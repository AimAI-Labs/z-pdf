package io.github.aimailabs.zpdf;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.aimailabs.zpdf.config.SecurityConfig;
import io.github.aimailabs.zpdf.config.SystemController;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.signing.SigningConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@WebMvcTest(SystemController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(WorkbenchProperties.class)
class ZpdfCoreApplicationTests {

	@MockitoBean
	private SigningConfiguration signing;

	@Autowired
	private MockMvc mockMvc;

	@Test
	void systemHealthEndpointIsAccessible() throws Exception {
		mockMvc.perform(get("/api/v1/system/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.service").value("zpdf-core"))
				.andExpect(jsonPath("$.features.signingEnabled").value(false));
	}

	@Test
	void protectedApiRequiresAuthentication() throws Exception {
		mockMvc.perform(get("/api/v1/documents"))
				.andExpect(status().isUnauthorized());
	}

}
