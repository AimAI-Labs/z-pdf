package io.github.aimailabs.zpdf.api;

import java.io.IOException;
import java.io.UncheckedIOException;

import io.github.aimailabs.zpdf.storage.PdfStorage;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ApiProblem.class)
    ProblemDetail known(ApiProblem error, HttpServletRequest request) {
        return trace(error.detail(), request);
    }

    @ExceptionHandler({MaxUploadSizeExceededException.class, PdfStorage.LimitExceeded.class})
    ProblemDetail limit(HttpServletRequest request) {
        return known(new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "PDF_TOO_LARGE",
                "The PDF exceeds the allowed size."), request);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ProblemDetail unreadable(HttpServletRequest request) {
        return known(ApiProblem.badRequest("The request contains a missing or invalid value."), request);
    }

    @ExceptionHandler({IOException.class, UncheckedIOException.class, DataAccessException.class,
            TransactionException.class})
    ProblemDetail dependencyFailure(Exception error, HttpServletRequest request) {
        log.warn("API dependency failure traceId={} type={}", ApiRequest.traceId(request),
                error.getClass().getSimpleName());
        return known(ApiProblem.unavailable(), request);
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
            return trace(problem, request);
        }

        log.error("Unexpected API failure traceId={} type={}", ApiRequest.traceId(request),
                error.getClass().getSimpleName());
        return known(new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "The request could not be completed."), request);
    }

    public static ProblemDetail trace(ProblemDetail detail, HttpServletRequest request) {
        detail.setProperty("traceId", ApiRequest.traceId(request));
        return detail;
    }
}
