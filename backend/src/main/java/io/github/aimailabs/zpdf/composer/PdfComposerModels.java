package io.github.aimailabs.zpdf.composer;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 表单控件拼装导出与模板拆分模型。
 */
public final class PdfComposerModels {
    private PdfComposerModels() {
    }

    public enum ControlKind {
        TEXT, TEXTAREA, CHECKBOX, RADIO, SELECT, DATE, SIGNATURE, LABEL, DIVIDER, TABLE_BLOCK
    }

    public enum LabelPosition {
        NONE, TOP, LEFT
    }

    public enum FontFamily {
        DEFAULT, SONG, HEI, HELVETICA, TIMES, COURIER, FANGSONG, KAITI, XIAOBIAOSONG, ZHONGSONG, YAHEI
    }

    public enum TextAlign {
        LEFT, CENTER, RIGHT
    }

    public enum ParseSource {
        ACROFORM, XFA, LAYOUT_INFERRED, TABLE_CELLS, IMAGE_ONLY
    }

    public enum ParseMode {
        AUTO, TABLE_CELLS, BOTH
    }

    public record Option(String value, String label) {
    }

    public record BlockText(
            String text,
            float x,
            float y,
            float width,
            float height,
            float fontSize,
            boolean bold,
            TextAlign align,
            FontFamily fontFamily) {
    }

    public record BlockField(
            String name,
            String label,
            ControlKind kind,
            float x,
            float y,
            float width,
            float height,
            Object defaultValue,
            Float fontSize,
            String placeholder) {
    }

    public record BlockLine(
            float x1,
            float y1,
            float x2,
            float y2,
            float lineWidth) {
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
            String placeholder,
            Float borderWidth,
            List<BlockText> blockTexts,
            List<BlockField> blockFields,
            List<BlockLine> blockLines,
            FontFamily fontFamily) {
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
            String placeholder,
            Float borderWidth,
            List<BlockText> blockTexts,
            List<BlockField> blockFields,
            List<BlockLine> blockLines) {
    }

    // XFA layouts can use different pages from the original PDF table geometry.
    public record TableCells(List<ParsedPage> pages, List<ParsedControl> controls) {
    }

    public record ParseResponse(
            String filename,
            ParseSource source,
            int pageCount,
            List<ParsedPage> pages,
            List<ParsedControl> controls,
            String notice,
            @JsonInclude(JsonInclude.Include.NON_NULL) TableCells tableCells) {
    }
}
