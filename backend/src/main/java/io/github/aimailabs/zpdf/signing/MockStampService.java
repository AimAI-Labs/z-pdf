package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.forms.form.element.SignatureFieldAppearance;
import com.itextpdf.io.image.ImageData;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.StampingProperties;
import com.itextpdf.kernel.pdf.annot.PdfWidgetAnnotation;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.element.Div;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.Property;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;
import com.itextpdf.signatures.BouncyCastleDigest;
import com.itextpdf.signatures.PdfSigner;
import com.itextpdf.signatures.PrivateKeySignature;
import com.itextpdf.signatures.SignerProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 无状态模拟盖章服务：支持未签名域 / 关键字 / 画布坐标定位、单页或全页印章叠加，
 * 以及可选的内存自签名测试证书 CMS 数字签名。
 */
@Service
public class MockStampService {
    private static final Logger log = LoggerFactory.getLogger(MockStampService.class);
    private static final int MAX_SEAL_IMAGE_BYTES = 2 * 1024 * 1024;
    private static final float DEFAULT_STAMP_SIZE = 110f;
    private static final float MIN_STAMP_SIZE = 24f;
    private static final float MAX_STAMP_SIZE = 400f;
    private static final float DEFAULT_MARGIN = 48f;
    private static final int MAX_CACHED_CERTS = 8;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final PdfInspection inspection;
    private final LocalPdfSignatureVerifier localVerifier;
    private final MockSealGenerator sealGenerator;
    private final Map<String, SelfSignedIdentity> identityCache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHED_CERTS, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SelfSignedIdentity> eldest) {
                    return size() > MAX_CACHED_CERTS;
                }
            });

    public MockStampService(PdfInspection inspection, LocalPdfSignatureVerifier localVerifier,
            MockSealGenerator sealGenerator) {
        this.inspection = inspection;
        this.localVerifier = localVerifier;
        this.sealGenerator = sealGenerator;
    }

    public StampResult stamp(PdfTempWorkspace.Captured source, PdfInspection.Metadata metadata,
            PdfTempWorkspace.TempFile output, StampOptions rawOptions, byte[] customSealImage, UUID traceId)
            throws IOException {
        if (metadata.format() == PdfInspection.Format.XFA || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                    "XFA PDF does not support mock stamping.");
        }

        StampOptions options = normalizeOptions(rawOptions);
        boolean hasCustomImage = customSealImage != null && customSealImage.length > 0;
        ImageData sealImageData = resolveSealImage(options, customSealImage);

        float stampW = clampSize(options.stampWidth(), DEFAULT_STAMP_SIZE);
        float stampH = clampSize(options.stampHeight(), DEFAULT_STAMP_SIZE);
        boolean allPages = Boolean.TRUE.equals(options.allPage());
        boolean attachSignature = options.attachSignature() == null || Boolean.TRUE.equals(options.attachSignature());

        ResolvedTarget target = resolveTarget(source.path(), options, stampW, stampH);
        long started = System.nanoTime();

        if (attachSignature) {
            stampWithCmsSignature(source.path(), output, target, sealImageData, allPages, options);
        } else {
            stampVisualOnly(source.path(), output, target, sealImageData, allPages);
        }

        PdfTempWorkspace.Captured captured = output.captured();
        PdfInspection.Metadata resultMeta = inspection.inspect(captured.path());
        if (resultMeta.pageCount() != metadata.pageCount()) {
            throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "MOCK_STAMP_FAILED",
                    "Mock stamped PDF page count mismatch.");
        }

        SigningService.VerificationState signatureState = null;
        if (attachSignature) {
            if (!resultMeta.hasSignature()) {
                throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "MOCK_STAMP_FAILED",
                        "Mock stamped PDF is missing signature.");
            }
            var verified = localVerifier.verify(captured.path());
            if (verified.signatures().isEmpty()
                    || !verified.signatures().getLast().integrityValid()) {
                throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "MOCK_STAMP_FAILED",
                        "Mock stamped PDF failed local integrity verification.");
            }
            signatureState = verified.state();
        } else if (resultMeta.hasSignature()) {
            signatureState = localVerifier.verify(captured.path()).state();
        }

        long durationMs = (System.nanoTime() - started) / 1_000_000L;
        log.info("pdf_mock_stamp result=SUCCEEDED traceId={} mode={} page={} allPages={} attachSignature={} "
                + "customImage={} pages={} bytes={} durationMs={}",
                traceId, target.resolvedMode(), target.pageNumber(), allPages, attachSignature,
                hasCustomImage, resultMeta.pageCount(), captured.size(), durationMs);

        return new StampResult(captured, resultMeta.pageCount(), attachSignature, signatureState, target.resolvedMode(),
                target.pageNumber(), allPages);
    }

    private ImageData resolveSealImage(StampOptions options, byte[] customSealImage) throws IOException {
        byte[] imageBytes;
        if (customSealImage != null && customSealImage.length > 0) {
            if (customSealImage.length > MAX_SEAL_IMAGE_BYTES || !isPngOrJpeg(customSealImage)) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SEAL_IMAGE",
                        "Seal image must be a valid PNG or JPEG under 2 MiB.");
            }
            imageBytes = customSealImage;
        } else {
            imageBytes = sealGenerator.generatePng(options.sealText(), options.sealSubText());
        }

        try {
            ImageData data = ImageDataFactory.create(imageBytes);
            if (data == null || data.getWidth() <= 0 || data.getHeight() <= 0) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SEAL_IMAGE",
                        "Seal image has invalid dimensions.");
            }
            return data;
        } catch (ApiProblem e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SEAL_IMAGE",
                    "Seal image could not be decoded.");
        }
    }

    private ResolvedTarget resolveTarget(Path pdfPath, StampOptions options, float stampW, float stampH) {
        return inspection.read(pdfPath, doc -> {
            LocateMode mode = options.locateMode() == null ? LocateMode.AUTO : options.locateMode();
            String preferredField = blankToNull(options.signatureFieldName());
            String stampKey = blankToNull(options.stampKey());

            return switch (mode) {
                case UNSIGNED_FIELD -> {
                    ResolvedTarget found = findUnsignedSignatureField(doc, preferredField);
                    if (found == null) {
                        throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "NO_UNSIGNED_SIGNATURE_FIELD",
                                "No unsigned signature field found in this PDF.");
                    }
                    yield found;
                }
                case KEYWORD -> {
                    if (stampKey == null) {
                        throw ApiProblem.badRequest("Stamp keyword is required in KEYWORD mode.");
                    }
                    ResolvedTarget found = locateByKeyword(doc, stampKey, stampW, stampH);
                    if (found == null) {
                        throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "STAMP_KEYWORD_NOT_FOUND",
                                "The stamp keyword was not found in this PDF.");
                    }
                    yield found;
                }
                case PLACEMENT -> {
                    if (options.placement() == null) {
                        throw invalidPlacement("missing_placement");
                    }
                    yield resolvePlacement(doc, options.placement());
                }
                case AUTO -> {
                    if (preferredField != null) {
                        ResolvedTarget specified = findUnsignedSignatureField(doc, preferredField);
                        if (specified == null) {
                            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "NO_UNSIGNED_SIGNATURE_FIELD",
                                    "Specified unsigned signature field was not found.");
                        }
                        yield specified;
                    }
                    ResolvedTarget unsignedField = findUnsignedSignatureField(doc, null);
                    if (unsignedField != null) {
                        yield unsignedField;
                    }
                    if (options.placement() != null) {
                        yield resolvePlacement(doc, options.placement());
                    }
                    if (stampKey != null) {
                        ResolvedTarget byKeyword = locateByKeyword(doc, stampKey, stampW, stampH);
                        if (byKeyword != null) {
                            yield byKeyword;
                        }
                        yield defaultLastPageTarget(doc, stampW, stampH, "DEFAULT_FALLBACK");
                    }
                    yield defaultLastPageTarget(doc, stampW, stampH, "DEFAULT_LAST_PAGE");
                }
            };
        });
    }

    private ResolvedTarget findUnsignedSignatureField(PdfDocument doc, String preferredName) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(doc, false);
        if (form == null) {
            return null;
        }
        Map<String, PdfFormField> allFields = form.getAllFormFields();
        for (var entry : allFields.entrySet()) {
            String name = entry.getKey();
            PdfFormField field = entry.getValue();
            if (!field.getChildFormFields().isEmpty()) {
                continue;
            }
            if (preferredName != null && !preferredName.equals(name)) {
                continue;
            }
            if (!PdfName.Sig.equals(field.getFormType())) {
                continue;
            }
            var value = field.getValue();
            if (value != null && !value.isNull()) {
                continue;
            }
            if (field.getPdfObject().containsKey(PdfName.V) && !field.getPdfObject().get(PdfName.V).isNull()) {
                continue;
            }
            List<PdfWidgetAnnotation> widgets = field.getWidgets();
            if (widgets.isEmpty()) {
                continue;
            }
            for (PdfWidgetAnnotation widget : widgets) {
                int pageNumber = resolveWidgetPageNumber(doc, widget);
                Rectangle rect = toRectangle(widget.getRectangle());
                if (pageNumber >= 1 && rect != null && rect.getWidth() > 0 && rect.getHeight() > 0) {
                    return new ResolvedTarget("UNSIGNED_FIELD", pageNumber, rect, name);
                }
            }
        }
        return null;
    }

    private int resolveWidgetPageNumber(PdfDocument doc, PdfWidgetAnnotation widget) {
        PdfPage page = widget.getPage();
        if (page != null) {
            int number = doc.getPageNumber(page);
            if (number >= 1) {
                return number;
            }
        }
        PdfDictionary widgetDict = widget.getPdfObject();
        for (int p = 1; p <= doc.getNumberOfPages(); p++) {
            PdfArray annots = doc.getPage(p).getPdfObject().getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                if (annots.getAsDictionary(i) == widgetDict) {
                    return p;
                }
            }
        }
        return -1;
    }

    private ResolvedTarget locateByKeyword(PdfDocument doc, String stampKey, float stampW, float stampH) {
        String compactKey = stripWhitespace(stampKey);
        for (int p = doc.getNumberOfPages(); p >= 1; p--) {
            PdfPage page = doc.getPage(p);
            KeywordCollector collector = new KeywordCollector();
            new PdfCanvasProcessor(collector).processPageContent(page);

            Rectangle keywordBox = collector.findLastMatch(stampKey, compactKey);
            if (keywordBox == null) {
                continue;
            }
            float cx = keywordBox.getLeft() + keywordBox.getWidth() / 2f;
            float cy = keywordBox.getBottom() + keywordBox.getHeight() / 2f;
            Rectangle desired = new Rectangle(cx - stampW / 2f, cy - stampH / 2f, stampW, stampH);
            Rectangle clamped = clampToPage(page, desired);
            return new ResolvedTarget("KEYWORD", p, clamped, null);
        }
        return null;
    }

    private ResolvedTarget resolvePlacement(PdfDocument doc, SigningService.PlacementInput input) {
        var coords = input.rect();
        if (input.pageIndex() == null || input.pageIndex() < 0 || input.pageIndex() >= doc.getNumberOfPages()
                || coords == null || coords.size() != 4
                || coords.stream().anyMatch(v -> v == null || !Double.isFinite(v))) {
            throw invalidPlacement("malformed_placement");
        }
        float left = coords.get(0).floatValue();
        float bottom = coords.get(1).floatValue();
        float right = coords.get(2).floatValue();
        float top = coords.get(3).floatValue();
        if (left >= right || bottom >= top) {
            throw invalidPlacement("inverted_rect");
        }
        int pageNumber = input.pageIndex() + 1;
        PdfPage page = doc.getPage(pageNumber);
        Rectangle bounds = visibleBounds(page);
        if (page.getRotation() % 90 != 0
                || left < bounds.getLeft()
                || bottom < bounds.getBottom()
                || right > bounds.getRight()
                || top > bounds.getTop()) {
            throw invalidPlacement("rect_out_of_page_bounds");
        }
        return new ResolvedTarget("PLACEMENT", pageNumber, new Rectangle(left, bottom, right - left, top - bottom),
                null);
    }

    private ResolvedTarget defaultLastPageTarget(PdfDocument doc, float stampW, float stampH, String resolvedMode) {
        int lastPage = doc.getNumberOfPages();
        PdfPage page = doc.getPage(lastPage);
        Rectangle bounds = visibleBounds(page);
        float w = Math.min(stampW, Math.max(MIN_STAMP_SIZE, bounds.getWidth() - 16f));
        float h = Math.min(stampH, Math.max(MIN_STAMP_SIZE, bounds.getHeight() - 16f));
        float marginX = Math.min(DEFAULT_MARGIN, Math.max(8f, (bounds.getWidth() - w) / 4f));
        float marginY = Math.min(DEFAULT_MARGIN, Math.max(8f, (bounds.getHeight() - h) / 4f));
        float x = bounds.getRight() - w - marginX;
        float y = bounds.getBottom() + marginY;
        Rectangle clamped = clampToPage(page, new Rectangle(x, y, w, h));
        return new ResolvedTarget(resolvedMode, lastPage, clamped, null);
    }

    private void stampWithCmsSignature(Path sourcePdf, PdfTempWorkspace.TempFile output, ResolvedTarget target,
            ImageData imageData, boolean allPages, StampOptions options) throws IOException {
        String signerCn = firstNonBlank(options.signerName(), options.sealText(), "ZPDF Mock Signer");
        SelfSignedIdentity identity = getOrCreateIdentity(signerCn);

        PdfReader reader = null;
        OutputStream out = null;
        try {
            reader = PdfInspection.openReader(sourcePdf, new com.itextpdf.kernel.pdf.ReaderProperties());
            out = output.open();
            PdfSigner signer = new PdfSigner(reader, out, new StampingProperties().useAppendMode());
            PdfDocument doc = signer.getDocument();

            String fieldName = target.existingFieldName() != null
                    ? target.existingFieldName()
                    : uniqueSignatureFieldName(doc);

            Rectangle sigBox = target.existingFieldName() != null
                    ? target.rect()
                    : fitRect(target.rect(), imageData.getWidth(), imageData.getHeight());

            Image img = new Image(imageData);
            img.scaleToFit(Math.max(1f, sigBox.getWidth() - 0.5f), Math.max(1f, sigBox.getHeight() - 0.5f));
            img.setHorizontalAlignment(HorizontalAlignment.CENTER);
            Div container = new Div()
                    .setWidth(sigBox.getWidth())
                    .setHeight(sigBox.getHeight())
                    .setBorder(Border.NO_BORDER)
                    .setPadding(0)
                    .setMargin(0)
                    .setVerticalAlignment(VerticalAlignment.MIDDLE)
                    .add(img);

            SignatureFieldAppearance appearance = new SignatureFieldAppearance(fieldName);
            appearance.setContent(container);
            UnitValue zeroPadding = UnitValue.createPointValue(0);
            appearance.setProperty(Property.PADDING_TOP, zeroPadding);
            appearance.setProperty(Property.PADDING_RIGHT, zeroPadding);
            appearance.setProperty(Property.PADDING_BOTTOM, zeroPadding);
            appearance.setProperty(Property.PADDING_LEFT, zeroPadding);
            appearance.setBorder(Border.NO_BORDER);

            SignerProperties props = new SignerProperties()
                    .setFieldName(fieldName)
                    .setSignatureAppearance(appearance);
            if (target.existingFieldName() == null) {
                props.setPageNumber(target.pageNumber())
                        .setPageRect(sigBox);
            }
            String reason = blankToNull(options.reason());
            if (reason != null) {
                props.setReason(reason);
            }
            String location = blankToNull(options.location());
            if (location != null) {
                props.setLocation(location);
            }
            signer.setSignerProperties(props);

            if (allPages) {
                int totalPages = doc.getNumberOfPages();
                for (int p = 1; p <= totalPages; p++) {
                    if (p == target.pageNumber()) {
                        continue;
                    }
                    PdfPage page = doc.getPage(p);
                    Rectangle pageBox = clampToPage(page, target.rect());
                    Rectangle fitted = fitRect(pageBox, imageData.getWidth(), imageData.getHeight());
                    new PdfCanvas(page, true).addImageFittedIntoRectangle(imageData, fitted, false);
                }
            }

            PrivateKeySignature pks = new PrivateKeySignature(
                    identity.privateKey(),
                    "SHA-256",
                    BouncyCastleProvider.PROVIDER_NAME);
            signer.signDetached(
                    new BouncyCastleDigest(),
                    pks,
                    identity.chain(),
                    null,
                    null,
                    null,
                    0,
                    PdfSigner.CryptoStandard.CMS);
        } catch (GeneralSecurityException e) {
            log.warn("pdf_mock_stamp step=SIGN status=FAILED type={}", e.getClass().getSimpleName());
            throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "MOCK_STAMP_FAILED",
                    "Failed to generate mock CMS signature.");
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void stampVisualOnly(Path sourcePdf, PdfTempWorkspace.TempFile output, ResolvedTarget target,
            ImageData imageData, boolean allPages) throws IOException {
        try (OutputStream out = output.open()) {
            inspection.edit(sourcePdf, out, doc -> {
                if (allPages) {
                    int totalPages = doc.getNumberOfPages();
                    for (int p = 1; p <= totalPages; p++) {
                        PdfPage page = doc.getPage(p);
                        Rectangle fitted = fitRect(clampToPage(page, target.rect()),
                                imageData.getWidth(), imageData.getHeight());
                        new PdfCanvas(page, true).addImageFittedIntoRectangle(imageData, fitted, false);
                    }
                } else {
                    PdfPage page = doc.getPage(target.pageNumber());
                    Rectangle fitted = fitRect(clampToPage(page, target.rect()),
                            imageData.getWidth(), imageData.getHeight());
                    new PdfCanvas(page, true).addImageFittedIntoRectangle(imageData, fitted, false);
                }
            });
        }
    }

    private SelfSignedIdentity getOrCreateIdentity(String cn) {
        String safeCn = sanitizeCn(cn);
        SelfSignedIdentity cached = identityCache.get(safeCn);
        if (cached != null) {
            return cached;
        }
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME);
            kpg.initialize(2048, new SecureRandom());
            KeyPair keyPair = kpg.generateKeyPair();

            Instant now = Instant.now();
            Date notBefore = Date.from(now.minus(5, ChronoUnit.MINUTES));
            Date notAfter = Date.from(now.plus(3650, ChronoUnit.DAYS));
            BigInteger serial = new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE);
            X500Name subject = new X500Name("CN=" + safeCn + ", OU=Mock Stamp, O=ZPDF Workbench");

            JcaX509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
                    subject,
                    serial,
                    notBefore,
                    notAfter,
                    subject,
                    keyPair.getPublic());
            certBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            certBuilder.addExtension(Extension.keyUsage, true,
                    new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation));

            var signer = new JcaContentSignerBuilder("SHA256WithRSA")
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(keyPair.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .getCertificate(certBuilder.build(signer));

            SelfSignedIdentity identity = new SelfSignedIdentity(keyPair.getPrivate(), new Certificate[] { cert });
            identityCache.put(safeCn, identity);
            return identity;
        } catch (GeneralSecurityException | IOException | OperatorCreationException e) {
            throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "MOCK_STAMP_FAILED",
                    "Failed to initialize mock signing certificate.");
        }
    }

    private static String uniqueSignatureFieldName(PdfDocument doc) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(doc, false);
        Set<String> existing = form == null ? Set.of() : form.getAllFormFields().keySet();
        String candidate;
        do {
            candidate = "mock_stamp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        } while (existing.contains(candidate));
        return candidate;
    }

    private static Rectangle fitRect(Rectangle box, float imgW, float imgH) {
        float bw = Math.max(1f, box.getWidth());
        float bh = Math.max(1f, box.getHeight());
        float scale = Math.min(bw / imgW, bh / imgH);
        float w = imgW * scale;
        float h = imgH * scale;
        float x = box.getLeft() + (bw - w) / 2f;
        float y = box.getBottom() + (bh - h) / 2f;
        return new Rectangle(x, y, w, h);
    }

    private static Rectangle visibleBounds(PdfPage page) {
        Rectangle crop = page.getCropBox();
        Rectangle media = page.getMediaBox();
        float left = Math.max(crop.getLeft(), media.getLeft());
        float bottom = Math.max(crop.getBottom(), media.getBottom());
        float right = Math.min(crop.getRight(), media.getRight());
        float top = Math.min(crop.getTop(), media.getTop());
        if (right <= left || top <= bottom) {
            return crop;
        }
        return new Rectangle(left, bottom, right - left, top - bottom);
    }

    private static Rectangle clampToPage(PdfPage page, Rectangle target) {
        Rectangle bounds = visibleBounds(page);
        float w = Math.min(target.getWidth(), bounds.getWidth());
        float h = Math.min(target.getHeight(), bounds.getHeight());
        float x = Math.max(bounds.getLeft(), Math.min(target.getLeft(), bounds.getRight() - w));
        float y = Math.max(bounds.getBottom(), Math.min(target.getBottom(), bounds.getTop() - h));
        return new Rectangle(x, y, w, h);
    }

    private static Rectangle toRectangle(PdfArray array) {
        if (array == null || array.size() != 4) {
            return null;
        }
        var n0 = array.getAsNumber(0);
        var n1 = array.getAsNumber(1);
        var n2 = array.getAsNumber(2);
        var n3 = array.getAsNumber(3);
        if (n0 == null || n1 == null || n2 == null || n3 == null) {
            return null;
        }
        float left = Math.min(n0.floatValue(), n2.floatValue());
        float bottom = Math.min(n1.floatValue(), n3.floatValue());
        float right = Math.max(n0.floatValue(), n2.floatValue());
        float top = Math.max(n1.floatValue(), n3.floatValue());
        return new Rectangle(left, bottom, right - left, top - bottom);
    }

    private static boolean isPngOrJpeg(byte[] bytes) {
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A) {
            return true;
        }
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;
    }

    private static float clampSize(Double value, float fallback) {
        if (value == null || !Double.isFinite(value)) {
            return fallback;
        }
        return (float) Math.max(MIN_STAMP_SIZE, Math.min(MAX_STAMP_SIZE, value));
    }

    private static StampOptions normalizeOptions(StampOptions raw) {
        if (raw == null) {
            return new StampOptions(LocateMode.AUTO, null, false, null, true, null,
                    null, null, null, null, null, null, null);
        }
        return raw;
    }

    private static String sanitizeCn(String cn) {
        String cleaned = cn.replaceAll("[,=+<>#;\"\\\\\\r\\n]", " ").strip();
        if (cleaned.isEmpty()) {
            return "ZPDF Mock Signer";
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private static String stripWhitespace(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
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

    private static ApiProblem invalidPlacement(String detail) {
        log.warn("pdf_mock_stamp result=REJECTED reason=INVALID_PLACEMENT detail={}", detail);
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SIGN_PLACEMENT",
                "The signature placement is invalid or unavailable.");
    }

    private record CharSpan(char ch, Rectangle rect) {
    }

    private static final class KeywordCollector implements IEventListener {
        private final List<CharSpan> rawChars = new ArrayList<>();
        private final List<CharSpan> compactChars = new ArrayList<>();
        private final StringBuilder rawText = new StringBuilder();
        private final StringBuilder compactText = new StringBuilder();

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if (type != EventType.RENDER_TEXT || !(data instanceof TextRenderInfo textInfo)) {
                return;
            }
            for (TextRenderInfo charInfo : textInfo.getCharacterRenderInfos()) {
                String s = charInfo.getText();
                if (s == null || s.isEmpty()) {
                    continue;
                }
                Rectangle rect = charBoundingBox(charInfo);
                for (int i = 0; i < s.length(); i++) {
                    char ch = s.charAt(i);
                    CharSpan span = new CharSpan(ch, rect);
                    rawChars.add(span);
                    rawText.append(ch);
                    if (!Character.isWhitespace(ch)) {
                        compactChars.add(span);
                        compactText.append(ch);
                    }
                }
            }
        }

        @Override
        public Set<EventType> getSupportedEvents() {
            return Set.of(EventType.RENDER_TEXT);
        }

        Rectangle findLastMatch(String rawKey, String compactKey) {
            int rawIdx = rawText.lastIndexOf(rawKey);
            if (rawIdx >= 0) {
                return mergeSpans(rawChars, rawIdx, rawIdx + rawKey.length());
            }
            if (!compactKey.isEmpty()) {
                int compactIdx = compactText.lastIndexOf(compactKey);
                if (compactIdx >= 0) {
                    return mergeSpans(compactChars, compactIdx, compactIdx + compactKey.length());
                }
            }
            return null;
        }

        private static Rectangle mergeSpans(List<CharSpan> spans, int start, int end) {
            float minX = Float.MAX_VALUE;
            float minY = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE;
            float maxY = -Float.MAX_VALUE;
            boolean found = false;
            for (int i = start; i < end; i++) {
                Rectangle r = spans.get(i).rect();
                if (r == null) {
                    continue;
                }
                minX = Math.min(minX, r.getLeft());
                minY = Math.min(minY, r.getBottom());
                maxX = Math.max(maxX, r.getRight());
                maxY = Math.max(maxY, r.getTop());
                found = true;
            }
            if (!found || maxX <= minX || maxY <= minY) {
                return null;
            }
            return new Rectangle(minX, minY, maxX - minX, maxY - minY);
        }

        private static Rectangle charBoundingBox(TextRenderInfo info) {
            Rectangle ascent = info.getAscentLine() == null ? null : info.getAscentLine().getBoundingRectangle();
            Rectangle descent = info.getDescentLine() == null ? null : info.getDescentLine().getBoundingRectangle();
            if (ascent == null && descent == null) {
                return null;
            }
            if (ascent == null) {
                return descent;
            }
            if (descent == null) {
                return ascent;
            }
            float minX = Math.min(ascent.getLeft(), descent.getLeft());
            float minY = Math.min(ascent.getBottom(), descent.getBottom());
            float maxX = Math.max(ascent.getRight(), descent.getRight());
            float maxY = Math.max(ascent.getTop(), descent.getTop());
            return new Rectangle(minX, minY, Math.max(1f, maxX - minX), Math.max(1f, maxY - minY));
        }
    }

    private record SelfSignedIdentity(PrivateKey privateKey, Certificate[] chain) {
    }

    private record ResolvedTarget(String resolvedMode, int pageNumber, Rectangle rect, String existingFieldName) {
    }

    public enum LocateMode {
        AUTO, UNSIGNED_FIELD, KEYWORD, PLACEMENT
    }

    public record StampOptions(
            LocateMode locateMode,
            String stampKey,
            Boolean allPage,
            SigningService.PlacementInput placement,
            Boolean attachSignature,
            String signatureFieldName,
            String sealText,
            String sealSubText,
            String signerName,
            String reason,
            String location,
            Double stampWidth,
            Double stampHeight) {
    }

    public record StampResult(
            PdfTempWorkspace.Captured captured,
            int pageCount,
            boolean signatureAdded,
            SigningService.VerificationState signatureState,
            String resolvedMode,
            int targetPageNumber,
            boolean allPages) {
    }
}
