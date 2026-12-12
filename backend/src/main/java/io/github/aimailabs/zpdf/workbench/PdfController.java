package io.github.aimailabs.zpdf.workbench;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Semaphore;

import io.github.aimailabs.zpdf.api.ApiRequest;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.pdf.PdfDocumentTransformService;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.pdf.PdfPageSurgeryService;
import io.github.aimailabs.zpdf.pdf.PdfTextEditor;
import io.github.aimailabs.zpdf.pdf.PdfXfaTemplateEditor;
import io.github.aimailabs.zpdf.signing.MockStampService;
import io.github.aimailabs.zpdf.signing.SigningService;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfInput;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

/**
 * PDF 处理 HTTP 端点：inspect / stream / xfa / edit / sign / mock-stamp / verify，支持上传或 cacheKey 复用缓存。
 */
@RestController
@RequestMapping("/api/v1/pdf")
public class PdfController {
    private static final Logger log = LoggerFactory.getLogger(PdfController.class);
    private static final int MAX_JSON_PART_BYTES = 64 * 1024;
    private static final int MAX_XFA_TEMPLATE_JSON_BYTES = 256 * 1024;
    private static final int MAX_SEAL_IMAGE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TEXT_EDIT_JSON_BYTES = 512 * 1024;

    private final PdfWorkbenchService service;
    private final PdfDocumentOperations documents;
    private final PdfSigningOperations signatures;
    private final ObjectMapper json;
    private final Semaphore transferSlots;
    private final int transferLimit;

    public PdfController(PdfWorkbenchService service, PdfDocumentOperations documents,
            PdfSigningOperations signatures, ObjectMapper json, WorkbenchProperties properties) {
        this.documents = documents;
        this.signatures = signatures;
        this.service = service;
        this.json = json;
        int limit = properties.limits().maxConcurrentRequests();
        if (limit < 1) {
            throw new IllegalStateException("PDF request concurrency limit must be positive");
        }
        this.transferLimit = limit;
        this.transferSlots = new Semaphore(limit);
    }

    @GetMapping(value = "/recent", produces = MediaType.APPLICATION_JSON_VALUE)
    public RecentView recent(@RequestParam(value = "limit", required = false) Integer limit) {
        Integer resolvedLimit = (limit == null || limit <= 0) ? null : limit;
        return new RecentView(service.listRecent(resolvedLimit));
    }

