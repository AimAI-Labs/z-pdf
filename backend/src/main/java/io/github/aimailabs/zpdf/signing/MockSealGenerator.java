package io.github.aimailabs.zpdf.signing;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 在内存中生成透明背景的红色圆形模拟公章 PNG。
 */
@Component
public class MockSealGenerator {
    private static final Logger log = LoggerFactory.getLogger(MockSealGenerator.class);
    private static final int SIZE = 420;
    private static final Color SEAL_RED = new Color(204, 28, 28, 232);
    private static final String DEFAULT_MAIN_TEXT = "模拟测试专用章";
    private static final String DEFAULT_SUB_TEXT = "电子签章模拟";
    private static final int MAX_MAIN_CHARS = 24;
    private static final int MAX_SUB_CHARS = 16;
    private static final List<String> PREFERRED_CJK_FAMILIES = List.of(
            "Microsoft YaHei",
            "SimSun",
            "SimHei",
            "STSong",
            "PingFang SC",
            "Hiragino Sans GB",
            "Noto Sans CJK SC",
            "Source Han Sans SC",
            "WenQuanYi Micro Hei",
            "WenQuanYi Zen Hei");

    private final Font baseFont;

    public MockSealGenerator(@Value("${APP_PDF_FONT_PATH:${app.pdf.font-path:}}") String configuredFontPath) {
        this.baseFont = resolveBaseFont(configuredFontPath);
    }

    public byte[] generatePng(String mainText, String subText) throws IOException {
        String resolvedMain = normalizeText(mainText, DEFAULT_MAIN_TEXT, MAX_MAIN_CHARS);
        String resolvedSub = subText == null
                ? DEFAULT_SUB_TEXT
                : normalizeText(subText, "", MAX_SUB_CHARS);

        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(SEAL_RED);

            double center = SIZE / 2.0;

            // 外粗圆环与内细圆环
            g.setStroke(new BasicStroke(10f));
            double outerRadius = 194.0;
            g.draw(new Ellipse2D.Double(center - outerRadius, center - outerRadius, outerRadius * 2, outerRadius * 2));

            g.setStroke(new BasicStroke(3f));
            double innerRadius = 180.0;
            g.draw(new Ellipse2D.Double(center - innerRadius, center - innerRadius, innerRadius * 2, innerRadius * 2));

            // 中央五角星
            g.fill(createStar(center, center, 54.0, 21.0));

            // 上弧形主文字
            if (!resolvedMain.isEmpty()) {
                drawArcText(g, resolvedMain, center, center, 142.0);
            }

            // 下方横排副文字
            if (!resolvedSub.isEmpty()) {
                drawSubText(g, resolvedSub, center, center + 95.0);
            }
        } finally {
            g.dispose();
        }

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", buffer)) {
            throw new IOException("PNG image writer unavailable");
        }
        return buffer.toByteArray();
    }

    private void drawArcText(Graphics2D g, String text, double cx, double cy, double radius) {
        int count = text.codePointCount(0, text.length());
        float fontSize = count <= 10 ? 34f : count <= 16 ? 28f : 22f;
        Font font = baseFont.deriveFont(Font.BOLD, fontSize);
        g.setFont(font);
        FontMetrics metrics = g.getFontMetrics();

        // 根据字数动态调整扇角，避免字数少时过散、字数多时重叠
        double spanDeg = Math.min(250.0, Math.max(96.0, count * 22.0));
        double startDeg = -90.0 - spanDeg / 2.0;
        double stepDeg = count == 1 ? 0.0 : spanDeg / (count - 1);

        int index = 0;
        for (int offset = 0; offset < text.length();) {
            int cp = text.codePointAt(offset);
            String ch = new String(Character.toChars(cp));
            double angleDeg = count == 1 ? -90.0 : startDeg + index * stepDeg;
            double angleRad = Math.toRadians(angleDeg);

            double x = cx + radius * Math.cos(angleRad);
            double y = cy + radius * Math.sin(angleRad);

            AffineTransform saved = g.getTransform();
            g.translate(x, y);
            g.rotate(angleRad + Math.PI / 2.0);
            int charWidth = metrics.stringWidth(ch);
            double baselineOffset = (metrics.getAscent() - metrics.getDescent()) / 2.0;
            g.drawString(ch, (float) (-charWidth / 2.0), (float) baselineOffset);
            g.setTransform(saved);

            offset += Character.charCount(cp);
            index++;
        }
    }

    private void drawSubText(Graphics2D g, String text, double cx, double cy) {
        int count = text.codePointCount(0, text.length());
        float fontSize = count <= 6 ? 26f : count <= 10 ? 22f : 18f;
        Font font = baseFont.deriveFont(Font.BOLD, fontSize);
        g.setFont(font);
        FontMetrics metrics = g.getFontMetrics();
        int width = metrics.stringWidth(text);
        if (width > 240) {
            font = font.deriveFont(fontSize * (240f / width));
            g.setFont(font);
            metrics = g.getFontMetrics();
            width = metrics.stringWidth(text);
        }
        double baselineOffset = (metrics.getAscent() - metrics.getDescent()) / 2.0;
        g.drawString(text, (float) (cx - width / 2.0), (float) (cy + baselineOffset));
    }

    private static Path2D createStar(double cx, double cy, double outerRadius, double innerRadius) {
        Path2D path = new Path2D.Double();
        for (int i = 0; i < 10; i++) {
            double r = (i % 2 == 0) ? outerRadius : innerRadius;
            double angle = Math.toRadians(-90.0 + i * 36.0);
            double x = cx + r * Math.cos(angle);
            double y = cy + r * Math.sin(angle);
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        path.closePath();
        return path;
    }

    private static String normalizeText(String raw, String fallback, int maxChars) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        if (trimmed.codePointCount(0, trimmed.length()) <= maxChars) {
            return trimmed;
        }
        int endIndex = trimmed.offsetByCodePoints(0, maxChars);
        return trimmed.substring(0, endIndex);
    }

    private static Font resolveBaseFont(String configuredFontPath) {
        if (configuredFontPath != null && !configuredFontPath.isBlank()) {
            Path path = Path.of(configuredFontPath.strip());
            if (Files.isRegularFile(path)) {
                try {
                    Font loaded = Font.createFont(Font.TRUETYPE_FONT, path.toFile());
                    log.debug("mock_seal_font source=configured");
                    return loaded;
                } catch (FontFormatException | IOException e) {
                    log.debug("mock_seal_font source=configured status=failed type={}", e.getClass().getSimpleName());
                }
            }
        }
        try {
            Set<String> available = Set.of(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
            for (String family : PREFERRED_CJK_FAMILIES) {
                if (available.contains(family)) {
                    log.debug("mock_seal_font source=system");
                    return new Font(family, Font.BOLD, 28);
                }
            }
        } catch (RuntimeException e) {
            log.debug("mock_seal_font source=system status=failed type={}", e.getClass().getSimpleName());
        }
        return new Font(Font.SERIF, Font.BOLD, 28);
    }
}
