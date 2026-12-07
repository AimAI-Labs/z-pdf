package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.ReaderProperties;
import com.itextpdf.kernel.pdf.annot.PdfWidgetAnnotation;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import com.itextpdf.signatures.SignatureUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 签章定位分析器：识别 PDF 中已签数字签名的定位方式（预置签名域、关键字锚定、坐标落章、骑缝章、不可见签名等）与章位区域信息。
 */
@Component
public class PdfSignatureLocator {
    private static final Logger log = LoggerFactory.getLogger(PdfSignatureLocator.class);
    private static final int MAX_SIGNATURES = 32;
    private static final int MAX_PRIOR_EOF_PROBES = 3;
    private static final int MAX_XOBJECT_DEPTH = 6;
    private static final int MAX_ANCHOR_CHARS = 40;
    private static final double MIN_VISIBLE_SIZE_PT = 0.5;
    private static final float EDGE_THRESHOLD_PT = 12f;
    private static final float LINE_Y_TOLERANCE_PT = 4f;
    private static final PdfName USAGE_RIGHTS = new PdfName("UR");

    private final PdfInspection inspection;

    public PdfSignatureLocator(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public List<SignatureLocation> inspect(Path pdfPath) {
        return inspection.read(pdfPath, document -> analyze(document, pdfPath));
    }

    /**
     * 在已打开的 PdfDocument 上分析签章定位方式（避免重复申请 PdfInspection 解析信号量）。
     */
    public List<SignatureLocation> analyze(PdfDocument document, Path pdfPath) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(document, false);
        Map<String, PdfFormField> allFields = form == null ? Map.of() : form.getAllFormFields();
        List<String> signedFieldNames = collectSignedFieldNames(document, allFields);

        if (signedFieldNames.isEmpty()) {
            SignatureLocation permsLocation = inspectCatalogPermsOnly(document);
            return permsLocation == null ? List.of() : List.of(permsLocation);
        }

        Map<PdfDictionary, Integer> widgetPages = indexWidgetPages(document);
        PdfDictionary perms = document.getCatalog().getPdfObject().getAsDictionary(PdfName.Perms);
        Map<Integer, List<TextLine>> pageTextCache = new HashMap<>();
        RevisionContext revisionContext = null;

        List<SignatureLocation> results = new ArrayList<>(signedFieldNames.size());
        for (String name : signedFieldNames) {
            PdfFormField field = allFields.get(name);
            PdfDictionary sigDict = resolveSignatureDictionary(field);
            SignatureKind signatureKind = resolveSignatureKind(sigDict, perms);

            WidgetSummary widgetSummary = inspectFieldWidgets(document, field, widgetPages);
            boolean visible = widgetSummary.visible();
            if (visible && revisionContext == null) {
                revisionContext = RevisionContext.load(pdfPath);
            }

            String anchorText = null;
            if (visible && !widgetSummary.regions().isEmpty()) {
                anchorText = findCoveredAnchorText(document, widgetSummary.regions().getFirst(), pageTextCache);
            }

            PriorRevisionCheck priorCheck = visible
                    ? revisionContext.checkFieldPriorToSign(name, sigDict)
                    : PriorRevisionCheck.NONE;

            Classification classification = classify(
                    visible,
                    widgetSummary.regions(),
                    priorCheck,
                    anchorText);

            results.add(new SignatureLocation(
                    name,
                    classification.locateMethod(),
                    classification.inferred(),
                    signatureKind,
                    visible,
                    widgetSummary.hasAppearance(),
                    widgetSummary.hasSealImage(),
                    anchorText,
                    classification.evidence(),
                    widgetSummary.regions()));
        }
        return List.copyOf(results);
    }

