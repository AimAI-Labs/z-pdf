package io.github.aimailabs.zpdf.config;

import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class PdfMediaTypeConfiguration {

    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> pdfMediaTypes() {
        return factory -> {
            var mappings = new MimeMappings();
            mappings.add("mjs", "text/javascript");
            mappings.add("wasm", "application/wasm");
            factory.addMimeMappings(mappings);
        };
    }
}
