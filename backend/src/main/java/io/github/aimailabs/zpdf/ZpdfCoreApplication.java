package io.github.aimailabs.zpdf;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ZpdfCoreApplication {

	public static void main(String[] args) {
		SpringApplication.run(ZpdfCoreApplication.class, args);
	}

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