    @GetMapping(value = "/cache/{cacheKey}")
    public void cachedPdf(
            @PathVariable("cacheKey") String cacheKey,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        acquire();
        try {
            service.loadCached(cacheKey == null ? null : cacheKey.trim(), ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
        } finally {
            transferSlots.release();
        }
    }

    @DeleteMapping(value = "/cache/{cacheKey}", produces = MediaType.APPLICATION_JSON_VALUE)
    public CacheDeleteView deleteCachedPdf(
            @PathVariable("cacheKey") String cacheKey,
            HttpServletRequest request) throws IOException {
        var outcome = service.deleteCached(cacheKey == null ? null : cacheKey.trim(), ApiRequest.traceId(request));
        return new CacheDeleteView(outcome == PdfCacheStore.DeleteOutcome.DELETED);
    }

    @DeleteMapping(value = "/cache", produces = MediaType.APPLICATION_JSON_VALUE)
    public CacheClearView clearCachedPdfs(HttpServletRequest request) throws IOException {
        var result = service.clearCached(ApiRequest.traceId(request));
        return new CacheClearView(result.deleted(), result.skipped());
    }

    @PostMapping(value = "/inspect", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.InspectView inspect(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            @RequestParam(value = "recordRecent", defaultValue = "true") boolean recordRecent,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.inspect(input, ApiRequest.traceId(request), recordRecent);
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/stream", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.StreamView stream(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.extractStream(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/raw-stream", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.RawStreamView rawStream(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.extractRawStream(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/layers", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.LayersView layers(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.analyzeLayers(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/resources", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.ResourcesView resources(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.profileResources(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/cos/root", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.CosRootView cosRoot(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.cosRoot(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/cos/node", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.CosNodeView cosNode(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            @RequestParam(value = "objNum") int objNum,
            @RequestParam(value = "genNum", defaultValue = "0") int genNum,
            @RequestParam(value = "includeStream", defaultValue = "false") boolean includeStream,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.cosNode(input, objNum, genNum, includeStream, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/preflight", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.PreflightView preflight(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.preflight(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/xfa", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public PdfWorkbenchService.XfaView xfa(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var view = service.extractXfa(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(view.cacheHit()));
            return view;
        });
    }

    @PostMapping(value = "/xfa/template", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void editXfaTemplate(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        XfaTemplateEditPayload payload = readJsonPart(request, "changes", XfaTemplateEditPayload.class, true,
                MAX_XFA_TEMPLATE_JSON_BYTES);
        if (payload == null || payload.changes() == null) {
            throw ApiProblem.badRequest("XFA binding changes payload is required.");
        }
        withResolvedInput(file, cacheKey, filename, input -> {
            documents.editXfaTemplate(input, payload.changes(), ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/edit", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void edit(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        EditPayload payload = readJsonPart(request, "changes", EditPayload.class, true);
        if (payload == null || payload.changes() == null) {
            throw ApiProblem.badRequest("Field changes payload is required.");
        }
        withResolvedInput(file, cacheKey, filename, input -> {
            documents.edit(input, payload.changes(), ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/transform", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void transform(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        PdfDocumentTransformService.TransformOptions options = readJsonPart(
                request, "options", PdfDocumentTransformService.TransformOptions.class, true);
        withResolvedInput(file, cacheKey, filename, input -> {
            documents.transform(input, options, ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/pages/operate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void operatePages(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        PdfPageSurgeryService.PageOperateRequest payload = readJsonPart(
                request, "request", PdfPageSurgeryService.PageOperateRequest.class, true);
        withResolvedInput(file, cacheKey, filename, input -> {
            documents.operatePages(input, payload, ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/pages/merge", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void mergePages(
            @RequestParam("files") List<MultipartFile> files,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        if (files == null || files.size() < 2 || files.size() > 10) {
            throw ApiProblem.badRequest("Provide between 2 and 10 PDF files to merge.");
        }
        acquire();
        List<InputStream> openedStreams = new java.util.ArrayList<>(files.size());
        try {
            List<PdfInput> inputs = new java.util.ArrayList<>(files.size());
            for (MultipartFile mf : files) {
                if (mf == null || mf.isEmpty()) {
                    throw ApiProblem.badRequest("Merged PDF files must not be empty.");
                }
                InputStream in = mf.getInputStream();
                openedStreams.add(in);
                inputs.add(PdfInput.uploaded(mf.getOriginalFilename(), in));
            }
            documents.mergePages(inputs, ApiRequest.traceId(request), result -> writePdfResponse(result, response));
        } finally {
            for (InputStream in : openedStreams) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // Best-effort cleanup
                }
            }
            transferSlots.release();
        }
    }

    @PostMapping(value = "/text-edit", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void textEdit(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        TextEditPayload payload = readJsonPart(request, "edits", TextEditPayload.class, true,
                MAX_TEXT_EDIT_JSON_BYTES);
        if (payload == null || payload.edits() == null) {
            throw ApiProblem.badRequest("Text edit payload is required.");
        }
        withResolvedInput(file, cacheKey, filename, input -> {
            documents.textEdit(input, payload.edits(), ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/sign", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void sign(@RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        SigningService.PlacementInput placement = readJsonPart(request, "placement",
                SigningService.PlacementInput.class, false);
        withResolvedInput(file, cacheKey, filename, input -> {
            signatures.sign(input, placement, ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/mock-stamp", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void mockStamp(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException {
        MockStampService.StampOptions options = readJsonPart(request, "options",
                MockStampService.StampOptions.class, false);
        byte[] sealImage = readOptionalBinaryPart(request, "sealImage", MAX_SEAL_IMAGE_BYTES);
        withResolvedInput(file, cacheKey, filename, input -> {
            signatures.mockStamp(input, options, sealImage, ApiRequest.traceId(request),
                    result -> writePdfResponse(result, response));
            return null;
        });
    }

    @PostMapping(value = "/verify", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public SigningService.VerifyResult verify(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "cacheKey", required = false) String cacheKey,
            @RequestParam(value = "filename", required = false) String filename,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        return withResolvedInput(file, cacheKey, filename, input -> {
            var result = signatures.verify(input, ApiRequest.traceId(request));
            response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(input.stream() == null));
            return result;
        });
    }

    private <T> T withResolvedInput(MultipartFile file, String cacheKey, String filename,
            InputHandler<T> handler) throws IOException {
        acquire();
        try {
            if (file != null && !file.isEmpty()) {
                String resolvedName = (file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank())
                        ? file.getOriginalFilename()
                        : filename;
                try (InputStream stream = file.getInputStream()) {
                    return handler.handle(PdfInput.uploaded(resolvedName, stream));
                }
            }
            if (cacheKey != null && !cacheKey.isBlank()) {
                return handler.handle(PdfInput.cached(filename, cacheKey.trim()));
            }
            if (file != null) {
                throw ApiProblem.badRequest("Uploaded PDF file must not be empty.");
            }
            throw ApiProblem.badRequest("Either file or cacheKey is required.");
        } finally {
            transferSlots.release();
        }
    }

    @FunctionalInterface
    private interface InputHandler<T> {
        T handle(PdfInput input) throws IOException;
    }

    private void acquire() {
        if (!transferSlots.tryAcquire()) {
            log.warn("pdf_transfer result=REJECTED reason=CONCURRENCY_LIMIT active={} limit={}",
                    transferLimit - transferSlots.availablePermits(), transferLimit);
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "TRANSFER_BUSY",
                    "PDF transfer is busy. Try again shortly.");
        }
    }

    private <T> T readJsonPart(HttpServletRequest request, String name, Class<T> type, boolean required)
            throws IOException, ServletException {
        return readJsonPart(request, name, type, required, MAX_JSON_PART_BYTES);
    }

    private <T> T readJsonPart(HttpServletRequest request, String name, Class<T> type, boolean required, int limit)
            throws IOException, ServletException {
        Part part = request.getPart(name);
        if (part == null) {
            if (required) {
                throw ApiProblem.badRequest("Missing required part: " + name);
            }
            return null;
        }
        byte[] bytes = readBounded(part.getInputStream(), limit);
        if (bytes.length == 0) {
            if (required) {
                throw ApiProblem.badRequest("Empty required part: " + name);
            }
            return null;
        }
        try {
            return json.readValue(bytes, type);
        } catch (RuntimeException e) {
            throw ApiProblem.badRequest("Invalid JSON payload in part: " + name);
        }
    }

    private static byte[] readOptionalBinaryPart(HttpServletRequest request, String name, int limit)
            throws IOException, ServletException {
        Part part = request.getPart(name);
        if (part == null) {
            return null;
        }
        byte[] bytes = readBounded(part.getInputStream(), limit);
        return bytes.length == 0 ? null : bytes;
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        try (input) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = input.read(chunk)) >= 0) {
                if (buffer.size() + read > limit) {
                    throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "REQUEST_TOO_LARGE",
                            "The JSON metadata payload is too large.");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    private static void writePdfResponse(PdfWorkbenchService.BinaryResult result, HttpServletResponse response)
            throws IOException {
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_PDF_VALUE);
        response.setContentLengthLong(result.byteLength());
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Pdf-Sha256", result.sha256());
        response.setHeader("X-Pdf-Page-Count", Integer.toString(result.pageCount()));
        response.setHeader("X-Pdf-Cached", Boolean.toString(result.cached()));
        response.setHeader("X-Pdf-Cache-Hit", Boolean.toString(result.cacheHit()));
        if (result.signatureState() != null) {
            response.setHeader("X-Pdf-Signature-State", result.signatureState().name());
        }
        if (result.extraHeaders() != null) {
            result.extraHeaders().forEach(response::setHeader);
        }
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(result.filename(), StandardCharsets.UTF_8).build().toString());
        try (InputStream content = result.content().open()) {
            content.transferTo(response.getOutputStream());
        }
    }

    public record RecentView(List<PdfCacheStore.CachedMetadata> items) {
    }

    public record CacheDeleteView(boolean deleted) {
    }

    public record CacheClearView(int deleted, int skipped) {
    }

    public record EditPayload(List<PdfFields.Change> changes) {
    }

    public record TextEditPayload(List<PdfTextEditor.Change> edits) {
    }

    public record XfaTemplateEditPayload(List<PdfXfaTemplateEditor.BindingChange> changes) {
    }
}
