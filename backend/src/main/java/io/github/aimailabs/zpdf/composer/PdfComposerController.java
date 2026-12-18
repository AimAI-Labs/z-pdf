package io.github.aimailabs.zpdf.composer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;

import io.github.aimailabs.zpdf.api.ApiRequest;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ComposeRequest;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseMode;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseResponse;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 独立表单控件拼装与模板拆分 HTTP 端点：parse / export。
 */
@RestController
@RequestMapping("/api/v1/composer")
public class PdfComposerController {
    private static final Logger log = LoggerFactory.getLogger(PdfComposerController.class);

    private final PdfComposerService service;
    private final PdfTemplateParserService parserService;
    private final Semaphore slots;
    private final int limit;

    public PdfComposerController(PdfComposerService service, PdfTemplateParserService parserService,
            WorkbenchProperties properties) {
        this.service = service;
        this.parserService = parserService;
        int concurrency = properties.limits().maxConcurrentRequests();
        if (concurrency < 1) {
            throw new IllegalStateException("Composer request concurrency limit must be positive");
        }
        this.limit = concurrency;
        this.slots = new Semaphore(concurrency);
    }

    @PostMapping(value = "/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ParseResponse parse(@RequestParam("file") MultipartFile file,
            @RequestParam(value = "mode", defaultValue = "AUTO") String mode,
            HttpServletRequest request)
            throws IOException {
        acquire();
        try (InputStream input = file.getInputStream()) {
            return parserService.parse(file.getOriginalFilename(), input, parseMode(mode), ApiRequest.traceId(request));
        } finally {
            slots.release();
        }
    }

    private static ParseMode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return ParseMode.AUTO;
        }
        for (ParseMode mode : ParseMode.values()) {
            if (mode.name().equalsIgnoreCase(raw.trim())) {
                return mode;
            }
        }
        return ParseMode.AUTO;
    }

    @PostMapping(value = "/export", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void export(@RequestBody ComposeRequest payload, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        acquire();
        try {
            service.export(payload, ApiRequest.traceId(request), result -> writePdf(result, response));
        } finally {
            slots.release();
        }
    }

    private void acquire() {
        if (!slots.tryAcquire()) {
            log.warn("composer_transfer result=REJECTED reason=CONCURRENCY_LIMIT active={} limit={}",
                    limit - slots.availablePermits(), limit);
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "TRANSFER_BUSY",
                    "PDF composer service is busy. Try again shortly.");
        }
    }

    private static void writePdf(PdfComposerService.ExportResult result, HttpServletResponse response)
            throws IOException {
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_PDF_VALUE);
        response.setContentLengthLong(result.byteLength());
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Pdf-Sha256", result.sha256());
        response.setHeader("X-Pdf-Page-Count", Integer.toString(result.pageCount()));
        if (!result.fontFallback().isEmpty()) {
            response.setHeader("X-Composer-Font-Fallback", result.fontFallback());
        }
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(result.filename(), StandardCharsets.UTF_8).build().toString());
        try (InputStream content = result.content().open()) {
            content.transferTo(response.getOutputStream());
        }
    }
}
