package io.github.aimailabs.zpdf.documents;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.api.ApiRequest;
import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {
    private final Documents documents;
    private final AuditLog audit;
    private final Semaphore uploads;
    private final Semaphore previews;

    public DocumentController(Documents documents, AuditLog audit, WorkbenchProperties properties) {
        this.documents = documents;
        this.audit = audit;
        uploads = transferSlots(properties.limits().maxConcurrentUploads());
        previews = transferSlots(properties.limits().maxConcurrentPreviews());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Documents.DocumentView> upload(@RequestParam MultipartFile file, Principal principal,
            @RequestParam(required = false) String templateKey, @RequestParam(required = false) String templateRevision,
            HttpServletRequest request) throws IOException {
        acquire(uploads);
        try (var input = file.getInputStream()) {
            var created = documents.upload(principal.getName(), file.getOriginalFilename(), input, templateKey, templateRevision,
                    ApiRequest.traceId(request));
            return ResponseEntity.created(URI.create("/api/v1/documents/" + created.documentId())).body(created);
        } finally {
            uploads.release();
        }
    }

    @GetMapping
    Documents.CursorPage<Documents.DocumentView> list(Principal principal, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) Documents.SignatureFilter status) {
        return documents.list(principal.getName(), cursor, limit, status);
    }

    @GetMapping("/{documentId}")
    Documents.DocumentView detail(@PathVariable UUID documentId, Principal principal) {
        return documents.get(documentId, principal.getName());
    }

    @GetMapping("/{documentId}/versions")
    Documents.CursorPage<Documents.VersionView> versions(@PathVariable UUID documentId, Principal principal,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "25") int limit) {
        return documents.versions(documentId, principal.getName(), cursor, limit);
    }

    @GetMapping("/{documentId}/versions/{versionId}/fields")
    PdfFields.View fields(@PathVariable UUID documentId, @PathVariable UUID versionId, Principal principal)
            throws IOException {
        return documents.fields(documentId, versionId, principal.getName());
    }

    @GetMapping("/{documentId}/versions/{versionId}/verification")
    Documents.SignatureView verification(@PathVariable UUID documentId, @PathVariable UUID versionId,
            Principal principal, HttpServletRequest request) throws IOException {
        return documents.signature(documentId, versionId, principal.getName(), ApiRequest.traceId(request));
    }

    @PostMapping(value = "/{documentId}/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Documents.VersionView> save(@PathVariable UUID documentId, Principal principal,
            @RequestBody Documents.Save changes, HttpServletRequest request) throws IOException {
        var saved = documents.save(documentId, principal.getName(), changes, ApiRequest.traceId(request));
        return ResponseEntity.created(URI.create("/api/v1/documents/" + documentId
                + "/versions/" + saved.versionId() + "/content")).body(saved);
    }

    @GetMapping("/{documentId}/versions/{versionId}/content")
    void content(@PathVariable UUID documentId, @PathVariable UUID versionId, Principal principal,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            @RequestParam(defaultValue = "false") boolean download, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        String actor = principal.getName();
        var content = documents.content(documentId, versionId, actor);
        long start = 0;
        long end = content.length() - 1;

        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        if (rangeHeader != null) {
            try {
                List<HttpRange> ranges = HttpRange.parseRanges(rangeHeader);
                if (ranges.size() != 1) {
                    throw new IllegalArgumentException();
                }
                start = ranges.getFirst().getRangeStart(content.length());
                end = ranges.getFirst().getRangeEnd(content.length());
                if (start < 0 || end < start || end >= content.length()) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + content.length());
                throw new ApiProblem(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, "RANGE_NOT_SATISFIABLE",
                        "Request a single satisfiable byte range.");
            }
        }

        acquire(previews);
        try (var input = Files.newInputStream(content.path())) {
            input.skipNBytes(start);
            if (!"HEAD".equals(request.getMethod())) {
                audit.record(documentId, versionId, actor, download ? AuditLog.Action.DOWNLOAD : AuditLog.Action.PREVIEW,
                        AuditLog.Result.SUCCEEDED, ApiRequest.traceId(request));
            }
            if (rangeHeader != null) {
                response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + content.length());
            }
            response.setContentType(MediaType.APPLICATION_PDF_VALUE);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.builder(download ? "attachment" : "inline")
                    .filename(content.name(), StandardCharsets.UTF_8).build().toString());
            long remaining = end - start + 1;
            response.setContentLengthLong(remaining);
            if ("HEAD".equals(request.getMethod())) {
                return;
            }
            var output = response.getOutputStream();
            byte[] buffer = new byte[32 * 1024];
            while (remaining > 0) {
                int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw new IOException("PDF object ended before the requested range");
                }
                output.write(buffer, 0, read);
                remaining -= read;
            }
        } finally {
            previews.release();
        }
    }

    private static Semaphore transferSlots(int limit) {
        if (limit < 1) {
            throw new IllegalStateException("PDF transfer limits must be positive");
        }
        return new Semaphore(limit);
    }

    private static void acquire(Semaphore slots) {
        if (!slots.tryAcquire()) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "TRANSFER_BUSY",
                    "PDF transfer is busy. Try again shortly.");
        }
    }
}
