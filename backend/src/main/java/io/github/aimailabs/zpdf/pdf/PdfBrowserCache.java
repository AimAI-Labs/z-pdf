package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Local direct loopback requests see all cached PDFs; remote or proxied requests stay scoped to the browser session. */
@Component
@RequestScope
public class PdfBrowserCache {
    private static final String COOKIE_NAME = "zpdf-cache";
    private static final List<String> PROXY_HEADERS = List.of(
            "Forwarded",
            "X-Forwarded-For",
            "X-Forwarded-Host",
            "X-Forwarded-Proto",
            "X-Real-IP"
    );
    private final PdfCacheStore store;
    private final HttpServletRequest request;
    private final HttpServletResponse response;
    private final boolean localDirect;
    private String browser;

    public PdfBrowserCache(PdfCacheStore store, HttpServletRequest request, HttpServletResponse response) {
        this.store = store;
        this.request = request;
        this.response = response;
        this.localDirect = isDirectLocalRequest(request);
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (COOKIE_NAME.equals(cookie.getName()) && store.access.known(cookie.getValue())) {
                    browser = cookie.getValue();
                    break;
                }
            }
        }
    }

    public boolean put(PdfTempWorkspace.Captured captured) {
        return put(captured, true);
    }

    public boolean put(PdfTempWorkspace.Captured captured, boolean recordRecent) {
        if (!store.put(captured, recordRecent)) return false;
        if (browser == null) {
            browser = UUID.randomUUID().toString();
            var cookie = new Cookie(COOKIE_NAME, browser);
            cookie.setHttpOnly(true);
            cookie.setSecure(request.isSecure());
            cookie.setAttribute("SameSite", "Strict");
            cookie.setPath(request.getContextPath() + "/api/v1/pdf");
            response.addCookie(cookie);
        }
        store.access.grant(browser, captured.sha256(), Instant.now().plus(store.ttl()));
        return true;
    }

    public Optional<PdfCacheStore.CachedFile> acquire(String key) {
        if (!localDirect && !store.access.authorized(browser, key)) return Optional.empty();
        var file = store.acquire(key);
        if (file.isPresent() && browser != null) {
            store.access.grant(browser, key, Instant.now().plus(store.ttl()));
        }
        return file;
    }

    public void saveMetadata(PdfCacheStore.CachedMetadata metadata) {
        if (browser != null) {
            store.access.remember(browser, metadata);
        }
        if (localDirect) {
            store.saveMetadata(metadata);
        }
    }

    public List<PdfCacheStore.CachedMetadata> listRecent(Integer limit) {
        if (localDirect) {
            return store.listAllCached(limit);
        }
        return store.access.recent(browser, limit);
    }

    public Optional<PdfCacheStore.CachedMetadata> readMetadata(String key) {
        if (browser != null) {
            var sessionMeta = store.access.metadata(browser, key);
            if (sessionMeta.isPresent()) {
                return sessionMeta;
            }
        }
        return localDirect ? store.readMetadata(key) : Optional.empty();
    }

    public PdfCacheStore.DeleteOutcome delete(String key) throws IOException {
        if (localDirect) {
            return store.delete(key);
        }
        boolean removed = store.access.revoke(browser, key);
        if (!removed) {
            return PdfCacheStore.DeleteOutcome.NOT_FOUND;
        }
        try {
            store.deleteIfUnreferenced(key);
        } catch (IOException ignored) {
            // Keep session delete idempotent and hide cross-session cache state.
        }
        return PdfCacheStore.DeleteOutcome.DELETED;
    }

    public PdfCacheStore.ClearResult clearAll() throws IOException {
        if (localDirect) {
            return store.clearAll();
        }
        List<String> removedKeys = store.access.clear(browser);
        for (String key : removedKeys) {
            try {
                store.deleteIfUnreferenced(key);
            } catch (IOException ignored) {
                // Best-effort cleanup when unreferenced by other sessions.
            }
        }
        return new PdfCacheStore.ClearResult(removedKeys.size(), 0);
    }

    static boolean isDirectLocalRequest(HttpServletRequest request) {
        if (request == null || !isLoopbackLiteral(request.getRemoteAddr())) {
            return false;
        }
        for (String header : PROXY_HEADERS) {
            String value = request.getHeader(header);
            if (value != null && !value.isBlank()) {
                return false;
            }
        }
        return isLoopbackServerName(request.getServerName());
    }

    private static boolean isLoopbackServerName(String serverName) {
        if (serverName == null || serverName.isBlank()) {
            return false;
        }
        String normalized = serverName.strip();
        return "localhost".equalsIgnoreCase(normalized) || isLoopbackLiteral(normalized);
    }

    private static boolean isLoopbackLiteral(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String normalized = value.strip();
        if (normalized.startsWith("[") && normalized.endsWith("]") && normalized.length() > 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        int zoneIndex = normalized.indexOf('%');
        if (zoneIndex >= 0) {
            normalized = normalized.substring(0, zoneIndex);
        }
        if (normalized.isEmpty()) {
            return false;
        }
        try {
            return InetAddress.ofLiteral(normalized).isLoopbackAddress();
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }
}
