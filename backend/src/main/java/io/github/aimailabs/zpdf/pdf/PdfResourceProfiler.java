package io.github.aimailabs.zpdf.pdf;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfStream;
import org.springframework.stereotype.Component;

/**
 * PDF 资源与体积组成审计器：扫描字体嵌入与 ToUnicode 状态、图片尺寸与压缩编码、
 * 各分类流对象体积构成及 Top 15 最大间接流对象。
 */
@Component
public class PdfResourceProfiler {
    private static final int MAX_FORM_DEPTH = 8;
    private static final int MAX_FONTS = 500;
    private static final int MAX_IMAGES = 1_000;
    private static final int MAX_TOP_OBJECTS = 15;
    private static final int MAX_FONT_PAGES = 20;
    private static final Pattern SUBSET_PREFIX = Pattern.compile("^[A-Z]{6}\\+.+");
    private static final Set<String> STANDARD_14 = Set.of(
            "Courier", "Courier-Bold", "Courier-Oblique", "Courier-BoldOblique",
            "Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique",
            "Times-Roman", "Times-Bold", "Times-Italic", "Times-BoldItalic",
            "Symbol", "ZapfDingbats");
    private static final PdfName TO_UNICODE = new PdfName("ToUnicode");
    private static final PdfName FONT_FILE = new PdfName("FontFile");
    private static final PdfName FONT_FILE_2 = new PdfName("FontFile2");
    private static final PdfName FONT_FILE_3 = new PdfName("FontFile3");

    private final PdfInspection inspection;

