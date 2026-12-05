package io.github.aimailabs.zpdf.config;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 为同源静态页面与接口统一附加基础 Content-Security-Policy 响应头。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class ContentSecurityPolicyFilter extends OncePerRequestFilter {
    private static final String POLICY = """
            default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self'; \
            style-src 'self' 'unsafe-inline'; connect-src 'self'; object-src 'none'; \
            img-src 'self' data: blob:; font-src 'self' data: blob:; \
            base-uri 'none'; frame-ancestors 'none'; form-action 'self'""";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Content-Security-Policy", POLICY);
        chain.doFilter(request, response);
    }
}
