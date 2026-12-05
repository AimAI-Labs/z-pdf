package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!prod")
@ConditionalOnProperty(name = "app.signing.provider", havingValue = "mock")
class MockSigningPlatform implements SigningGateway, SigningVerifier {
    private final Scenario scenario;

    MockSigningPlatform(@Value("${APP_SIGNING_MOCK_OUTCOME:${app.signing.mock-outcome:TIMEOUT}}") Scenario scenario) {
        this.scenario = scenario;
    }

    @Override
    public String key() {
        return "mock";
    }

    @Override
    public String gatewayKey() {
        return key();
    }

    @Override
    public Outcome dispatch(Input input, Path frozenPdf) throws IOException {
        String reference = input.requestId().toString();
        return switch (scenario) {
            case TIMEOUT -> throw new IOException("Simulated timeout");
            case NOT_EXECUTED -> new NotExecuted(reference);
            case PENDING_THEN_NOT_EXECUTED -> new Pending(reference);
            case UNVERIFIED_RESULT -> new Returned(input.requestId(), input.versionId(), input.inputSha256(), reference,
                    () -> Files.newInputStream(frozenPdf));
        };
    }

    @Override
    public Outcome lookup(Input input, String providerReference) {
        return switch (scenario) {
            case NOT_EXECUTED, PENDING_THEN_NOT_EXECUTED -> new NotExecuted(input.requestId().toString());
            default -> new Unknown();
        };
    }

    @Override
    public Verdict verify(Input request, String providerReference, Path frozenPdf, Path resultPdf) {
        return Verdict.REJECTED;
    }

    enum Scenario {
        TIMEOUT, NOT_EXECUTED, PENDING_THEN_NOT_EXECUTED, UNVERIFIED_RESULT
    }
}
