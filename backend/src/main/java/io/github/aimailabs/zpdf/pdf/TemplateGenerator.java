package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Map;

/** A deployment adapter for a specific approved report generator. */
public interface TemplateGenerator {
    String key();

    void generate(String templateKey, String revision, Path basePdf, Map<String, String> values, OutputStream output)
            throws IOException;
}
