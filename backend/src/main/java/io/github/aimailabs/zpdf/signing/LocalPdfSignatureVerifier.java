package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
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

import com.itextpdf.signatures.PdfPKCS7;
import com.itextpdf.signatures.SignatureUtil;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfSignatureLocator;
import io.github.aimailabs.zpdf.signing.SigningService.CertificateStatus;
import io.github.aimailabs.zpdf.signing.SigningService.SignatureDetail;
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

        PdfPKCS7 pkcs7;
        try {
            pkcs7 = util.readSignatureData(fieldName);
        } catch (RuntimeException e) {
            log.debug("Signature data parse failed type={}", e.getClass().getSimpleName());
            return invalidDetail(fieldName, coversWholeDocument, revision, totalRevisions, sigLocation);
        }
        if (pkcs7 == null) {
            return invalidDetail(fieldName, coversWholeDocument, revision, totalRevisions, sigLocation);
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
                sigLocation);
    }

    private static SignatureDetail invalidDetail(String fieldName, boolean coversWholeDocument, int revision,
            int totalRevisions, PdfSignatureLocator.SignatureLocation sigLocation) {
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
                sigLocation);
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
