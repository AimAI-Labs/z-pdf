package io.github.aimailabs.zpdf.composer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.CheckBoxFormFieldBuilder;
import com.itextpdf.forms.fields.ChoiceFormFieldBuilder;
import com.itextpdf.forms.fields.PdfButtonFormField;
import com.itextpdf.forms.fields.PdfChoiceFormField;
import com.itextpdf.forms.fields.PdfFormAnnotation;
import com.itextpdf.forms.fields.PdfSignatureFormField;
import com.itextpdf.forms.fields.PdfTextFormField;
import com.itextpdf.forms.fields.RadioFormFieldBuilder;
import com.itextpdf.forms.fields.SignatureFormFieldBuilder;
import com.itextpdf.forms.fields.TextFormFieldBuilder;
import com.itextpdf.forms.fields.properties.CheckBoxType;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.colors.Color;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.canvas.PdfCanvasConstants;
import com.itextpdf.layout.properties.TextAlignment;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockField;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockLine;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockText;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ComposeRequest;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlItem;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.Option;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.PageSpec;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 独立无状态表单控件拼装导出服务：使用临时工作区生成标准 AcroForm PDF 并在响应后立即清理。
 */
@Service
public class PdfComposerService {
    private static final Logger log = LoggerFactory.getLogger(PdfComposerService.class);
    private static final int MAX_PAGES = 50;
    private static final int MAX_CONTROLS = 500;
    private static final float MIN_PAGE_DIMENSION = 100f;
    private static final float MAX_PAGE_DIMENSION = 2000f;

    private static final Color INK_PRIMARY = new DeviceRgb(29, 29, 31);
    private static final Color INK_MUTED = new DeviceRgb(110, 110, 115);
    private static final Color BORDER_GRAY = new DeviceRgb(210, 210, 215);
    private static final Color FIELD_BG = new DeviceRgb(250, 250, 252);
    private static final Color SIGN_BORDER = new DeviceRgb(0, 102, 204);
    private static final Color SIGN_BG = new DeviceRgb(245, 249, 255);

    private final PdfTempWorkspace workspace;
    private final String fontPath;

    public PdfComposerService(PdfTempWorkspace workspace,
            @Value("${APP_PDF_FONT_PATH:${app.pdf.font-path:}}") String fontPath) {
        this.workspace = workspace;
        this.fontPath = fontPath;
    }

    public void export(ComposeRequest request, UUID traceId, ResultConsumer consumer) throws IOException {
        validate(request);
        long started = System.nanoTime();
        int totalControls = request.pages().stream()
                .mapToInt(p -> p.items() == null ? 0 : p.items().size())
                .sum();

        try (var temp = workspace.allocate()) {
            try (OutputStream out = temp.open();
                    var writer = new PdfWriter(out);
                    var document = new PdfDocument(writer)) {
                PdfFont font = resolveFont();
                PdfAcroForm form = PdfAcroForm.getAcroForm(document, true);
                form.setNeedAppearances(false);

                Set<String> usedFieldNames = new HashSet<>();
                int[] fieldSeq = { 0 };

                for (PageSpec pageSpec : request.pages()) {
                    float pageWidth = pageSpec.width();
                    float pageHeight = pageSpec.height();
                    PdfPage page = document.addNewPage(new PageSize(pageWidth, pageHeight));
                    PdfCanvas canvas = new PdfCanvas(page);

                    if (pageSpec.items() == null) {
                        continue;
                    }
                    for (ControlItem item : pageSpec.items()) {
                        if (item == null || item.kind() == null) {
                            continue;
                        }
                        renderItem(document, form, page, canvas, font, pageWidth, pageHeight, item, usedFieldNames,
                                fieldSeq);
                    }
                }
            }

            var captured = temp.captured();
            String safeFilename = sanitizeFilename(request.filename());
            log.info("pdf_op action=COMPOSE_EXPORT result=SUCCEEDED traceId={} bytes={} pages={} controls={} durationMs={}",
                    traceId, captured.size(), request.pages().size(), totalControls, elapsedMs(started));
            consumer.accept(new ExportResult(safeFilename, captured.sha256(), captured.size(),
                    request.pages().size(), () -> Files.newInputStream(captured.path())));
        }
    }

