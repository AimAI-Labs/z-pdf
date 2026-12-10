package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Security;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.CertificateParsingException;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.security.interfaces.DSAPublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfBoolean;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfLiteral;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNull;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.signatures.PdfPKCS7;
import com.itextpdf.signatures.SignatureUtil;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfSignatureLocator;
import io.github.aimailabs.zpdf.signing.SigningService.CertificateInfo;
import io.github.aimailabs.zpdf.signing.SigningService.CertificateStatus;
import io.github.aimailabs.zpdf.signing.SigningService.SignatureDetail;
import io.github.aimailabs.zpdf.signing.SigningService.SignatureRawDetails;
import io.github.aimailabs.zpdf.signing.SigningService.VerificationState;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本地离线 PDF 密码学验签器：校验签名完整性、文档覆盖范围及证书链信任状态（不发起外网 OCSP/CRL 请求）。
 */
@Component
public class LocalPdfSignatureVerifier {
    private static final Logger log = LoggerFactory.getLogger(LocalPdfSignatureVerifier.class);

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final PdfInspection pdf;
    private final PdfSignatureLocator signatureLocator;
    private final Set<TrustAnchor> trustAnchors;

    public LocalPdfSignatureVerifier(PdfInspection pdf,
            PdfSignatureLocator signatureLocator,
            @Value("${app.signing.trust-store-path:}") String trustStorePath) {
        this.pdf = pdf;
        this.signatureLocator = signatureLocator;
        this.trustAnchors = loadTrustAnchors(trustStorePath);
        log.info("local_signature_verifier_ready trustAnchors={} customTrustStore={}",
                trustAnchors.size(), trustStorePath != null && !trustStorePath.isBlank());
    }

    public LocalResult verify(Path pdfPath) {
        return pdf.read(pdfPath, document -> {
            SignatureUtil util = new SignatureUtil(document);
            List<String> names = util.getSignatureNames();
            if (names.isEmpty()) {
                return new LocalResult(VerificationState.SIGNATURE_DETECTED, List.of());
            }

            int totalRevisions = util.getTotalRevisions();
            List<PdfSignatureLocator.SignatureLocation> locations = signatureLocator.analyze(document, pdfPath);
            Map<String, PdfSignatureLocator.SignatureLocation> locationByField = new LinkedHashMap<>();
            for (PdfSignatureLocator.SignatureLocation loc : locations) {
                locationByField.putIfAbsent(loc.fieldName(), loc);
            }

            List<SignatureDetail> details = new ArrayList<>(names.size());
            boolean anyRejected = false;
            boolean allTrusted = true;

            for (int index = 0; index < names.size(); index++) {
                String name = names.get(index);
                boolean isLast = index == names.size() - 1;
                SignatureDetail detail = inspectSingleSignature(
                        util, name, totalRevisions, isLast, locationByField.get(name));
                details.add(detail);
                if (!detail.integrityValid() || detail.failureReason() != null) {
                    anyRejected = true;
                }
                if (detail.certificateStatus() != CertificateStatus.TRUSTED) {
                    allTrusted = false;
                }
            }

            VerificationState state;
            if (anyRejected) {
                state = VerificationState.REJECTED;
            } else if (allTrusted) {
                state = VerificationState.VERIFIED;
            } else {
                state = VerificationState.INTEGRITY_ONLY;
            }
            return new LocalResult(state, List.copyOf(details));
        });
    }

