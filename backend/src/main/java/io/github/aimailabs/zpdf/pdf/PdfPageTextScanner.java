package io.github.aimailabs.zpdf.pdf;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.itextpdf.io.source.PdfTokenizer;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfResources;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;

/**
 * 扫描页面内容流及单引用 Form XObject 中的文本绘制指令，追踪文本矩阵得到每条指令的基线起点与字号，
 * 并给出可原位替换的字节区间。
 *
 * <p>内联图像（BI..ID..EI）会在词法分析阶段安全跳过。若同一个 Form XObject 在本页内被调用超过一次，
 * 其内部指令将被排除（避免误擦同页其他实例），由调用方自动回退为白底覆盖。
 */
final class PdfPageTextScanner {
    private static final int MAX_FORM_DEPTH = 6;

    /** 单个待替换的字节区间。 */
    record Replacement(int start, int end, byte[] bytes) {
    }

    /** 所属 Form XObject 节点（null 表示位于页面顶层内容流）。 */
    record FormTarget(FormTarget parent, String xobjectName, PdfStream stream, byte[] rawBytes, int depth) {
    }

    /** 图形状态快照，用于 q/Q 成对压栈与恢复。 */
    private record GraphicsState(
            float[] ctm,
            float[] fillColor,
            ColorSpaceKind fillColorSpace,
            String fontName,
            PdfFont font,
            float fontSize,
            float characterSpacing,
            float wordSpacing,
            float horizontalScale,
            float leading,
            float[] textMatrix,
            float[] lineMatrix,
            boolean tracking) {
    }

    private enum ColorSpaceKind {
        GRAY, RGB, CMYK
    }

    private static final class IdentityKey {
        private final PdfStream stream;

        IdentityKey(PdfStream stream) {
            this.stream = stream;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof IdentityKey key && key.stream == stream;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(stream);
        }
    }

    /**
     * 一条文本绘制指令：基线起点与终点（用户空间）、旋转角度（度）、字体资源名、字号、填充色（RGB），
     * 所属 Form XObject 目标以及使其失效的替换点。
     */
    record TextCommand(float x, float y, float endX, float endY, float rotation, String text, String fontName,
            float fontSize, float[] fillColor, FormTarget formTarget, List<Replacement> replacements) {
    }

    record Scan(List<TextCommand> commands, boolean supported) {
    }

    private final List<TextCommand> commands = new ArrayList<>();
    private final Map<Object, Integer> doCounts = new HashMap<>();
    private final Set<Object> failedFormKeys = new HashSet<>();

    private float[] ctm = { 1, 0, 0, 1, 0, 0 };
    private float[] fillColor = { 0, 0, 0 };
    private ColorSpaceKind fillColorSpace = ColorSpaceKind.GRAY;
    private final List<GraphicsState> stateStack = new ArrayList<>();
    private float[] textMatrix = { 1, 0, 0, 1, 0, 0 };
    private float[] lineMatrix = { 1, 0, 0, 1, 0, 0 };
    private float fontSize = 0;
    private float characterSpacing = 0;
    private float wordSpacing = 0;
    private float horizontalScale = 100;
    private float leading = 0;
    private String fontName;
    private PdfFont font;
    private boolean tracking = false;

    private PdfPageTextScanner() {
    }

    /** 内容流含不可安全重写的构造时返回 supported=false，由调用方整页回退覆盖。 */
    static Scan scan(PdfPage page, byte[] raw) {
        if (raw == null || raw.length == 0) {
            return new Scan(List.of(), true);
        }
        var scanner = new PdfPageTextScanner();
        if (!scanner.scanStream(raw, page.getResources(), null, new LinkedHashMap<>(), new HashSet<>())) {
            return new Scan(List.of(), false);
        }
        List<TextCommand> filtered = new ArrayList<>(scanner.commands.size());
        for (TextCommand cmd : scanner.commands) {
            if (!scanner.isExcludedFormTarget(cmd.formTarget())) {
                filtered.add(cmd);
            }
        }
        return new Scan(List.copyOf(filtered), true);
    }