    private void renderItem(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas, PdfFont font,
            float pageWidth, float pageHeight, ControlItem item, Set<String> usedFieldNames, int[] fieldSeq) {
        float width = clamp(finiteOr(item.width(), 120f), 8f, pageWidth);
        float height = clamp(finiteOr(item.height(), 24f), 4f, pageHeight);
        float x = clamp(finiteOr(item.x(), 0f), 0f, Math.max(0f, pageWidth - width));
        float y = clamp(finiteOr(item.y(), 0f), 0f, Math.max(0f, pageHeight - height));
        float pdfY = pageHeight - y - height;

        float fontSize = clamp(finiteOr(item.fontSize(), 10.5f), 6f, 48f);
        boolean bold = Boolean.TRUE.equals(item.bold());
        TextAlign align = item.align() == null ? TextAlign.LEFT : item.align();

        if (item.kind() == ControlKind.LABEL) {
            String text = firstNonBlank(stringValue(item.defaultValue()), item.label(), item.placeholder(), "文本标签");
            drawAlignedText(canvas, font, fontSize, bold, INK_PRIMARY, x, pdfY, width, height, text, align);
            return;
        }
        if (item.kind() == ControlKind.DIVIDER) {
            float midY = pdfY + height / 2f;
            canvas.saveState()
                    .setStrokeColor(BORDER_GRAY)
                    .setLineWidth(1f)
                    .moveTo(x, midY)
                    .lineTo(x + width, midY)
                    .stroke()
                    .restoreState();
            return;
        }
        if (item.kind() == ControlKind.TABLE_BLOCK) {
            renderTableBlock(document, form, page, canvas, font, x, pdfY, width, height, item, usedFieldNames,
                    fieldSeq);
            return;
        }

        Rectangle controlRect = applyLabelLayout(canvas, font, item, x, pdfY, width, height, pageHeight);
        String fieldName = uniqueFieldName(item.name(), item.kind(), usedFieldNames, fieldSeq);

        switch (item.kind()) {
            case TEXT, TEXTAREA, DATE -> createTextField(document, form, page, font, item, fieldName, controlRect,
                    fontSize, align);
            case CHECKBOX -> createCheckboxField(document, form, page, canvas, font, item, fieldName, controlRect,
                    fontSize);
            case RADIO -> createRadioField(document, form, page, canvas, font, item, fieldName, controlRect, fontSize);
            case SELECT -> createSelectField(document, form, page, font, item, fieldName, controlRect, fontSize);
            case SIGNATURE -> createSignatureField(document, form, page, canvas, font, item, fieldName, controlRect,
                    fontSize);
            default -> {
            }
        }
    }

