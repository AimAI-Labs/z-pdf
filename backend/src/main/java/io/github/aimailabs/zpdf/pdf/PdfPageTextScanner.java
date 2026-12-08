package io.github.aimailabs.zpdf.pdf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    record TextCommand(float x, float y, String fontName, float fontSize, float[] fillColor,
            List<Replacement> replacements) {
    }

    record Scan(List<TextCommand> commands, boolean supported) {
    }

    private static final byte[] EMPTY_STRING = bytes("()");
    private static final byte[] EMPTY_ARRAY = bytes("[]");
    private static final byte[] NEXT_LINE = bytes("T*");

    private final PdfPage page;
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
        this.page = page;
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
            case "Tj" -> {
                PdfContentLexer.Token text = lastString(operands);
                if (text == null) {
                    return;
                }
                addCommand(new Replacement(text.start(), text.end(), EMPTY_STRING));
                advance(stringAdvance(text));
            }
            case "TJ" -> {
                PdfContentLexer.Token arrayStart = operands.getFirst();
                PdfContentLexer.Token arrayEnd = operands.getLast();
                if (arrayStart.kind() != PdfContentLexer.Kind.ARRAY_START
                        || arrayEnd.kind() != PdfContentLexer.Kind.ARRAY_END) {
                    return;
                }
                float advance = 0;
                for (int index = 1; index < operands.size() - 1; index++) {
                    PdfContentLexer.Token element = operands.get(index);
                    if (element.isString()) {
                        advance += stringAdvance(element);
                    } else if (element.kind() == PdfContentLexer.Kind.NUMBER) {
                        advance -= number(element) / 1000f * fontSize * horizontalScale / 100f;
                    }
                }
                // 整个数组替换为空数组，连同内部字符串一次性失效。
                addCommand(new Replacement(arrayStart.start(), arrayEnd.end(), EMPTY_ARRAY));
                advance(advance);
            }
            case "'" -> {
                PdfContentLexer.Token text = lastString(operands);
                if (text == null) {
                    return;
                }
                nextLine();
                // T* 不带操作数，必须连操作数字符串一起替换，否则留下非法语法。
                addCommand(new Replacement(text.start(), keyword.end(), NEXT_LINE));
                advance(stringAdvance(text));
            }
            case "\"" -> {
                PdfContentLexer.Token text = lastString(operands);
                if (text == null) {
                    return;
                }
                float[] values = numbers(operands, 2);
                if (values != null) {
                    wordSpacing = values[0];
                    characterSpacing = values[1];
                }
                nextLine();
                addCommand(new Replacement(operands.getFirst().start(), keyword.end(), NEXT_LINE));
                advance(stringAdvance(text));
            }
            default -> {
                // 其余操作符不影响文本定位。
            }
        }
    }

    private boolean tracking = false;

    private void addCommand(Replacement replacement) {
        addCommand(List.of(replacement));
    }

    private void addCommand(List<Replacement> replacements) {
        if (!tracking) {
            return;
        }
        float[] origin = multiply(textMatrix, ctm);
        float scale = (float) Math.hypot(textMatrix[0], textMatrix[1]);
        float resolved = fontSize <= 0 ? 0 : fontSize * (scale < 1e-3f ? 1 : scale);
        commands.add(new TextCommand(origin[4], origin[5], fontName, resolved, fillColor.clone(),
                List.copyOf(replacements)));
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

    private float stringAdvance(PdfContentLexer.Token token) {
        if (font == null || fontSize == 0) {
            return 0;
        }
        String value = literalText(token);
        if (value.isEmpty()) {
            return 0;
        }
        int width;
        try {
            width = font.getWidth(value);
        } catch (RuntimeException e) {
            width = 0;
        }
        float scaled = width / 1000f * fontSize + characterSpacing * value.length();
        return scaled * horizontalScale / 100f;
    }

    /** 取字符串 token 的原始内容（去掉定界符并反转义），用于估算前进宽度。 */
    private String literalText(PdfContentLexer.Token token) {
        if (token.kind() == PdfContentLexer.Kind.HEX_STRING) {
            return "";
        }
        int start = token.start() + 1;
        int end = Math.min(token.end() - 1, raw.length);
        if (end <= start) {
            return "";
        }
        StringBuilder text = new StringBuilder(end - start);
        for (int index = start; index < end; index++) {
            int current = raw[index] & 0xFF;
            if (current != '\\') {
                text.append((char) current);
                continue;
            }
            if (++index >= end) {
                break;
            }
            int escaped = raw[index] & 0xFF;
            switch (escaped) {
                case 'n' -> text.append('\n');
                case 'r' -> text.append('\r');
                case 't' -> text.append('\t');
                case 'b' -> text.append('\b');
                case 'f' -> text.append('\f');
                default -> {
                    if (escaped >= '0' && escaped <= '7') {
                        int value = 0;
                        int digits = 0;
                        while (digits < 3 && index < end && raw[index] >= '0' && raw[index] <= '7') {
                            value = value * 8 + (raw[index] - '0');
                            index++;
                            digits++;
                        }
                        index--;
                        text.append((char) (value & 0xFF));
                    } else {
                        text.append((char) escaped);
                    }
                }
            }
        }
        return text.toString();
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

    private static PdfContentLexer.Token lastString(List<PdfContentLexer.Token> operands) {
        for (int index = operands.size() - 1; index >= 0; index--) {
            if (operands.get(index).isString()) {
                return operands.get(index);
            }
        }
        return null;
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