    public PdfResourceProfiler(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public ResourceProfile profile(Path path, long fileBytes) {
        return inspection.read(path, (document, checkDeadline) -> {
            int pageCount = document.getNumberOfPages();
            int totalObjects = Math.max(0, document.getNumberOfPdfObjects());

            Map<PdfObject, String> streamCategories = new HashMap<>();
            Map<String, FontAccumulator> fontMap = new LinkedHashMap<>();
            List<ImageEntry> images = new ArrayList<>();
            Set<PdfDictionary> visitedImageForms = new HashSet<>();

            collectDocumentSpecialStreams(document, streamCategories);

            for (int pageNum = 1; pageNum <= pageCount; pageNum++) {
                checkDeadline.run();
                PdfPage page = document.getPage(pageNum);
                collectPageContentStreams(page, streamCategories);
                PdfDictionary resources = page.getPdfObject().getAsDictionary(PdfName.Resources);
                if (resources != null) {
                    collectFontsFromResources(resources, pageNum, fontMap, streamCategories, new HashSet<>(), 0);
                    collectImagesFromResources(resources, pageNum, images, streamCategories, visitedImageForms, 0);
                }
                collectAnnotationStreams(page, fontMap, streamCategories);
            }

            Map<String, BucketStats> bucketStats = initBuckets();
            List<LargeObject> streamObjects = new ArrayList<>();

            for (int objNum = 1; objNum < totalObjects; objNum++) {
                if ((objNum & 0x3F) == 0) {
                    checkDeadline.run();
                }
                PdfObject obj;
                try {
                    obj = document.getPdfObject(objNum);
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (!(obj instanceof PdfStream stream)) {
                    continue;
                }
                int genNum = stream.getIndirectReference() != null ? stream.getIndirectReference().getGenNumber() : 0;
                String objRef = objNum + " " + genNum + " R";
                long compressed = safeCompressedLength(stream);
                long uncompressed = safeUncompressedLength(stream);
                String category = classifyStream(stream, streamCategories);

                BucketStats bucket = bucketStats.getOrDefault(category, bucketStats.get("OTHER"));
                bucket.add(compressed, uncompressed);

                PdfName subtypeName = stream.getAsName(PdfName.Subtype);
                if (subtypeName == null) {
                    subtypeName = stream.getAsName(PdfName.Type);
                }
                streamObjects.add(new LargeObject(
                        objNum,
                        genNum,
                        objRef,
                        category,
                        subtypeName != null ? subtypeName.getValue() : null,
                        compressed,
                        uncompressed));
            }

            streamObjects.sort(Comparator.comparingLong(LargeObject::compressedBytes).reversed());
            List<LargeObject> topObjects = streamObjects.size() > MAX_TOP_OBJECTS
                    ? List.copyOf(streamObjects.subList(0, MAX_TOP_OBJECTS))
                    : List.copyOf(streamObjects);

            long totalStreamBytes = bucketStats.values().stream()
                    .mapToLong(b -> b.compressedBytes)
                    .sum();
            long structuralOverhead = Math.max(0L, fileBytes - totalStreamBytes);
            List<SizeBucket> buckets = new ArrayList<>();
            for (BucketStats stats : bucketStats.values()) {
                if (stats.objectCount > 0 || stats.compressedBytes > 0) {
                    buckets.add(stats.toRecord());
                }
            }
            if (structuralOverhead > 0) {
                buckets.add(new SizeBucket("STRUCTURE", "结构/字典/交叉引用", structuralOverhead, structuralOverhead, 0));
            }

            List<FontEntry> fonts = fontMap.values().stream()
                    .limit(MAX_FONTS)
                    .map(FontAccumulator::toRecord)
                    .toList();

            return new ResourceProfile(
                    fileBytes,
                    pageCount,
                    totalObjects,
                    totalStreamBytes,
                    List.copyOf(buckets),
                    topObjects,
                    fonts,
                    List.copyOf(images));
        });
    }

    private static void collectDocumentSpecialStreams(PdfDocument document, Map<PdfObject, String> streamCategories) {
        PdfDictionary catalog = document.getCatalog().getPdfObject();
        PdfObject metaObj = catalog.get(PdfName.Metadata);
        if (metaObj instanceof PdfStream) {
            streamCategories.putIfAbsent(metaObj, "METADATA");
        }
        PdfDictionary form = catalog.getAsDictionary(PdfName.AcroForm);
        if (form != null) {
            PdfObject xfa = form.get(PdfName.XFA);
            if (xfa instanceof PdfStream) {
                streamCategories.putIfAbsent(xfa, "XFA");
            } else if (xfa instanceof PdfArray arr) {
                for (int i = 0; i < arr.size(); i++) {
                    PdfObject item = arr.get(i);
                    if (item instanceof PdfStream) {
                        streamCategories.putIfAbsent(item, "XFA");
                    }
                }
            }
            PdfDictionary dr = form.getAsDictionary(PdfName.DR);
            if (dr != null) {
                PdfDictionary fontDict = dr.getAsDictionary(PdfName.Font);
                if (fontDict != null) {
                    for (PdfName key : fontDict.keySet()) {
                        PdfDictionary f = fontDict.getAsDictionary(key);
                        if (f != null) {
                            markFontStreams(f, streamCategories);
                        }
                    }
                }
            }
        }
    }

    private static void collectPageContentStreams(PdfPage page, Map<PdfObject, String> streamCategories) {
        int count = page.getContentStreamCount();
        for (int i = 0; i < count; i++) {
            PdfStream content = page.getContentStream(i);
            if (content != null) {
                streamCategories.putIfAbsent(content, "CONTENT_STREAMS");
            }
        }
    }

    private static void collectAnnotationStreams(
            PdfPage page,
            Map<String, FontAccumulator> fontMap,
            Map<PdfObject, String> streamCategories) {
        PdfArray annots = page.getPdfObject().getAsArray(PdfName.Annots);
        if (annots == null) {
            return;
        }
        for (int i = 0; i < annots.size(); i++) {
            PdfDictionary annot = annots.getAsDictionary(i);
            if (annot == null) {
                continue;
            }
            PdfDictionary ap = annot.getAsDictionary(PdfName.AP);
            if (ap == null) {
                continue;
            }
            for (PdfName apKey : List.of(PdfName.N, PdfName.R, PdfName.D)) {
                PdfObject entry = ap.get(apKey);
                if (entry instanceof PdfStream apStream) {
                    streamCategories.putIfAbsent(apStream, "APPEARANCES");
                    PdfDictionary res = apStream.getAsDictionary(PdfName.Resources);
                    if (res != null) {
                        collectFontsFromResources(res, page.getDocument().getPageNumber(page), fontMap,
                                streamCategories, new HashSet<>(), 1);
                    }
                } else if (entry instanceof PdfDictionary subMap) {
                    for (PdfName state : subMap.keySet()) {
                        PdfStream apStream = subMap.getAsStream(state);
                        if (apStream != null) {
                            streamCategories.putIfAbsent(apStream, "APPEARANCES");
                        }
                    }
                }
            }
        }
    }

    private static void collectFontsFromResources(
            PdfDictionary resources,
            int pageNumber,
            Map<String, FontAccumulator> fontMap,
            Map<PdfObject, String> streamCategories,
            Set<PdfDictionary> visitedRes,
            int depth) {
        if (depth > MAX_FORM_DEPTH || resources == null || !visitedRes.add(resources)) {
            return;
        }
        PdfDictionary fonts = resources.getAsDictionary(PdfName.Font);
        if (fonts != null) {
            for (PdfName resKey : fonts.keySet()) {
                PdfDictionary fontDict = fonts.getAsDictionary(resKey);
                if (fontDict == null) {
                    continue;
                }
                markFontStreams(fontDict, streamCategories);
                String objRef = refString(fontDict);
                PdfName baseFont = fontDict.getAsName(PdfName.BaseFont);
                String name = baseFont != null ? baseFont.getValue() : resKey.getValue();
                String key = objRef != null ? objRef : (name + "|" + resKey.getValue());

                FontAccumulator acc = fontMap.get(key);
                if (acc == null) {
                    if (fontMap.size() >= MAX_FONTS) {
                        continue;
                    }
                    acc = inspectFont(fontDict, objRef, name);
                    fontMap.put(key, acc);
                }
                acc.addPage(pageNumber);
            }
        }
        PdfDictionary xobjects = resources.getAsDictionary(PdfName.XObject);
        if (xobjects != null) {
            for (PdfName key : xobjects.keySet()) {
                PdfStream xo = xobjects.getAsStream(key);
                if (xo != null && PdfName.Form.equals(xo.getAsName(PdfName.Subtype))) {
                    PdfDictionary subRes = xo.getAsDictionary(PdfName.Resources);
                    if (subRes != null) {
                        collectFontsFromResources(subRes, pageNumber, fontMap, streamCategories, visitedRes, depth + 1);
                    }
                }
            }
        }
    }

    private static FontAccumulator inspectFont(PdfDictionary fontDict, String objRef, String name) {
        PdfName subtypeName = fontDict.getAsName(PdfName.Subtype);
        String subtype = subtypeName != null ? subtypeName.getValue() : "Unknown";
        String encoding = extractEncodingName(fontDict.get(PdfName.Encoding));
        boolean hasToUnicode = fontDict.containsKey(TO_UNICODE);
        boolean subset = name != null && SUBSET_PREFIX.matcher(name).matches();
        boolean standard14 = name != null && STANDARD_14.contains(name);

        PdfDictionary descriptor = fontDict.getAsDictionary(PdfName.FontDescriptor);
        if (descriptor == null && PdfName.Type0.equals(subtypeName)) {
            PdfArray descendants = fontDict.getAsArray(PdfName.DescendantFonts);
            if (descendants != null && !descendants.isEmpty()) {
                PdfDictionary cidFont = descendants.getAsDictionary(0);
                if (cidFont != null) {
                    descriptor = cidFont.getAsDictionary(PdfName.FontDescriptor);
                }
            }
        }

        PdfStream fontStream = findEmbeddedFontStream(descriptor);
        boolean embedded = fontStream != null;
        long streamBytes = fontStream != null ? safeCompressedLength(fontStream) : 0L;

        return new FontAccumulator(
                objRef,
                name != null ? name : "Unnamed",
                subtype,
                encoding,
                embedded,
                subset,
                hasToUnicode,
                standard14,
                streamBytes);
    }

    private static void markFontStreams(PdfDictionary fontDict, Map<PdfObject, String> streamCategories) {
        PdfObject toUnicode = fontDict.get(TO_UNICODE);
        if (toUnicode instanceof PdfStream) {
            streamCategories.putIfAbsent(toUnicode, "FONTS");
        }
        PdfDictionary descriptor = fontDict.getAsDictionary(PdfName.FontDescriptor);
        if (descriptor != null) {
            markDescriptorStreams(descriptor, streamCategories);
        }
        PdfArray descendants = fontDict.getAsArray(PdfName.DescendantFonts);
        if (descendants != null) {
            for (int i = 0; i < descendants.size(); i++) {
                PdfDictionary cid = descendants.getAsDictionary(i);
                if (cid != null) {
                    PdfDictionary cidDesc = cid.getAsDictionary(PdfName.FontDescriptor);
                    if (cidDesc != null) {
                        markDescriptorStreams(cidDesc, streamCategories);
                    }
                    PdfObject cidToGid = cid.get(PdfName.CIDToGIDMap);
                    if (cidToGid instanceof PdfStream) {
                        streamCategories.putIfAbsent(cidToGid, "FONTS");
                    }
                }
            }
        }
    }

    private static void markDescriptorStreams(PdfDictionary descriptor, Map<PdfObject, String> streamCategories) {
        for (PdfName key : List.of(FONT_FILE, FONT_FILE_2, FONT_FILE_3)) {
            PdfObject obj = descriptor.get(key);
            if (obj instanceof PdfStream) {
                streamCategories.putIfAbsent(obj, "FONTS");
            }
        }
    }

    private static PdfStream findEmbeddedFontStream(PdfDictionary descriptor) {
        if (descriptor == null) {
            return null;
        }
        for (PdfName key : List.of(FONT_FILE, FONT_FILE_2, FONT_FILE_3)) {
            PdfStream s = descriptor.getAsStream(key);
            if (s != null) {
                return s;
            }
        }
        return null;
    }

    private static void collectImagesFromResources(
            PdfDictionary resources,
            int pageNumber,
            List<ImageEntry> images,
            Map<PdfObject, String> streamCategories,
            Set<PdfDictionary> visitedForms,
            int depth) {
        if (depth > MAX_FORM_DEPTH || resources == null || images.size() >= MAX_IMAGES) {
            return;
        }
        PdfDictionary xobjects = resources.getAsDictionary(PdfName.XObject);
        if (xobjects == null) {
            return;
        }
        for (PdfName resKey : xobjects.keySet()) {
            if (images.size() >= MAX_IMAGES) {
                break;
            }
            PdfStream xo = xobjects.getAsStream(resKey);
            if (xo == null) {
                continue;
            }
            PdfName subtype = xo.getAsName(PdfName.Subtype);
            if (PdfName.Image.equals(subtype)) {
                streamCategories.putIfAbsent(xo, "IMAGES");
                PdfNumber w = xo.getAsNumber(PdfName.Width);
                PdfNumber h = xo.getAsNumber(PdfName.Height);
                PdfNumber bpc = xo.getAsNumber(PdfName.BitsPerComponent);
                images.add(new ImageEntry(
                        refString(xo),
                        resKey.getValue(),
                        pageNumber,
                        w != null ? w.intValue() : 0,
                        h != null ? h.intValue() : 0,
                        bpc != null ? bpc.intValue() : null,
                        extractColorSpace(xo.get(PdfName.ColorSpace)),
                        extractFilterNames(xo.get(PdfName.Filter)),
                        safeCompressedLength(xo)));
            } else if (PdfName.Form.equals(subtype) && visitedForms.add(xo)) {
                PdfDictionary subRes = xo.getAsDictionary(PdfName.Resources);
                if (subRes != null) {
                    collectImagesFromResources(subRes, pageNumber, images, streamCategories, visitedForms, depth + 1);
                }
            }
        }
    }

    private static String classifyStream(PdfStream stream, Map<PdfObject, String> streamCategories) {
        String direct = streamCategories.get(stream);
        if (direct != null) {
            return direct;
        }
        PdfName subtype = stream.getAsName(PdfName.Subtype);
        PdfName type = stream.getAsName(PdfName.Type);
        if (PdfName.Image.equals(subtype)) {
            return "IMAGES";
        }
        if (PdfName.XML.equals(subtype) || PdfName.Metadata.equals(type)) {
            return "METADATA";
        }
        if (PdfName.XRef.equals(type) || PdfName.ObjStm.equals(type)) {
            return "XREF_OBJSTM";
        }
        if (PdfName.EmbeddedFile.equals(type)) {
            return "EMBEDDED_FILES";
        }
        if (PdfName.Form.equals(subtype)) {
            return "CONTENT_STREAMS";
        }
        return "OTHER";
    }

    private static Map<String, BucketStats> initBuckets() {
        Map<String, BucketStats> map = new LinkedHashMap<>();
        map.put("IMAGES", new BucketStats("IMAGES", "图片与图像流"));
        map.put("FONTS", new BucketStats("FONTS", "嵌入字体与 CMap"));
        map.put("CONTENT_STREAMS", new BucketStats("CONTENT_STREAMS", "页面内容与 Form XObject"));
        map.put("APPEARANCES", new BucketStats("APPEARANCES", "表单与签章外观流"));
        map.put("XFA", new BucketStats("XFA", "XFA 模板与数据 XML"));
        map.put("METADATA", new BucketStats("METADATA", "XMP 元数据流"));
        map.put("XREF_OBJSTM", new BucketStats("XREF_OBJSTM", "交叉引用与对象流"));
        map.put("EMBEDDED_FILES", new BucketStats("EMBEDDED_FILES", "内嵌附件"));
        map.put("OTHER", new BucketStats("OTHER", "其他流对象"));
        return map;
    }

    private static long safeCompressedLength(PdfStream stream) {
        try {
            long len = stream.getLength();
            if (len > 0) {
                return len;
            }
            byte[] raw = stream.getBytes(false);
            return raw != null ? raw.length : 0L;
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static long safeUncompressedLength(PdfStream stream) {
        try {
            byte[] decoded = stream.getBytes(true);
            return decoded != null ? decoded.length : 0L;
        } catch (RuntimeException ignored) {
            return safeCompressedLength(stream);
        }
    }

    private static String refString(PdfObject obj) {
        if (obj == null) {
            return null;
        }
        PdfIndirectReference ref = obj.getIndirectReference();
        if (ref == null) {
            return null;
        }
        return ref.getObjNumber() + " " + ref.getGenNumber() + " R";
    }

    private static String extractEncodingName(PdfObject enc) {
        if (enc instanceof PdfName name) {
            return name.getValue();
        }
        if (enc instanceof PdfDictionary dict) {
            PdfName base = dict.getAsName(PdfName.BaseEncoding);
            return base != null ? base.getValue() + " (+Diff)" : "Custom";
        }
        return null;
    }

    private static String extractColorSpace(PdfObject cs) {
        if (cs instanceof PdfName name) {
            return name.getValue();
        }
        if (cs instanceof PdfArray arr && !arr.isEmpty()) {
            PdfName first = arr.getAsName(0);
            return first != null ? first.getValue() : "Array";
        }
        return null;
    }

    private static String extractFilterNames(PdfObject filter) {
        if (filter instanceof PdfName name) {
            return name.getValue();
        }
        if (filter instanceof PdfArray arr) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                PdfName n = arr.getAsName(i);
                if (n != null) {
                    names.add(n.getValue());
                }
            }
            return names.isEmpty() ? null : String.join(" -> ", names);
        }
        return null;
    }

    private static final class BucketStats {
        private final String key;
        private final String label;
        private long compressedBytes;
        private long uncompressedBytes;
        private int objectCount;

        private BucketStats(String key, String label) {
            this.key = key;
            this.label = label;
        }

        private void add(long compressed, long uncompressed) {
            this.compressedBytes += Math.max(0L, compressed);
            this.uncompressedBytes += Math.max(0L, uncompressed);
            this.objectCount += 1;
        }

        private SizeBucket toRecord() {
            return new SizeBucket(key, label, compressedBytes, uncompressedBytes, objectCount);
        }
    }

    private static final class FontAccumulator {
        private final String objRef;
        private final String name;
        private final String subtype;
        private final String encoding;
        private final boolean embedded;
        private final boolean subset;
        private final boolean hasToUnicode;
        private final boolean standard14;
        private final long streamBytes;
        private final Set<Integer> pageNumbers = new LinkedHashSet<>();

        private FontAccumulator(
                String objRef,
                String name,
                String subtype,
                String encoding,
                boolean embedded,
                boolean subset,
                boolean hasToUnicode,
                boolean standard14,
                long streamBytes) {
            this.objRef = objRef;
            this.name = name;
            this.subtype = subtype;
            this.encoding = encoding;
            this.embedded = embedded;
            this.subset = subset;
            this.hasToUnicode = hasToUnicode;
            this.standard14 = standard14;
            this.streamBytes = streamBytes;
        }

        private void addPage(int pageNumber) {
            if (pageNumber > 0) {
                pageNumbers.add(pageNumber);
            }
        }

        private FontEntry toRecord() {
            List<Integer> pages = pageNumbers.stream().sorted().limit(MAX_FONT_PAGES).toList();
            return new FontEntry(
                    objRef, name, subtype, encoding, embedded, subset, hasToUnicode,
                    standard14, streamBytes, pages, pageNumbers.size());
        }
    }

    public record SizeBucket(
            String key,
            String label,
            long compressedBytes,
            long uncompressedBytes,
            int objectCount) {
    }

    public record LargeObject(
            int objNum,
            int genNum,
            String objRef,
            String category,
            String subtype,
            long compressedBytes,
            long uncompressedBytes) {
    }

    public record FontEntry(
            String objRef,
            String name,
            String subtype,
            String encoding,
            boolean embedded,
            boolean subset,
            boolean hasToUnicode,
            boolean standard14,
            long streamBytes,
            List<Integer> pages,
            int pageCount) {
    }

    public record ImageEntry(
            String objRef,
            String resourceName,
            int pageNumber,
            int pixelWidth,
            int pixelHeight,
            Integer bitsPerComponent,
            String colorSpace,
            String filter,
            long compressedBytes) {
    }

    public record ResourceProfile(
            long fileBytes,
            int pageCount,
            int totalObjects,
            long totalStreamBytes,
            List<SizeBucket> buckets,
            List<LargeObject> topObjects,
            List<FontEntry> fonts,
            List<ImageEntry> images) {
    }
}
