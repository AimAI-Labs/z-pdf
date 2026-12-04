package io.github.aimailabs.zpdf.config;

import java.io.IOException;
import java.util.Map;

import io.github.aimailabs.zpdf.api.ApiErrors;
import io.github.aimailabs.zpdf.api.ApiProblem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * 基础安全边界配置。
 * 生产环境应接入外部可信身份源；静态前端入口与基础健康端点同源提供，API 默认受保护。
 */
@Configuration
public class SecurityConfig {

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper json) throws Exception {
		AuthenticationEntryPoint unauthenticated = (request, response, error) -> {
			if (!"XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
				response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"ZPDF\"");
			}
			writeProblem(json, request, response, new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
					"Sign in to access this resource."));
		};
		http
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(
								"/",
								"/index.html",
								"/favicon.*",
								"/assets/**",
								"/vendor/**",
								"/actuator/health/**",
								"/api/v1/system/health"
						).permitAll()
						.anyRequest().authenticated()
				)
				.exceptionHandling(errors -> errors.authenticationEntryPoint(unauthenticated)
						.accessDeniedHandler((request, response, error) -> {
							var authentication = SecurityContextHolder.getContext().getAuthentication();
							if (authentication == null || !authentication.isAuthenticated()
									|| authentication instanceof AnonymousAuthenticationToken) {
								unauthenticated.commence(request, response, null);
							} else {
								writeProblem(json, request, response, ApiProblem.forbidden());
							}
						}))
				.httpBasic(basic -> basic.authenticationEntryPoint(unauthenticated)
						.securityContextRepository(new HttpSessionSecurityContextRepository()));
		return http.build();
	}

	@Bean
	UserDetailsService localAccounts(Environment environment, @Value("${APP_DEV_USERNAME:}") String username,
			@Value("${APP_DEV_PASSWORD:}") String password) {
		if (environment.acceptsProfiles(Profiles.of("prod"))) {
			return new InMemoryUserDetailsManager();
		}
		if (username.isBlank() && password.isBlank()) {
			return new InMemoryUserDetailsManager();
		}
		if (username.isBlank() || password.isBlank()) {
			throw new IllegalStateException("Both development account variables are required");
		}
		return new InMemoryUserDetailsManager(User.withUsername(username)
				.password(PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(password))
				.roles("USER")
				.build());
	}

	private static void writeProblem(ObjectMapper json, HttpServletRequest request, HttpServletResponse response,
			ApiProblem problem) throws IOException {
		response.setStatus(problem.detail().getStatus());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		// Security runs before MVC installs its ProblemDetail Jackson mix-in.
		var detail = ApiErrors.trace(problem.detail(), request);
		json.writeValue(response.getOutputStream(), Map.of(
				"type", "about:blank", "status", detail.getStatus(), "detail", detail.getDetail(),
				"code", detail.getProperties().get("code"), "traceId", detail.getProperties().get("traceId")));
	}
}
