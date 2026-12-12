package io.github.aimailabs.zpdf.pdf;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.itextpdf.io.source.PdfTokenizer;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfResources;

/**
 * 扫描页面顶层内容流中的文本绘制指令，追踪文本矩阵得到每条指令的基线起点与字号，
 * 并给出可原位替换的字节区间。
 *
 * <p>只处理页面自身内容流，不递归 Form XObject：XObject 内部的绘制指令无法用顶层字节区间定位，
 * 对应文本块由调用方回退为矩形覆盖。遇到内联图像（BI）时同样判定为不支持。
 */
final class PdfPageTextScanner {
    /** 单个待替换的字节区间。 */
    record Replacement(int start, int end, byte[] bytes) {
    }

    /**
     * 一条文本绘制指令：基线起点（用户空间）、字体资源名、字号、填充色（RGB，未知为 null），
     * 以及使其失效的替换点。
     */
    record TextCommand(float x, float y, float endX, String text, String fontName, float fontSize, float[] fillColor,
            List<Replacement> replacements) {
    }

    record Scan(List<TextCommand> commands, boolean supported) {
    }

    private final PdfResources resources;
    private final byte[] raw;
    private final Map<String, PdfFont> fontCache = new LinkedHashMap<>();

    private final List<TextCommand> commands = new ArrayList<>();
    private float[] ctm = { 1, 0, 0, 1, 0, 0 };
    private final List<float[]> graphicsStack = new ArrayList<>();
    private float[] fillColor = { 0, 0, 0 };
    private final List<float[]> fillColorStack = new ArrayList<>();
    private float[] textMatrix = { 1, 0, 0, 1, 0, 0 };
    private float[] lineMatrix = { 1, 0, 0, 1, 0, 0 };
    private float fontSize = 0;
    private float characterSpacing = 0;
    private float wordSpacing = 0;
    private float horizontalScale = 100;
    private float leading = 0;
    private String fontName;
    private PdfFont font;

    private PdfPageTextScanner(PdfPage page, byte[] raw) {
        this.resources = page.getResources();
        this.raw = raw;
    }

    /** 内容流含不可安全重写的构造时返回 supported=false，由调用方整页回退覆盖。 */
    static Scan scan(PdfPage page, byte[] raw) {
        if (raw == null || raw.length == 0) {
            return new Scan(List.of(), true);
        }
        var scanner = new PdfPageTextScanner(page, raw);
        if (!scanner.run()) {
            return new Scan(List.of(), false);
        }
        return new Scan(List.copyOf(scanner.commands), true);
    }

    private boolean run() {
        List<PdfContentLexer.Token> tokens = new PdfContentLexer(raw).tokens();
        List<PdfContentLexer.Token> operands = new ArrayList<>();
        for (PdfContentLexer.Token token : tokens) {
            if (token.kind() != PdfContentLexer.Kind.OPERATOR) {
                operands.add(token);
                continue;
            }
            if ("BI".equals(token.text())) {
                // 内联图像数据不是可分词文本，继续扫描会错位，直接判定不支持。
                return false;
            }
            handleOperator(token.text(), operands, token);
            operands.clear();
        }
        return true;
    }

    private void handleOperator(String operator, List<PdfContentLexer.Token> operands, PdfContentLexer.Token keyword) {
        switch (operator) {
            case "q" -> {
                graphicsStack.add(ctm.clone());
                fillColorStack.add(fillColor.clone());
            }
            case "Q" -> {
                if (!graphicsStack.isEmpty()) {
                    ctm = graphicsStack.removeLast();
                }
                if (!fillColorStack.isEmpty()) {
                    fillColor = fillColorStack.removeLast();
                }
            }
            case "g" -> {
                float[] values = numbers(operands, 1);
                if (values != null) {
                    fillColor = new float[] { values[0], values[0], values[0] };
                }
            }
            case "rg" -> {
                float[] values = numbers(operands, 3);
                if (values != null) {
                    fillColor = values.clone();
                }
            }
            case "k" -> {
                float[] values = numbers(operands, 4);
                if (values != null) {
                    fillColor = cmykToRgb(values);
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
                if (name != null && !name.equals(fontName)) {
                    fontName = name;
                    font = resolveFont(name);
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
                scanText(operands, keyword, prefix);
            }
            default -> {
                // 其余操作符不影响文本定位。
            }
        }
    }

    private boolean tracking = false;

    private void scanText(List<PdfContentLexer.Token> operands, PdfContentLexer.Token keyword, String prefix) {
        if (!tracking || font == null || fontSize == 0) return;
        var text = new StringBuilder();
        double units = 0;
        for (var token : operands) {
            if (token.kind() == PdfContentLexer.Kind.NUMBER && "TJ".equals(keyword.text())) {
                units -= number(token);
            } else if (token.isString()) {
                byte[] content = Arrays.copyOfRange(raw, token.start() + 1, token.end() - 1);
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
        if (text.isEmpty() || Math.abs(end[5] - origin[5]) > 0.5f || end[4] < origin[4]) return;

        // A numeric TJ advances the text matrix without drawing, so following runs stay put.
        String shift = BigDecimal.valueOf(-units).stripTrailingZeros().toPlainString();
        var replacement = new Replacement(operands.getFirst().start(), keyword.end(),
                bytes(prefix + "[" + shift + "] TJ"));
        float scale = (float) Math.hypot(textMatrix[0], textMatrix[1]);
        float resolved = fontSize <= 0 ? 0 : fontSize * (scale < 1e-3f ? 1 : scale);
        commands.add(new TextCommand(origin[4], origin[5], end[4], text.toString(), fontName, resolved,
                fillColor.clone(), List.of(replacement)));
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

    private PdfFont resolveFont(String name) {
        return fontCache.computeIfAbsent(name, key -> {
            if (resources == null) {
                return null;
            }
            try {
                PdfObject resource = resources.getResourceObject(PdfName.Font, new PdfName(key));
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
