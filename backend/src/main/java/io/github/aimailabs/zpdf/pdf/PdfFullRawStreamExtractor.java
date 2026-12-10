package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfBoolean;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfLiteral;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNull;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import org.springframework.stereotype.Component;

/**
 * 完整原始 Content Stream 与结构提取器：输出文件头、Catalog/Trailer/Info、签名字典、
 * 每页全部内容流、Form XObject 递归流与批注/外观流，不做小尺寸截断。
 */
@Component
public class PdfFullRawStreamExtractor {
    static final int MAX_TOTAL_CHARS = 16 * 1024 * 1024;
    private static final int MAX_FORMAT_DEPTH = 5;
    private static final int MAX_COLLECTION_ITEMS = 200;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final Pattern HEADER_PATTERN = Pattern.compile("%PDF-(\\d+\\.\\d+)");

    private final PdfInspection inspection;

    public PdfFullRawStreamExtractor(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public FullRawStream extract(Path path) {
        long fileBytes = safeFileSize(path);
        String headerLine = readPdfHeaderLine(path);

        return inspection.read(path, (document, checkDeadline) -> {
            int pageCount = document.getNumberOfPages();
            int totalObjects = document.getNumberOfPdfObjects();
            CharBudget budget = new CharBudget(MAX_TOTAL_CHARS);
            int totalStreams = 0;

            String documentHeader = buildDocumentHeader(
                    document, fileBytes, pageCount, totalObjects, headerLine, budget);

            List<PageRawSection> pages = new ArrayList<>(pageCount);
            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                checkDeadline.run();
                PdfPage page = document.getPage(pageNumber);
                PageBuild build = buildPageSection(pageNumber, page, budget, checkDeadline);
                totalStreams += build.streamCount();
                pages.add(build.section());
            }

            int totalChars = documentHeader.length();
            for (PageRawSection section : pages) {
                totalChars += section.content().length();
            }
            return new FullRawStream(
                    pageCount,
                    totalObjects,
                    totalStreams,
                    totalChars,
                    budget.truncated(),
                    documentHeader,
                    List.copyOf(pages));
        });
    }

    private static String buildDocumentHeader(
            PdfDocument document,
            long fileBytes,
            int pageCount,
            int totalObjects,
            String headerLine,
            CharBudget budget) {
        StringBuilder out = new StringBuilder();
        String effectiveHeader = headerLine != null ? headerLine : "%PDF-" + document.getPdfVersion();
        out.append(effectiveHeader).append('\n');
        out.append("% ============================================================\n");
        out.append("% ZPDF 完整原始 PDF 结构与内容流导出\n");
        out.append("% 文件头: ").append(effectiveHeader).append('\n');
        out.append("% PDF 有效版本: ").append(document.getPdfVersion()).append('\n');
        out.append("% 文件大小: ").append(fileBytes).append(" bytes\n");
        out.append("% 总页数: ").append(pageCount).append(" | 间接对象总数: ").append(totalObjects).append('\n');
        out.append("% ============================================================\n\n");

        PdfDictionary trailer = document.getTrailer();
        if (trailer != null) {
            out.append("% [Trailer 字典]\ntrailer\n");
            appendDictionary(out, trailer, budget, true);
            out.append("\n\n");
        }

        PdfDictionary catalog = document.getCatalog().getPdfObject();
        appendIndirectDictionarySection(out, "% [Catalog 字典]", catalog, budget);

        PdfDictionary info = trailer == null ? null : trailer.getAsDictionary(PdfName.Info);
        if (info != null) {
            appendIndirectDictionarySection(out, "% [Info 元数据字典]", info, budget);
        }

        PdfDictionary perms = catalog.getAsDictionary(PdfName.Perms);
        if (perms != null && !perms.isEmpty()) {
            appendIndirectDictionarySection(out, "% [Catalog /Perms 字典]", perms, budget);
        }

        PdfDictionary acroForm = catalog.getAsDictionary(PdfName.AcroForm);
        if (acroForm != null) {
            appendIndirectDictionarySection(out, "% [AcroForm 字典]", acroForm, budget);
        }

        return budget.consume(out.toString());
    }

    private record PageBuild(PageRawSection section, int streamCount) {
    }