    private static List<String> collectSignedFieldNames(PdfDocument document, Map<String, PdfFormField> allFields) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        SignatureUtil util = new SignatureUtil(document);
        for (String name : util.getSignatureNames()) {
            if (names.size() >= MAX_SIGNATURES) {
                break;
            }
            if (name != null && !name.isBlank()) {
                names.add(name);
            }
        }
        for (var entry : allFields.entrySet()) {
            if (names.size() >= MAX_SIGNATURES) {
                break;
            }
            String name = entry.getKey();
            PdfFormField field = entry.getValue();
            if (name == null || name.isBlank() || !field.getChildFormFields().isEmpty()) {
                continue;
            }
            if (isSignedField(field)) {
                names.add(name);
            }
        }
        return List.copyOf(names);
    }

    private static boolean isSignedField(PdfFormField field) {
        PdfDictionary dict = field.getPdfObject();
        PdfObject value = dict.get(PdfName.V);
        if (value == null || value.isNull()) {
            return false;
        }
        return PdfName.Sig.equals(field.getFormType())
                || (value instanceof PdfDictionary sig && sig.containsKey(PdfName.ByteRange));
    }

    private static PdfDictionary resolveSignatureDictionary(PdfFormField field) {
        if (field == null) {
            return null;
        }
        return field.getPdfObject().getAsDictionary(PdfName.V);
    }

    private static SignatureLocation inspectCatalogPermsOnly(PdfDocument document) {
        PdfDictionary perms = document.getCatalog().getPdfObject().getAsDictionary(PdfName.Perms);
        if (perms == null) {
            return null;
        }
        SignatureKind kind = null;
        if (perms.containsKey(PdfName.DocMDP)) {
            kind = SignatureKind.CERTIFICATION;
        } else if (perms.containsKey(PdfName.UR3) || perms.containsKey(USAGE_RIGHTS)) {
            kind = SignatureKind.USAGE_RIGHTS;
        }
        if (kind == null) {
            return null;
        }
        return new SignatureLocation(
                "DocPerms",
                LocateMethod.DOC_PERMS_ONLY,
                false,
                kind,
                false,
                false,
                false,
                null,
                "文档目录 /Perms 包含权限或认证签名字典，无常规可视签名域",
                List.of());
    }

    private static SignatureKind resolveSignatureKind(PdfDictionary sigDict, PdfDictionary perms) {
        if (sigDict != null && perms != null) {
            if (perms.getAsDictionary(PdfName.DocMDP) == sigDict) {
                return SignatureKind.CERTIFICATION;
            }
            if (perms.getAsDictionary(PdfName.UR3) == sigDict || perms.getAsDictionary(USAGE_RIGHTS) == sigDict) {
                return SignatureKind.USAGE_RIGHTS;
            }
        }
        if (sigDict != null) {
            PdfArray references = sigDict.getAsArray(PdfName.Reference);
            if (references != null) {
                for (int i = 0; i < references.size(); i++) {
                    PdfDictionary ref = references.getAsDictionary(i);
                    if (ref != null && PdfName.DocMDP.equals(ref.getAsName(PdfName.TransformMethod))) {
                        return SignatureKind.CERTIFICATION;
                    }
                }
            }
        }
        return SignatureKind.APPROVAL;
    }

    private static Map<PdfDictionary, Integer> indexWidgetPages(PdfDocument document) {
        Map<PdfDictionary, Integer> pages = new HashMap<>();
        for (int p = 1; p <= document.getNumberOfPages(); p++) {
            PdfArray annots = document.getPage(p).getPdfObject().getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot != null && PdfName.Widget.equals(annot.getAsName(PdfName.Subtype))) {
                    pages.putIfAbsent(annot, p);
                }
            }
        }
        return pages;
    }

    private static WidgetSummary inspectFieldWidgets(
            PdfDocument document,
            PdfFormField field,
            Map<PdfDictionary, Integer> widgetPages) {
        if (field == null) {
            return new WidgetSummary(false, false, false, List.of());
        }
        List<PdfWidgetAnnotation> widgets = field.getWidgets();
        if (widgets.isEmpty()) {
            return new WidgetSummary(false, false, false, List.of());
        }

        List<SignatureRegion> regions = new ArrayList<>();
        boolean hasAppearance = false;
        boolean hasSealImage = false;
        int totalPages = document.getNumberOfPages();

        for (PdfWidgetAnnotation widget : widgets) {
            PdfDictionary widgetDict = widget.getPdfObject();
            int flags = widgetDict.getAsInt(PdfName.F) == null ? 0 : widgetDict.getAsInt(PdfName.F);
            boolean hiddenFlag = (flags & (1 << 1)) != 0 || (flags & (1 << 5)) != 0;

            PdfDictionary ap = widgetDict.getAsDictionary(PdfName.AP);
            PdfObject normalAp = ap == null ? null : ap.get(PdfName.N);
            if (normalAp != null && !normalAp.isNull()) {
                hasAppearance = true;
                if (normalAp instanceof PdfStream normalStream && containsImageXObject(normalStream)) {
                    hasSealImage = true;
                } else if (normalAp instanceof PdfDictionary normalDict) {
                    for (PdfName key : normalDict.keySet()) {
                        PdfStream stream = normalDict.getAsStream(key);
                        if (stream != null && containsImageXObject(stream)) {
                            hasSealImage = true;
                            break;
                        }
                    }
                }
            }

            if (hiddenFlag) {
                continue;
            }

            Integer pageNumber = resolveWidgetPage(document, widget, widgetPages);
            if (pageNumber == null || pageNumber < 1 || pageNumber > totalPages) {
                continue;
            }

            double[] rect = normalizeRect(widget.getRectangle());
            if (rect == null) {
                continue;
            }
            double width = rect[2] - rect[0];
            double height = rect[3] - rect[1];
            if (width <= MIN_VISIBLE_SIZE_PT || height <= MIN_VISIBLE_SIZE_PT) {
                continue;
            }

            PdfPage page = document.getPage(pageNumber);
            PagePosition position = resolvePagePosition(page, rect);
            regions.add(new SignatureRegion(
                    pageNumber - 1,
                    List.of(round2(rect[0]), round2(rect[1]), round2(rect[2]), round2(rect[3])),
                    round2(width),
                    round2(height),
                    position));
        }

        return new WidgetSummary(!regions.isEmpty(), hasAppearance, hasSealImage, List.copyOf(regions));
    }

    private static Integer resolveWidgetPage(
            PdfDocument document,
            PdfWidgetAnnotation widget,
            Map<PdfDictionary, Integer> widgetPages) {
        Integer pageNumber = widgetPages.get(widget.getPdfObject());
        if (pageNumber != null) {
            return pageNumber;
        }
        PdfPage page = widget.getPage();
        if (page != null) {
            int resolved = document.getPageNumber(page);
            if (resolved >= 1) {
                return resolved;
            }
        }
        return null;
    }

    private static double[] normalizeRect(PdfArray array) {
        if (array == null || array.size() != 4) {
            return null;
        }
        double[] values = new double[4];
        for (int i = 0; i < 4; i++) {
            var num = array.getAsNumber(i);
            if (num == null || !Double.isFinite(num.doubleValue())) {
                return null;
            }
            values[i] = num.doubleValue();
        }
        return new double[] {
                Math.min(values[0], values[2]),
                Math.min(values[1], values[3]),
                Math.max(values[0], values[2]),
                Math.max(values[1], values[3])
        };
    }

    private static PagePosition resolvePagePosition(PdfPage page, double[] rect) {
        Rectangle bounds = visibleBounds(page);
        double left = rect[0];
        double bottom = rect[1];
        double right = rect[2];
        double top = rect[3];
        double width = right - left;

        if (width <= bounds.getWidth() * 0.25 && left <= bounds.getLeft() + EDGE_THRESHOLD_PT) {
            return PagePosition.LEFT_EDGE;
        }
        if (width <= bounds.getWidth() * 0.25 && right >= bounds.getRight() - EDGE_THRESHOLD_PT) {
            return PagePosition.RIGHT_EDGE;
        }

        double cx = (left + right) / 2.0;
        double cy = (bottom + top) / 2.0;
        double rx = clampUnit((cx - bounds.getLeft()) / Math.max(1.0, bounds.getWidth()));
        double ry = clampUnit((cy - bounds.getBottom()) / Math.max(1.0, bounds.getHeight()));

        int col = rx < 1.0 / 3.0 ? 0 : (rx < 2.0 / 3.0 ? 1 : 2);
        int row = ry >= 2.0 / 3.0 ? 0 : (ry >= 1.0 / 3.0 ? 1 : 2);

        return switch (row * 3 + col) {
            case 0 -> PagePosition.TOP_LEFT;
            case 1 -> PagePosition.TOP_CENTER;
            case 2 -> PagePosition.TOP_RIGHT;
            case 3 -> PagePosition.MIDDLE_LEFT;
            case 4 -> PagePosition.CENTER;
            case 5 -> PagePosition.MIDDLE_RIGHT;
            case 6 -> PagePosition.BOTTOM_LEFT;
            case 7 -> PagePosition.BOTTOM_CENTER;
            default -> PagePosition.BOTTOM_RIGHT;
        };
    }

    private static Rectangle visibleBounds(PdfPage page) {
        Rectangle crop = page.getCropBox();
        Rectangle media = page.getMediaBox();
        float left = Math.max(crop.getLeft(), media.getLeft());
        float bottom = Math.max(crop.getBottom(), media.getBottom());
        float right = Math.min(crop.getRight(), media.getRight());
        float top = Math.min(crop.getTop(), media.getTop());
        if (right <= left || top <= bottom) {
            return crop;
        }
        return new Rectangle(left, bottom, right - left, top - bottom);
    }

    private static boolean containsImageXObject(PdfStream stream) {
        Set<PdfStream> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return containsImageXObject(stream, visited, 0);
    }

    private static boolean containsImageXObject(PdfStream stream, Set<PdfStream> visited, int depth) {
        if (stream == null || depth > MAX_XOBJECT_DEPTH || !visited.add(stream)) {
            return false;
        }
        if (PdfName.Image.equals(stream.getAsName(PdfName.Subtype))) {
            return true;
        }
        PdfDictionary resources = stream.getAsDictionary(PdfName.Resources);
        if (resources == null) {
            return false;
        }
        PdfDictionary xObjects = resources.getAsDictionary(PdfName.XObject);
        if (xObjects == null) {
            return false;
        }
        for (PdfName name : xObjects.keySet()) {
            PdfStream child = xObjects.getAsStream(name);
            if (child == null) {
                continue;
            }
            PdfName subtype = child.getAsName(PdfName.Subtype);
            if (PdfName.Image.equals(subtype)) {
                return true;
            }
            if (PdfName.Form.equals(subtype) && containsImageXObject(child, visited, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private static String findCoveredAnchorText(
            PdfDocument document,
            SignatureRegion region,
            Map<Integer, List<TextLine>> pageTextCache) {
        int pageNumber = region.pageIndex() + 1;
        List<TextLine> lines = pageTextCache.computeIfAbsent(pageNumber, p -> extractPageLines(document.getPage(p)));
        if (lines.isEmpty()) {
            return null;
        }

        double left = region.rect().get(0);
        double bottom = region.rect().get(1);
        double right = region.rect().get(2);
        double top = region.rect().get(3);
        double w = right - left;
        double h = top - bottom;

        Rectangle fullBox = new Rectangle((float) left, (float) bottom, (float) w, (float) h);
        Rectangle centerBox = new Rectangle(
                (float) (left + w * 0.2),
                (float) (bottom + h * 0.2),
                (float) (w * 0.6),
                (float) (h * 0.6));
        double centerX = (left + right) / 2.0;
        double centerY = (bottom + top) / 2.0;

        List<TextLine> centerHits = new ArrayList<>();
        int totalIntersectingLines = 0;
        for (TextLine line : lines) {
            if (!intersects(line.rect(), fullBox)) {
                continue;
            }
            totalIntersectingLines++;
            if (totalIntersectingLines > 3) {
                return null;
            }
            if (intersects(line.rect(), centerBox)) {
                centerHits.add(line);
            }
        }

        if (centerHits.isEmpty() || centerHits.size() > 2) {
            return null;
        }

        TextLine bestLine = null;
        double bestDist = Double.MAX_VALUE;
        for (TextLine line : centerHits) {
            String trimmed = line.text().strip();
            int nonSpaceCount = countNonWhitespace(trimmed);
            if (nonSpaceCount < 1 || nonSpaceCount > 32) {
                continue;
            }
            double lx = (line.rect().getLeft() + line.rect().getRight()) / 2.0;
            double ly = (line.rect().getBottom() + line.rect().getTop()) / 2.0;
            double dist = Math.hypot(lx - centerX, ly - centerY);
            if (dist < bestDist) {
                bestDist = dist;
                bestLine = line;
            }
        }

        if (bestLine == null) {
            return null;
        }
        String text = bestLine.text().strip();
        return text.length() > MAX_ANCHOR_CHARS ? text.substring(0, MAX_ANCHOR_CHARS) + "…" : text;
    }

    private static List<TextLine> extractPageLines(PdfPage page) {
        try {
            TextCollector collector = new TextCollector();
            new PdfCanvasProcessor(collector).processPageContent(page);
            return collector.buildLines();
        } catch (RuntimeException e) {
            log.debug("Signature anchor text scan skipped type={}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static Classification classify(
            boolean visible,
            List<SignatureRegion> regions,
            PriorRevisionCheck priorCheck,
            String anchorText) {
        if (!visible || regions.isEmpty()) {
            return new Classification(
                    LocateMethod.INVISIBLE,
                    false,
                    "签名域无可视化矩形区域（或被隐藏），属于不可见数字签名");
        }

        long distinctPages = regions.stream().map(SignatureRegion::pageIndex).distinct().count();
        if (distinctPages >= 2) {
            long edgeCount = regions.stream()
                    .filter(r -> r.pagePosition() == PagePosition.LEFT_EDGE
                            || r.pagePosition() == PagePosition.RIGHT_EDGE)
                    .count();
            if (edgeCount > regions.size() / 2) {
                return new Classification(
                        LocateMethod.PERFORATION_SEAL,
                        false,
                        "签名域跨 " + distinctPages + " 页落于页面边缘，符合骑缝章定位特征");
            }
            return new Classification(
                    LocateMethod.MULTI_PAGE_FIELD,
                    false,
                    "同一签名域在 " + distinctPages + " 个页面均包含可视章位区域");
        }

        if (priorCheck.existedBeforeSign()) {
            return new Classification(
                    LocateMethod.PREEXISTING_FIELD,
                    false,
                    "签名前修订中已存在同名未签名域，签章直接落入预置签名域");
        }

        if (priorCheck.hasPriorRevision()) {
            if (anchorText != null) {
                return new Classification(
                        LocateMethod.KEYWORD_ANCHORED,
                        true,
                        "签章时新建签名域，章位中心覆盖页面文本「" + anchorText + "」，疑似关键字定位");
            }
            return new Classification(
                    LocateMethod.COORDINATE,
                    false,
                    "签章时新建签名域，按指定 PDF 坐标矩形落章");
        }

        if (anchorText != null) {
            return new Classification(
                    LocateMethod.KEYWORD_ANCHORED,
                    true,
                    "单修订签名文档，章位中心覆盖页面文本「" + anchorText + "」，疑似关键字定位");
        }
        return new Classification(
                LocateMethod.SIGNATURE_FIELD,
                false,
                "单修订签名文档，包含固定 PDF 坐标的可视签名域");
    }

    private static boolean intersects(Rectangle a, Rectangle b) {
        return a.getRight() >= b.getLeft()
                && a.getLeft() <= b.getRight()
                && a.getTop() >= b.getBottom()
                && a.getBottom() <= b.getTop();
    }

    private static int countNonWhitespace(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    private static double clampUnit(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record WidgetSummary(
            boolean visible,
            boolean hasAppearance,
            boolean hasSealImage,
            List<SignatureRegion> regions) {
    }

    private record Classification(
            LocateMethod locateMethod,
            boolean inferred,
            String evidence) {
    }

    private record PriorRevisionCheck(boolean hasPriorRevision, boolean existedBeforeSign) {
        static final PriorRevisionCheck NONE = new PriorRevisionCheck(false, false);
    }

    private record TextLine(String text, Rectangle rect) {
    }

    private static final class RevisionContext {
        private final byte[] rawBytes;
        private final List<Long> eofOffsets;
        private final Map<Long, Set<String>> priorUnsignedByOffset = new HashMap<>();

        private RevisionContext(byte[] rawBytes, List<Long> eofOffsets) {
            this.rawBytes = rawBytes;
            this.eofOffsets = eofOffsets;
        }

        static RevisionContext load(Path pdfPath) {
            if (pdfPath == null) {
                return new RevisionContext(new byte[0], List.of());
            }
            try {
                byte[] bytes = Files.readAllBytes(pdfPath);
                List<Long> offsets = scanEofOffsets(bytes);
                return new RevisionContext(bytes, offsets);
            } catch (IOException | RuntimeException e) {
                log.debug("PDF revision scan skipped type={}", e.getClass().getSimpleName());
                return new RevisionContext(new byte[0], List.of());
            }
        }

        PriorRevisionCheck checkFieldPriorToSign(String fieldName, PdfDictionary sigDict) {
            if (eofOffsets.size() < 2 || rawBytes.length == 0) {
                return PriorRevisionCheck.NONE;
            }
            long sigEnd = resolveSignatureByteRangeEnd(sigDict);
            if (sigEnd <= 0) {
                sigEnd = eofOffsets.getLast();
            }

            List<Long> candidates = new ArrayList<>();
            for (int i = eofOffsets.size() - 1; i >= 0; i--) {
                long offset = eofOffsets.get(i);
                if (offset < sigEnd - 10 && offset <= rawBytes.length) {
                    candidates.add(offset);
                    if (candidates.size() >= MAX_PRIOR_EOF_PROBES) {
                        break;
                    }
                }
            }
            if (candidates.isEmpty()) {
                return PriorRevisionCheck.NONE;
            }

            for (long offset : candidates) {
                Set<String> unsigned = priorUnsignedByOffset.computeIfAbsent(offset, this::readUnsignedFieldsAt);
                if (unsigned != null) {
                    return new PriorRevisionCheck(true, unsigned.contains(fieldName));
                }
            }
            return PriorRevisionCheck.NONE;
        }

        private Set<String> readUnsignedFieldsAt(long endOffset) {
            int length = (int) Math.min(endOffset, rawBytes.length);
            byte[] slice = Arrays.copyOf(rawBytes, length);
            var memory = new MemoryLimitsAwareHandler()
                    .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                    .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
            memory.setMaxNumberOfElementsInXrefStructure(250_000);
            try (PdfReader reader = new PdfReader(
                    new RandomAccessSourceFactory().createSource(slice),
                    new ReaderProperties().setMemoryLimitsAwareHandler(memory))) {
                try (PdfDocument doc = new PdfDocument(reader)) {
                    if (reader.isEncrypted() || reader.hasRebuiltXref() || reader.hasFixedXref()) {
                        return null;
                    }
                    PdfAcroForm form = PdfAcroForm.getAcroForm(doc, false);
                    if (form == null) {
                        return Set.of();
                    }
                    Set<String> unsigned = new HashSet<>();
                    for (var entry : form.getAllFormFields().entrySet()) {
                        PdfFormField field = entry.getValue();
                        if (!field.getChildFormFields().isEmpty()) {
                            continue;
                        }
                        if (!PdfName.Sig.equals(field.getFormType())) {
                            continue;
                        }
                        PdfObject val = field.getPdfObject().get(PdfName.V);
                        if (val == null || val.isNull()) {
                            unsigned.add(entry.getKey());
                        }
                    }
                    return Collections.unmodifiableSet(unsigned);
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        private static long resolveSignatureByteRangeEnd(PdfDictionary sigDict) {
            if (sigDict == null) {
                return -1L;
            }
            PdfArray br = sigDict.getAsArray(PdfName.ByteRange);
            if (br == null || br.size() != 4) {
                return -1L;
            }
            var off1 = br.getAsNumber(2);
            var len1 = br.getAsNumber(3);
            if (off1 == null || len1 == null) {
                return -1L;
            }
            long end = off1.longValue() + len1.longValue();
            return end > 0 ? end : -1L;
        }

        private static List<Long> scanEofOffsets(byte[] bytes) {
            byte[] marker = { '%', '%', 'E', 'O', 'F' };
            List<Long> offsets = new ArrayList<>();
            int limit = bytes.length - marker.length;
            for (int i = 0; i <= limit; i++) {
                if (bytes[i] != marker[0]
                        || bytes[i + 1] != marker[1]
                        || bytes[i + 2] != marker[2]
                        || bytes[i + 3] != marker[3]
                        || bytes[i + 4] != marker[4]) {
                    continue;
                }
                boolean validBefore = i == 0 || bytes[i - 1] == '\n' || bytes[i - 1] == '\r';
                int after = i + marker.length;
                boolean validAfter = after == bytes.length
                        || bytes[after] == '\n'
                        || bytes[after] == '\r'
                        || bytes[after] == ' ';
                if (!validBefore || !validAfter) {
                    continue;
                }
                int end = after;
                while (end < bytes.length && (bytes[end] == '\r' || bytes[end] == '\n')) {
                    end++;
                }
                offsets.add((long) end);
            }
            return offsets;
        }
    }

    private record CharBox(char ch, Rectangle rect) {
    }

    private static final class TextCollector implements IEventListener {
        private final List<CharBox> chars = new ArrayList<>();

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if (type != EventType.RENDER_TEXT || !(data instanceof TextRenderInfo textInfo)) {
                return;
            }
            for (TextRenderInfo charInfo : textInfo.getCharacterRenderInfos()) {
                String s = charInfo.getText();
                if (s == null || s.isEmpty()) {
                    continue;
                }
                Rectangle rect = charBoundingBox(charInfo);
                if (rect == null) {
                    continue;
                }
                for (int i = 0; i < s.length(); i++) {
                    chars.add(new CharBox(s.charAt(i), rect));
                }
            }
        }

        @Override
        public Set<EventType> getSupportedEvents() {
            return Set.of(EventType.RENDER_TEXT);
        }

        List<TextLine> buildLines() {
            if (chars.isEmpty()) {
                return List.of();
            }
            List<TextLine> lines = new ArrayList<>();
            StringBuilder currentText = new StringBuilder();
            Rectangle currentRect = null;
            float currentCenterY = 0f;

            for (CharBox cb : chars) {
                float cy = (cb.rect().getBottom() + cb.rect().getTop()) / 2f;
                if (currentRect == null) {
                    currentText.append(cb.ch());
                    currentRect = new Rectangle(cb.rect());
                    currentCenterY = cy;
                    continue;
                }
                if (Math.abs(cy - currentCenterY) <= LINE_Y_TOLERANCE_PT) {
                    currentText.append(cb.ch());
                    currentRect = union(currentRect, cb.rect());
                    currentCenterY = (currentRect.getBottom() + currentRect.getTop()) / 2f;
                } else {
                    lines.add(new TextLine(currentText.toString(), currentRect));
                    currentText.setLength(0);
                    currentText.append(cb.ch());
                    currentRect = new Rectangle(cb.rect());
                    currentCenterY = cy;
                }
            }
            if (currentRect != null && !currentText.isEmpty()) {
                lines.add(new TextLine(currentText.toString(), currentRect));
            }
            return lines;
        }

        private static Rectangle union(Rectangle a, Rectangle b) {
            float minX = Math.min(a.getLeft(), b.getLeft());
            float minY = Math.min(a.getBottom(), b.getBottom());
            float maxX = Math.max(a.getRight(), b.getRight());
            float maxY = Math.max(a.getTop(), b.getTop());
            return new Rectangle(minX, minY, maxX - minX, maxY - minY);
        }

        private static Rectangle charBoundingBox(TextRenderInfo info) {
            Rectangle ascent = info.getAscentLine() == null ? null : info.getAscentLine().getBoundingRectangle();
            Rectangle descent = info.getDescentLine() == null ? null : info.getDescentLine().getBoundingRectangle();
            if (ascent == null && descent == null) {
                return null;
            }
            if (ascent == null) {
                return descent;
            }
            if (descent == null) {
                return ascent;
            }
            float minX = Math.min(ascent.getLeft(), descent.getLeft());
            float minY = Math.min(ascent.getBottom(), descent.getBottom());
            float maxX = Math.max(ascent.getRight(), descent.getRight());
            float maxY = Math.max(ascent.getTop(), descent.getTop());
            return new Rectangle(minX, minY, Math.max(1f, maxX - minX), Math.max(1f, maxY - minY));
        }
    }

    public enum LocateMethod {
        PREEXISTING_FIELD,
        KEYWORD_ANCHORED,
        COORDINATE,
        PERFORATION_SEAL,
        MULTI_PAGE_FIELD,
        SIGNATURE_FIELD,
        INVISIBLE,
        DOC_PERMS_ONLY
    }

    public enum SignatureKind {
        APPROVAL,
        CERTIFICATION,
        USAGE_RIGHTS
    }

    public enum PagePosition {
        TOP_LEFT,
        TOP_CENTER,
        TOP_RIGHT,
        MIDDLE_LEFT,
        CENTER,
        MIDDLE_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_CENTER,
        BOTTOM_RIGHT,
        LEFT_EDGE,
        RIGHT_EDGE
    }

    public record SignatureRegion(
            int pageIndex,
            List<Double> rect,
            double width,
            double height,
            PagePosition pagePosition) {
    }

    public record SignatureLocation(
            String fieldName,
            LocateMethod locateMethod,
            boolean inferred,
            SignatureKind signatureKind,
            boolean visible,
            boolean hasAppearance,
            boolean hasSealImage,
            String anchorText,
            String evidence,
            List<SignatureRegion> regions) {
        public SignatureLocation {
            regions = regions == null ? List.of() : List.copyOf(regions);
        }
    }
}
