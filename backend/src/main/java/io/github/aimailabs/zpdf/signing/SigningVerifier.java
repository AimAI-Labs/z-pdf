package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.nio.file.Path;

/** The designated verifier checks the frozen revision, covered changes, signer and certificate policy. */
public interface SigningVerifier {
    String gatewayKey();

    Verdict verify(SigningGateway.Input request, String providerReference, Path frozenPdf, Path resultPdf)
            throws IOException;

    enum Verdict {
        PASSED, REJECTED, UNAVAILABLE
    }
}