    private static PageBuild buildPageSection(
            int pageNumber,
            PdfPage page,
            CharBudget budget,
            Runnable checkDeadline) {
        StringBuilder out = new StringBuilder();
        PdfDictionary pageDict = page.getPdfObject();
        Rectangle mediaBox = page.getMediaBox();
        Rectangle cropBox = page.getCropBox();

        out.append("% ------------------------------------------------------------\n");
        out.append("% 第 ").append(pageNumber).append(" 页 ").append(objRefLabel(pageDict)).append('\n');
        out.append("% MediaBox=").append(formatRect(mediaBox))
                .append(" CropBox=").append(formatRect(cropBox))
                .append(" Rotate=").append(page.getRotation()).append('\n');
        out.append("% ------------------------------------------------------------\n");
        appendIndirectDictionarySection(out, "% [Page 字典]", pageDict, budget);

        PdfDictionary resources = pageDict.getAsDictionary(PdfName.Resources);
        if (resources != null && !resources.isEmpty()) {
            appendIndirectDictionarySection(out, "% [Page /Resources]", resources, budget);
        }

        int streamCount = 0;
        int contentStreamCount = page.getContentStreamCount();
        int totalDecodedBytes = 0;
        if (contentStreamCount == 0) {
            out.append("% [Page /Contents] (无内容流)\n\n");
        } else {
            for (int i = 0; i < contentStreamCount; i++) {
                checkDeadline.run();
                PdfStream cs = page.getContentStream(i);
                if (cs == null) {
                    continue;
                }
                streamCount++;
                byte[] decoded = safeDecodedBytes(cs);
                totalDecodedBytes += decoded.length;
                out.append("% [Page /Contents #").append(i + 1).append("] ")
                        .append(objRefLabel(cs))
                        .append(" (").append(decoded.length).append(" bytes)\n");
                appendIndirectStreamSection(out, cs, decoded, budget);
            }
        }

        Set<PdfStream> collectedForms = Collections.newSetFromMap(new IdentityHashMap<>());
        collectFormXObjects(resources, collectedForms, 0);
        int formXObjectCount = collectedForms.size();
        for (PdfStream form : collectedForms) {
            checkDeadline.run();
            streamCount++;
            byte[] decoded = safeDecodedBytes(form);
            totalDecodedBytes += decoded.length;
            out.append("% [Form XObject] ").append(objRefLabel(form))
                    .append(" (").append(decoded.length).append(" bytes)\n");
            appendIndirectStreamSection(out, form, decoded, budget);
        }

        PdfArray annots = pageDict.getAsArray(PdfName.Annots);
        int annotationCount = annots == null ? 0 : annots.size();
        if (annots != null && !annots.isEmpty()) {
            Set<PdfStream> apStreams = Collections.newSetFromMap(new IdentityHashMap<>());
            for (int i = 0; i < annots.size(); i++) {
                checkDeadline.run();
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot == null) {
                    continue;
                }
                PdfName subtype = annot.getAsName(PdfName.Subtype);
                String annotComment = "% [Annotation #" + (i + 1) + " /"
                        + (subtype != null ? subtype.getValue() : "Unknown") + "]";
                appendIndirectDictionarySection(out, annotComment, annot, budget);

                PdfDictionary sigDict = resolveSignatureDict(annot);
                if (sigDict != null) {
                    appendIndirectDictionarySection(out, "% [签名字典 /V]", sigDict, budget);
                }

                apStreams.clear();
                collectAppearanceStreams(annot.getAsDictionary(PdfName.AP), apStreams);
                for (PdfStream ap : apStreams) {
                    streamCount++;
                    byte[] decoded = safeDecodedBytes(ap);
                    totalDecodedBytes += decoded.length;
                    out.append("% [Appearance Stream] ").append(objRefLabel(ap))
                            .append(" (").append(decoded.length).append(" bytes)\n");
                    appendIndirectStreamSection(out, ap, decoded, budget);
                }
            }
        }