    private void renderTableBlock(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas, PdfFont font,
            float x, float pdfY, float width, float height, ControlItem item, Set<String> usedFieldNames,
            int[] fieldSeq) {
        float borderW = clamp(finiteOr(item.borderWidth(), 0.75f), 0f, 4f);
        if (borderW > 0f) {
            canvas.saveState()
                    .setStrokeColor(INK_PRIMARY)
                    .setLineWidth(borderW)
                    .rectangle(x, pdfY, width, height)
                    .stroke()
                    .restoreState();
        }

        List<BlockLine> lines = item.blockLines();
        if (lines != null && !lines.isEmpty()) {
            int limit = Math.min(lines.size(), 200);
            for (int i = 0; i < limit; i++) {
                BlockLine bl = lines.get(i);
                if (bl == null) {
                    continue;
                }
                float px1 = x + clamp(bl.x1(), 0f, width);
                float py1 = pdfY + height - clamp(bl.y1(), 0f, height);
                float px2 = x + clamp(bl.x2(), 0f, width);
                float py2 = pdfY + height - clamp(bl.y2(), 0f, height);
                float lw = clamp(bl.lineWidth() > 0f ? bl.lineWidth() : 0.75f, 0.25f, 3f);
                canvas.saveState()
                        .setStrokeColor(INK_PRIMARY)
                        .setLineWidth(lw)
                        .moveTo(px1, py1)
                        .lineTo(px2, py2)
                        .stroke()
                        .restoreState();
            }
        }

        List<BlockText> texts = item.blockTexts();
        if (texts != null) {
            int limit = Math.min(texts.size(), 200);
            for (int i = 0; i < limit; i++) {
                BlockText bt = texts.get(i);
                if (bt == null || bt.text() == null || bt.text().isBlank()) {
                    continue;
                }
                float tw = clamp(bt.width(), 4f, width);
                float th = clamp(bt.height(), 6f, height);
                float tx = clamp(bt.x(), 0f, Math.max(0f, width - tw));
                float ty = clamp(bt.y(), 0f, Math.max(0f, height - th));
                float tPdfY = pdfY + height - ty - th;
                float fSize = clamp(bt.fontSize(), 6f, 48f);
                TextAlign tAlign = bt.align() == null ? TextAlign.LEFT : bt.align();
                drawAlignedText(canvas, font, fSize, bt.bold(), INK_PRIMARY, x + tx, tPdfY, tw, th, bt.text().trim(),
                        tAlign);
            }
        }

        List<BlockField> fields = item.blockFields();
        if (fields != null) {
            int limit = Math.min(fields.size(), 60);
            for (int i = 0; i < limit; i++) {
                BlockField bf = fields.get(i);
                if (bf == null || bf.kind() == null || bf.kind() == ControlKind.TABLE_BLOCK) {
                    continue;
                }
                float fw = clamp(bf.width(), 8f, width);
                float fh = clamp(bf.height(), 8f, height);
                float fx = clamp(bf.x(), 0f, Math.max(0f, width - fw));
                float fy = clamp(bf.y(), 0f, Math.max(0f, height - fh));
                float fPdfY = pdfY + height - fy - fh;
                Rectangle rect = new Rectangle(x + fx, fPdfY, fw, fh);
                float fSize = clamp(finiteOr(bf.fontSize(), 10.5f), 6f, 48f);
                String fieldName = uniqueFieldName(bf.name(), bf.kind(), usedFieldNames, fieldSeq);
                ControlItem subItem = new ControlItem(
                        fieldName,
                        bf.label(),
                        bf.kind(),
                        x + fx,
                        fy,
                        fw,
                        fh,
                        bf.defaultValue(),
                        false,
                        false,
                        null,
                        fSize,
                        false,
                        TextAlign.LEFT,
                        LabelPosition.NONE,
                        null,
                        null,
                        null,
                        bf.placeholder(),
                        null,
                        null,
                        null,
                        null);
                switch (bf.kind()) {
                    case TEXT, TEXTAREA, DATE -> createTextField(document, form, page, font, subItem, fieldName, rect,
                            fSize, TextAlign.LEFT, true);
                    case CHECKBOX -> createCheckboxField(document, form, page, canvas, font, subItem, fieldName, rect,
                            fSize, true);
                    case RADIO -> createRadioField(document, form, page, canvas, font, subItem, fieldName, rect, fSize);
                    case SELECT -> createSelectField(document, form, page, font, subItem, fieldName, rect, fSize);
                    case SIGNATURE -> createSignatureField(document, form, page, canvas, font, subItem, fieldName, rect,
                            fSize);
                    default -> {
                    }
                }
            }
        }
    }

