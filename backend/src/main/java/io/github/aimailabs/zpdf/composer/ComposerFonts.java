package io.github.aimailabs.zpdf.composer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.FontFamily;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** PdfFont instances belong to a single export document. */
final class ComposerFonts {
    private static final Logger log = LoggerFactory.getLogger(ComposerFonts.class);
    private final EnumMap<FontFamily, PdfFont> fonts = new EnumMap<>(FontFamily.class);
    private static final String BUNDLED = "static/vendor/composer-fonts/";
    private final EnumSet<FontFamily> fallbacks = EnumSet.noneOf(FontFamily.class);
    private final String fontPath;
    private final String fontDir;

    ComposerFonts(String fontPath, String fontDir) {
        this.fontPath = fontPath;
        this.fontDir = fontDir;
    }

    String fallbackHeader() {
        return fallbacks.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private static PdfFont embedded(String path) throws IOException {
        return PdfFontFactory.createFont(path, PdfEncodings.IDENTITY_H,
                PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
    }

    private PdfFont installed(FontFamily family) throws IOException {
        if (fontDir != null && !fontDir.isBlank()) {
            String name = family.name().toLowerCase(Locale.ROOT);
            for (String extension : List.of(".ttf", ".otf")) {
                Path path = Path.of(fontDir, name + extension);
                if (Files.isRegularFile(path)) return embedded(path.toString());
            }
        }
        return substitute(family);
    }

    private PdfFont substitute(FontFamily family) {
        fallbacks.add(family);
        return font(switch (family) {
            case SONG -> FontFamily.HELVETICA;
            case YAHEI -> FontFamily.HEI;
            default -> FontFamily.SONG;
        });
    }

    Face face(FontFamily family) {
        PdfFont preferred = font(family == null ? FontFamily.DEFAULT : family);
        return new Face(preferred, font(FontFamily.DEFAULT), font(FontFamily.SONG));
    }

    private PdfFont font(FontFamily family) {
        PdfFont existing = fonts.get(family);
        if (existing != null) return existing;
        PdfFont loaded;
        try {
            loaded = switch (family) {
                case DEFAULT -> fontPath == null || fontPath.isBlank() ? font(FontFamily.SONG)
                        : embedded(fontPath);
                case FANGSONG -> embedded(BUNDLED + "ZhuqueFangsong-Regular.ttf");
                case KAITI -> embedded(BUNDLED + "LXGWWenKaiGBLite-Regular.ttf");
                case XIAOBIAOSONG, ZHONGSONG, YAHEI -> installed(family);
                case SONG -> PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
                case HEI -> PdfFontFactory.createFont("MHei-Medium", "UniCNS-UCS2-H");
                case HELVETICA -> PdfFontFactory.createFont(StandardFonts.HELVETICA);
                case TIMES -> PdfFontFactory.createFont(StandardFonts.TIMES_ROMAN);
                case COURIER -> PdfFontFactory.createFont(StandardFonts.COURIER);
            };
        } catch (IOException | RuntimeException e) {
            if (family == FontFamily.HELVETICA) {
                throw new IllegalStateException("Unable to load fallback Helvetica font", e);
            }
            log.warn("composer_font unavailable family={} type={}", family, e.getClass().getSimpleName());
            loaded = substitute(family);
        }
        fonts.put(family, loaded);
        return loaded;
    }

    record Run(PdfFont font, String text) {
    }

    record Face(PdfFont preferred, PdfFont configured, PdfFont song) {
        // AcroForm default appearances use a single font for the entire field.
        PdfFont fieldFont(String value) {
            if (supports(preferred, value)) return preferred;
            if (supports(configured, value)) return configured;
            return song;
        }

        private static boolean supports(PdfFont font, String text) {
            return text.codePoints().allMatch(cp -> cp == '\n' || cp == '\r' || cp == ' ' || font.containsGlyph(cp));
        }

        // Split only at font changes so Latin and Chinese can coexist in one label.
        List<Run> runs(String text) {
            List<Run> runs = new ArrayList<>();
            int start = 0;
            PdfFont current = null;
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i);
                PdfFont next = preferred.containsGlyph(cp) ? preferred
                        : configured.containsGlyph(cp) ? configured : song;
                if (current != null && current != next) {
                    runs.add(new Run(current, text.substring(start, i)));
                    start = i;
                }
                current = next;
                i += Character.charCount(cp);
            }
            if (current != null) runs.add(new Run(current, text.substring(start)));
            return runs;
        }
    }
}
