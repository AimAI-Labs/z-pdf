package io.github.aimailabs.zpdf.pdf;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Only uploads and verified outputs can grant access. A digest alone never grants access. */
@Component
@RequestScope
public class PdfBrowserCache {
    private static final String COOKIE_NAME = "zpdf-cache";
    private final PdfCacheStore store;
    private final HttpServletRequest request;
    private final HttpServletResponse response;
    private String browser;

    public PdfBrowserCache(PdfCacheStore store, HttpServletRequest request, HttpServletResponse response) {
        this.store = store;
        this.request = request;
        this.response = response;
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
        if (!store.put(captured)) return false;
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
        if (!store.access.authorized(browser, key)) return Optional.empty();
        var file = store.acquire(key);
        if (file.isPresent()) store.access.grant(browser, key, Instant.now().plus(store.ttl()));
        return file;
    }

    public void saveMetadata(PdfCacheStore.CachedMetadata metadata) {
        store.access.remember(browser, metadata);
    }

    public List<PdfCacheStore.CachedMetadata> listRecent(int limit) {
        return store.access.recent(browser, limit);
    }

    public Optional<PdfCacheStore.CachedMetadata> readMetadata(String key) {
        return listRecent(Integer.MAX_VALUE).stream().filter(item -> key.equals(item.sha256())).findFirst();
    }
}
