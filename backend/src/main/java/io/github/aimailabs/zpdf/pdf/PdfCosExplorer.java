package io.github.aimailabs.zpdf.pdf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.springframework.stereotype.Component;

/**
 * Web 版 COS 对象树浏览器服务（对标 iText RUPS）：
 * 仅按需展开 1 层间接对象、支持小规模内联子结构、防护循环引用，并对流内容提供文本/十六进制截断预览。
 */
@Component
public class PdfCosExplorer {
    private static final int MAX_COLLECTION_ENTRIES = 400;
    private static final int MAX_ROOT_OBJECTS = 20_000;
    private static final int MAX_INLINE_DEPTH = 2;
    private static final int MAX_STREAM_TEXT_BYTES = 128 * 1024;
    private static final int MAX_STREAM_HEX_BYTES = 4 * 1024;
    private static final Set<PdfName> BINARY_STREAM_SUBTYPES = Set.of(
            PdfName.Image, new PdfName("Type1C"), new PdfName("CIDFontType0C"), new PdfName("OpenType"));

    private final PdfInspection inspection;

    public PdfCosExplorer(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public CosRoot readRoot(Path path) {
        return inspection.read(path, (document, checkDeadline) -> {
            checkDeadline.run();
            int xrefSize = Math.max(0, document.getNumberOfPdfObjects());
            String xrefType = resolveXrefType(document);

            PdfDictionary trailer = document.getTrailer();
            List<CosEntry> trailerEntries = trailer != null
                    ? extractDictionaryEntries(trailer, 0)
                    : List.of();

            PdfDictionary catalog = document.getCatalog().getPdfObject();
            PdfIndirectReference catalogRefObj = catalog != null ? catalog.getIndirectReference() : null;
            PdfDictionary info = trailer != null ? trailer.getAsDictionary(PdfName.Info) : null;
            PdfIndirectReference infoRefObj = info != null ? info.getIndirectReference() : null;

            int pageCount = document.getNumberOfPages();
            List<PageRef> pages = new ArrayList<>(pageCount);
            for (int i = 1; i <= pageCount; i++) {
                checkDeadline.run();
                PdfPage page = document.getPage(i);
                PdfIndirectReference ref = page.getPdfObject().getIndirectReference();
                if (ref != null) {
                    pages.add(new PageRef(i, ref.getObjNumber(), ref.getGenNumber(),
                            ref.getObjNumber() + " " + ref.getGenNumber() + " R"));
                }
            }

            List<CosObjectSummary> objects = new ArrayList<>(Math.min(xrefSize, MAX_ROOT_OBJECTS));
            boolean objectsTruncated = false;
            for (int objNum = 1; objNum < xrefSize; objNum++) {
                if ((objNum & 0x3F) == 0) {
                    checkDeadline.run();
                }
                PdfObject obj;
                try {
                    obj = document.getPdfObject(objNum);
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (obj == null) {
                    continue;
                }
                if (objects.size() >= MAX_ROOT_OBJECTS) {
                    objectsTruncated = true;
                    break;
                }
                int genNum = obj.getIndirectReference() != null
                        ? obj.getIndirectReference().getGenNumber()
                        : 0;
                String objRef = objNum + " " + genNum + " R";
                Long streamBytes = obj instanceof PdfStream stream
                        ? Math.max(0L, stream.getLength())
                        : null;
                objects.add(new CosObjectSummary(
                        objNum,
                        genNum,
                        objRef,
                        objectType(obj),
                        summarizeObject(obj),
                        isExpandable(obj),
                        streamBytes));
            }
            int objectCount = objectsTruncated
                    ? Math.max(objects.size(), Math.max(0, xrefSize - 1))
                    : objects.size();

            return new CosRoot(
                    xrefType,
                    objectCount,
                    catalogRefObj != null ? catalogRefObj.getObjNumber() : null,
                    catalogRefObj != null ? catalogRefObj.getGenNumber() : null,
                    infoRefObj != null ? infoRefObj.getObjNumber() : null,
                    infoRefObj != null ? infoRefObj.getGenNumber() : null,
                    trailerEntries,
                    pages,
                    objects,
                    objectsTruncated);
        });
    }

    public CosNode readNode(Path path, int objNum, int genNum, boolean includeStream) {
        if (objNum < 1) {
            throw ApiProblem.badRequest("PDF object number must be >= 1.");
        }
        return inspection.read(path, (document, checkDeadline) -> {
            checkDeadline.run();
            int totalObjects = document.getNumberOfPdfObjects();
            if (objNum >= totalObjects) {
                throw ApiProblem.badRequest("PDF object number out of range: " + objNum);
            }
            PdfObject obj = document.getPdfObject(objNum);
            if (obj == null || obj instanceof PdfNull) {
                return new CosNode(
                        objNum,
                        genNum,
                        objNum + " " + genNum + " R",
                        "NULL",
                        "null",
                        List.of(),
                        null);
            }
            int actualGen = obj.getIndirectReference() != null
                    ? obj.getIndirectReference().getGenNumber()
                    : genNum;
            String objRef = objNum + " " + actualGen + " R";
            String type = objectType(obj);
            String summary = summarizeObject(obj);

            List<CosEntry> entries = List.of();
            if (obj instanceof PdfDictionary dict) {
                entries = extractDictionaryEntries(dict, 0);
            } else if (obj instanceof PdfArray arr) {
                entries = extractArrayEntries(arr, 0);
            }

            StreamPreview streamPreview = null;
            if (includeStream && obj instanceof PdfStream stream) {
                streamPreview = buildStreamPreview(stream);
            }

            return new CosNode(objNum, actualGen, objRef, type, summary, entries, streamPreview);
        });
    }

    private static List<CosEntry> extractDictionaryEntries(PdfDictionary dict, int depth) {
        List<CosEntry> entries = new ArrayList<>();
        int count = 0;
        for (PdfName key : dict.keySet()) {
            if (count >= MAX_COLLECTION_ENTRIES) {
                entries.add(new CosEntry(
                        "...",
                        "TRUNCATED",
                        "仅展示前 " + MAX_COLLECTION_ENTRIES + " 项（共 " + dict.size() + " 项）",
                        null, null, null, List.of()));
                break;
            }
            count++;
            PdfObject raw = dict.get(key, false);
            entries.add(toEntry("/" + key.getValue(), raw, depth));
        }
        return List.copyOf(entries);
    }

    private static List<CosEntry> extractArrayEntries(PdfArray arr, int depth) {
        List<CosEntry> entries = new ArrayList<>();
        int limit = Math.min(arr.size(), MAX_COLLECTION_ENTRIES);
        for (int i = 0; i < limit; i++) {
            PdfObject raw = arr.get(i, false);
            entries.add(toEntry("[" + i + "]", raw, depth));
        }
        if (arr.size() > MAX_COLLECTION_ENTRIES) {
            entries.add(new CosEntry(
                    "...",
                    "TRUNCATED",
                    "仅展示前 " + MAX_COLLECTION_ENTRIES + " 项（共 " + arr.size() + " 项）",
                    null, null, null, List.of()));
        }
        return List.copyOf(entries);
    }

    private static CosEntry toEntry(String key, PdfObject raw, int depth) {
        if (raw == null || raw instanceof PdfNull) {
            return new CosEntry(key, "NULL", "null", null, null, null, List.of());
        }
        if (raw instanceof PdfIndirectReference ref) {
            int n = ref.getObjNumber();
            int g = ref.getGenNumber();
            String label = n + " " + g + " R";
            String hint = label;
            try {
                PdfObject resolved = ref.getRefersTo(true);
                if (resolved != null) {
                    hint = label + " · " + summarizeObject(resolved);
                }
            } catch (RuntimeException ignored) {
                // Keep plain reference label
            }
            return new CosEntry(key, "REF", hint, n, g, label, List.of());
        }
        PdfIndirectReference ownRef = raw.getIndirectReference();
        if (ownRef != null && ownRef.getObjNumber() > 0 && depth > 0) {
            int n = ownRef.getObjNumber();
            int g = ownRef.getGenNumber();
            String label = n + " " + g + " R";
            return new CosEntry(key, "REF", label + " · " + summarizeObject(raw), n, g, label, List.of());
        }

        List<CosEntry> inline = List.of();
        if (depth < MAX_INLINE_DEPTH) {
            if (raw instanceof PdfDictionary subDict) {
                inline = extractDictionaryEntries(subDict, depth + 1);
            } else if (raw instanceof PdfArray subArr) {
                inline = extractArrayEntries(subArr, depth + 1);
            }
        }
        return new CosEntry(key, objectType(raw), summarizeObject(raw), null, null, null, inline);
    }

    private static boolean isExpandable(PdfObject obj) {
        if (obj instanceof PdfDictionary dict) {
            return !dict.isEmpty();
        }
        if (obj instanceof PdfArray arr) {
            return !arr.isEmpty();
        }
        return false;
    }

    private static String objectType(PdfObject obj) {
        if (obj instanceof PdfStream) {
            return "STREAM";
        }
        if (obj instanceof PdfDictionary) {
            return "DICTIONARY";
        }
        if (obj instanceof PdfArray) {
            return "ARRAY";
        }
        if (obj instanceof PdfName) {
            return "NAME";
        }
        if (obj instanceof PdfString) {
            return "STRING";
        }
        if (obj instanceof PdfNumber) {
            return "NUMBER";
        }
        if (obj instanceof PdfBoolean) {
            return "BOOLEAN";
        }
        if (obj instanceof PdfLiteral) {
            return "LITERAL";
        }
        if (obj instanceof PdfIndirectReference) {
            return "REF";
        }
        return "NULL";
    }

    private static String summarizeObject(PdfObject obj) {
        if (obj == null || obj instanceof PdfNull) {
            return "null";
        }
        if (obj instanceof PdfStream stream) {
            PdfName type = stream.getAsName(PdfName.Type);
            PdfName subtype = stream.getAsName(PdfName.Subtype);
            StringBuilder sb = new StringBuilder("<<stream");
            if (type != null) {
                sb.append(" /Type /").append(type.getValue());
            }
            if (subtype != null) {
                sb.append(" /Subtype /").append(subtype.getValue());
            }
            long len = Math.max(0L, stream.getLength());
            sb.append(", ").append(len).append(" bytes>>");
            return sb.toString();
        }
        if (obj instanceof PdfDictionary dict) {
            PdfName type = dict.getAsName(PdfName.Type);
            PdfName subtype = dict.getAsName(PdfName.Subtype);
            StringBuilder sb = new StringBuilder("<<dict");
            if (type != null) {
                sb.append(" /").append(type.getValue());
            }
            if (subtype != null) {
                sb.append(" /").append(subtype.getValue());
            }
            sb.append(" (").append(dict.size()).append(" 键)>>");
            return sb.toString();
        }
        if (obj instanceof PdfArray arr) {
            return "[array (" + arr.size() + " 项)]";
        }
        if (obj instanceof PdfName name) {
            return "/" + name.getValue();
        }
        if (obj instanceof PdfString str) {
            String value = str.toUnicodeString();
            if (value.length() > 160) {
                value = value.substring(0, 160) + "…";
            }
            return "(" + sanitizeDisplay(value) + ")";
        }
        if (obj instanceof PdfNumber num) {
            return num.toString();
        }
        if (obj instanceof PdfBoolean bool) {
            return Boolean.toString(bool.getValue());
        }
        if (obj instanceof PdfLiteral lit) {
            return sanitizeDisplay(lit.toString());
        }
        return obj.toString();
    }

    private static String sanitizeDisplay(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t') {
                sb.append(' ');
            } else if (ch >= 0x20 && ch != 0x7F) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static StreamPreview buildStreamPreview(PdfStream stream) {
        String filter = extractFilterNames(stream.get(PdfName.Filter));
        long compressedBytes = Math.max(0L, stream.getLength());
        byte[] decoded = null;
        boolean decodeFailed = false;
        try {
            decoded = stream.getBytes(true);
        } catch (RuntimeException ignored) {
            decodeFailed = true;
            try {
                decoded = stream.getBytes(false);
            } catch (RuntimeException ignoredRaw) {
                decoded = new byte[0];
            }
        }
        if (decoded == null) {
            decoded = new byte[0];
        }
        long decodedBytes = decoded.length;
        PdfName subtype = stream.getAsName(PdfName.Subtype);
        boolean binary = decodeFailed
                || (subtype != null && BINARY_STREAM_SUBTYPES.contains(subtype))
                || !looksLikeText(decoded);

        if (binary) {
            int limit = Math.min(decoded.length, MAX_STREAM_HEX_BYTES);
            return new StreamPreview(
                    filter,
                    compressedBytes,
                    decodedBytes,
                    true,
                    limit < decoded.length,
                    hexDump(decoded, limit));
        }

        int limit = Math.min(decoded.length, MAX_STREAM_TEXT_BYTES);
        String text = new String(decoded, 0, limit, StandardCharsets.UTF_8);
        return new StreamPreview(
                filter,
                compressedBytes,
                decodedBytes,
                false,
                limit < decoded.length,
                text);
    }

    private static boolean looksLikeText(byte[] data) {
        if (data.length == 0) {
            return true;
        }
        int sample = Math.min(data.length, 512);
        int printable = 0;
        for (int i = 0; i < sample; i++) {
            int b = data[i] & 0xFF;
            if (b == '\n' || b == '\r' || b == '\t' || (b >= 0x20 && b <= 0x7E) || b >= 0x80) {
                printable++;
            }
        }
        return (printable * 100) / sample >= 85;
    }

    private static String hexDump(byte[] data, int limit) {
        StringBuilder out = new StringBuilder();
        for (int offset = 0; offset < limit; offset += 16) {
            out.append(String.format("%08X  ", offset));
            int rowEnd = Math.min(offset + 16, limit);
            for (int i = offset; i < offset + 16; i++) {
                if (i < rowEnd) {
                    out.append(String.format("%02X ", data[i] & 0xFF));
                } else {
                    out.append("   ");
                }
                if (i == offset + 7) {
                    out.append(' ');
                }
            }
            out.append(" |");
            for (int i = offset; i < rowEnd; i++) {
                int b = data[i] & 0xFF;
                out.append(b >= 0x20 && b <= 0x7E ? (char) b : '.');
            }
            out.append("|\n");
        }
        return out.toString();
    }

    private static String extractFilterNames(PdfObject filter) {
        if (filter instanceof PdfName name) {
            return "/" + name.getValue();
        }
        if (filter instanceof PdfArray arr) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                PdfName n = arr.getAsName(i);
                if (n != null) {
                    names.add("/" + n.getValue());
                }
            }
            return names.isEmpty() ? null : String.join(" -> ", names);
        }
        return null;
    }

