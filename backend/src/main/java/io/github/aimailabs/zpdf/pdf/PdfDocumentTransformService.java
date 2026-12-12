package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.List;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfPage;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 无状态 AcroForm 展平（Flatten）与文档清洗净化（Sanitize）服务。
 */
@Component
public class PdfDocumentTransformService {
    private static final PdfName JAVA_SCRIPT = new PdfName("JavaScript");
    private static final PdfName JS = new PdfName("JS");
    private static final PdfName OPEN_ACTION = new PdfName("OpenAction");
    private static final PdfName AA = new PdfName("AA");
    private static final PdfName LAUNCH = new PdfName("Launch");
    private static final PdfName SUBMIT_FORM = new PdfName("SubmitForm");
    private static final PdfName IMPORT_DATA = new PdfName("ImportData");

    private final PdfInspection inspection;

    public PdfDocumentTransformService(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public void transform(
            Path sourcePath,
            PdfInspection.Metadata metadata,
            OutputStream output,
            TransformOptions options) throws IOException {
        if (options == null || !options.hasAnyAction()) {
            throw ApiProblem.badRequest("Select at least one flatten or sanitize option.");
        }
        if (Boolean.FALSE.equals(options.flattenRevisions())) {
            throw ApiProblem.badRequest("Document cleanup requires rewriting the PDF into a single revision.");
        }
        boolean isXfa = metadata.format() == PdfInspection.Format.XFA
                || metadata.format() == PdfInspection.Format.HYBRID_XFA;
        if (options.flattenForm() && isXfa) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                    "Dynamic or hybrid XFA forms cannot be flattened as AcroForm.");
        }
        if (metadata.hasSignature() && !options.allowInvalidateSignature()) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                    "Signed PDF requires explicit confirmation before flattening or sanitizing.");
        }

        List<PdfName> infoKeys = options.stripInfo() ? inspection.read(sourcePath, document -> {
            PdfDictionary info = document.getTrailer().getAsDictionary(PdfName.Info);
            return info == null ? List.<PdfName>of() : List.copyOf(info.keySet());
        }) : List.of();
        inspection.rewrite(sourcePath, output, document -> {
            if (metadata.hasSignature()) {
                stripSignatureDictionaries(document);
            }
            if (options.flattenForm()) {
                flattenForm(document, options.flattenFieldNames());
            }
            if (options.stripInfo()) {
                clearDocumentInfo(document, infoKeys);
            }
            if (options.stripXmp()) {
                document.getCatalog().getPdfObject().remove(PdfName.Metadata);
            }
            if (options.stripJavaScriptAndActions()) {
                stripScriptsAndActions(document);
            }
            if (options.stripAnnotations()) {
                stripAnnotations(document);
            }
        });
    }

    private static void flattenForm(PdfDocument document, List<String> fieldNames) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(document, false);
        if (form == null) {
            return;
        }
        if (fieldNames != null && !fieldNames.isEmpty()) {
            for (String name : fieldNames) {
                if (name != null && !name.isBlank()) {
                    form.partialFormFlattening(name);
                }
            }
        }
        form.flattenFields();
    }

    private static void stripSignatureDictionaries(PdfDocument document) {
        PdfDictionary catalog = document.getCatalog().getPdfObject();
        catalog.remove(PdfName.Perms);
        PdfDictionary form = catalog.getAsDictionary(PdfName.AcroForm);
        if (form != null) {
            form.remove(PdfName.SigFlags);
        }
        PdfAcroForm acroForm = PdfAcroForm.getAcroForm(document, false);
        if (acroForm != null) {
            for (var entry : acroForm.getAllFormFields().entrySet()) {
                if (PdfName.Sig.equals(entry.getValue().getFormType())) {
                    entry.getValue().getPdfObject().remove(PdfName.V);
                }
            }
        }
    }

    private static void clearDocumentInfo(PdfDocument document, List<PdfName> originalKeys) {
        // In stamping mode iText owns the Info dictionary until close. setMoreInfo removes a key
        // when passed null, unlike the typed setters which construct a PdfString.
        var info = document.getDocumentInfo();
        for (PdfName key : originalKeys) {
            info.setMoreInfo(key.getValue(), null);
        }
        for (String key : List.of("Title", "Author", "Subject", "Keywords", "Creator", "Producer",
                "CreationDate", "ModDate", "Trapped")) {
            info.setMoreInfo(key, null);
        }
    }

    public void confirm(Path result, TransformOptions options) {
        inspection.read(result, document -> {
            var trailer = document.getTrailer();
            var info = trailer.getAsDictionary(PdfName.Info);
            // The writer may add its own producer and timestamps when closing.
            boolean retainedInfo = options.stripInfo() && info != null && info.keySet().stream()
                    .anyMatch(key -> !PdfName.Producer.equals(key) && !PdfName.ModDate.equals(key)
                            && !PdfName.CreationDate.equals(key));
            if (retainedInfo || trailer.containsKey(PdfName.Prev)
                    || (options.stripXmp() && document.getCatalog().getPdfObject().containsKey(PdfName.Metadata))) {
                throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_WRITE_FAILED",
                        "The rewritten PDF did not pass cleanup checks.");
            }
            return null;
        });
    }

    private static void stripScriptsAndActions(PdfDocument document) {
        PdfDictionary catalog = document.getCatalog().getPdfObject();
        catalog.remove(OPEN_ACTION);
        catalog.remove(AA);
        PdfDictionary names = catalog.getAsDictionary(PdfName.Names);
        if (names != null) {
            names.remove(JAVA_SCRIPT);
            if (names.isEmpty()) {
                catalog.remove(PdfName.Names);
            }
        }
        int pages = document.getNumberOfPages();
        for (int p = 1; p <= pages; p++) {
            PdfPage page = document.getPage(p);
            PdfDictionary pageDict = page.getPdfObject();
            pageDict.remove(AA);
            PdfArray annots = pageDict.getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot == null) {
                    continue;
                }
                annot.remove(AA);
                PdfDictionary action = annot.getAsDictionary(PdfName.A);
                if (action != null && isRiskyAction(action)) {
                    annot.remove(PdfName.A);
                }
            }
        }
    }

    private static boolean isRiskyAction(PdfDictionary action) {
        PdfName s = action.getAsName(PdfName.S);
        return JAVA_SCRIPT.equals(s) || LAUNCH.equals(s) || SUBMIT_FORM.equals(s)
                || IMPORT_DATA.equals(s) || PdfName.URI.equals(s) || action.containsKey(JS);
    }

    private static void stripAnnotations(PdfDocument document) {
        int pages = document.getNumberOfPages();
        for (int p = 1; p <= pages; p++) {
            PdfDictionary pageDict = document.getPage(p).getPdfObject();
            PdfArray annots = pageDict.getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = annots.size() - 1; i >= 0; i--) {
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot == null || !PdfName.Widget.equals(annot.getAsName(PdfName.Subtype))) {
                    annots.remove(i);
                }
            }
            if (annots.isEmpty()) {
                pageDict.remove(PdfName.Annots);
            }
        }
    }

    public record TransformOptions(
            boolean flattenForm,
            List<String> flattenFieldNames,
            boolean stripInfo,
            boolean stripXmp,
            boolean stripJavaScriptAndActions,
            boolean stripAnnotations,
            Boolean flattenRevisions,
            boolean allowInvalidateSignature) {
        public boolean hasAnyAction() {
            return flattenForm || stripInfo || stripXmp || stripJavaScriptAndActions
                    || stripAnnotations || Boolean.TRUE.equals(flattenRevisions);
        }
    }
}
