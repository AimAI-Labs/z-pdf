package io.github.aimailabs.zpdf.pdf;

import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.MAX_EVENT_RAW_CHARS;
import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.MAX_SIGNATURE_RAW_CHARS;
import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatPdfDictionary;
import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatSignatureWidgetRaw;
import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatStampAnnotationRaw;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.colors.PatternColor;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.geom.IShape;
import com.itextpdf.kernel.geom.Line;
import com.itextpdf.kernel.geom.LineSegment;
import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.geom.Point;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.geom.Subpath;
import com.itextpdf.kernel.geom.Vector;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.ImageRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.PathRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.Baseline;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.ImageEvent;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.LineEvent;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.ObjectEvent;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.SignatureStreamInfo;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.StreamEvent;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor.TextEvent;
import io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.FormattedRaw;
import io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.OmissionCollector;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cms.CMSSignedData;

final class PdfStreamPageCollector implements IEventListener {
    private static final int MAX_SEGMENTS_PER_PATH = 256;
    private static final float MIN_FILLED_LINE_THICKNESS = 2.5f;
    private static final float MIN_SEGMENT_LENGTH = 0.01f;
    private static final int MAX_TOTAL_EVENT_RAW_CHARS = 1_024 * 1024;

    private static final Set<EventType> SUPPORTED_EVENTS = EnumSet.of(
            EventType.RENDER_TEXT,
            EventType.RENDER_IMAGE,
            EventType.RENDER_PATH);

    private final int remainingLimit;
    private final int segmentBudget;
    private final Runnable checkDeadline;
    private final List<StreamEvent> events = new ArrayList<>();
    private boolean truncated;
    private int seenCount;
    private int segmentsUsed;
    private FormattedRaw pendingRawContent;
    private int rawCharsUsed;

    PdfStreamPageCollector(int remainingLimit, int segmentBudget, Runnable checkDeadline) {
        this.remainingLimit = remainingLimit;
        this.segmentBudget = segmentBudget;
        this.checkDeadline = checkDeadline;
    }

    void setPendingRawContent(FormattedRaw raw) {
        this.pendingRawContent = raw;
    }

    void clearPendingRawContent() {
        this.pendingRawContent = null;
    }

    private FormattedRaw consumeRawContent() {
        return budgetRawContent(pendingRawContent, MAX_EVENT_RAW_CHARS);
    }

    private FormattedRaw budgetRawContent(FormattedRaw raw) {
        return budgetRawContent(raw, MAX_EVENT_RAW_CHARS);
    }

    private FormattedRaw budgetRawContent(FormattedRaw raw, int maxPerEvent) {
        if (raw == null || raw.text() == null || raw.text().isEmpty()) {
            return FormattedRaw.EMPTY;
        }
        int remaining = MAX_TOTAL_EVENT_RAW_CHARS - rawCharsUsed;
        if (remaining <= 0) {
            return FormattedRaw.EMPTY;
        }
        int limit = Math.min(maxPerEvent, remaining);
        String source = raw.text();
        String result = source.length() <= limit ? source : source.substring(0, Math.max(0, limit - 1)) + "…";
        rawCharsUsed += result.length();
        if (source.length() <= limit) {
            return new FormattedRaw(result, raw.omissions());
        }
        OmissionCollector omissions = new OmissionCollector();
        omissions.addAll(raw.omissions());
        omissions.add("内容超出单对象展示上限（" + limit + " 字符），末尾已截断");
        return new FormattedRaw(result, omissions.snapshot());
    }

