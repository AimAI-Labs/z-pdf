package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.nio.file.Path;

/** 指定验签端契约：严格校验签名完整性、覆盖范围、签章人与证书策略。 */
public interface SigningVerifier {
    String gatewayKey();

    Verdict verifySigned(SigningGateway.Input request, String providerReference, Path sourcePdf, Path signedPdf)
            throws IOException;

    default Verdict verifyStandalone(Path signedPdf) throws IOException {
        return Verdict.UNAVAILABLE;
    }

    enum Verdict {
        PASSED, REJECTED, UNAVAILABLE
    }
}
