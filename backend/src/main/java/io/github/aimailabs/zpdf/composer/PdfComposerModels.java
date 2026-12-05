package io.github.aimailabs.zpdf.composer;

import java.util.List;

/**
 * 表单控件拼装导出请求模型。
 */
public final class PdfComposerModels {
    private PdfComposerModels() {
    }

    public enum ControlKind {
        TEXT, TEXTAREA, CHECKBOX, RADIO, SELECT, DATE, SIGNATURE, LABEL, DIVIDER
    }

    public enum LabelPosition {
        NONE, TOP, LEFT
    }

    public enum TextAlign {
        LEFT, CENTER, RIGHT
    }

    public record Option(String value, String label) {
    }

    public record ControlItem(
            String name,
            String label,
            ControlKind kind,
            float x,
            float y,
            float width,
            float height,
            Object defaultValue,
            boolean required,
            boolean readOnly,
            Integer maxLength,
            Float fontSize,
            Boolean bold,
            TextAlign align,
            LabelPosition labelPosition,
            Float labelWidth,
            List<Option> options,
            String radioDirection,
            String placeholder) {
    }

    public record PageSpec(float width, float height, List<ControlItem> items) {
    }

    public record ComposeRequest(String filename, List<PageSpec> pages) {
    }
}
