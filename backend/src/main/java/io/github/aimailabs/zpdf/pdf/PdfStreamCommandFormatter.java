package io.github.aimailabs.zpdf.pdf;

import java.util.Collections;
import java.util.IdentityHashMap;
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
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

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

    static String formatCommand(PdfLiteral operator, List<PdfObject> operands) {
        String op = operator.toString();
        if (operands == null || operands.isEmpty()) {
            return op;
        }
        int end = operands.size();
        PdfObject last = operands.get(end - 1);
        if (last == operator || (last instanceof PdfLiteral lit && op.equals(lit.toString()))) {
            end--;
        }
        if (end <= 0) {
            return op;
        }
        StringBuilder out = new StringBuilder();
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < end; i++) {
            if (i > 0) {
                out.append(' ');
            }
            appendPdfObject(out, operands.get(i), 0, visited);
            if (out.length() >= MAX_EVENT_RAW_CHARS) {
                return out.substring(0, MAX_EVENT_RAW_CHARS);
            }
        }
        out.append(' ').append(op);
        return out.toString();
    }

    static String formatPdfDictionary(PdfDictionary dict) {
        return formatPdfDictionary(dict, MAX_EVENT_RAW_CHARS, false);
    }

    static String formatPdfDictionary(PdfDictionary dict, int maxChars, boolean summarizeContents) {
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
                break;
            }
            out.append("  ").append(key).append(' ');
            PdfObject value = dict.get(key, false);
            if (summarizeContents && PdfName.Contents.equals(key) && value instanceof PdfString contentsStr) {
                byte[] raw = contentsStr.getValueBytes();
                int slotBytes = raw == null ? 0 : raw.length;
                int effective = slotBytes;
                while (effective > 0 && raw[effective - 1] == 0) {
                    effective--;
                }
                if (effective != slotBytes) {
                    out.append("<").append(effective).append(" B / ").append(slotBytes).append(" B slot>");
                } else {
                    out.append("<").append(slotBytes).append(" bytes>");
                }
            } else if (PdfName.P.equals(key) || PdfName.Parent.equals(key) || PdfName.Kids.equals(key)) {
                appendBriefReference(out, value);
            } else {
                appendPdfObject(out, value, 1, visited);
            }
            out.append('\n');
            if (out.length() >= maxChars) {
                return out.substring(0, maxChars);
            }
        }
        out.append(">>");
        return out.toString();
    }

    static String formatSignatureWidgetRaw(PdfDictionary widget, PdfDictionary sigDict, PdfStream apStream) {
        StringBuilder out = new StringBuilder();
        String widgetText = formatPdfDictionary(widget, MAX_SIGNATURE_RAW_CHARS, false);
        if (widgetText != null) {
            out.append("% [Widget 字典]\n").append(widgetText);
        }
        if (sigDict != null) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append("% [签名字典 /V]\n");
            String sigText = formatPdfDictionary(sigDict, MAX_SIGNATURE_RAW_CHARS, true);
            if (sigText != null) {
                out.append(sigText);
            }
        }
        if (apStream != null) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append("% [外观流 /AP /N]\n");
            String apDictText = formatPdfDictionary(apStream, 2048, false);
            if (apDictText != null) {
                out.append(apDictText).append('\n');
            }
            try {
                byte[] bytes = apStream.getBytes();
                if (bytes != null && bytes.length > 0) {
                    int remaining = Math.max(256, MAX_SIGNATURE_RAW_CHARS - out.length() - 32);
                    out.append("stream\n")
                            .append(formatContentBytes(bytes, Math.min(bytes.length, remaining)))
                            .append("\nendstream");
                }
            } catch (RuntimeException ignored) {
                // Skip unreadable appearance stream bytes.
            }
        }
        if (out.length() > MAX_SIGNATURE_RAW_CHARS) {
            return out.substring(0, MAX_SIGNATURE_RAW_CHARS - 1) + "…";
        }
        return out.toString();
    }

    static String formatStampAnnotationRaw(PdfDictionary annot, PdfStream apStream) {
        StringBuilder out = new StringBuilder();
        String annotText = formatPdfDictionary(annot, MAX_EVENT_RAW_CHARS, false);
        if (annotText != null) {
            if (apStream != null) {
                out.append("% [批注字典]\n");
            }
            out.append(annotText);
        }
        if (apStream != null) {
            String apDictText = formatPdfDictionary(apStream, 2048, false);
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
                    out.append("stream\n")
                            .append(formatContentBytes(bytes, Math.min(bytes.length, remaining)))
                            .append("\nendstream");
                }
            }
        }
        if (out.length() > MAX_SIGNATURE_RAW_CHARS) {
            return out.substring(0, MAX_SIGNATURE_RAW_CHARS - 1) + "…";
        }
        return out.toString();
    }

    private static void appendBriefReference(StringBuilder out, PdfObject value) {
        if (value == null || value instanceof PdfNull) {
            out.append("null");
        } else if (value.getIndirectReference() != null) {
            PdfIndirectReference ref = value.getIndirectReference();
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
        } else if (value instanceof PdfArray arr) {
            out.append('[').append(arr.size()).append(" items]");
        } else if (value instanceof PdfDictionary) {
            out.append("<<...>>");
        } else {
            out.append(value);
        }
    }

    private static void appendPdfObject(StringBuilder out, PdfObject obj, int depth, Set<PdfObject> visited) {
        if (out.length() >= MAX_EVENT_RAW_CHARS) {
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
            appendPdfString(out, str);
            return;
        }
        if (depth >= 2 && obj.getIndirectReference() != null) {
            PdfIndirectReference ref = obj.getIndirectReference();
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" R");
            return;
        }
        if (!visited.add(obj)) {
            out.append("...");
            return;
        }
        try {
            if (obj instanceof PdfArray array) {
                if (depth >= 3) {
                    out.append("[...]");
                    return;
                }
                out.append('[');
                int limit = Math.min(array.size(), 24);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    appendPdfObject(out, array.get(i, false), depth + 1, visited);
                    if (out.length() >= MAX_EVENT_RAW_CHARS) {
                        break;
                    }
                }
                if (array.size() > limit) {
                    out.append(" ...");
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
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    appendPdfObject(out, stream.get(key, false), depth + 1, visited);
                }
                out.append(">> stream(").append(stream.getLength()).append(" B)");
                return;
            }
            if (obj instanceof PdfDictionary dict) {
                if (depth >= 2) {
                    out.append("<<...>>");
                    return;
                }
                out.append("<<");
                int count = 0;
                for (PdfName key : dict.keySet()) {
                    if (count++ >= 20) {
                        out.append(" ...");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    if (PdfName.P.equals(key) || PdfName.Parent.equals(key)) {
                        appendBriefReference(out, dict.get(key, false));
                    } else {
                        appendPdfObject(out, dict.get(key, false), depth + 1, visited);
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

    private static void appendPdfString(StringBuilder out, PdfString str) {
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
        }
        out.append(')');
    }

    static String formatInlineImageDict(PdfStream stream) {
        StringBuilder out = new StringBuilder();
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        int count = 0;
        for (PdfName key : stream.keySet()) {
            if (count++ >= 16) {
                out.append("  ...");
                break;
            }
            if (count > 1) {
                out.append('\n');
            }
            out.append("  ").append(key).append(' ');
            appendPdfObject(out, stream.get(key, false), 1, visited);
        }
        return out.toString();
    }
}
