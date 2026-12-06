package io.github.aimailabs.zpdf.composer;

import java.util.Locale;
import java.util.regex.Pattern;

import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;

final class TemplateControlSupport {
    static final int MAX_CONTROLS = 300;

    private static final Pattern TRAILING_COLON = Pattern.compile("[:：\\s*＊]+$");

    static ControlKind inferVisualControlKind(String label, float height) {
        String lower = label.toLowerCase(Locale.ROOT);
        if (lower.contains("签章") || lower.contains("签字") || lower.contains("盖章") || lower.contains("签名")
                || lower.contains("sign")) {
            return ControlKind.SIGNATURE;
        }
        if (lower.contains("日期") || lower.contains("时间") || lower.contains("年") && lower.contains("月")
                || lower.contains("date")) {
            return ControlKind.DATE;
        }
        if (height >= 44f || lower.contains("备注") || lower.contains("说明") || lower.contains("意见")
                || lower.contains("原因") || lower.contains("描述") || lower.contains("详情")) {
            return ControlKind.TEXTAREA;
        }
        return ControlKind.TEXT;
    }

    static boolean looksLikeDate(String name, String label) {
        String hint = (name + " " + label).toLowerCase(Locale.ROOT);
        return hint.contains("date") || hint.contains("日期") || hint.contains("时间");
    }

    static String cleanLabel(String raw) {
        if (raw == null) {
            return "";
        }
        return TRAILING_COLON.matcher(raw).replaceAll("").trim();
    }

    static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    static float round1(float val) {
        return Math.round(val * 10f) / 10f;
    }

    static String sanitizeFilename(String name, String fallback, boolean appendPdfExt) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        StringBuilder clean = new StringBuilder();
        base.codePoints()
                .filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
                .limit(180)
                .forEach(clean::appendCodePoint);
        String result = clean.toString().strip();
        if (result.isEmpty()) {
            return fallback;
        }
        if (appendPdfExt && !result.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return result + ".pdf";
        }
        return result;
    }
}
