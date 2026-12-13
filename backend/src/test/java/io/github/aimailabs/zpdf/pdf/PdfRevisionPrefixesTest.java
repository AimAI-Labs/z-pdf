package io.github.aimailabs.zpdf.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfRevisionPrefixesTest {
    @Test
    void findsSplitMarkersAndBoundsTheRetainedHistory(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("markers.pdf");
        String prefix = "x".repeat(65533) + "\n%%EOF\r\n";
        Files.writeString(path, prefix + "x%%EOF\n%%EOFx\n%%EOF");
        var revisions = PdfRevisionPrefixes.read(path);
        assertThat(revisions.eofOffsets()).containsExactly((long) prefix.length(), Files.size(path));
        assertThat(revisions.readDelta(prefix.length(), revisions.size(), 4)).isEqualTo("x%%E");

        Files.writeString(path, "%%EOF\n".repeat(500));
        var offsets = PdfRevisionPrefixes.read(path).eofOffsets();
        assertThat(offsets).hasSize(256).isSorted();
        assertThat(offsets.getLast()).isEqualTo(Files.size(path));
    }
}
