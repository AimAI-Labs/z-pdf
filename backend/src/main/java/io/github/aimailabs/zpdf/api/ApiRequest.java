package io.github.aimailabs.zpdf.api;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiRequest extends OncePerRequestFilter {
    private static final String TRACE_ATTRIBUTE = ApiRequest.class.getName() + ".trace";
    private static final String TRACE_MDC_KEY = "traceId";

    public static UUID traceId(HttpServletRequest request) {
        UUID traceId = (UUID) request.getAttribute(TRACE_ATTRIBUTE);
        if (traceId == null) {
            traceId = UUID.randomUUID();
            request.setAttribute(TRACE_ATTRIBUTE, traceId);
        }
        return traceId;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID traceId = traceId(request);
        MDC.put(TRACE_MDC_KEY, traceId.toString());
        try {
            response.setHeader("X-Trace-Id", traceId.toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            chain.doFilter(request, response);
        } finally {
            MDC.remove(TRACE_MDC_KEY);
        }
    }
}
