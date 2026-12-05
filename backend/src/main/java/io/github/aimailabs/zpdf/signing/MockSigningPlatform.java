package io.github.aimailabs.zpdf.signing;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfSignatureFormField;
import com.itextpdf.forms.fields.SignatureFormFieldBuilder;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.ReaderProperties;
import com.itextpdf.kernel.pdf.StampingProperties;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 仅限非生产环境联调与自动化测试使用的模拟签章/验签桩。
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "app.signing.provider", havingValue = "mock")
class MockSigningPlatform implements SigningGateway, SigningVerifier {
    private final Scenario scenario;

    MockSigningPlatform(@Value("${APP_SIGNING_MOCK_OUTCOME:${app.signing.mock-outcome:TIMEOUT}}") Scenario scenario) {
        this.scenario = scenario;
    }

    @Override
    public String key() {
        return "mock";
    }

    @Override
    public String gatewayKey() {
        return key();
    }

    @Override
    public boolean acceptsPlacement() {
        return true;
    }

    @Override
    public Outcome sign(Input input, Path sourcePdf) throws IOException {
        String reference = input.requestId().toString();
        return switch (scenario) {
            case TIMEOUT -> throw new IOException("Simulated signing timeout");
            case NOT_EXECUTED -> new NotExecuted(reference);
            case UNVERIFIED_RESULT -> new Signed(reference, () -> Files.newInputStream(sourcePdf));
            case VERIFIER_UNAVAILABLE, VERIFIED_DEMO -> {
                byte[] stamped = stampDemoSignature(sourcePdf, input.placement());
                yield new Signed(reference, () -> new ByteArrayInputStream(stamped));
            }
        };
    }

    @Override
    public Verdict verifySigned(Input request, String providerReference, Path sourcePdf, Path signedPdf) {
        return switch (scenario) {
            case VERIFIED_DEMO -> Verdict.PASSED;
            case VERIFIER_UNAVAILABLE -> Verdict.UNAVAILABLE;
            default -> Verdict.REJECTED;
        };
    }

    @Override
    public Verdict verifyStandalone(Path signedPdf) {
        return switch (scenario) {
            case VERIFIED_DEMO -> Verdict.PASSED;
            case VERIFIER_UNAVAILABLE -> Verdict.UNAVAILABLE;
            default -> Verdict.REJECTED;
        };
    }

    private static byte[] stampDemoSignature(Path sourcePdf, Placement placement) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PdfReader reader = PdfInspection.openReader(sourcePdf, new ReaderProperties());
                PdfWriter writer = new PdfWriter(buffer);
                PdfDocument document = new PdfDocument(reader, writer, new StampingProperties().useAppendMode())) {
            int pageNumber = placement == null ? 1 : placement.pageIndex() + 1;
            Rectangle rect = placement == null
                    ? new Rectangle(36, 36, 120, 48)
                    : new Rectangle(
                            placement.rect().get(0).floatValue(),
                            placement.rect().get(1).floatValue(),
                            (float) (placement.rect().get(2) - placement.rect().get(0)),
                            (float) (placement.rect().get(3) - placement.rect().get(1)));
            PdfAcroForm form = PdfAcroForm.getAcroForm(document, true);
            PdfSignatureFormField signature = new SignatureFormFieldBuilder(document, "mock.signature")
                    .setWidgetRectangle(rect)
                    .createSignature();
            PdfDictionary value = new PdfDictionary();
            value.put(PdfName.Type, PdfName.Sig);
            PdfArray byteRange = new PdfArray();
            byteRange.add(new PdfNumber(0));
            byteRange.add(new PdfNumber(0));
            byteRange.add(new PdfNumber(0));
            byteRange.add(new PdfNumber(0));
            value.put(PdfName.ByteRange, byteRange);
            signature.put(PdfName.V, value);
            form.addField(signature, document.getPage(pageNumber));
        }
        return buffer.toByteArray();
    }

    enum Scenario {
        TIMEOUT, NOT_EXECUTED, UNVERIFIED_RESULT, VERIFIER_UNAVAILABLE, VERIFIED_DEMO
    }
}
