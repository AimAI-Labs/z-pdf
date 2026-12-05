package io.github.aimailabs.zpdf.composer;

import java.util.List;

/**
 * 表单控件拼装导出与模板拆分模型。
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

    public enum ParseSource {
        ACROFORM, XFA, LAYOUT_INFERRED, IMAGE_ONLY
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

    public record ParsedPage(int pageNumber, float width, float height) {
    }

    public record ParsedControl(
            String tempId,
            String name,
            String label,
            ControlKind kind,
            int pageNumber,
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

    public record ParseResponse(
            String filename,
            ParseSource source,
            int pageCount,
            List<ParsedPage> pages,
            List<ParsedControl> controls,
            String notice) {
    }
}