    private boolean isExcludedFormTarget(FormTarget target) {
        for (FormTarget current = target; current != null; current = current.parent()) {
            Object key = streamKey(current.stream());
            if (doCounts.getOrDefault(key, 0) > 1 || failedFormKeys.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static Object streamKey(PdfStream stream) {
        var ref = stream.getIndirectReference();
        return ref != null ? ref : new IdentityKey(stream);
    }

    private boolean scanStream(
            byte[] streamBytes,
            PdfResources currentResources,
            FormTarget currentForm,
            Map<String, PdfFont> localFonts,
            Set<Object> activeForms) {
        var lexer = new PdfContentLexer(streamBytes);
        List<PdfContentLexer.Token> tokens = lexer.tokens();
        if (lexer.hasMalformedInlineImage()) {
            return false;
        }
        List<PdfContentLexer.Token> operands = new ArrayList<>();
        for (PdfContentLexer.Token token : tokens) {
            if (token.kind() != PdfContentLexer.Kind.OPERATOR) {
                operands.add(token);
                continue;
            }
            handleOperator(token.text(), operands, token, streamBytes, currentResources, currentForm, localFonts,
                    activeForms);
            operands.clear();
        }
        return true;
    }

    private void pushState() {
        stateStack.add(new GraphicsState(
                ctm.clone(),
                fillColor.clone(),
                fillColorSpace,
                fontName,
                font,
                fontSize,
                characterSpacing,
                wordSpacing,
                horizontalScale,
                leading,
                textMatrix.clone(),
                lineMatrix.clone(),
                tracking));
    }

    private void popState() {
        if (stateStack.isEmpty()) {
            return;
        }
        GraphicsState saved = stateStack.removeLast();
        ctm = saved.ctm();
        fillColor = saved.fillColor();
        fillColorSpace = saved.fillColorSpace();
        fontName = saved.fontName();
        font = saved.font();
        fontSize = saved.fontSize();
        characterSpacing = saved.characterSpacing();
        wordSpacing = saved.wordSpacing();
        horizontalScale = saved.horizontalScale();
        leading = saved.leading();
        textMatrix = saved.textMatrix();
        lineMatrix = saved.lineMatrix();
        tracking = saved.tracking();
    }

    private void handleOperator(
            String operator,
            List<PdfContentLexer.Token> operands,
            PdfContentLexer.Token keyword,
            byte[] streamBytes,
            PdfResources currentResources,
            FormTarget currentForm,
            Map<String, PdfFont> localFonts,
            Set<Object> activeForms) {
        switch (operator) {
            case "q" -> pushState();
            case "Q" -> popState();
            case "g" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    fillColorSpace = ColorSpaceKind.GRAY;
                    fillColor = new float[] { values[0], values[0], values[0] };
                }
            }
            case "rg" -> {
                float[] values = numbers(operands, 3);
                if (values != null) {
                    fillColorSpace = ColorSpaceKind.RGB;
                    fillColor = values.clone();
                }
            }
            case "k" -> {
                float[] values = numbers(operands, 4);
                if (values != null) {
                    fillColorSpace = ColorSpaceKind.CMYK;
                    fillColor = cmykToRgb(values);
                }
            }
            case "cs" -> {
                String name = firstName(operands);
                if (name != null) {
                    fillColorSpace = resolveColorSpace(currentResources, name);
                }
            }
            case "sc", "scn" -> {
                float[] values = allNumbers(operands);
                if (values != null && values.length > 0) {
                    if (values.length == 1) {
                        fillColor = new float[] { values[0], values[0], values[0] };
                    } else if (values.length == 3) {
                        fillColor = values.clone();
                    } else if (values.length >= 4) {
                        fillColor = cmykToRgb(values);
                    }
                }
            }
            case "cm" -> {
                float[] values = numbers(operands, 6);
                if (values != null) {
                    ctm = multiply(values, ctm);
                }
            }
            case "BT" -> {
                textMatrix = new float[] { 1, 0, 0, 1, 0, 0 };
                lineMatrix = textMatrix.clone();
                tracking = true;
            }
            case "ET" -> tracking = false;
            case "Tf" -> {
                float[] size = numbers(operands, 1);
                if (size != null) {
                    fontSize = size[0];
                }
                String name = firstName(operands);
                if (name != null && (!name.equals(fontName) || !localFonts.containsKey(name))) {
                    fontName = name;
                    font = resolveFont(currentResources, localFonts, name);
                }
            }
            case "Tm" -> {
                float[] values = numbers(operands, 6);
                if (values != null) {
                    textMatrix = values.clone();
                    lineMatrix = values.clone();
                }
            }
            case "Td", "TD" -> {
                float[] values = numbers(operands, 2);
                if (values != null) {
                    if ("TD".equals(operator)) {
                        leading = -values[1];
                    }
                    lineMatrix = multiply(new float[] { 1, 0, 0, 1, values[0], values[1] }, lineMatrix);
                    textMatrix = lineMatrix.clone();
                }
            }
            case "T*" -> nextLine();
            case "TL" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    leading = values[0];
                }
            }
            case "Tc" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    characterSpacing = values[0];
                }
            }
            case "Tw" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    wordSpacing = values[0];
                }
            }
            case "Tz" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    horizontalScale = values[0];
                }
            }
            case "Do" -> handleDo(operands, currentResources, currentForm, localFonts, activeForms);
            case "Ts", "Tr" -> {
                // 文本抬升与渲染模式不影响基线起点。
            }
            case "Tj", "TJ", "'", "\"" -> {
                if (operands.isEmpty()) return;
                String prefix = "";
                if ("\"".equals(operator)) {
                    float[] values = numbers(operands, 2);
                    if (values == null) return;
                    wordSpacing = values[0];
                    characterSpacing = values[1];
                    prefix = operands.get(0).text() + " Tw " + operands.get(1).text() + " Tc ";
                }
                if ("'".equals(operator) || "\"".equals(operator)) {
                    nextLine();
                    prefix += "T* ";
                }
                scanText(operands, keyword, prefix, streamBytes, currentForm);
            }
            default -> {
                // 其余操作符不影响文本定位。
            }
        }
    }

    private void handleDo(
            List<PdfContentLexer.Token> operands,
            PdfResources currentResources,
            FormTarget currentForm,
            Map<String, PdfFont> localFonts,
            Set<Object> activeForms) {
        if (currentResources == null) {
            return;
        }
        String name = firstName(operands);
        if (name == null) {
            return;
        }
        PdfObject xo;
        try {
            xo = currentResources.getResourceObject(PdfName.XObject, new PdfName(name));
        } catch (RuntimeException e) {
            return;
        }
        if (!(xo instanceof PdfStream xStream) || !PdfName.Form.equals(xStream.getAsName(PdfName.Subtype))) {
            return;
        }
        Object key = streamKey(xStream);
        doCounts.merge(key, 1, Integer::sum);

        int nextDepth = (currentForm == null ? 0 : currentForm.depth()) + 1;
        if (nextDepth > MAX_FORM_DEPTH || activeForms.contains(key)) {
            return;
        }
        byte[] formBytes;
        try {
            formBytes = xStream.getBytes();
        } catch (RuntimeException e) {
            failedFormKeys.add(key);
            return;
        }
        if (formBytes == null || formBytes.length == 0) {
            return;
        }

        PdfDictionary resDict = xStream.getAsDictionary(PdfName.Resources);
        PdfResources formResources = resDict != null ? new PdfResources(resDict) : currentResources;
        Map<String, PdfFont> nextFonts = resDict != null ? new LinkedHashMap<>() : localFonts;
        float[] formMatrix = readMatrix(xStream.getAsArray(PdfName.Matrix));

        pushState();
        activeForms.add(key);
        try {
            ctm = multiply(formMatrix, ctm);
            textMatrix = new float[] { 1, 0, 0, 1, 0, 0 };
            lineMatrix = textMatrix.clone();
            tracking = false;
            if (resDict != null) {
                fontName = null;
                font = null;
            }
            var childTarget = new FormTarget(currentForm, name, xStream, formBytes, nextDepth);
            if (!scanStream(formBytes, formResources, childTarget, nextFonts, activeForms)) {
                failedFormKeys.add(key);
            }
        } finally {
            activeForms.remove(key);
            popState();
        }
    }

    private static float[] readMatrix(PdfArray matrix) {
        if (matrix == null || matrix.size() != 6) {
            return new float[] { 1, 0, 0, 1, 0, 0 };
        }
        float[] values = new float[6];
        for (int index = 0; index < 6; index++) {
            var num = matrix.getAsNumber(index);
            if (num == null || !Float.isFinite(num.floatValue())) {
                return new float[] { 1, 0, 0, 1, 0, 0 };
            }
            values[index] = num.floatValue();
        }
        return values;
    }

    private void scanText(
            List<PdfContentLexer.Token> operands,
            PdfContentLexer.Token keyword,
            String prefix,
            byte[] streamBytes,
            FormTarget currentForm) {
        if (!tracking || font == null || fontSize == 0) return;
        var text = new StringBuilder();
        double units = 0;
        for (var token : operands) {
            if (token.kind() == PdfContentLexer.Kind.NUMBER && "TJ".equals(keyword.text())) {
                units -= number(token);
            } else if (token.isString()) {
                byte[] content = Arrays.copyOfRange(streamBytes, token.start() + 1, token.end() - 1);
                var string = new PdfString(PdfTokenizer.decodeStringContent(content,
                        token.kind() == PdfContentLexer.Kind.HEX_STRING));
                String decoded = font.decode(string);
                text.append(decoded);
                long spaces = decoded.chars().filter(c -> c == ' ').count();
                units += font.getContentWidth(string)
                        + (characterSpacing * font.decodeIntoGlyphLine(string).size() + wordSpacing * spaces)
                                * 1000d / fontSize;
            }
        }
        if (!Double.isFinite(units)) return;
        float[] origin = multiply(textMatrix, ctm);
        advance((float) (units * fontSize * horizontalScale / 100000d));
        float[] end = multiply(textMatrix, ctm);
        if (text.isEmpty() || Math.hypot(end[4] - origin[4], end[5] - origin[5]) <= 0.01f) return;

        // A numeric TJ advances the text matrix without drawing, so following runs stay put.
        String shift = BigDecimal.valueOf(-units).stripTrailingZeros().toPlainString();
        var replacement = new Replacement(operands.getFirst().start(), keyword.end(),
                bytes(prefix + "[" + shift + "] TJ"));
        float scaleY = (float) Math.hypot(origin[2], origin[3]);
        float scaleX = (float) Math.hypot(origin[0], origin[1]);
        float scale = scaleY >= 1e-3f ? scaleY : (scaleX >= 1e-3f ? scaleX : 1f);
        float resolved = Math.abs(fontSize) * scale;
        float rotation = (float) Math.toDegrees(Math.atan2(origin[1], origin[0]));
        if (Math.abs(rotation) < 0.5f) {
            rotation = 0f;
        }
        commands.add(new TextCommand(origin[4], origin[5], end[4], end[5], rotation, text.toString(), fontName,
                resolved, fillColor.clone(), currentForm, List.of(replacement)));
    }

    private static float[] cmykToRgb(float[] cmyk) {
        float black = cmyk[3];
        return new float[] {
                (1 - cmyk[0]) * (1 - black),
                (1 - cmyk[1]) * (1 - black),
                (1 - cmyk[2]) * (1 - black)
        };
    }

    private void nextLine() {
        lineMatrix = multiply(new float[] { 1, 0, 0, 1, 0, -leading }, lineMatrix);
        textMatrix = lineMatrix.clone();
    }

    private void advance(float amount) {
        textMatrix = multiply(new float[] { 1, 0, 0, 1, amount, 0 }, textMatrix);
    }

    private static PdfFont resolveFont(PdfResources currentResources, Map<String, PdfFont> localFonts, String name) {
        return localFonts.computeIfAbsent(name, key -> {
            if (currentResources == null) {
                return null;
            }
            try {
                PdfObject resource = currentResources.getResourceObject(PdfName.Font, new PdfName(key));
                PdfDictionary dictionary = resource instanceof PdfDictionary dict ? dict : null;
                return dictionary == null ? null : PdfFontFactory.createFont(dictionary);
            } catch (RuntimeException e) {
                return null;
            }
        });
    }

    private static String firstName(List<PdfContentLexer.Token> operands) {
        for (PdfContentLexer.Token operand : operands) {
            if (operand.kind() == PdfContentLexer.Kind.NAME) {
                return operand.text();
            }
        }
        return null;
    }

    private static ColorSpaceKind resolveColorSpace(PdfResources currentResources, String name) {
        return switch (name) {
            case "DeviceGray", "CalGray" -> ColorSpaceKind.GRAY;
            case "DeviceRGB", "CalRGB" -> ColorSpaceKind.RGB;
            case "DeviceCMYK" -> ColorSpaceKind.CMYK;
            default -> {
                if (currentResources != null) {
                    try {
                        PdfObject csObj = currentResources.getResourceObject(PdfName.ColorSpace, new PdfName(name));
                        if (csObj instanceof PdfArray array && array.size() >= 2) {
                            PdfName csType = array.getAsName(0);
                            if (PdfName.ICCBased.equals(csType)) {
                                var stream = array.getAsStream(1);
                                var n = stream == null ? null : stream.getAsNumber(PdfName.N);
                                if (n != null) {
                                    int comps = n.intValue();
                                    if (comps == 1) yield ColorSpaceKind.GRAY;
                                    if (comps == 4) yield ColorSpaceKind.CMYK;
                                }
                            } else if (PdfName.CalGray.equals(csType)) {
                                yield ColorSpaceKind.GRAY;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Ignore malformed colorspace resource and fall back to RGB.
                    }
                }
                yield ColorSpaceKind.RGB;
            }
        };
    }

    private static float[] allNumbers(List<PdfContentLexer.Token> operands) {
        int count = 0;
        for (PdfContentLexer.Token operand : operands) {
            if (operand.kind() == PdfContentLexer.Kind.NUMBER) {
                count++;
            }
        }
        if (count == 0) {
            return null;
        }
        float[] values = new float[count];
        int index = 0;
        for (PdfContentLexer.Token operand : operands) {
            if (operand.kind() == PdfContentLexer.Kind.NUMBER) {
                values[index++] = number(operand);
            }
        }
        return values;
    }

    private static float[] numbers(List<PdfContentLexer.Token> operands, int count) {
        float[] values = new float[count];
        int found = 0;
        for (PdfContentLexer.Token operand : operands) {
            if (operand.kind() != PdfContentLexer.Kind.NUMBER) {
                continue;
            }
            if (found == count) {
                return null;
            }
            values[found++] = number(operand);
        }
        return found == count ? values : null;
    }

    private static float number(PdfContentLexer.Token token) {
        try {
            return Float.parseFloat(token.text());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** m1 × m2（作用于同一坐标点）。 */
    private static float[] multiply(float[] m1, float[] m2) {
        return new float[] {
                m1[0] * m2[0] + m1[1] * m2[2],
                m1[0] * m2[1] + m1[1] * m2[3],
                m1[2] * m2[0] + m1[3] * m2[2],
                m1[2] * m2[1] + m1[3] * m2[3],
                m1[4] * m2[0] + m1[5] * m2[2] + m2[4],
                m1[4] * m2[1] + m1[5] * m2[3] + m2[5]
        };
    }

    private static byte[] bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }
}