    private Rectangle applyLabelLayout(PdfCanvas canvas, PdfFont font, ControlItem item, float x, float pdfY,
            float width, float height, float pageHeight) {
        LabelPosition pos = item.labelPosition() == null ? LabelPosition.NONE : item.labelPosition();
        String labelText = item.label() == null ? "" : item.label().trim();
        if (pos == LabelPosition.NONE || labelText.isEmpty() || item.kind() == ControlKind.CHECKBOX) {
            return new Rectangle(x, pdfY, width, height);
        }
        float labelFontSize = 9.5f;
        if (pos == LabelPosition.TOP) {
            float labelHeight = Math.min(16f, height * 0.38f);
            float remaining = height - labelHeight;
            if (remaining >= 14f) {
                float labelBaselineY = pdfY + remaining + Math.max(2f, (labelHeight - labelFontSize) / 2f);
                drawTextLine(canvas, font, labelFontSize, false, INK_PRIMARY, x, labelBaselineY, labelText);
                return new Rectangle(x, pdfY, width, remaining);
            }
            float aboveY = Math.min(pageHeight - labelFontSize - 2f, pdfY + height + 3f);
            drawTextLine(canvas, font, labelFontSize, false, INK_PRIMARY, x, aboveY, labelText);
            return new Rectangle(x, pdfY, width, height);
        }
        // LEFT
        float requestedLabelW = item.labelWidth() != null && Float.isFinite(item.labelWidth())
                ? item.labelWidth()
                : Math.min(72f, width * 0.35f);
        float labelW = clamp(requestedLabelW, 24f, Math.max(24f, width - 24f));
        float controlW = Math.max(20f, width - labelW - 6f);
        float labelBaselineY = pdfY + Math.max(3f, (height - labelFontSize) / 2f + 1f);
        drawTextLine(canvas, font, labelFontSize, false, INK_PRIMARY, x, labelBaselineY, labelText);
        return new Rectangle(x + width - controlW, pdfY, controlW, height);
    }