    private static String resolveXrefType(PdfDocument document) {
        try {
            PdfReader reader = document.getReader();
            if (reader != null && reader.hasHybridXref()) {
                return "HYBRID";
            }
            if ((reader != null && reader.hasXrefStm())
                    || PdfName.XRef.equals(document.getTrailer().getAsName(PdfName.Type))) {
                return "XREF_STREAM";
            }
            return "XREF_TABLE";
        } catch (RuntimeException ignored) {
            return "UNKNOWN";
        }
    }

    public record CosEntry(
            String key,
            String valueType,
            String summary,
            Integer refObjNum,
            Integer refGenNum,
            String refLabel,
            List<CosEntry> inlineEntries) {
        public CosEntry {
            inlineEntries = inlineEntries == null ? List.of() : List.copyOf(inlineEntries);
        }
    }

    public record PageRef(int pageNumber, int objNum, int genNum, String objRef) {
    }

    public record CosObjectSummary(
            int objNum,
            int genNum,
            String objRef,
            String type,
            String summary,
            boolean expandable,
            Long streamBytes) {
    }

    public record CosRoot(
            String xrefType,
            int objectCount,
            Integer catalogObjNum,
            Integer catalogGenNum,
            Integer infoObjNum,
            Integer infoGenNum,
            List<CosEntry> trailerEntries,
            List<PageRef> pages,
            List<CosObjectSummary> objects,
            boolean objectsTruncated) {
        public CosRoot {
            trailerEntries = trailerEntries == null ? List.of() : List.copyOf(trailerEntries);
            pages = pages == null ? List.of() : List.copyOf(pages);
            objects = objects == null ? List.of() : List.copyOf(objects);
        }
    }

    public record StreamPreview(
            String filter,
            long compressedBytes,
            long decodedBytes,
            boolean binary,
            boolean truncated,
            String content) {
    }

    public record CosNode(
            int objNum,
            int genNum,
            String objRef,
            String type,
            String summary,
            List<CosEntry> entries,
            StreamPreview stream) {
    }
}
