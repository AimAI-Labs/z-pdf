package io.github.aimailabs.zpdf.pdf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfBoolean;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfLiteral;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNull;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;

final class PdfStreamCommandFormatter {
    static final int MAX_EVENT_RAW_CHARS = 2048;
    static final int MAX_SIGNATURE_RAW_CHARS = 8192;
    private static final int MAX_OMISSION_NOTES = 12;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    record FormattedRaw(String text, List<String> omissions) {
        static final FormattedRaw EMPTY = new FormattedRaw(null, List.of());

        FormattedRaw {
            omissions = omissions == null || omissions.isEmpty() ? List.of() : List.copyOf(omissions);
        }
    }

    static final class OmissionCollector {
        private final Set<String> notes = new LinkedHashSet<>();
        private int overflowCount;

        void add(String note) {
            if (note == null || note.isBlank()) {
                return;
            }
            if (notes.contains(note)) {
                return;
            }
            if (notes.size() < MAX_OMISSION_NOTES) {
                notes.add(note);
            } else {
                overflowCount++;
            }
        }

        void addAll(List<String> items) {
            if (items == null) {
                return;
            }
            for (String item : items) {
                add(item);
            }
        }

        List<String> snapshot() {
            if (notes.isEmpty()) {
                return List.of();
            }
            if (overflowCount == 0) {
                return List.copyOf(notes);
            }
            List<String> out = new ArrayList<>(notes.size() + 1);
            out.addAll(notes);
            out.add("另有 " + overflowCount + " 处嵌套或超限内容已省略");
            return List.copyOf(out);
        }
    }

