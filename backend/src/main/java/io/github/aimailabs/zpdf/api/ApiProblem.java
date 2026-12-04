package io.github.aimailabs.zpdf.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

public final class ApiProblem extends RuntimeException {
    private final ProblemDetail detail;

    public ApiProblem(HttpStatus status, String code, String message) {
        super(message);
        detail = ProblemDetail.forStatusAndDetail(status, message);
        detail.setProperty("code", code);
    }

    public ApiProblem with(String name, Object value) {
        detail.setProperty(name, value);
        return this;
    }

    public ProblemDetail detail() {
        return detail;
    }

    public static ApiProblem badRequest(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message);
    }

    public static ApiProblem notFound() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "NOT_FOUND", "The requested resource was not found.");
    }

    public static ApiProblem forbidden() {
        return new ApiProblem(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission for this action.");
    }

    public static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "The resource is temporarily unavailable.");
    }
}