    private void createTextField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfFont font, ControlItem item,
            String fieldName, Rectangle rect, float fontSize, TextAlign align) {
        createTextField(document, form, page, font, item, fieldName, rect, fontSize, align, false);
    }

    private void createTextField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfFont font, ControlItem item,
            String fieldName, Rectangle rect, float fontSize, TextAlign align, boolean transparentStyle) {
        TextFormFieldBuilder builder = new TextFormFieldBuilder(document, fieldName)
                .setWidgetRectangle(rect)
                .setPage(page)
                .setFont(font);
        PdfTextFormField field = item.kind() == ControlKind.TEXTAREA
                ? builder.createMultilineText()
                : builder.createText();
        field.setFontAndSize(font, fontSize);
        field.setRequired(item.required());
        field.setReadOnly(item.readOnly());
        if (item.maxLength() != null && item.maxLength() > 0 && item.maxLength() <= 4096) {
            field.setMaxLen(item.maxLength());
        }
        field.setJustification(toTextAlignment(align));
        if (!transparentStyle) {
            styleAnnotation(field.getFirstFormAnnotation());
        } else if (field.getFirstFormAnnotation() != null) {
            field.getFirstFormAnnotation().setBorderWidth(0f);
        }

        form.addField(field, page);
        String value = stringValue(item.defaultValue());
        if (!value.isEmpty() && canEncodeAllGlyphs(font, value)) {
            field.setValue(value, font, fontSize);
        }
    }

    private void createCheckboxField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas,
            PdfFont font, ControlItem item, String fieldName, Rectangle rect, float fontSize) {
        createCheckboxField(document, form, page, canvas, font, item, fieldName, rect, fontSize, false);
    }

    private void createCheckboxField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas,
            PdfFont font, ControlItem item, String fieldName, Rectangle rect, float fontSize, boolean tableBlockStyle) {
        float boxSize = tableBlockStyle
                ? clamp(Math.min(fontSize * 0.9f, Math.min(rect.getWidth(), rect.getHeight())), 8.5f, 12f)
                : clamp(Math.min(14f, Math.min(rect.getWidth(), rect.getHeight())), 10f, 18f);
        float boxY = rect.getY() + (rect.getHeight() - boxSize) / 2f;
        Rectangle boxRect = new Rectangle(rect.getX(), boxY, boxSize, boxSize);

        // 直接在页面内容流绘制实体方框，确保预览器与打印均可见
        canvas.saveState()
                .setStrokeColor(tableBlockStyle ? INK_PRIMARY : BORDER_GRAY)
                .setLineWidth(0.75f)
                .rectangle(boxRect)
                .stroke()
                .restoreState();

        PdfButtonFormField checkbox = new CheckBoxFormFieldBuilder(document, fieldName)
                .setWidgetRectangle(boxRect)
                .setPage(page)
                .setCheckType(CheckBoxType.CHECK)
                .createCheckBox();
        checkbox.setRequired(item.required());
        checkbox.setReadOnly(item.readOnly());
        PdfFormAnnotation annot = checkbox.getFirstFormAnnotation();
        if (!tableBlockStyle) {
            styleAnnotation(annot);
        } else if (annot != null) {
            annot.setBorderWidth(0f);
        }

        form.addField(checkbox, page);
        boolean checked = booleanValue(item.defaultValue());
        checkbox.setValue(checked ? "Yes" : "Off");
        if (annot != null) {
            annot.regenerateField();
        }

        String caption = firstNonBlank(item.placeholder(), item.label(), "");
        if (!caption.isEmpty() && rect.getWidth() > boxSize + 10f) {
            float textX = boxRect.getRight() + (tableBlockStyle ? 3.5f : 5f);
            float textY = rect.getY() + Math.max(2f, (rect.getHeight() - fontSize) / 2f + 1.5f);
            drawTextLine(canvas, font, Math.min(fontSize, 12f), false, INK_PRIMARY, textX, textY, caption);
        }
    }

    private void createRadioField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas,
            PdfFont font, ControlItem item, String fieldName, Rectangle rect, float fontSize) {
        List<Option> options = normalizeOptions(item.options());
        RadioFormFieldBuilder builder = new RadioFormFieldBuilder(document, fieldName).setPage(page);
        PdfButtonFormField group = builder.createRadioGroup();
        group.setRequired(item.required());
        group.setReadOnly(item.readOnly());

        boolean vertical = "vertical".equalsIgnoreCase(item.radioDirection());
        int count = options.size();
        float slotW = vertical ? rect.getWidth() : rect.getWidth() / count;
        float slotH = vertical ? rect.getHeight() / count : rect.getHeight();
        float btnSize = 12f;

        String defaultVal = stringValue(item.defaultValue());
        String matchedExport = null;
        Set<String> usedExports = new HashSet<>();

        for (int i = 0; i < count; i++) {
            Option option = options.get(i);
            String exportVal = safeExportName(option.value(), i + 1, usedExports);
            if (!defaultVal.isEmpty() && (defaultVal.equals(option.value()) || defaultVal.equals(option.label()))) {
                matchedExport = exportVal;
            }
            float slotX = vertical ? rect.getX() : rect.getX() + i * slotW;
            float slotY = vertical ? rect.getY() + rect.getHeight() - (i + 1) * slotH : rect.getY();
            float btnY = slotY + Math.max(0f, (slotH - btnSize) / 2f);
            Rectangle btnRect = new Rectangle(slotX, btnY, Math.min(btnSize, slotW), Math.min(btnSize, slotH));

            PdfFormAnnotation annot = builder.createRadioButton(exportVal, btnRect);
            styleAnnotation(annot);
            group.addKid(annot);

            String label = firstNonBlank(option.label(), option.value(), "选项 " + (i + 1));
            float textX = btnRect.getRight() + 4f;
            float textSize = Math.min(fontSize, 11f);
            float textY = slotY + Math.max(1f, (slotH - textSize) / 2f + 1f);
            if (textX < slotX + slotW - 4f) {
                drawTextLine(canvas, font, textSize, false, INK_PRIMARY, textX, textY, label);
            }
        }

        if (matchedExport != null) {
            group.setValue(matchedExport);
        }
        form.addField(group, page);
    }

    private void createSelectField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfFont font, ControlItem item,
            String fieldName, Rectangle rect, float fontSize) {
        List<Option> options = normalizeOptions(item.options());
        String[][] matrix = new String[options.size()][2];
        String defaultVal = stringValue(item.defaultValue());
        String matchedVal = null;

        for (int i = 0; i < options.size(); i++) {
            Option opt = options.get(i);
            String val = firstNonBlank(opt.value(), opt.label(), "opt_" + (i + 1));
            String label = firstNonBlank(opt.label(), opt.value(), val);
            matrix[i][0] = val;
            matrix[i][1] = label;
            if (!defaultVal.isEmpty() && (defaultVal.equals(val) || defaultVal.equals(label))) {
                matchedVal = val;
            }
        }

        PdfChoiceFormField choice = new ChoiceFormFieldBuilder(document, fieldName)
                .setWidgetRectangle(rect)
                .setPage(page)
                .setFont(font)
                .setOptions(matrix)
                .createComboBox();
        choice.setFontAndSize(font, fontSize);
        choice.setRequired(item.required());
        choice.setReadOnly(item.readOnly());
        styleAnnotation(choice.getFirstFormAnnotation());
        if (matchedVal != null) {
            choice.setListSelected(new String[] { matchedVal });
        }
        form.addField(choice, page);
    }

    private void createSignatureField(PdfDocument document, PdfAcroForm form, PdfPage page, PdfCanvas canvas,
            PdfFont font, ControlItem item, String fieldName, Rectangle rect, float fontSize) {
        canvas.saveState()
                .setFillColor(SIGN_BG)
                .setStrokeColor(SIGN_BORDER)
                .setLineWidth(0.9f)
                .setLineDash(4f, 3f, 0f)
                .rectangle(rect)
                .fillStroke()
                .restoreState();

        String hint = firstNonBlank(item.placeholder(), item.label(), "签章域");
        float hintSize = Math.min(fontSize, 10.5f);
        drawAlignedText(canvas, font, hintSize, false, INK_MUTED, rect.getX(), rect.getY(), rect.getWidth(),
                rect.getHeight(), hint, TextAlign.CENTER);

        PdfSignatureFormField sig = new SignatureFormFieldBuilder(document, fieldName)
                .setWidgetRectangle(rect)
                .setPage(page)
                .createSignature();
        sig.setRequired(item.required());
        sig.setReadOnly(item.readOnly());
        form.addField(sig, page);
    }

    private static void styleAnnotation(PdfFormAnnotation annot) {
        if (annot == null) {
            return;
        }
        annot.setBorderColor(BORDER_GRAY);
        annot.setBackgroundColor(FIELD_BG);
        annot.setBorderWidth(0.75f);
    }

    private static void drawAlignedText(PdfCanvas canvas, PdfFont font, float fontSize, boolean bold, Color color,
            float x, float pdfY, float width, float height, String text, TextAlign align) {
        if (text.isEmpty() || !canEncodeAllGlyphs(font, text)) {
            return;
        }
        float textWidth = font.getWidth(text, fontSize);
        float drawX = switch (align) {
            case CENTER -> x + Math.max(0f, (width - textWidth) / 2f);
            case RIGHT -> x + Math.max(0f, width - textWidth - 2f);
            case LEFT -> x + 1f;
        };
        float drawY = pdfY + Math.max(2f, (height - fontSize) / 2f + fontSize * 0.15f);
        drawTextLine(canvas, font, fontSize, bold, color, drawX, drawY, text);
    }

    private static void drawTextLine(PdfCanvas canvas, PdfFont font, float fontSize, boolean bold, Color color,
            float x, float baselineY, String text) {
        if (text.isEmpty() || !canEncodeAllGlyphs(font, text)) {
            return;
        }
        canvas.saveState();
        canvas.beginText();
        canvas.setFontAndSize(font, fontSize);
        canvas.setFillColor(color);
        if (bold) {
            canvas.setStrokeColor(color);
            canvas.setLineWidth(Math.max(0.25f, fontSize * 0.03f));
            canvas.setTextRenderingMode(PdfCanvasConstants.TextRenderingMode.FILL_STROKE);
        }
        canvas.moveText(x, baselineY);
        canvas.showText(text);
        canvas.endText();
        canvas.restoreState();
    }

    private PdfFont resolveFont() {
        if (fontPath != null && !fontPath.isBlank()) {
            try {
                return PdfFontFactory.createFont(fontPath, PdfEncodings.IDENTITY_H,
                        PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
            } catch (IOException | RuntimeException e) {
                log.warn("composer_font custom_font_unavailable fallback=STSong-Light type={}",
                        e.getClass().getSimpleName());
            }
        }
        try {
            return PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
        } catch (IOException | RuntimeException e) {
            log.warn("composer_font asian_font_unavailable fallback=HELVETICA type={}",
                    e.getClass().getSimpleName());
            try {
                return PdfFontFactory.createFont(StandardFonts.HELVETICA);
            } catch (IOException ex) {
                throw new IllegalStateException("Unable to load fallback Helvetica font", ex);
            }
        }
    }

    private static boolean canEncodeAllGlyphs(PdfFont font, String text) {
        return text.codePoints().allMatch(cp -> cp == '\n' || cp == '\r' || cp == ' ' || font.containsGlyph(cp));
    }

    private static void validate(ComposeRequest request) {
        if (request == null || request.pages() == null || request.pages().isEmpty()) {
            throw ApiProblem.badRequest("Provide at least one page to compose PDF.");
        }
        if (request.pages().size() > MAX_PAGES) {
            throw ApiProblem.badRequest("Composed PDF supports at most " + MAX_PAGES + " pages.");
        }
        int total = 0;
        for (PageSpec page : request.pages()) {
            if (page == null || !Float.isFinite(page.width()) || !Float.isFinite(page.height())
                    || page.width() < MIN_PAGE_DIMENSION || page.width() > MAX_PAGE_DIMENSION
                    || page.height() < MIN_PAGE_DIMENSION || page.height() > MAX_PAGE_DIMENSION) {
                throw ApiProblem.badRequest("Each page dimension must be between 100 and 2000 pt.");
            }
            if (page.items() != null) {
                for (ControlItem item : page.items()) {
                    if (item == null) {
                        continue;
                    }
                    total += 1;
                    if (item.kind() == ControlKind.TABLE_BLOCK && item.blockFields() != null) {
                        total += item.blockFields().size();
                    }
                }
                if (total > MAX_CONTROLS) {
                    throw ApiProblem.badRequest("Composed PDF supports at most " + MAX_CONTROLS + " controls.");
                }
            }
        }
    }

    private static String uniqueFieldName(String raw, ControlKind kind, Set<String> used, int[] seq) {
        seq[0] += 1;
        String cleaned = raw == null ? "" : raw.trim().replaceAll("[\\r\\n\\t]+", "_");
        if (cleaned.isEmpty()) {
            cleaned = kind.name().toLowerCase() + "_" + seq[0];
        }
        if (cleaned.length() > 120) {
            cleaned = cleaned.substring(0, 120);
        }
        String candidate = cleaned;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = cleaned + "_" + suffix;
            suffix += 1;
        }
        return candidate;
    }

    private static String safeExportName(String raw, int index, Set<String> used) {
        String base = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9_.-]", "");
        if (base.isEmpty()) {
            base = "opt_" + index;
        }
        String candidate = base;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = base + "_" + suffix;
            suffix += 1;
        }
        return candidate;
    }

    private static List<Option> normalizeOptions(List<Option> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of(new Option("opt_1", "选项一"), new Option("opt_2", "选项二"));
        }
        List<Option> list = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size() && list.size() < 50; i++) {
            Option opt = raw.get(i);
            if (opt == null) {
                continue;
            }
            String label = firstNonBlank(opt.label(), opt.value(), "选项 " + (i + 1));
            String value = firstNonBlank(opt.value(), label, "opt_" + (i + 1));
            list.add(new Option(value, label));
        }
        return list.isEmpty()
                ? List.of(new Option("opt_1", "选项一"), new Option("opt_2", "选项二"))
                : list;
    }

    private static TextAlignment toTextAlignment(TextAlign align) {
        return switch (align) {
            case CENTER -> TextAlignment.CENTER;
            case RIGHT -> TextAlignment.RIGHT;
            case LEFT -> TextAlignment.LEFT;
        };
    }

    private static String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) {
            return "composed-form.pdf";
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
            return "composed-form.pdf";
        }
        return result.toLowerCase().endsWith(".pdf") ? result : result + ".pdf";
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return "true".equalsIgnoreCase(s) || "yes".equalsIgnoreCase(s) || "1".equals(s);
        }
        return false;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static float finiteOr(Float value, float fallback) {
        return value != null && Float.isFinite(value) ? value : fallback;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    @FunctionalInterface
    public interface StreamSupplier {
        InputStream open() throws IOException;
    }

    @FunctionalInterface
    public interface ResultConsumer {
        void accept(ExportResult result) throws IOException;
    }

    public record ExportResult(String filename, String sha256, long byteLength, int pageCount,
            StreamSupplier content) {
    }
}
