package io.github.aimailabs.zpdf.config;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.EncodedResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;

@Configuration(proxyBeanMethods = false)
class StaticAssetConfiguration implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Only content-hashed bundles and versioned PDF.js files are immutable.
        // Keep the HTML entry point and API responses outside these handlers.
        registerAssets(registry, "/assets/");
        registerAssets(registry, "/vendor/pdfjs/");
    }

    private static void registerAssets(ResourceHandlerRegistry registry, String path) {
        registry.addResourceHandler(path + "**")
                .addResourceLocations("classpath:/static" + path)
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .resourceChain(false)
                .addResolver(new GzipResourceResolver());
    }

    private static final class GzipResourceResolver extends EncodedResourceResolver {
        // The default resolver strips quality values, including an explicit gzip opt-out.
        private static final Pattern GZIP_DISABLED =
                Pattern.compile("(?i)(?:^|,)\\s*gzip\\s*;\\s*q\\s*=\\s*0(?:\\.0*)?\\s*(?:,|$)");

        GzipResourceResolver() {
            setContentCodings(List.of("gzip"));
        }

        @Override
        protected Resource resolveResourceInternal(HttpServletRequest request, String path,
                List<? extends Resource> locations, ResourceResolverChain chain) {
            String accept = request == null ? null : request.getHeader(HttpHeaders.ACCEPT_ENCODING);
            if (accept == null || GZIP_DISABLED.matcher(accept).find()) {
                return chain.resolveResource(request, path, locations);
            }
            return super.resolveResourceInternal(request, path, locations, chain);
        }
    }
}
