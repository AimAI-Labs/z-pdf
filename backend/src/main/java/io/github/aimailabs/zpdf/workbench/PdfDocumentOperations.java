package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfDocumentTransformService;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfPageSurgeryService;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import io.github.aimailabs.zpdf.pdf.PdfTextEditor;
import io.github.aimailabs.zpdf.pdf.PdfXfaTemplateEditor;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchFiles.CheckedOutput;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfConsumer;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfInput;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class PdfDocumentOperations {
    private final PdfWorkbenchFiles files;
    private final PdfInspection inspection;
    private final PdfFields fields;
    private final PdfTextEditor textEditor;
    private final PdfXfaTemplateEditor xfaTemplateEditor;
    private final PdfDocumentTransformService transformService;
    private final PdfPageSurgeryService pageSurgeryService;

    PdfDocumentOperations(PdfWorkbenchFiles files, PdfInspection inspection, PdfFields fields,
            PdfTextEditor textEditor, PdfXfaTemplateEditor xfaTemplateEditor,
            PdfDocumentTransformService transformService, PdfPageSurgeryService pageSurgeryService) {
        this.files = files;
        this.inspection = inspection;
        this.fields = fields;
        this.textEditor = textEditor;
        this.xfaTemplateEditor = xfaTemplateEditor;
        this.transformService = transformService;
        this.pageSurgeryService = pageSurgeryService;
    }

    public void edit(PdfInput input, List<PdfFields.Change> changes, UUID traceId,
            PdfConsumer consumer) throws IOException {
        files.write(input, "EDIT", "edited", traceId, consumer, (source, metadata, targetTemp) -> {
            if (metadata.hasSignature() || metadata.format() != PdfInspection.Format.ACROFORM) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This PDF cannot be edited.");
            }
            Map<String, Object> expected;
            try (OutputStream out = targetTemp.open()) {
                expected = fields.save(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            confirmFormStructure(metadata, result);
            fields.confirm(result.path(), expected);
            return new CheckedOutput(result, metadata.pageCount());
        });
    }

    public void textEdit(PdfInput input, List<PdfTextEditor.Change> changes, UUID traceId,
            PdfConsumer consumer) throws IOException {
        files.write(input, "TEXT_EDIT", "edited", traceId, consumer, (source, metadata, targetTemp) -> {
            if (metadata.hasSignature()) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "A signed PDF cannot be text-edited.");
            }
            PdfTextEditor.Outcome outcome;
            try (OutputStream out = targetTemp.open()) {
                outcome = textEditor.apply(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.hasSignature() || resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Pdf-Text-Erased", Integer.toString(outcome.erased()));
            headers.put("X-Pdf-Text-Covered", Integer.toString(outcome.covered()));
            headers.put("X-Pdf-Text-Added", Integer.toString(outcome.added()));
            headers.put("X-Pdf-Text-Drawn", Integer.toString(outcome.drawn()));
            headers.put("X-Pdf-Text-Cover-Fallback", Boolean.toString(outcome.coverFallback()));
            headers.put("X-Pdf-Text-Font-Fallback", Boolean.toString(outcome.fontFallback()));
            return new CheckedOutput(result, resultMeta.pageCount(), null, headers);
        });
    }

    public void editXfaTemplate(PdfInput input,
            List<PdfXfaTemplateEditor.BindingChange> changes, UUID traceId, PdfConsumer consumer) throws IOException {
        files.write(input, "XFA_TEMPLATE_EDIT", "template", traceId, consumer, (source, metadata, targetTemp) -> {
            if (metadata.hasSignature()
                    || (metadata.format() != PdfInspection.Format.XFA
                            && metadata.format() != PdfInspection.Format.HYBRID_XFA)) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "This XFA template cannot be modified.");
            }
            try (OutputStream out = targetTemp.open()) {
                xfaTemplateEditor.apply(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            confirmFormStructure(metadata, result);
            xfaTemplateEditor.confirm(result.path(), changes);
            return new CheckedOutput(result, metadata.pageCount());
        });
    }

    public void transform(
            PdfInput input,
            PdfDocumentTransformService.TransformOptions options,
            UUID traceId,
            PdfConsumer consumer) throws IOException {
        String suffix = options != null && options.flattenForm() ? "flattened" : "sanitized";
        files.write(input, "TRANSFORM", suffix, traceId, consumer, (source, metadata, targetTemp) -> {
            try (OutputStream out = targetTemp.open()) {
                transformService.transform(source.path(), metadata, out, options);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            transformService.confirm(result.path(), options);
            return new CheckedOutput(result, resultMeta.pageCount());
        });
    }

    public void operatePages(
            PdfInput input,
            PdfPageSurgeryService.PageOperateRequest request,
            UUID traceId,
            PdfConsumer consumer) throws IOException {
        files.write(input, "PAGE_SURGERY", "pages", traceId, consumer, (source, metadata, targetTemp) -> {
            PdfPageSurgeryService.ExpectedPages expected;
            try (OutputStream out = targetTemp.open()) {
                expected = pageSurgeryService.operate(source.path(), metadata, out, request);
            }
            return confirmPages(targetTemp.captured(), expected);
        });
    }

    public void mergePages(List<PdfInput> inputs, UUID traceId, PdfConsumer consumer) throws IOException {
        files.merge(inputs, traceId, consumer, (paths, targetTemp) -> {
            PdfPageSurgeryService.ExpectedPages expected;
            try (OutputStream out = targetTemp.open()) {
                expected = pageSurgeryService.merge(paths, out);
            }
            return confirmPages(targetTemp.captured(), expected);
        });
    }

    private void confirmFormStructure(PdfInspection.Metadata source, PdfTempWorkspace.Captured result) {
        var inspected = inspection.inspect(result.path());
        if (inspected.hasSignature() || inspected.format() != source.format()
                || inspected.pageCount() != source.pageCount()) {
            throw PdfInspection.invalid();
        }
    }

    private CheckedOutput confirmPages(PdfTempWorkspace.Captured result, PdfPageSurgeryService.ExpectedPages expected) {
        pageSurgeryService.confirm(result.path(), expected);
        return new CheckedOutput(result, inspection.inspect(result.path()).pageCount());
    }
}