    static String formatContentBytes(byte[] raw, int length) {
        int count = Math.min(raw.length, Math.max(0, length));
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            int value = raw[i] & 0xFF;
            if (value == '\r' || value == '\n' || value == '\t' || (value >= 0x20 && value <= 0x7E)) {
                out.append((char) value);
            } else {
                out.append("\\x")
                        .append(HEX[(value >>> 4) & 0x0F])
                        .append(HEX[value & 0x0F]);
            }
        }
        return out.toString();
    }

    static FormattedRaw formatCommand(PdfLiteral operator, List<PdfObject> operands) {
        String op = operator.toString();
        if (operands == null || operands.isEmpty()) {
            return new FormattedRaw(op, List.of());
        }
        int end = operands.size();
        PdfObject last = operands.get(end - 1);
        if (last == operator || (last instanceof PdfLiteral lit && op.equals(lit.toString()))) {
            end--;
        }
        if (end <= 0) {
            return new FormattedRaw(op, List.of());
        }
        StringBuilder out = new StringBuilder();
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        OmissionCollector omissions = new OmissionCollector();
        String opPath = op + " 操作数";
        for (int i = 0; i < end; i++) {
            if (i > 0) {
                out.append(' ');
            }
            appendPdfObject(out, operands.get(i), 0, MAX_EVENT_RAW_CHARS, opPath, visited, omissions);
            if (out.length() >= MAX_EVENT_RAW_CHARS) {
                omissions.add(op + " 指令：文本超出展示上限（" + MAX_EVENT_RAW_CHARS + " 字符），末尾已截断");
                return new FormattedRaw(out.substring(0, MAX_EVENT_RAW_CHARS), omissions.snapshot());
            }
        }
        out.append(' ').append(op);
        return new FormattedRaw(out.toString(), omissions.snapshot());
    }

    static FormattedRaw formatPdfDictionary(PdfDictionary dict) {
        OmissionCollector omissions = new OmissionCollector();
        String text = formatPdfDictionary(dict, MAX_EVENT_RAW_CHARS, false, "", omissions);
        return text == null ? FormattedRaw.EMPTY : new FormattedRaw(text, omissions.snapshot());
    }

    static String formatPdfDictionary(
            PdfDictionary dict,
            int maxChars,
            boolean summarizeContents,
            String sectionLabel,
            OmissionCollector omissions) {
        if (dict == null) {
            return null;
        }
        StringBuilder out = new StringBuilder("<<\n");
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        visited.add(dict);
        int count = 0;
        for (PdfName key : dict.keySet()) {
            if (count++ >= 48) {
                out.append("  ...\n");
                omissions.add(labelOrDefault(sectionLabel, "字典") + "：字典共 " + dict.size() + " 个键，仅展示前 48 个");
                break;
            }
            out.append("  ").append(key).append(' ');
            PdfObject value = dict.get(key, false);
            String path = joinPath(sectionLabel, key.toString());
            if (summarizeContents && PdfName.Contents.equals(key) && value instanceof PdfString contentsStr) {
                byte[] raw = contentsStr.getValueBytes();
                int slotBytes = raw == null ? 0 : raw.length;
                int effective = slotBytes;
                while (effective > 0 && raw[effective - 1] == 0) {
                    effective--;
                }
                if (effective != slotBytes) {
                    out.append("<").append(effective).append(" B / ").append(slotBytes).append(" B slot>");
                    omissions.add(path + "：签名二进制载荷已摘要（有效 " + effective + " B / 槽位 " + slotBytes + " B）");
                } else {
                    out.append("<").append(slotBytes).append(" bytes>");
                    omissions.add(path + "：签名二进制载荷已摘要（共 " + slotBytes + " B）");
                }
            } else if (PdfName.P.equals(key) || PdfName.Parent.equals(key) || PdfName.Kids.equals(key)) {
                appendBriefReference(out, value, path, omissions);
            } else {
                appendPdfObject(out, value, 1, maxChars, path, visited, omissions);
            }
            out.append('\n');
            if (out.length() >= maxChars) {
                omissions.add(labelOrDefault(sectionLabel, "字典") + "：字典文本超出展示上限（" + maxChars + " 字符），末尾已截断");
                return out.substring(0, maxChars);
            }
        }
        out.append(">>");
        return out.toString();
    }

    static FormattedRaw formatSignatureWidgetRaw(PdfDictionary widget, PdfDictionary sigDict, PdfStream apStream) {
        StringBuilder out = new StringBuilder();
        OmissionCollector omissions = new OmissionCollector();
        String widgetText = formatPdfDictionary(widget, MAX_SIGNATURE_RAW_CHARS, false, "[Widget 字典]", omissions);
        if (widgetText != null) {
            out.append("% [Widget 字典]\n").append(widgetText);
        }
        if (sigDict != null) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append("% [签名字典 /V]\n");
            String sigText = formatPdfDictionary(sigDict, MAX_SIGNATURE_RAW_CHARS, true, "[签名字典 /V]", omissions);
            if (sigText != null) {
                out.append(sigText);
            }
        }
        if (apStream != null) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append("% [外观流 /AP /N]\n");
            String apDictText = formatPdfDictionary(apStream, 2048, false, "[外观流 /AP /N]", omissions);
            if (apDictText != null) {
                out.append(apDictText).append('\n');
            }
            try {
                byte[] bytes = apStream.getBytes();
                if (bytes != null && bytes.length > 0) {
                    int remaining = Math.max(256, MAX_SIGNATURE_RAW_CHARS - out.length() - 32);
                    int shown = Math.min(bytes.length, remaining);
                    if (bytes.length > shown) {
                        omissions.add("[外观流 /AP /N]：外观流共 " + bytes.length + " B，超出展示上限仅保留前 " + shown + " B");
                    }
                    out.append("stream\n")
                            .append(formatContentBytes(bytes, shown))
                            .append("\nendstream");
                }
            } catch (RuntimeException ignored) {
                // Skip unreadable appearance stream bytes.
            }
        }
        String text = out.toString();
        if (text.length() > MAX_SIGNATURE_RAW_CHARS) {
            omissions.add("内容超出单对象展示上限（" + MAX_SIGNATURE_RAW_CHARS + " 字符），末尾已截断");
            text = text.substring(0, MAX_SIGNATURE_RAW_CHARS - 1) + "…";
        }
        return text.isEmpty() ? FormattedRaw.EMPTY : new FormattedRaw(text, omissions.snapshot());
    }

    static FormattedRaw formatStampAnnotationRaw(PdfDictionary annot, PdfStream apStream) {
        StringBuilder out = new StringBuilder();
        OmissionCollector omissions = new OmissionCollector();
        String section = apStream != null ? "[批注字典]" : "";
        String annotText = formatPdfDictionary(annot, MAX_EVENT_RAW_CHARS, false, section, omissions);
        if (annotText != null) {
            if (apStream != null) {
                out.append("% [批注字典]\n");
            }
            out.append(annotText);
        }
        if (apStream != null) {
            String apDictText = formatPdfDictionary(apStream, 2048, false, "[外观流 /AP /N]", omissions);
            byte[] bytes = null;
            try {
                bytes = apStream.getBytes();
            } catch (RuntimeException ignored) {
                // Skip unreadable appearance stream bytes.
            }
            if (apDictText != null || (bytes != null && bytes.length > 0)) {
                if (!out.isEmpty()) {
                    out.append("\n\n");
                }
                out.append("% [外观流 /AP /N]\n");
                if (apDictText != null) {
                    out.append(apDictText).append('\n');
                }
                if (bytes != null && bytes.length > 0) {
                    int remaining = Math.max(256, MAX_SIGNATURE_RAW_CHARS - out.length() - 32);
                    int shown = Math.min(bytes.length, remaining);
                    if (bytes.length > shown) {
                        omissions.add("[外观流 /AP /N]：外观流共 " + bytes.length + " B，超出展示上限仅保留前 " + shown + " B");
                    }
                    out.append("stream\n")
                            .append(formatContentBytes(bytes, shown))
                            .append("\nendstream");
                }
            }
        }
        String text = out.toString();
        if (text.length() > MAX_SIGNATURE_RAW_CHARS) {
            omissions.add("内容超出单对象展示上限（" + MAX_SIGNATURE_RAW_CHARS + " 字符），末尾已截断");
            text = text.substring(0, MAX_SIGNATURE_RAW_CHARS - 1) + "…";
        }
        return text.isEmpty() ? FormattedRaw.EMPTY : new FormattedRaw(text, omissions.snapshot());
    }

    private static void appendBriefReference(
            StringBuilder out,
            PdfObject value,
            String path,
            OmissionCollector omissions) {
        if (value == null || value instanceof PdfNull) {
            out.append("null");
        } else if (value.getIndirectReference() != null) {
            PdfIndirectReference ref = value.getIndirectReference();
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
        } else if (value instanceof PdfArray arr) {
            out.append('[').append(arr.size()).append(" items]");
            if (!arr.isEmpty()) {
                omissions.add(path + "：内联数组已简略为 [" + arr.size() + " items]");
            }
        } else if (value instanceof PdfDictionary dict) {
            if (dict.isEmpty()) {
                out.append("<<>>");
            } else {
                out.append("<<...>>");
                omissions.add(path + "：内联字典已折叠为 <<...>>（共 " + dict.size() + " 个键："
                        + previewDictKeys(dict, 3) + "）");
            }
        } else {
            out.append(value);
        }
    }

    private static void appendPdfObject(
            StringBuilder out,
            PdfObject obj,
            int depth,
            int maxChars,
            String path,
            Set<PdfObject> visited,
            OmissionCollector omissions) {
        if (out.length() >= maxChars) {
            return;
        }
        if (obj == null || obj instanceof PdfNull) {
            out.append("null");
            return;
        }
        if (obj instanceof PdfIndirectReference ref) {
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
            return;
        }
        if (obj instanceof PdfName || obj instanceof PdfNumber || obj instanceof PdfBoolean || obj instanceof PdfLiteral) {
            out.append(obj);
            return;
        }
        if (obj instanceof PdfString str) {
            appendPdfString(out, str, path, omissions);
            return;
        }
        if (depth >= 2 && obj.getIndirectReference() != null) {
            PdfIndirectReference ref = obj.getIndirectReference();
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
            return;
        }
        if (!visited.add(obj)) {
            out.append("...");
            omissions.add(path + "：检测到循环对象引用，已省略为 ...");
            return;
        }
        try {
            if (obj instanceof PdfArray array) {
                if (array.isEmpty()) {
                    out.append("[]");
                    return;
                }
                if (depth >= 3) {
                    out.append("[...]");
                    omissions.add(path + "：嵌套数组已折叠为 [...]（共 " + array.size() + " 项）");
                    return;
                }
                out.append('[');
                int limit = Math.min(array.size(), 24);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    appendPdfObject(out, array.get(i, false), depth + 1, maxChars, path, visited, omissions);
                    if (out.length() >= maxChars) {
                        break;
                    }
                }
                if (array.size() > limit) {
                    out.append(" ...");
                    omissions.add(path + "：数组共 " + array.size() + " 项，仅展示前 24 项");
                }
                out.append(']');
                return;
            }
            if (obj instanceof PdfStream stream) {
                out.append("<<");
                int count = 0;
                for (PdfName key : stream.keySet()) {
                    if (count++ >= 16) {
                        out.append(" ...");
                        omissions.add(path + "：流字典共 " + stream.size() + " 个键，仅展示前 16 个");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    appendPdfObject(out, stream.get(key, false), depth + 1, maxChars,
                            joinPath(path, key.toString()), visited, omissions);
                }
                out.append(">> stream(").append(stream.getLength()).append(" B)");
                omissions.add(path + "：内嵌流数据未展开，仅显示长度（" + stream.getLength() + " B）");
                return;
            }
            if (obj instanceof PdfDictionary dict) {
                if (dict.isEmpty()) {
                    out.append("<<>>");
                    return;
                }
                if (depth >= 2) {
                    out.append("<<...>>");
                    omissions.add(path + "：内联字典已折叠为 <<...>>（共 " + dict.size() + " 个键："
                            + previewDictKeys(dict, 3) + "）");
                    return;
                }
                out.append("<<");
                int count = 0;
                for (PdfName key : dict.keySet()) {
                    if (count++ >= 20) {
                        out.append(" ...");
                        omissions.add(path + "：字典共 " + dict.size() + " 个键，仅展示前 20 个");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    String childPath = joinPath(path, key.toString());
                    if (PdfName.P.equals(key) || PdfName.Parent.equals(key)) {
                        appendBriefReference(out, dict.get(key, false), childPath, omissions);
                    } else {
                        appendPdfObject(out, dict.get(key, false), depth + 1, maxChars, childPath, visited, omissions);
                    }
                }
                out.append(">>");
                return;
            }
            out.append(obj);
        } finally {
            visited.remove(obj);
        }
    }

    private static void appendPdfString(
            StringBuilder out,
            PdfString str,
            String path,
            OmissionCollector omissions) {
        byte[] bytes = str.getValueBytes();
        if (bytes == null) {
            out.append("()");
            return;
        }
        if (str.isHexWriting()) {
            out.append('<');
            int limit = Math.min(bytes.length, 256);
            for (int i = 0; i < limit; i++) {
                int b = bytes[i] & 0xFF;
                out.append(HEX[(b >>> 4) & 0x0F]).append(HEX[b & 0x0F]);
            }
            if (bytes.length > limit) {
                out.append("...");
                omissions.add(path + "：字符串共 " + bytes.length + " B，已截断仅展示前 " + limit + " B");
            }
            out.append('>');
            return;
        }
        out.append('(');
        int limit = Math.min(bytes.length, 512);
        for (int i = 0; i < limit; i++) {
            int value = bytes[i] & 0xFF;
            if (value == '(' || value == ')' || value == '\\') {
                out.append('\\').append((char) value);
            } else if (value == '\r') {
                out.append("\\r");
            } else if (value == '\n') {
                out.append("\\n");
            } else if (value == '\t') {
                out.append("\\t");
            } else if (value >= 0x20 && value <= 0x7E) {
                out.append((char) value);
            } else {
                out.append("\\x")
                        .append(HEX[(value >>> 4) & 0x0F])
                        .append(HEX[value & 0x0F]);
            }
        }
        if (bytes.length > limit) {
            out.append("...");
            omissions.add(path + "：字符串共 " + bytes.length + " B，已截断仅展示前 " + limit + " B");
        }
        out.append(')');
    }

    static FormattedRaw formatInlineImageDict(PdfStream stream) {
        StringBuilder out = new StringBuilder();
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        OmissionCollector omissions = new OmissionCollector();
        int count = 0;
        for (PdfName key : stream.keySet()) {
            if (count++ >= 16) {
                out.append("  ...");
                omissions.add("内联图像字典：字典共 " + stream.size() + " 个键，仅展示前 16 个");
                break;
            }
            if (count > 1) {
                out.append('\n');
            }
            out.append("  ").append(key).append(' ');
            appendPdfObject(out, stream.get(key, false), 1, MAX_EVENT_RAW_CHARS,
                    key.toString(), visited, omissions);
        }
        return new FormattedRaw(out.toString(), omissions.snapshot());
    }

    private static String joinPath(String prefix, String segment) {
        if (prefix == null || prefix.isEmpty()) {
            return segment;
        }
        return prefix + " " + segment;
    }

    private static String labelOrDefault(String label, String fallback) {
        return (label == null || label.isEmpty()) ? fallback : label;
    }

    private static String previewDictKeys(PdfDictionary dict, int limit) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (PdfName key : dict.keySet()) {
            if (count >= limit) {
                sb.append(" 等");
                break;
            }
            if (count > 0) {
                sb.append(", ");
            }
            sb.append(key);
            count++;
        }
        return sb.toString();
    }
}
