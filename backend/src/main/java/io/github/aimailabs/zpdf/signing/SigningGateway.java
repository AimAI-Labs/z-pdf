package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Implementations must use bounded timeouts and retrieve files only from approved, authenticated endpoints. */
public interface SigningGateway {
    String key();

    default boolean acceptsPlacement() {
        return false;
    }

    Outcome dispatch(Input input, Path frozenPdf) throws IOException;

    Outcome lookup(Input input, String providerReference) throws IOException;

    /** The adapter correlates provider results with the original request and its frozen input before returning them. */
    sealed interface Outcome permits Pending, Unknown, NotExecuted, Returned {
    }

    record Pending(String providerReference) implements Outcome {
    }

    record Unknown() implements Outcome {
    }

    record NotExecuted(String providerReference) implements Outcome {
    }

    record Returned(UUID requestId, UUID versionId, String inputSha256, String providerReference, Content content)
            implements Outcome {
    }

    @FunctionalInterface
    interface Content {
        InputStream open() throws IOException;
    }

    record Input(UUID requestId, UUID documentId, UUID versionId, String inputSha256, Placement placement) {
    }

    record Placement(int pageIndex, List<Double> rect) {
    }
}
