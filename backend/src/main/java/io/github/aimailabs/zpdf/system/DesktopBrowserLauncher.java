package io.github.aimailabs.zpdf.system;

import java.io.IOException;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Opens the local workbench URL in the default browser once the server is ready
 * when packaged as a desktop application ({@code app.desktop.open-browser=true}).
 */
@Component
@ConditionalOnProperty(name = "app.desktop.open-browser", havingValue = "true")
public class DesktopBrowserLauncher {

	private static final Logger log = LoggerFactory.getLogger(DesktopBrowserLauncher.class);

	private final Environment environment;

	public DesktopBrowserLauncher(Environment environment) {
		this.environment = environment;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void openBrowserOnReady(ApplicationReadyEvent event) {
		if (!(event.getApplicationContext() instanceof WebServerApplicationContext webContext)) {
			return;
		}
		int port = webContext.getWebServer().getPort();
		if (port <= 0) {
			return;
		}

		String address = environment.getProperty("server.address", "127.0.0.1");
		String host = (address == null || address.isBlank() || "0.0.0.0".equals(address) || "::".equals(address))
				? "127.0.0.1"
				: address.trim();
		String url = "http://" + host + ":" + port + "/";

		log.info("ZPDF desktop ready at {}", url);

		String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (!osName.contains("win")) {
			return;
		}

		try {
			new ProcessBuilder("cmd", "/c", "start", "", url).start();
		} catch (IOException ex) {
			log.warn("Failed to open browser automatically, please visit {}", url, ex);
		}
	}
}