        String content = budget.consume(out.toString());
        return new PageBuild(
                new PageRawSection(pageNumber, contentStreamCount, formXObjectCount, annotationCount, totalDecodedBytes, content),
                streamCount);
    }

    private static void collectFormXObjects(PdfDictionary resources, Set<PdfStream> collected, int depth) {
        if (resources == null || depth > 8) {
            return;
        }
        PdfDictionary xObjects = resources.getAsDictionary(PdfName.XObject);
        if (xObjects == null) {
            return;
        }
        for (PdfName key : xObjects.keySet()) {
            PdfStream stream = xObjects.getAsStream(key);
            if (stream == null) {
                continue;
            }
            if (PdfName.Form.equals(stream.getAsName(PdfName.Subtype)) && collected.add(stream)) {
                collectFormXObjects(stream.getAsDictionary(PdfName.Resources), collected, depth + 1);
            }
        }
    }

    private static void collectAppearanceStreams(PdfDictionary ap, Set<PdfStream> target) {
        if (ap == null) {
            return;
        }
        for (PdfName key : List.of(PdfName.N, PdfName.R, PdfName.D)) {
            PdfObject obj = ap.get(key);
            if (obj instanceof PdfStream stream) {
                target.add(stream);
            } else if (obj instanceof PdfDictionary dict) {
                for (PdfName state : dict.keySet()) {
                    PdfStream stream = dict.getAsStream(state);
                    if (stream != null) {
                        target.add(stream);
                    }
                }
            }
        }
    }

    private static PdfDictionary resolveSignatureDict(PdfDictionary annot) {
        PdfDictionary v = annot.getAsDictionary(PdfName.V);
        if (v != null && (v.containsKey(PdfName.ByteRange) || v.containsKey(PdfName.Contents))) {
            return v;
        }
        PdfDictionary parent = annot.getAsDictionary(PdfName.Parent);
        int hops = 0;
        while (parent != null && hops++ < 16) {
            PdfDictionary pv = parent.getAsDictionary(PdfName.V);
            if (pv != null && (pv.containsKey(PdfName.ByteRange) || pv.containsKey(PdfName.Contents))) {
                return pv;
            }
            parent = parent.getAsDictionary(PdfName.Parent);
        }
        return null;
    }

    private static void appendIndirectDictionarySection(
            StringBuilder out,
            String commentPrefix,
            PdfDictionary dict,
            CharBudget budget) {
        if (dict == null || !budget.canWrite(out.length())) {
            return;
        }
        PdfIndirectReference ref = dict.getIndirectReference();
        out.append(commentPrefix).append(' ').append(objRefLabel(dict)).append('\n');
        if (ref != null) {
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" obj\n");
        }
        appendDictionary(out, dict, budget, true);
        if (ref != null) {
            out.append("\nendobj\n\n");
        } else {
            out.append("\n\n");
        }
    }

    private static void appendIndirectStreamSection(
            StringBuilder out,
            PdfStream stream,
            byte[] decoded,
            CharBudget budget) {
        if (stream == null || !budget.canWrite(out.length())) {
            return;
        }
        PdfIndirectReference ref = stream.getIndirectReference();
        if (ref != null) {
            out.append(ref.getObjNumber()).append(' ').append(ref.getGenNumber()).append(" obj\n");
        }
        appendDictionary(out, stream, budget, true);
        out.append("\nstream\n");
        appendDecodedStream(out, decoded, budget);
        out.append("\nendstream");
        if (ref != null) {
            out.append("\nendobj\n\n");
        } else {
            out.append("\n\n");
        }
    }

    private static void appendDecodedStream(StringBuilder out, byte[] decoded, CharBudget budget) {
        if (decoded == null || decoded.length == 0 || !budget.canWrite(out.length())) {
            return;
        }
        int remaining = budget.remaining(out.length());
        int limit = Math.min(decoded.length, remaining);
        for (int i = 0; i < limit; i++) {
            int value = decoded[i] & 0xFF;
            if (value == '\r' || value == '\n' || value == '\t' || (value >= 0x20 && value <= 0x7E)) {
                out.append((char) value);
            } else {
                out.append("\\x")
                        .append(HEX[(value >>> 4) & 0x0F])
                        .append(HEX[value & 0x0F]);
            }
            if (out.length() >= remaining) {
                budget.markTruncated();
                break;
            }
        }
    }

    private static void appendDictionary(
            StringBuilder out,
            PdfDictionary dict,
            CharBudget budget,
            boolean topLevel) {
        if (dict == null || !budget.canWrite(out.length())) {
            return;
        }
        Set<PdfObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        visited.add(dict);
        out.append("<<\n");
        for (PdfName key : dict.keySet()) {
            if (!budget.canWrite(out.length())) {
                budget.markTruncated();
                break;
            }
            out.append("  ").append(key).append(' ');
            PdfObject value = dict.get(key, false);
            if (PdfName.Contents.equals(key) && value instanceof PdfString contentsStr && dict.containsKey(PdfName.ByteRange)) {
                appendSignatureContentsSummary(out, contentsStr);
            } else if (PdfName.P.equals(key) || PdfName.Parent.equals(key) || PdfName.Prev.equals(key)) {
                appendBrief(out, value);
            } else {
                appendPdfObject(out, value, 1, visited, budget, topLevel);
            }
            out.append('\n');
        }
        out.append(">>");
    }

    private static void appendSignatureContentsSummary(StringBuilder out, PdfString contentsStr) {
        byte[] raw = contentsStr.getValueBytes();
        if (raw == null) {
            out.append("<>");
            return;
        }
        int effective = raw.length;
        while (effective > 0 && raw[effective - 1] == 0) {
            effective--;
        }
        int previewLen = Math.min(effective, 32);
        out.append('<');
        for (int i = 0; i < previewLen; i++) {
            int b = raw[i] & 0xFF;
            out.append(HEX[(b >>> 4) & 0x0F]).append(HEX[b & 0x0F]);
        }
        if (effective > previewLen) {
            out.append("...");
        }
        out.append("> % (effective=").append(effective).append(" B, slot=").append(raw.length).append(" B)");
    }

    private static void appendBrief(StringBuilder out, PdfObject value) {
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

    private static void appendPdfObject(
            StringBuilder out,
            PdfObject obj,
            int depth,
            Set<PdfObject> visited,
            CharBudget budget,
            boolean expandTopRefs) {
        if (!budget.canWrite(out.length())) {
            budget.markTruncated();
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
        if ((depth >= 2 || !expandTopRefs) && obj.getIndirectReference() != null) {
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
                if (depth >= MAX_FORMAT_DEPTH) {
                    out.append("[...]");
                    return;
                }
                out.append('[');
                int limit = Math.min(array.size(), MAX_COLLECTION_ITEMS);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    appendPdfObject(out, array.get(i, false), depth + 1, visited, budget, expandTopRefs);
                }
                if (array.size() > limit) {
                    out.append(" ...(").append(array.size()).append(" items)");
                }
                out.append(']');
                return;
            }
            if (obj instanceof PdfStream stream) {
                out.append("<<");
                int count = 0;
                for (PdfName key : stream.keySet()) {
                    if (count++ >= 32) {
                        out.append(" ...");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    appendPdfObject(out, stream.get(key, false), depth + 1, visited, budget, false);
                }
                out.append(">> stream(").append(stream.getLength()).append(" B)");
                return;
            }
            if (obj instanceof PdfDictionary dict) {
                if (depth >= MAX_FORMAT_DEPTH) {
                    out.append("<<...>>");
                    return;
                }
                out.append("<<");
                int count = 0;
                for (PdfName key : dict.keySet()) {
                    if (count++ >= 64) {
                        out.append(" ...");
                        break;
                    }
                    if (count > 1) {
                        out.append(' ');
                    }
                    out.append(key).append(' ');
                    if (PdfName.P.equals(key) || PdfName.Parent.equals(key)) {
                        appendBrief(out, dict.get(key, false));
                    } else {
                        appendPdfObject(out, dict.get(key, false), depth + 1, visited, budget, false);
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
            int limit = Math.min(bytes.length, 512);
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
        int limit = Math.min(bytes.length, 1024);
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

    private static byte[] safeDecodedBytes(PdfStream stream) {
        try {
            byte[] decoded = stream.getBytes();
            return decoded == null ? new byte[0] : decoded;
        } catch (RuntimeException ignored) {
            return new byte[0];
        }
    }

    private static String objRefLabel(PdfObject obj) {
        if (obj == null || obj.getIndirectReference() == null) {
            return "(direct)";
        }
        PdfIndirectReference ref = obj.getIndirectReference();
        return ref.getObjNumber() + " " + ref.getGenNumber() + " obj";
    }

    private static String formatRect(Rectangle rect) {
        if (rect == null) {
            return "null";
        }
        return String.format("[%.2f, %.2f, %.2f, %.2f]",
                rect.getLeft(), rect.getBottom(), rect.getRight(), rect.getTop());
    }

    private static long safeFileSize(Path path) {
        if (path == null) {
            return 0L;
        }
        try {
            return Files.size(path);
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static String readPdfHeaderLine(Path path) {
        if (path == null) {
            return null;
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = in.readNBytes(64);
            String head = new String(buf, StandardCharsets.ISO_8859_1);
            Matcher matcher = HEADER_PATTERN.matcher(head);
            return matcher.find() ? "%PDF-" + matcher.group(1) : null;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static final class CharBudget {
        private int remaining;
        private boolean truncated;

        private CharBudget(int maxChars) {
            this.remaining = maxChars;
        }

        private boolean canWrite(int currentLocalLength) {
            return remaining - currentLocalLength > 0;
        }

        private int remaining(int currentLocalLength) {
            return Math.max(0, remaining - currentLocalLength);
        }

        private void markTruncated() {
            this.truncated = true;
        }

        private boolean truncated() {
            return truncated;
        }

        private String consume(String text) {
            if (text.length() <= remaining) {
                remaining -= text.length();
                return text;
            }
            truncated = true;
            String sliced = text.substring(0, Math.max(0, remaining));
            remaining = 0;
            return sliced;
        }
    }

    public record PageRawSection(
            int pageNumber,
            int contentStreamCount,
            int formXObjectCount,
            int annotationCount,
            int byteLength,
            String content) {
    }

    public record FullRawStream(
            int pageCount,
            int totalObjects,
            int totalStreams,
            int totalChars,
            boolean truncated,
            String documentHeader,
            List<PageRawSection> pages) {
    }
}
