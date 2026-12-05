package io.github.aimailabs.zpdf.signing;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SigningConfiguration {
    private final WorkbenchProperties properties;
    private final String requestedProvider;
    private final Map<String, SigningGateway> gateways;
    private final Map<String, SigningVerifier> verifiers;

    public SigningConfiguration(WorkbenchProperties properties,
            @Value("${app.signing.provider:}") String requestedProvider,
            List<SigningGateway> gateways, List<SigningVerifier> verifiers) {
        this.properties = properties;
        this.requestedProvider = requestedProvider == null ? "" : requestedProvider.strip();
        this.gateways = gateways.stream().collect(Collectors.toUnmodifiableMap(SigningGateway::key, Function.identity()));
        this.verifiers = verifiers.stream()
                .collect(Collectors.toUnmodifiableMap(SigningVerifier::gatewayKey, Function.identity()));
    }

    public SigningGateway activeGateway() {
        if (!properties.features().signingEnabled() || !properties.features().writeEnabled()
                || requestedProvider.isEmpty() || !verifiers.containsKey(requestedProvider)) {
            return null;
        }
        return gateways.get(requestedProvider);
    }

    public SigningVerifier activeVerifier() {
        if (requestedProvider.isEmpty()) {
            return null;
        }
        return verifiers.get(requestedProvider);
    }

    public SigningVerifier verifier(String key) {
        return verifiers.get(key);
    }
}
