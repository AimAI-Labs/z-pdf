package io.github.aimailabs.zpdf;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.config.ContentSecurityPolicyFilter;
import io.github.aimailabs.zpdf.config.SystemController;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.documents.DocumentController;
import io.github.aimailabs.zpdf.documents.Documents;
import io.github.aimailabs.zpdf.signing.SigningConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({SystemController.class, DocumentController.class})
@Import(ContentSecurityPolicyFilter.class)
@EnableConfigurationProperties(WorkbenchProperties.class)
class ZpdfCoreApplicationTests {

	@MockitoBean
	private SigningConfiguration signing;

	@MockitoBean
	private Documents documents;

	@MockitoBean
	private AuditLog auditLog;

	@Autowired
	private MockMvc mockMvc;

	@Test
	void systemHealthEndpointIsAccessible() throws Exception {
		mockMvc.perform(get("/api/v1/system/health"))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.service").value("zpdf-core"))
				.andExpect(jsonPath("$.identityMode").doesNotExist())
				.andExpect(jsonPath("$.features.signingEnabled").value(false));
	}

	@Test
	void documentsEndpointIsAccessibleWithoutAuthentication() throws Exception {
		when(documents.list(any(), anyInt(), any())).thenReturn(new Documents.CursorPage<>(List.of(), null));

		mockMvc.perform(get("/api/v1/documents"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isArray());
	}

	@Test
	void sessionEndpointIsRemoved() throws Exception {
		mockMvc.perform(get("/api/v1/system/session"))
				.andExpect(status().isNotFound());
	}

}