    public List<SignatureDetail> inspectDetailsSafely(Path pdfPath) {
        try {
            return verify(pdfPath).signatures();
        } catch (RuntimeException e) {
            log.debug("Local signature detail extraction skipped type={}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private SignatureDetail inspectSingleSignature(SignatureUtil util, String fieldName, int totalRevisions,
            boolean isLast, PdfSignatureLocator.SignatureLocation sigLocation) {
        int revision = util.getRevision(fieldName);
        boolean coversWholeDocument = util.signatureCoversWholeDocument(fieldName);

        PdfDictionary sigDict = safeGetSignatureDictionary(util, fieldName);

        PdfPKCS7 pkcs7;
        try {
            pkcs7 = util.readSignatureData(fieldName);
        } catch (RuntimeException e) {
            log.debug("Signature data parse failed type={}", e.getClass().getSimpleName());
            return invalidDetail(fieldName, coversWholeDocument, revision, totalRevisions, sigLocation,
                    extractRawDetails(sigDict, null));
        }
        if (pkcs7 == null) {
            return invalidDetail(fieldName, coversWholeDocument, revision, totalRevisions, sigLocation,
                    extractRawDetails(sigDict, null));
        }

        boolean integrityValid;
        try {
            integrityValid = pkcs7.verifySignatureIntegrityAndAuthenticity();
        } catch (GeneralSecurityException | RuntimeException e) {
            log.debug("Signature integrity verification failed type={}", e.getClass().getSimpleName());
            integrityValid = false;
        }

        X509Certificate signingCert = pkcs7.getSigningCertificate();
        CertificateStatus certStatus = verifyCertificate(signingCert, pkcs7.getSignCertificateChain());

        String signerName = firstNonBlank(extractPrincipalName(signingCert == null ? null : signingCert.getSubjectX500Principal()),
                pkcs7.getSignName());
        String issuerName = extractPrincipalName(signingCert == null ? null : signingCert.getIssuerX500Principal());
        Instant signedAt = toInstant(pkcs7.getTimeStampDate());
        if (signedAt == null) {
            signedAt = toInstant(pkcs7.getSignDate());
        }
        Instant notBefore = signingCert == null || signingCert.getNotBefore() == null
                ? null
                : signingCert.getNotBefore().toInstant();
        Instant notAfter = signingCert == null || signingCert.getNotAfter() == null
                ? null
                : signingCert.getNotAfter().toInstant();

        String failureReason = null;
        if (!integrityValid) {
            failureReason = "INTEGRITY_FAILED";
        } else if (isLast && !coversWholeDocument) {
            failureReason = "DOCUMENT_MODIFIED_AFTER_SIGN";
        }

        SignatureRawDetails rawDetails = extractRawDetails(sigDict, pkcs7);

        return new SignatureDetail(
                fieldName,
                signerName,
                issuerName,
                signedAt,
                integrityValid,
                coversWholeDocument,
                revision,
                totalRevisions,
                blankToNull(pkcs7.getDigestAlgorithmName()),
                blankToNull(pkcs7.getSignatureAlgorithmName()),
                blankToNull(pkcs7.getReason()),
                blankToNull(pkcs7.getLocation()),
                certStatus,
                notBefore,
                notAfter,
                failureReason,
                sigLocation,
                rawDetails);
    }

    private static SignatureDetail invalidDetail(String fieldName, boolean coversWholeDocument, int revision,
            int totalRevisions, PdfSignatureLocator.SignatureLocation sigLocation, SignatureRawDetails rawDetails) {
        return new SignatureDetail(
                fieldName,
                null,
                null,
                null,
                false,
                coversWholeDocument,
                revision,
                totalRevisions,
                null,
                null,
                null,
                null,
                CertificateStatus.INVALID,
                null,
                null,
                "INVALID_SIGNATURE_DATA",
                sigLocation,
                rawDetails);
    }

    private CertificateStatus verifyCertificate(X509Certificate signingCert, Certificate[] chain) {
        if (signingCert == null) {
            return CertificateStatus.INVALID;
        }
        try {
            signingCert.checkValidity();
        } catch (CertificateExpiredException | CertificateNotYetValidException e) {
            return CertificateStatus.EXPIRED;
        }
        if (trustAnchors.isEmpty()) {
            return CertificateStatus.UNTRUSTED;
        }

        try {
            List<X509Certificate> candidates = new ArrayList<>();
            candidates.add(signingCert);
            if (chain != null) {
                for (Certificate cert : chain) {
                    if (cert instanceof X509Certificate x509 && !x509.equals(signingCert)) {
                        candidates.add(x509);
                    }
                }
            }
            X509CertSelector selector = new X509CertSelector();
            selector.setCertificate(signingCert);
            PKIXBuilderParameters params = new PKIXBuilderParameters(trustAnchors, selector);
            params.setRevocationEnabled(false);
            params.addCertStore(CertStore.getInstance("Collection", new CollectionCertStoreParameters(candidates)));
            CertPathBuilder.getInstance("PKIX").build(params);
            return CertificateStatus.TRUSTED;
        } catch (CertPathBuilderException e) {
            return CertificateStatus.UNTRUSTED;
        } catch (GeneralSecurityException e) {
            log.debug("Certificate path validation error type={}", e.getClass().getSimpleName());
            return CertificateStatus.UNTRUSTED;
        }
    }

    private static Set<TrustAnchor> loadTrustAnchors(String customPath) {
        Set<TrustAnchor> anchors = new HashSet<>();
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore) null);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager x509Manager) {
                    for (X509Certificate cert : x509Manager.getAcceptedIssuers()) {
                        anchors.add(new TrustAnchor(cert, null));
                    }
                }
            }
        } catch (GeneralSecurityException e) {
            log.warn("Failed to load default JVM trust anchors type={}", e.getClass().getSimpleName());
        }

        if (customPath != null && !customPath.isBlank()) {
            Path path = Path.of(customPath.strip());
            if (!Files.exists(path)) {
                log.warn("Configured signing trust store path does not exist");
            } else {
                loadCustomAnchors(path, anchors);
            }
        }
        return Collections.unmodifiableSet(anchors);
    }

    private static void loadCustomAnchors(Path path, Set<TrustAnchor> anchors) {
        try {
            if (Files.isDirectory(path)) {
                try (Stream<Path> files = Files.list(path)) {
                    files.filter(Files::isRegularFile)
                            .filter(LocalPdfSignatureVerifier::isCertificateFile)
                            .forEach(file -> loadPemOrDerFile(file, anchors));
                }
            } else if (isKeyStoreFile(path)) {
                loadKeyStoreFile(path, anchors);
            } else {
                loadPemOrDerFile(path, anchors);
            }
        } catch (IOException e) {
            log.warn("Failed to read configured signing trust store type={}", e.getClass().getSimpleName());
        }
    }

    private static boolean isCertificateFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".pem") || name.endsWith(".crt") || name.endsWith(".cer") || name.endsWith(".der");
    }

    private static boolean isKeyStoreFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".jks") || name.endsWith(".p12") || name.endsWith(".pfx");
    }

    private static void loadPemOrDerFile(Path file, Set<TrustAnchor> anchors) {
        try (InputStream in = Files.newInputStream(file)) {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            for (Certificate cert : factory.generateCertificates(in)) {
                if (cert instanceof X509Certificate x509) {
                    anchors.add(new TrustAnchor(x509, null));
                }
            }
        } catch (IOException | GeneralSecurityException e) {
            log.warn("Skipped unreadable trust certificate file type={}", e.getClass().getSimpleName());
        }
    }

    private static void loadKeyStoreFile(Path file, Set<TrustAnchor> anchors) {
        try {
            KeyStore store = KeyStore.getInstance(file.toFile(), (char[]) null);
            Enumeration<String> aliases = store.aliases();
            while (aliases.hasMoreElements()) {
                Certificate cert = store.getCertificate(aliases.nextElement());
                if (cert instanceof X509Certificate x509) {
                    anchors.add(new TrustAnchor(x509, null));
                }
            }
        } catch (IOException | GeneralSecurityException e) {
            log.warn("Skipped unreadable trust keystore file type={}", e.getClass().getSimpleName());
        }
    }

    private static String extractPrincipalName(X500Principal principal) {
        if (principal == null) {
            return null;
        }
        String dn = principal.getName(X500Principal.RFC2253);
        try {
            LdapName ldap = new LdapName(dn);
            String cn = null;
            String org = null;
            String ou = null;
            for (Rdn rdn : ldap.getRdns()) {
                String type = rdn.getType().toUpperCase(Locale.ROOT);
                String value = rdn.getValue() == null ? null : rdn.getValue().toString().strip();
                if (value == null || value.isEmpty()) {
                    continue;
                }
                switch (type) {
                    case "CN" -> cn = value;
                    case "O" -> org = value;
                    case "OU" -> ou = value;
                    default -> {
                    }
                }
            }
            return firstNonBlank(cn, org, ou, dn);
        } catch (InvalidNameException e) {
            return blankToNull(dn);
        }
    }

    private static PdfDictionary safeGetSignatureDictionary(SignatureUtil util, String fieldName) {
        try {
            return util.getSignatureDictionary(fieldName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static SignatureRawDetails extractRawDetails(PdfDictionary sigDict, PdfPKCS7 pkcs7) {
        String filter = null;
        String subFilter = null;
        String signatureObjRef = null;
        String rawSignDate = null;
        String contactInfo = null;
        List<Long> byteRange = List.of();
        Integer contentsBytes = null;
        Integer contentsSlotBytes = null;
        String contentsHexPreview = null;
        String rawSigDictionary = null;
        Integer docMdpPermission = null;

        if (sigDict != null) {
            PdfName filterName = sigDict.getAsName(PdfName.Filter);
            filter = filterName == null ? null : blankToNull(filterName.getValue());
            PdfName subFilterName = sigDict.getAsName(PdfName.SubFilter);
            subFilter = subFilterName == null ? null : blankToNull(subFilterName.getValue());
            PdfIndirectReference ref = sigDict.getIndirectReference();
            if (ref != null) {
                signatureObjRef = ref.getObjNumber() + " " + ref.getGenNumber() + " R";
            }
            PdfString mStr = sigDict.getAsString(PdfName.M);
            rawSignDate = mStr == null ? null : blankToNull(mStr.toUnicodeString());
            PdfString contactStr = sigDict.getAsString(PdfName.ContactInfo);
            contactInfo = contactStr == null ? null : blankToNull(contactStr.toUnicodeString());
            byteRange = extractByteRange(sigDict.getAsArray(PdfName.ByteRange));
            PdfString contentsStr = sigDict.getAsString(PdfName.Contents);
            if (contentsStr != null) {
                byte[] rawContents = contentsStr.getValueBytes();
                if (rawContents != null) {
                    contentsSlotBytes = rawContents.length;
                    int trimmed = rawContents.length;
                    while (trimmed > 0 && rawContents[trimmed - 1] == 0) {
                        trimmed--;
                    }
                    contentsBytes = trimmed;
                    contentsHexPreview = formatContentsHexPreview(rawContents, trimmed);
                }
            }
            docMdpPermission = extractDocMdpPermission(sigDict);
            rawSigDictionary = formatRawSignatureDictionary(sigDict, contentsHexPreview, contentsBytes,
                    contentsSlotBytes);
        }

        if (pkcs7 == null) {
            return new SignatureRawDetails(
                    filter,
                    subFilter,
                    signatureObjRef,
                    rawSignDate,
                    contactInfo,
                    byteRange,
                    contentsBytes,
                    contentsSlotBytes,
                    null,
                    null,
                    null,
                    null,
                    null,
                    docMdpPermission,
                    "NONE",
                    false,
                    false,
                    null,
                    null,
                    null,
                    0,
                    0,
                    null,
                    List.of(),
                    rawSigDictionary,
                    contentsHexPreview);
        }

        if (subFilter == null) {
            PdfName pkcsSub = safeInvoke(() -> pkcs7.getFilterSubtype());
            subFilter = pkcsSub == null ? null : blankToNull(pkcsSub.getValue());
        }

        Integer cmsVersion = safeInvoke(() -> pkcs7.getVersion());
        Integer signerInfoVersion = safeInvoke(() -> pkcs7.getSigningInfoVersion());
        String digestAlgorithmOid = blankToNull(safeInvoke(pkcs7::getDigestAlgorithmOid));
        String signatureMechanismName = blankToNull(safeInvoke(pkcs7::getSignatureMechanismName));
        String signatureMechanismOid = blankToNull(safeInvoke(pkcs7::getSignatureMechanismOid));
        boolean timestampSignature = Boolean.TRUE.equals(safeInvoke(pkcs7::isTsp));

        Instant timestampAt = toInstant(safeInvoke(pkcs7::getTimeStampDate));
        if (timestampAt == null) {
            var tstInfo = safeInvoke(pkcs7::getTimeStampTokenInfo);
            if (tstInfo != null) {
                try {
                    var genTime = tstInfo.getGenTime();
                    if (genTime != null) {
                        timestampAt = genTime.toInstant();
                    }
                } catch (Exception ignored) {
                    // Skip unparseable timestamp genTime.
                }
            }
        }
        boolean hasTimestamp = timestampAt != null || safeInvoke(pkcs7::getTimeStampTokenInfo) != null;
        Boolean timestampImprintValid = null;
        if (hasTimestamp) {
            try {
                timestampImprintValid = pkcs7.verifyTimestampImprint();
            } catch (GeneralSecurityException | RuntimeException ignored) {
                timestampImprintValid = Boolean.FALSE;
            }
        }
        String timestampAuthority = extractTimestampAuthority(safeInvoke(pkcs7::getTimestampCertificates));
        String signingTimeSource = timestampAt != null
                ? "TIMESTAMP"
                : (toInstant(safeInvoke(pkcs7::getSignDate)) != null ? "SIGNER_CLOCK" : "NONE");

        int ocspCount = countOcsps(pkcs7);
        int crlCount = countCrls(pkcs7);

        X509Certificate signingCert = safeInvoke(pkcs7::getSigningCertificate);
        CertificateInfo signingCertInfo = toCertificateInfo(signingCert);
        List<CertificateInfo> chainInfos = buildCertificateChainInfos(signingCert, pkcs7);

        return new SignatureRawDetails(
                filter,
                subFilter,
                signatureObjRef,
                rawSignDate,
                contactInfo,
                byteRange,
                contentsBytes,
                contentsSlotBytes,
                cmsVersion,
                signerInfoVersion,
                digestAlgorithmOid,
                signatureMechanismName,
                signatureMechanismOid,
                docMdpPermission,
                signingTimeSource,
                timestampSignature,
                hasTimestamp,
                timestampAt,
                timestampImprintValid,
                timestampAuthority,
                ocspCount,
                crlCount,
                signingCertInfo,
                chainInfos,
                rawSigDictionary,
                contentsHexPreview);
    }

    private static List<Long> extractByteRange(PdfArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            PdfNumber num = array.getAsNumber(i);
            if (num != null) {
                values.add(num.longValue());
            }
        }
        return List.copyOf(values);
    }

    private static Integer extractDocMdpPermission(PdfDictionary sigDict) {
        PdfArray refs = sigDict.getAsArray(PdfName.Reference);
        if (refs == null) {
            return null;
        }
        for (int i = 0; i < refs.size(); i++) {
            PdfDictionary ref = refs.getAsDictionary(i);
            if (ref != null && PdfName.DocMDP.equals(ref.getAsName(PdfName.TransformMethod))) {
                PdfDictionary params = ref.getAsDictionary(PdfName.TransformParams);
                if (params != null) {
                    PdfNumber p = params.getAsNumber(PdfName.P);
                    if (p != null) {
                        return p.intValue();
                    }
                }
            }
        }
        return null;
    }

    private static String extractTimestampAuthority(Certificate[] tsaCerts) {
        if (tsaCerts == null || tsaCerts.length == 0) {
            return null;
        }
        for (Certificate cert : tsaCerts) {
            if (cert instanceof X509Certificate x509) {
                String name = extractPrincipalName(x509.getSubjectX500Principal());
                if (name != null) {
                    return name;
                }
            }
        }
        return null;
    }

    private static int countOcsps(PdfPKCS7 pkcs7) {
        int count = 0;
        if (safeInvoke(pkcs7::getOcsp) != null) {
            count++;
        }
        var signedOcsps = safeInvoke(pkcs7::getSignedDataOcsps);
        if (signedOcsps != null) {
            count = Math.max(count, signedOcsps.size());
        }
        return count;
    }

    private static int countCrls(PdfPKCS7 pkcs7) {
        int count = 0;
        var crls = safeInvoke(pkcs7::getCRLs);
        if (crls != null) {
            count += crls.size();
        }
        var signedCrls = safeInvoke(pkcs7::getSignedDataCRLs);
        if (signedCrls != null) {
            count = Math.max(count, signedCrls.size());
        }
        return count;
    }

    private static List<CertificateInfo> buildCertificateChainInfos(X509Certificate signingCert, PdfPKCS7 pkcs7) {
        Certificate[] rawChain = safeInvoke(pkcs7::getSignCertificateChain);
        if (rawChain == null || rawChain.length == 0) {
            rawChain = safeInvoke(pkcs7::getCertificates);
        }
        List<X509Certificate> ordered = new ArrayList<>();
        Set<X509Certificate> seen = new HashSet<>();
        if (signingCert != null && seen.add(signingCert)) {
            ordered.add(signingCert);
        }
        if (rawChain != null) {
            for (Certificate cert : rawChain) {
                if (cert instanceof X509Certificate x509 && seen.add(x509)) {
                    ordered.add(x509);
                }
            }
        }
        List<CertificateInfo> infos = new ArrayList<>(ordered.size());
        for (X509Certificate x509 : ordered) {
            CertificateInfo info = toCertificateInfo(x509);
            if (info != null) {
                infos.add(info);
            }
        }
        return List.copyOf(infos);
    }

    private static CertificateInfo toCertificateInfo(X509Certificate cert) {
        if (cert == null) {
            return null;
        }
        X500Principal subject = cert.getSubjectX500Principal();
        X500Principal issuer = cert.getIssuerX500Principal();
        String subjectDn = subject == null ? null : blankToNull(subject.getName(X500Principal.RFC2253));
        String issuerDn = issuer == null ? null : blankToNull(issuer.getName(X500Principal.RFC2253));
        String subjectName = extractPrincipalName(subject);
        String issuerName = extractPrincipalName(issuer);
        String serial = cert.getSerialNumber() == null
                ? null
                : cert.getSerialNumber().toString(16).toUpperCase(Locale.ROOT);
        PublicKey pubKey = cert.getPublicKey();
        String pubAlgo = pubKey == null ? null : blankToNull(pubKey.getAlgorithm());
        Integer pubBits = resolvePublicKeyBits(pubKey);
        String sigAlgo = blankToNull(cert.getSigAlgName());
        String sigAlgoOid = blankToNull(cert.getSigAlgOID());
        String fingerprint = sha256Fingerprint(cert);
        List<String> keyUsage = extractKeyUsage(cert);
        List<String> eku = extractExtendedKeyUsage(cert);
        List<String> ekuOids = extractExtendedKeyUsageOids(cert);
        int basicConstraints = cert.getBasicConstraints();
        boolean isCa = basicConstraints >= 0;
        boolean selfSigned = subject != null && subject.equals(issuer);

        return new CertificateInfo(
                subjectName,
                subjectDn,
                issuerName,
                issuerDn,
                serial,
                cert.getVersion(),
                cert.getNotBefore() == null ? null : cert.getNotBefore().toInstant(),
                cert.getNotAfter() == null ? null : cert.getNotAfter().toInstant(),
                pubAlgo,
                pubBits,
                sigAlgo,
                sigAlgoOid,
                fingerprint,
                keyUsage,
                eku,
                isCa,
                selfSigned,
                basicConstraints,
                ekuOids);
    }

    private static Integer resolvePublicKeyBits(PublicKey key) {
        if (key == null) {
            return null;
        }
        if (key instanceof RSAPublicKey rsa) {
            return rsa.getModulus().bitLength();
        }
        if (key instanceof ECPublicKey ec && ec.getParams() != null && ec.getParams().getCurve() != null
                && ec.getParams().getCurve().getField() != null) {
            return ec.getParams().getCurve().getField().getFieldSize();
        }
        if (key instanceof DSAPublicKey dsa && dsa.getParams() != null && dsa.getParams().getP() != null) {
            return dsa.getParams().getP().bitLength();
        }
        return null;
    }

    private static String sha256Fingerprint(X509Certificate cert) {
        try {
            byte[] encoded = cert.getEncoded();
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded);
            StringBuilder out = new StringBuilder(digest.length * 3);
            for (int i = 0; i < digest.length; i++) {
                if (i > 0) {
                    out.append(':');
                }
                int b = digest[i] & 0xFF;
                out.append(Character.forDigit((b >>> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return out.toString().toUpperCase(Locale.ROOT);
        } catch (GeneralSecurityException | RuntimeException ignored) {
            return null;
        }
    }

    private static final String[] KEY_USAGE_NAMES = {
            "digitalSignature",
            "nonRepudiation",
            "keyEncipherment",
            "dataEncipherment",
            "keyAgreement",
            "keyCertSign",
            "cRLSign",
            "encipherOnly",
            "decipherOnly"
    };

    private static List<String> extractKeyUsage(X509Certificate cert) {
        boolean[] bits = cert.getKeyUsage();
        if (bits == null) {
            return List.of();
        }
        List<String> usages = new ArrayList<>();
        for (int i = 0; i < Math.min(bits.length, KEY_USAGE_NAMES.length); i++) {
            if (bits[i]) {
                usages.add(KEY_USAGE_NAMES[i]);
            }
        }
        return List.copyOf(usages);
    }

    private static final Map<String, String> EKU_LABELS = Map.of(
            "1.3.6.1.5.5.7.3.1", "serverAuth",
            "1.3.6.1.5.5.7.3.2", "clientAuth",
            "1.3.6.1.5.5.7.3.3", "codeSigning",
            "1.3.6.1.5.5.7.3.4", "emailProtection",
            "1.3.6.1.5.5.7.3.8", "timeStamping",
            "1.3.6.1.5.5.7.3.9", "ocspSigning",
            "1.2.840.113583.1.1.5", "adobePdfSigning",
            "1.3.6.1.4.1.311.10.3.12", "documentSigning");

    private static List<String> extractExtendedKeyUsage(X509Certificate cert) {
        try {
            List<String> oids = cert.getExtendedKeyUsage();
            if (oids == null || oids.isEmpty()) {
                return List.of();
            }
            List<String> labels = new ArrayList<>(oids.size());
            for (String oid : oids) {
                String label = EKU_LABELS.get(oid);
                labels.add(label == null ? oid : label + " (" + oid + ")");
            }
            return List.copyOf(labels);
        } catch (CertificateParsingException | RuntimeException ignored) {
            return List.of();
        }
    }

    private static List<String> extractExtendedKeyUsageOids(X509Certificate cert) {
        try {
            List<String> oids = cert.getExtendedKeyUsage();
            if (oids == null || oids.isEmpty()) {
                return List.of();
            }
            return List.copyOf(oids);
        } catch (CertificateParsingException | RuntimeException ignored) {
            return List.of();
        }
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final int MAX_RAW_SIG_DICT_CHARS = 4096;

    private static String formatContentsHexPreview(byte[] raw, int effectiveLen) {
        if (raw == null || effectiveLen <= 0) {
            return null;
        }
        int previewLen = Math.min(effectiveLen, 32);
        StringBuilder out = new StringBuilder(previewLen * 2 + 3);
        for (int i = 0; i < previewLen; i++) {
            int b = raw[i] & 0xFF;
            out.append(HEX[(b >>> 4) & 0x0F]).append(HEX[b & 0x0F]);
        }
        if (effectiveLen > previewLen) {
            out.append("...");
        }
        return out.toString();
    }

    private static String formatRawSignatureDictionary(
            PdfDictionary sigDict,
            String contentsHexPreview,
            Integer contentsBytes,
            Integer contentsSlotBytes) {
        if (sigDict == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        PdfIndirectReference selfRef = sigDict.getIndirectReference();
        if (selfRef != null) {
            out.append(selfRef.getObjNumber()).append(' ').append(selfRef.getGenNumber()).append(" obj\n");
        }
        out.append("<<\n");
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        visited.add(sigDict);
        int count = 0;
        for (PdfName key : sigDict.keySet()) {
            if (count++ >= 48 || out.length() >= MAX_RAW_SIG_DICT_CHARS) {
                out.append("  ...\n");
                break;
            }
            out.append("  ").append(key).append(' ');
            if (PdfName.Contents.equals(key)) {
                out.append('<').append(contentsHexPreview == null ? "" : contentsHexPreview).append('>');
                if (contentsBytes != null || contentsSlotBytes != null) {
                    out.append(" % (effective=").append(contentsBytes == null ? 0 : contentsBytes)
                            .append(" B, slot=").append(contentsSlotBytes == null ? 0 : contentsSlotBytes)
                            .append(" B)");
                }
            } else {
                appendRawPdfObject(out, sigDict.get(key, false), 1, visited);
            }
            out.append('\n');
        }
        out.append(">>");
        if (selfRef != null) {
            out.append("\nendobj");
        }
        if (out.length() > MAX_RAW_SIG_DICT_CHARS) {
            return out.substring(0, MAX_RAW_SIG_DICT_CHARS - 1) + "…";
        }
        return out.toString();
    }

    private static void appendRawPdfObject(StringBuilder out, PdfObject obj, int depth, Set<PdfObject> visited) {
        if (out.length() >= MAX_RAW_SIG_DICT_CHARS) {
            return;
        }
        if (obj == null || obj instanceof PdfNull) {
            out.append("null");
            return;
        }
        if (obj instanceof PdfIndirectReference ref) {
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
            return;
        }
        if (obj instanceof PdfName || obj instanceof PdfNumber || obj instanceof PdfBoolean || obj instanceof PdfLiteral) {
            out.append(obj);
            return;
        }
        if (obj instanceof PdfString str) {
            appendRawPdfString(out, str);
            return;
        }
        if (depth >= 2 && obj.getIndirectReference() != null) {
            PdfIndirectReference ref = obj.getIndirectReference();
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
            return;
        }
        if (!visited.add(obj)) {
            out.append("...");
            return;
        }
        try {
            if (obj instanceof PdfArray array) {
                if (depth >= 4) {
                    out.append("[...]");
                    return;
                }
                out.append('[');
                int limit = Math.min(array.size(), 32);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    appendRawPdfObject(out, array.get(i, false), depth + 1, visited);
                }
                if (array.size() > limit) {
                    out.append(" ...");
                }
                out.append(']');
                return;
            }
            if (obj instanceof PdfStream stream) {
                out.append("<<...>> stream(").append(stream.getLength()).append(" B)");
                return;
            }
            if (obj instanceof PdfDictionary dict) {
                if (depth >= 4) {
                    out.append("<<...>>");
                    return;
                }
                out.append("<<");
                int count = 0;
                for (PdfName key : dict.keySet()) {
                    if (count++ >= 24) {
                        out.append(" ...");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    appendRawPdfObject(out, dict.get(key, false), depth + 1, visited);
                }
                out.append(">>");
                return;
            }
            out.append(obj);
        } finally {
            visited.remove(obj);
        }
    }

    private static void appendRawPdfString(StringBuilder out, PdfString str) {
        byte[] bytes = str.getValueBytes();
        if (bytes == null) {
            out.append("()");
            return;
        }
        if (str.isHexWriting()) {
            out.append('<');
            int limit = Math.min(bytes.length, 64);
            for (int i = 0; i < limit; i++) {
                int b = bytes[i] & 0xFF;
                out.append(HEX[(b >>> 4) & 0x0F]).append(HEX[b & 0x0F]);
            }
            if (bytes.length > limit) {
                out.append("...");
            }
            out.append('>');
            return;
        }
        out.append('(');
        int limit = Math.min(bytes.length, 256);
        for (int i = 0; i < limit; i++) {
            int value = bytes[i] & 0xFF;
            if (value == '(' || value == ')' || value == '\\') {
                out.append('\\').append((char) value);
            } else if (value == '\r') {
                out.append("\\r");
            } else if (value == '\n') {
                out.append("\\n");
            } else if (value == '\t') {
                out.append("\\t");
            } else if (value >= 0x20 && value <= 0x7E) {
                out.append((char) value);
            } else {
                out.append("\\x").append(HEX[(value >>> 4) & 0x0F]).append(HEX[value & 0x0F]);
            }
        }
        if (bytes.length > limit) {
            out.append("...");
        }
        out.append(')');
    }

    private static <T> T safeInvoke(java.util.function.Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Instant toInstant(Calendar calendar) {
        return calendar == null ? null : calendar.toInstant();
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            String candidate = blankToNull(value);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    public record LocalResult(VerificationState state, List<SignatureDetail> signatures) {
    }
}
