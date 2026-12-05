package io.github.aimailabs.zpdf.api;

import java.io.IOException;
import java.io.UncheckedIOException;

import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ApiProblem.class)
    ProblemDetail known(ApiProblem error, HttpServletRequest request) {
        logFailure(error.detail(), request);
        return trace(error.detail(), request);
    }

    @ExceptionHandler({MaxUploadSizeExceededException.class, PdfTempWorkspace.LimitExceeded.class})
    ProblemDetail limit(HttpServletRequest request) {
        return known(new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "PDF_TOO_LARGE",
                "The PDF exceeds the allowed size."), request);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestPartException.class})
    ProblemDetail unreadable(HttpServletRequest request) {
        return known(ApiProblem.badRequest("The request contains a missing or invalid value."), request);
    }

    @ExceptionHandler({IOException.class, UncheckedIOException.class})
    ProblemDetail ioFailure(Exception error, HttpServletRequest request) {
        log.warn("api_result result=FAILED status=503 code=DEPENDENCY_UNAVAILABLE endpoint={} type={}",
                endpoint(request), error.getClass().getSimpleName());
        log.debug("API I/O failure detail", error);
        return trace(ApiProblem.unavailable().detail(), request);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail otherFailure(Exception error, HttpServletRequest request) {
        if (error instanceof ErrorResponse handled) {
            int status = handled.getStatusCode().value();
            ProblemDetail problem = ProblemDetail.forStatus(handled.getStatusCode());
            problem.setProperty("code", switch (status) {
                case 404 -> "NOT_FOUND";
                case 405 -> "METHOD_NOT_ALLOWED";
                case 415 -> "UNSUPPORTED_MEDIA_TYPE";
                default -> status >= 500 ? "INTERNAL_ERROR" : "BAD_REQUEST";
            });
            if (status >= 500) {
                logFailure(problem, request);
            } else {
                log.debug("api_result result=FAILED status={} code={} endpoint={}", status,
                        problem.getProperties().get("code"), endpoint(request));
            }
            return trace(problem, request);
        }

        log.error("api_result result=FAILED status=500 code=INTERNAL_ERROR endpoint={} type={}",
                endpoint(request), error.getClass().getSimpleName(), error);
        return known(new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "The request could not be completed."), request);
    }

    /**
     * 统一输出失败日志：只记录状态、业务码与端点，不记录文件名、字段名、字段值或 PDF 内容。
     */
    private static void logFailure(ProblemDetail detail, HttpServletRequest request) {
        int status = detail.getStatus();
        Object code = detail.getProperties() == null ? null : detail.getProperties().get("code");
        if (status >= 500) {
            log.error("api_result result=FAILED status={} code={} endpoint={}", status, code, endpoint(request));
        } else {
            log.warn("api_result result=FAILED status={} code={} endpoint={}", status, code, endpoint(request));
        }
    }

    private static String endpoint(HttpServletRequest request) {
        return request.getMethod() + " " + request.getRequestURI();
    }

    public static ProblemDetail trace(ProblemDetail detail, HttpServletRequest request) {
        detail.setProperty("traceId", ApiRequest.traceId(request));
        return detail;
    }
}
