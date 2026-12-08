package io.github.aimailabs.zpdf.pdf;

import java.util.ArrayList;
import java.util.List;

/**
 * 轻量 PDF 内容流词法分析器：只做 token 切分与精确字节区间定位，不解释语义。
 *
 * <p>内容流编辑必须能按原始字节区间原位重写，因此不使用 iText 的 PdfTokenizer
 * （它按行缓冲，位置与 token 边界不一致）。此处仅覆盖内容流需要的子集：
 * 数字、名字、字面量/十六进制字符串、数组与字典括号、操作符、注释。
 */
final class PdfContentLexer {
    enum Kind {
        NUMBER, NAME, STRING, HEX_STRING, ARRAY_START, ARRAY_END, DICT_START, DICT_END, OPERATOR
    }

    record Token(Kind kind, int start, int end, String text) {
        boolean isString() {
            return kind == Kind.STRING || kind == Kind.HEX_STRING;
        }
    }

    private final byte[] data;
    private int position;

    PdfContentLexer(byte[] data) {
        this.data = data;
    }

    List<Token> tokens() {
        List<Token> result = new ArrayList<>();
        Token token;
        while ((token = next()) != null) {
            result.add(token);
        }
        return result;
    }

    private Token next() {
        skipWhitespaceAndComments();
        if (position >= data.length) {
            return null;
        }
        int start = position;
        int current = data[position] & 0xFF;
        switch (current) {
            case '(' -> {
                scanLiteralString();
                return new Token(Kind.STRING, start, position, null);
            }
            case '<' -> {
                if (peek(1) == '<') {
                    position += 2;
                    return new Token(Kind.DICT_START, start, position, null);
                }
                scanHexString();
                return new Token(Kind.HEX_STRING, start, position, null);
            }
            case '>' -> {
                position += peek(1) == '>' ? 2 : 1;
                return new Token(Kind.DICT_END, start, position, null);
            }
            case '[' -> {
                position++;
                return new Token(Kind.ARRAY_START, start, position, null);
            }
            case ']' -> {
                position++;
                return new Token(Kind.ARRAY_END, start, position, null);
            }
            case '/' -> {
                position++;
                while (position < data.length && !isDelimiter(data[position]) && !isWhitespace(data[position])) {
                    position++;
                }
                return new Token(Kind.NAME, start, position, new String(data, start + 1, position - start - 1,
                        java.nio.charset.StandardCharsets.ISO_8859_1));
            }
            case ')', '{', '}', '%' -> {
                // 不配对的定界符：跳过单个字节，避免死循环。
                position++;
                return next();
            }
            default -> {
                while (position < data.length && !isDelimiter(data[position]) && !isWhitespace(data[position])) {
                    position++;
                }
                if (position == start) {
                    position++;
                    return next();
                }
                String text = new String(data, start, position - start, java.nio.charset.StandardCharsets.ISO_8859_1);
                return new Token(isNumber(text) ? Kind.NUMBER : Kind.OPERATOR, start, position, text);
            }
        }
    }

    private int peek(int offset) {
        int index = position + offset;
        return index < data.length ? data[index] & 0xFF : -1;
    }

    private void skipWhitespaceAndComments() {
        while (position < data.length) {
            int current = data[position] & 0xFF;
            if (isWhitespace((byte) current)) {
                position++;
                continue;
            }
            if (current == '%') {
                while (position < data.length && data[position] != '\n' && data[position] != '\r') {
                    position++;
                }
                continue;
            }
            return;
        }
    }

    private void scanLiteralString() {
        int depth = 0;
        while (position < data.length) {
            int current = data[position++] & 0xFF;
            if (current == '\\') {
                position++;
                continue;
            }
            if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
                if (depth == 0) {
                    return;
                }
            }
        }
    }

    private void scanHexString() {
        position++;
        while (position < data.length && data[position] != '>') {
            position++;
        }
        if (position < data.length) {
            position++;
        }
    }

    private static boolean isNumber(String text) {
        int length = text.length();
        if (length == 0) {
            return false;
        }
        boolean seenDigit = false;
        boolean seenDot = false;
        for (int index = 0; index < length; index++) {
            char value = text.charAt(index);
            if (value >= '0' && value <= '9') {
                seenDigit = true;
            } else if (value == '.' && !seenDot) {
                seenDot = true;
            } else if ((value == '+' || value == '-') && index == 0) {
                continue;
            } else {
                return false;
            }
        }
        return seenDigit;
    }

    private static boolean isWhitespace(byte value) {
        int current = value & 0xFF;
        return current == 0x00 || current == 0x09 || current == 0x0A || current == 0x0C || current == 0x0D
                || current == 0x20;
    }

    private static boolean isDelimiter(byte value) {
        int current = value & 0xFF;
        return current == '(' || current == ')' || current == '<' || current == '>' || current == '['
                || current == ']' || current == '{' || current == '}' || current == '/' || current == '%';
    }
}