    @Override
    public void eventOccurred(IEventData data, EventType type) {
        if (!canAddEvent()) {
            return;
        }
        if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo textInfo) {
            String text = textInfo.getText();
            if (text == null) {
                text = "";
            }
            Baseline baseline = toBaseline(
                    textInfo.getBaseline() == null ? null : textInfo.getBaseline().getBoundingRectangle());
            List<Float> rect = toTextRect(textInfo, baseline);
            FormattedRaw raw = consumeRawContent();
            events.add(new TextEvent(
                    events.size(),
                    "TEXT",
                    text,
                    baseline,
                    rect,
                    safeFontName(textInfo),
                    safeFontSize(textInfo),
                    raw.text(),
                    raw.omissions()));
        } else if (type == EventType.RENDER_IMAGE && data instanceof ImageRenderInfo imageInfo) {
            PdfName resourceName = imageInfo.getImageResourceName();
            Integer[] pixels = safeImagePixels(imageInfo);
            FormattedRaw raw = consumeRawContent();
            events.add(new ImageEvent(
                    events.size(),
                    "IMAGE",
                    resourceName == null ? null : resourceName.getValue(),
                    imageInfo.isInline(),
                    null,
                    toImageRect(imageInfo.getImageCtm()),
                    pixels[0],
                    pixels[1],
                    raw.text(),
                    raw.omissions()));
        } else if (type == EventType.RENDER_PATH && data instanceof PathRenderInfo pathInfo
                && (pathInfo.getOperation() != PathRenderInfo.NO_OP || pathInfo.isPathModifiesClippingPath())) {
            LineEvent pathEvent = toPathEvent(events.size(), pathInfo);
            if (pathEvent != null) {
                events.add(pathEvent);
            }
        }
    }

    private boolean canAddEvent() {
        if ((++seenCount & 0xFF) == 0) {
            checkDeadline.run();
        }
        if (events.size() < remainingLimit) {
            return true;
        }
        truncated = true;
        return false;
    }

    void addObject(String type, String subtype, String name, List<Float> rect) {
        if (canAddEvent()) {
            FormattedRaw raw = consumeRawContent();
            events.add(new ObjectEvent(events.size(), type, null, rect, subtype, name, null,
                    raw.text(), null, raw.omissions()));
        }
    }

    void collectAnnotations(PdfPage page) {
        PdfArray annotations = page.getPdfObject().getAsArray(PdfName.Annots);
        if (annotations == null) {
            return;
        }
        for (int i = 0; i < annotations.size(); i++) {
            if (!canAddEvent()) {
                return;
            }
            PdfDictionary annotation = annotations.getAsDictionary(i);
            if (annotation == null) {
                continue;
            }
            PdfName subtype = annotation.getAsName(PdfName.Subtype);
            var rect = objectRect(annotation.getAsArray(PdfName.Rect), new Matrix());
            if (PdfName.Widget.equals(subtype)) {
                events.add(widgetEvent(annotation, rect));
            } else if (PdfName.Stamp.equals(subtype)) {
                String stampName = firstNonBlankString(
                        readUnicode(annotation.getAsString(PdfName.Name)),
                        readNameValue(annotation.getAsName(PdfName.Name)),
                        readUnicode(annotation.getAsString(PdfName.T)));
                String stampValue = firstNonBlankString(
                        readUnicode(annotation.getAsString(PdfName.Contents)),
                        readUnicode(annotation.getAsString(PdfName.Subj)));
                PdfStream apStream = resolveNormalAppearanceStream(annotation);
                FormattedRaw raw = budgetRawContent(formatStampAnnotationRaw(annotation, apStream), MAX_SIGNATURE_RAW_CHARS);
                events.add(new ObjectEvent(events.size(), "ANNOTATION", null, rect, nameValue(subtype),
                        stampName, stampValue, raw.text(), null, raw.omissions()));
            } else {
                FormattedRaw raw = budgetRawContent(formatPdfDictionary(annotation));
                events.add(new ObjectEvent(events.size(), "ANNOTATION", null, rect, nameValue(subtype), null, null,
                        raw.text(), null, raw.omissions()));
            }
        }
    }

    private ObjectEvent widgetEvent(PdfDictionary widget, List<Float> rect) {
        List<String> names = new ArrayList<>();
        var visited = new IdentityHashMap<PdfDictionary, Boolean>();
        PdfName fieldType = null;
        Integer flags = null;
        String value = null;
        PdfDictionary sigDict = null;
        for (PdfDictionary field = widget; field != null && visited.size() < 64
                && visited.put(field, Boolean.TRUE) == null; field = field.getAsDictionary(PdfName.Parent)) {
            var title = field.getAsString(PdfName.T);
            if (title != null) {
                String part = title.toUnicodeString();
                names.add(part.substring(0, Math.min(128, part.length())));
            }
            if (fieldType == null) {
                fieldType = field.getAsName(PdfName.FT);
            }
            if (flags == null) {
                flags = field.getAsInt(PdfName.Ff);
            }
            if (value == null) {
                value = extractFieldValue(field.get(PdfName.V, true));
            }
            if (sigDict == null) {
                PdfDictionary candidate = field.getAsDictionary(PdfName.V);
                if (candidate != null) {
                    sigDict = candidate;
                }
            }
        }
        int mask = flags == null ? 0 : flags;
        String kind = switch (fieldType == null ? "" : fieldType.getValue()) {
            case "Tx" -> (mask & (1 << 20)) != 0 ? "FileSelect"
                    : (mask & (1 << 13)) != 0 ? "Password"
                    : (mask & (1 << 12)) != 0 ? "MultilineText" : "Text";
            case "Btn" -> (mask & (1 << 16)) != 0 ? "PushButton"
                    : (mask & (1 << 15)) != 0 ? "RadioButton" : "CheckBox";
            case "Ch" -> (mask & (1 << 17)) != 0 ? "ComboBox" : "ListBox";
            case "Sig" -> "Signature";
            default -> nameValue(fieldType);
        };
        if (value == null && ("CheckBox".equals(kind) || "RadioButton".equals(kind))) {
            PdfName state = widget.getAsName(PdfName.AS);
            if (state != null && !PdfName.OFF.equals(state)) {
                value = state.getValue();
            }
        }
        String name = names.isEmpty() ? null : String.join(".", names.reversed());
        String trimmedName = name == null ? null : name.substring(0, Math.min(512, name.length()));

        boolean isSignature = "Signature".equals(kind)
                || (sigDict != null && (sigDict.containsKey(PdfName.ByteRange) || sigDict.containsKey(PdfName.Contents)));
        if (isSignature) {
            PdfStream apStream = resolveNormalAppearanceStream(widget);
            SignatureStreamInfo sigInfo = buildSignatureStreamInfo(widget, sigDict, apStream, mask);
            String displayValue = value;
            if (displayValue == null) {
                displayValue = firstNonBlankString(sigInfo.signerName(), sigInfo.subFilter());
            }
            String truncatedValue = displayValue == null
                    ? null
                    : displayValue.substring(0, Math.min(512, displayValue.length()));
            FormattedRaw raw = budgetRawContent(formatSignatureWidgetRaw(widget, sigDict, apStream),
                    MAX_SIGNATURE_RAW_CHARS);
            return new ObjectEvent(events.size(), "WIDGET", null, rect,
                    kind == null ? "Signature" : kind,
                    trimmedName,
                    truncatedValue,
                    raw.text(),
                    sigInfo,
                    raw.omissions());
        }

        String truncatedValue = value == null ? null : value.substring(0, Math.min(512, value.length()));
        FormattedRaw raw = budgetRawContent(formatPdfDictionary(widget));
        return new ObjectEvent(events.size(), "WIDGET", null, rect, kind,
                trimmedName,
                truncatedValue,
                raw.text(),
                null,
                raw.omissions());
    }

    private static SignatureStreamInfo buildSignatureStreamInfo(
            PdfDictionary widget,
            PdfDictionary sigDict,
            PdfStream apStream,
            int fieldFlags) {
        String widgetObjRef = formatObjRef(widget.getIndirectReference());
        String sigObjRef = sigDict == null ? null : formatObjRef(sigDict.getIndirectReference());
        boolean signed = sigDict != null
                && (sigDict.containsKey(PdfName.ByteRange) || sigDict.containsKey(PdfName.Contents));

        String filter = null;
        String subFilter = null;
        String signerName = null;
        String signingTime = null;
        String reason = null;
        String location = null;
        String contactInfo = null;
        List<Long> byteRange = List.of();
        Integer contentsBytes = null;
        Integer contentsSlotBytes = null;

        if (sigDict != null) {
            filter = readNameValue(sigDict.getAsName(PdfName.Filter));
            subFilter = readNameValue(sigDict.getAsName(PdfName.SubFilter));
            signerName = readUnicode(sigDict.getAsString(PdfName.Name));
            signingTime = readUnicode(sigDict.getAsString(PdfName.M));
            reason = readUnicode(sigDict.getAsString(PdfName.Reason));
            location = readUnicode(sigDict.getAsString(PdfName.Location));
            contactInfo = readUnicode(sigDict.getAsString(PdfName.ContactInfo));
            byteRange = extractByteRange(sigDict.getAsArray(PdfName.ByteRange));
            PdfString contentsStr = sigDict.getAsString(PdfName.Contents);
            if (contentsStr != null) {
                byte[] raw = contentsStr.getValueBytes();
                if (raw != null) {
                    contentsSlotBytes = raw.length;
                    int effective = raw.length;
                    while (effective > 0 && raw[effective - 1] == 0) {
                        effective--;
                    }
                    contentsBytes = effective;
                    if (signerName == null && effective > 0) {
                        signerName = extractSignerFromCms(raw, effective);
                    }
                }
            }
        }

        String appearanceObjRef = apStream == null ? null : formatObjRef(apStream.getIndirectReference());
        List<Float> appearanceBBox = extractFloatList(apStream == null ? null : apStream.getAsArray(PdfName.BBox));
        Integer appearanceStreamBytes = resolveStreamByteLength(apStream);
        ImageDimensions imageDims = apStream == null ? null : findFirstSealImage(apStream);
        boolean hasSealImage = imageDims != null;
        Integer sealW = imageDims == null ? null : imageDims.width();
        Integer sealH = imageDims == null ? null : imageDims.height();

        List<String> flags = collectWidgetFlags(widget, fieldFlags);

        return new SignatureStreamInfo(
                signed,
                widgetObjRef,
                sigObjRef,
                filter,
                subFilter,
                signerName,
                signingTime,
                reason,
                location,
                contactInfo,
                byteRange,
                contentsBytes,
                contentsSlotBytes,
                appearanceObjRef,
                appearanceBBox,
                appearanceStreamBytes,
                hasSealImage,
                sealW,
                sealH,
                flags);
    }

    private static PdfStream resolveNormalAppearanceStream(PdfDictionary annot) {
        PdfDictionary ap = annot.getAsDictionary(PdfName.AP);
        if (ap == null) {
            return null;
        }
        PdfObject normal = ap.get(PdfName.N);
        if (normal instanceof PdfStream stream) {
            return stream;
        }
        if (normal instanceof PdfDictionary dict) {
            for (PdfName key : dict.keySet()) {
                PdfStream candidate = dict.getAsStream(key);
                if (candidate != null) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static Integer resolveStreamByteLength(PdfStream stream) {
        if (stream == null) {
            return null;
        }
        try {
            byte[] decoded = stream.getBytes();
            if (decoded != null) {
                return decoded.length;
            }
        } catch (RuntimeException ignored) {
            // Fall back to raw encoded stream length.
        }
        int len = stream.getLength();
        return len >= 0 ? len : null;
    }

    private record ImageDimensions(Integer width, Integer height) {
    }

    private static ImageDimensions findFirstSealImage(PdfStream root) {
        Set<PdfStream> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return findFirstSealImage(root, visited, 0);
    }

    private static ImageDimensions findFirstSealImage(PdfStream stream, Set<PdfStream> visited, int depth) {
        if (stream == null || depth > 6 || !visited.add(stream)) {
            return null;
        }
        if (PdfName.Image.equals(stream.getAsName(PdfName.Subtype))) {
            PdfNumber w = stream.getAsNumber(PdfName.Width);
            PdfNumber h = stream.getAsNumber(PdfName.Height);
            return new ImageDimensions(w == null ? null : w.intValue(), h == null ? null : h.intValue());
        }
        PdfDictionary resources = stream.getAsDictionary(PdfName.Resources);
        if (resources == null) {
            return null;
        }
        PdfDictionary xObjects = resources.getAsDictionary(PdfName.XObject);
        if (xObjects == null) {
            return null;
        }
        for (PdfName key : xObjects.keySet()) {
            PdfStream child = xObjects.getAsStream(key);
            if (child == null) {
                continue;
            }
            PdfName subtype = child.getAsName(PdfName.Subtype);
            if (PdfName.Image.equals(subtype)) {
                PdfNumber w = child.getAsNumber(PdfName.Width);
                PdfNumber h = child.getAsNumber(PdfName.Height);
                return new ImageDimensions(w == null ? null : w.intValue(), h == null ? null : h.intValue());
            }
            if (PdfName.Form.equals(subtype)) {
                ImageDimensions found = findFirstSealImage(child, visited, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String extractSignerFromCms(byte[] raw, int effectiveLength) {
        try {
            byte[] der = effectiveLength == raw.length ? raw : java.util.Arrays.copyOf(raw, effectiveLength);
            CMSSignedData cms = new CMSSignedData(der);
            var matches = cms.getCertificates().getMatches(null);
            for (Object obj : matches) {
                if (obj instanceof X509CertificateHolder holder && holder.getSubject() != null) {
                    RDN[] cns = holder.getSubject().getRDNs(BCStyle.CN);
                    if (cns != null && cns.length > 0 && cns[0].getFirst() != null) {
                        String cn = IETFUtils.valueToString(cns[0].getFirst().getValue());
                        if (cn != null && !cn.isBlank()) {
                            return cn.strip();
                        }
                    }
                    String full = holder.getSubject().toString();
                    if (full != null && !full.isBlank()) {
                        return full.strip();
                    }
                }
            }
        } catch (Exception ignored) {
            // Skip malformed or non-CMS /Contents payloads.
        }
        return null;
    }

    private static List<String> collectWidgetFlags(PdfDictionary widget, int fieldFlags) {
        List<String> flags = new ArrayList<>();
        Integer annotFlagsObj = widget.getAsInt(PdfName.F);
        int annotFlags = annotFlagsObj == null ? 0 : annotFlagsObj;
        if ((annotFlags & (1 << 1)) != 0) {
            flags.add("Hidden");
        }
        if ((annotFlags & (1 << 2)) != 0) {
            flags.add("Print");
        }
        if ((annotFlags & (1 << 3)) != 0) {
            flags.add("NoZoom");
        }
        if ((annotFlags & (1 << 4)) != 0) {
            flags.add("NoRotate");
        }
        if ((annotFlags & (1 << 5)) != 0) {
            flags.add("NoView");
        }
        if ((annotFlags & (1 << 6)) != 0) {
            flags.add("AnnotReadOnly");
        }
        if ((annotFlags & (1 << 7)) != 0) {
            flags.add("Locked");
        }
        if ((fieldFlags & 1) != 0) {
            flags.add("ReadOnly");
        }
        if ((fieldFlags & (1 << 1)) != 0) {
            flags.add("Required");
        }
        return List.copyOf(flags);
    }

    private static List<Long> extractByteRange(PdfArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            PdfNumber num = array.getAsNumber(i);
            if (num != null) {
                values.add(num.longValue());
            }
        }
        return List.copyOf(values);
    }

    private static List<Float> extractFloatList(PdfArray array) {
        if (array == null || array.size() != 4) {
            return List.of();
        }
        List<Float> values = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            PdfNumber num = array.getAsNumber(i);
            if (num == null || !Float.isFinite(num.floatValue())) {
                return List.of();
            }
            values.add(num.floatValue());
        }
        return List.copyOf(values);
    }

    private static String formatObjRef(PdfIndirectReference ref) {
        return ref == null ? null : ref.getObjNumber() + " " + ref.getGenNumber() + " R";
    }

    private static String readUnicode(PdfString str) {
        if (str == null) {
            return null;
        }
        String value = str.toUnicodeString();
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String readNameValue(PdfName name) {
        if (name == null) {
            return null;
        }
        String value = name.getValue();
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    private static String firstNonBlankString(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return null;
    }

    private static String extractFieldValue(PdfObject raw) {
        if (raw instanceof PdfString str) {
            return str.toUnicodeString();
        }
        if (raw instanceof PdfName name) {
            return PdfName.OFF.equals(name) ? null : name.getValue();
        }
        if (raw instanceof PdfArray array) {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < Math.min(array.size(), 20); i++) {
                PdfObject item = array.get(i, true);
                if (item instanceof PdfString s) {
                    parts.add(s.toUnicodeString());
                } else if (item instanceof PdfName n && !PdfName.OFF.equals(n)) {
                    parts.add(n.getValue());
                }
            }
            return parts.isEmpty() ? null : String.join(", ", parts);
        }
        return null;
    }

    private LineEvent toPathEvent(int index, PathRenderInfo info) {
        if (info.getPath() == null || info.getPath().isEmpty()) {
            return null;
        }
        com.itextpdf.kernel.geom.Path path = new com.itextpdf.kernel.geom.Path(info.getPath());
        boolean closed = false;
        for (Subpath subpath : path.getSubpaths()) {
            if (subpath.isClosed()) {
                closed = true;
                break;
            }
        }
        path.replaceCloseWithLine();

        Matrix ctm = info.getCtm();
        List<List<Float>> segments = new ArrayList<>();
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        boolean segmentsTruncated = false;
        boolean curved = false;
        int segmentsSeen = 0;
        int segmentCount = 0;
        int subpathsWithGeometry = 0;
        int previousAxis = 0;
        boolean rectangular = closed;

        for (Subpath subpath : path.getSubpaths()) {
            int startSegmentCount = segmentCount;
            for (IShape shape : subpath.getSegments()) {
                if ((++segmentsSeen & 0xFF) == 0) {
                    checkDeadline.run();
                }
                List<Point> points = shape.getBasePoints();
                List<Float> coordinates = new ArrayList<>(points.size() * 2);
                for (Point point : points) {
                    Vector transformed = transformPoint(point, ctm);
                    float x = transformed.get(Vector.I1);
                    float y = transformed.get(Vector.I2);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) {
                        break;
                    }
                    coordinates.add(x);
                    coordinates.add(y);
                }
                if (points.size() < 2 || coordinates.size() != points.size() * 2) {
                    continue;
                }
                boolean straight = shape instanceof Line;
                if (straight && Math.abs(coordinates.get(2) - coordinates.get(0)) < MIN_SEGMENT_LENGTH
                        && Math.abs(coordinates.get(3) - coordinates.get(1)) < MIN_SEGMENT_LENGTH) {
                    continue;
                }
                segmentCount++;
                curved |= !straight;
                if (rectangular) {
                    Point start = points.getFirst();
                    Point end = points.getLast();
                    int axis = start.getX() == end.getX() ? 1 : start.getY() == end.getY() ? 2 : 0;
                    rectangular = straight && axis != 0 && axis != previousAxis;
                    previousAxis = axis;
                }
                for (int i = 0; i < coordinates.size(); i += 2) {
                    float x = coordinates.get(i);
                    float y = coordinates.get(i + 1);
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
                if (segments.size() >= MAX_SEGMENTS_PER_PATH
                        || segmentsUsed + segments.size() >= segmentBudget) {
                    segmentsTruncated = true;
                    truncated |= segmentsUsed + segments.size() >= segmentBudget;
                    continue;
                }
                segments.add(List.copyOf(coordinates));
            }
            if (segmentCount > startSegmentCount) {
                subpathsWithGeometry++;
            }
        }

        if (!Float.isFinite(minX)) {
            return null;
        }

        boolean stroke = (info.getOperation() & PathRenderInfo.STROKE) != 0;
        boolean fill = (info.getOperation() & PathRenderInfo.FILL) != 0;
        boolean clip = info.isPathModifiesClippingPath();
        boolean pattern = (fill && info.getFillColor() instanceof PatternColor)
                || (stroke && info.getStrokeColor() instanceof PatternColor);
        Float lineWidth = safeLineWidth(info);
        float thickness = Math.min(maxX - minX, maxY - minY);
        float thinLimit = Math.max(MIN_FILLED_LINE_THICKNESS, lineWidth == null ? 0f : lineWidth);
        boolean line = !curved && !clip && !pattern && (stroke || thickness <= thinLimit);
        String shape = curved ? "CURVE" : rectangular && subpathsWithGeometry == 1 && segmentCount == 4 ? "RECTANGLE"
                : closed ? "POLYGON" : segmentCount == 1 ? "LINE" : "POLYLINE";

        segmentsUsed += segments.size();
        FormattedRaw raw = consumeRawContent();
        return new LineEvent(
                index,
                line ? "LINE" : "PATH",
                null,
                List.of(minX, minY, maxX, maxY),
                List.copyOf(segments),
                closed,
                stroke,
                fill,
                lineWidth,
                segmentsTruncated,
                shape,
                clip,
                pattern,
                fill ? info.getRule() : null,
                clip ? info.getClippingRule() : null,
                raw.text(),
                raw.omissions());
    }

    private static Vector transformPoint(Point point, Matrix ctm) {
        Vector vector = new Vector((float) point.getX(), (float) point.getY(), 1f);
        return ctm == null ? vector : vector.cross(ctm);
    }

    private static Float safeLineWidth(PathRenderInfo info) {
        try {
            float width = info.getLineWidth();
            return Float.isFinite(width) ? width : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Override
    public Set<EventType> getSupportedEvents() {
        return SUPPORTED_EVENTS;
    }

    List<StreamEvent> events() {
        return events;
    }

    boolean truncated() {
        return truncated;
    }

    int segmentCount() {
        return segmentsUsed;
    }

    private static Baseline toBaseline(Rectangle rect) {
        if (rect == null) {
            return new Baseline(0f, 0f, 0f, 0f);
        }
        return new Baseline(
                finiteOrZero(rect.getX()),
                finiteOrZero(rect.getY()),
                finiteOrZero(rect.getWidth()),
                finiteOrZero(rect.getHeight()));
    }

    private static List<Float> toTextRect(TextRenderInfo info, Baseline baseline) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;

        for (LineSegment segment : new LineSegment[] {
                info.getAscentLine(),
                info.getDescentLine(),
                info.getBaseline()
        }) {
            if (segment == null) {
                continue;
            }
            Rectangle box = segment.getBoundingRectangle();
            if (box == null) {
                continue;
            }
            float x1 = box.getX();
            float y1 = box.getY();
            float x2 = x1 + box.getWidth();
            float y2 = y1 + box.getHeight();
            if (Float.isFinite(x1) && Float.isFinite(y1) && Float.isFinite(x2) && Float.isFinite(y2)) {
                minX = Math.min(minX, Math.min(x1, x2));
                minY = Math.min(minY, Math.min(y1, y2));
                maxX = Math.max(maxX, Math.max(x1, x2));
                maxY = Math.max(maxY, Math.max(y1, y2));
            }
        }

        if (!Float.isFinite(minX) || !Float.isFinite(minY) || !Float.isFinite(maxX) || !Float.isFinite(maxY)
                || (maxX <= minX && maxY <= minY)) {
            float x1 = baseline.x();
            float y1 = baseline.y();
            float x2 = x1 + baseline.width();
            float y2 = y1 + baseline.height();
            return List.of(
                    finiteOrZero(Math.min(x1, x2)),
                    finiteOrZero(Math.min(y1, y2)),
                    finiteOrZero(Math.max(x1, x2)),
                    finiteOrZero(Math.max(y1, y2)));
        }

        return List.of(finiteOrZero(minX), finiteOrZero(minY), finiteOrZero(maxX), finiteOrZero(maxY));
    }

    private static List<Float> toImageRect(Matrix ctm) {
        if (ctm == null) {
            return List.of(0f, 0f, 0f, 0f);
        }
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;

        float[][] corners = { { 0f, 0f }, { 1f, 0f }, { 0f, 1f }, { 1f, 1f } };
        for (float[] corner : corners) {
            Vector transformed = new Vector(corner[0], corner[1], 1f).cross(ctm);
            float x = transformed.get(Vector.I1);
            float y = transformed.get(Vector.I2);
            if (!Float.isFinite(x) || !Float.isFinite(y)) {
                return List.of(0f, 0f, 0f, 0f);
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return List.of(finiteOrZero(minX), finiteOrZero(minY), finiteOrZero(maxX), finiteOrZero(maxY));
    }

    private static String safeFontName(TextRenderInfo info) {
        try {
            PdfFont font = info.getFont();
            if (font == null || font.getFontProgram() == null || font.getFontProgram().getFontNames() == null) {
                return null;
            }
            String name = font.getFontProgram().getFontNames().getFontName();
            return (name == null || name.isBlank()) ? null : name;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Float safeFontSize(TextRenderInfo info) {
        try {
            float size = info.getFontSize();
            return Float.isFinite(size) ? size : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Integer[] safeImagePixels(ImageRenderInfo info) {
        try {
            var image = info.getImage();
            if (image == null || image.getPdfObject() == null) {
                return new Integer[] { null, null };
            }
            var dict = image.getPdfObject();
            PdfNumber width = dict.getAsNumber(PdfName.Width);
            PdfNumber height = dict.getAsNumber(PdfName.Height);
            return new Integer[] {
                    width == null ? null : width.intValue(),
                    height == null ? null : height.intValue()
            };
        } catch (RuntimeException ignored) {
            return new Integer[] { null, null };
        }
    }

    static float finiteOrZero(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    static List<Float> objectRect(PdfArray coordinates, Matrix transform) {
        if (coordinates == null || coordinates.size() != 4) {
            return null;
        }
        float[] values = new float[4];
        for (int i = 0; i < values.length; i++) {
            PdfNumber number = coordinates.getAsNumber(i);
            if (number == null || !Float.isFinite(number.floatValue())) {
                return null;
            }
            values[i] = number.floatValue();
        }
        return toImageRect(new Matrix(values[2] - values[0], 0, 0, values[3] - values[1], values[0], values[1])
                .multiply(transform));
    }

    static String nameValue(PdfName name) {
        return name == null ? null : name.getValue();
    }
}
