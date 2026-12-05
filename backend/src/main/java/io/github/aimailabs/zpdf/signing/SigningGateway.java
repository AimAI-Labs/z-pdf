package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** 同步无状态签章平台适配器契约。实现必须设置受控超时且仅访问获批认证端点。 */
public interface SigningGateway {
    String key();

    default boolean acceptsPlacement() {
        return false;
    }

    Outcome sign(Input input, Path sourcePdf) throws IOException;

    sealed interface Outcome permits Signed, NotExecuted, Unavailable, Unknown {
    }

    record Signed(String providerReference, Content content) implements Outcome {
    }

    record NotExecuted(String providerReference) implements Outcome {
    }

    record Unavailable() implements Outcome {
    }

    record Unknown() implements Outcome {
    }

    @FunctionalInterface
    interface Content {
        InputStream open() throws IOException;
    }

    record Input(UUID requestId, String inputSha256, Placement placement) {
    }

    record Placement(int pageIndex, List<Double> rect) {
    }
}
