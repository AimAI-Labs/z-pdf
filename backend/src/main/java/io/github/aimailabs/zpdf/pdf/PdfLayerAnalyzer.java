package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.x500.X500Principal;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.signatures.PdfPKCS7;
import com.itextpdf.signatures.SignatureUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 多层 PDF 结构分析器：按增量修订（%%EOF）拆分原始合成层、签章增量层、表单/内容/LTV 增量层，
 * 并提取可选内容图层（OCG）。
 */
@Component
public class PdfLayerAnalyzer {
    private static final Logger log = LoggerFactory.getLogger(PdfLayerAnalyzer.class);
    private static final int MAX_REVISIONS = 32;
    private static final int MAX_CHANGED_OBJECTS_DETAIL = 40;
    private static final int MAX_DELTA_SCAN_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DELTA_PREVIEW_CHARS = 32 * 1024;
    private static final PdfName DSS = new PdfName("DSS");
    private static final PdfName OC_PROPERTIES = new PdfName("OCProperties");
    private static final PdfName OCGS = new PdfName("OCGs");
    private static final PdfName BASE_STATE = new PdfName("BaseState");
    private static final PdfName ON = new PdfName("ON");
    private static final PdfName OFF = new PdfName("OFF");
    private static final PdfName LOCKED = new PdfName("Locked");
    private static final Pattern OBJ_HEADER_PATTERN = Pattern.compile("(?m)^(\\d+)\\s+(\\d+)\\s+obj\\b");

    private final PdfInspection inspection;

    public PdfLayerAnalyzer(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public Analysis analyze(Path pdfPath) throws IOException {
        PdfRevisionPrefixes prefixes = PdfRevisionPrefixes.read(pdfPath);
        long totalBytes = prefixes.size();

        var current = inspection.read(pdfPath, doc ->
                new CurrentRevision(snapshotDocument(doc, totalBytes), extractOcgLayers(doc)));
        List<RevisionSnapshot> snapshots = new ArrayList<>();
        snapshots.add(current.snapshot());
        List<Long> offsets = prefixes.eofOffsets();
        int cursor = offsets.size() - 1;
        // Follow the trailer chain. An EOF marker alone can also occur inside an embedded file.
        while (snapshots.size() < MAX_REVISIONS) {
            RevisionSnapshot next = snapshots.getFirst();
            if (next.previousXref() < 0) break;
            while (cursor >= 0 && offsets.get(cursor) > next.xref()) cursor--;
            if (cursor < 0 || offsets.get(cursor) <= next.previousXref()) break;
            long offset = offsets.get(cursor--);
            RevisionSnapshot prior = prefixes.probe(offset, true, doc ->
                    doc.getReader().getLastXref() == next.previousXref() && doc.getNumberOfPages() > 0
                            ? snapshotDocument(doc, offset) : null);
            if (prior == null) break;
            snapshots.addFirst(prior);
        }
        boolean historyTruncated = snapshots.getFirst().previousXref() >= 0;
        List<RevisionLayer> layers = new ArrayList<>(snapshots.size());
        long prevEnd = 0L;
        RevisionSnapshot prev = null;
        for (int i = 0; i < snapshots.size(); i++) {
            RevisionSnapshot curr = snapshots.get(i);
            long byteStart = prevEnd;
            long byteEnd = curr.byteEnd();
            boolean baseline = historyTruncated && i == 0;
            long deltaBytes = baseline ? 0L : Math.max(0L, byteEnd - byteStart);

            List<RevisionSignature> addedSignatures = baseline ? List.of() : diffSignatures(prev, curr);
            boolean dssAdded = curr.hasDss() && (prev == null || !prev.hasDss());
            boolean formChanged = prev != null && !Objects.equals(prev.formValues(), curr.formValues());
            boolean contentOrAnnotChanged = prev != null && (prev.pageCount() != curr.pageCount()
                    || !Arrays.equals(prev.pageObjects(), curr.pageObjects()));

            Classification classification = baseline
                    ? new Classification("BASELINE", "可用历史起点", "更早修订未解析，无法计算此层差异。")
                    : classifyRevision(i, curr.pageCount(), deltaBytes, addedSignatures, dssAdded,
                            formChanged, contentOrAnnotChanged);

            String delta = baseline ? "" : prefixes.readDelta(byteStart, byteEnd, MAX_DELTA_SCAN_BYTES);
            DeltaObjects deltaObjects = extractDeltaObjects(delta, curr.objectKinds());
            String deltaPreview = buildDeltaPreview(delta, deltaBytes);

            layers.add(new RevisionLayer(
                    i + 1,
                    classification.kind(),
                    classification.label(),
                    classification.summary(),
                    byteStart,
                    byteEnd,
                    deltaBytes,
                    byteEnd,
                    curr.pageCount(),
                    curr.pdfVersion(),
                    curr.xrefType(),
                    addedSignatures,
                    deltaObjects.totalCount(),
                    deltaObjects.items(),
                    deltaPreview,
                    true));

            prev = curr;
            prevEnd = byteEnd;
        }

        return new Analysis(current.snapshot().pageCount(), totalBytes, layers.size(), historyTruncated,
                List.copyOf(layers), current.ocgLayers());
    }

    private record CurrentRevision(RevisionSnapshot snapshot, List<OcgLayer> ocgLayers) {
    }

    private static RevisionSnapshot snapshotDocument(PdfDocument doc, long byteEnd) {
        int pageCount = doc.getNumberOfPages();
        String pdfVersion = doc.getPdfVersion() == null
                ? null
                : doc.getPdfVersion().toString().replace("PDF-", "");
        String xrefType = resolveCrossRefType(doc);
        PdfDictionary catalog = doc.getCatalog().getPdfObject();
        boolean hasDss = catalog.containsKey(DSS);

        MessageDigest pageObjects = PdfTempWorkspace.sha256();
        for (int p = 1; p <= pageCount; p++) {
            PdfDictionary page = doc.getPage(p).getPdfObject();
            pageObjects.update((byte) 'C');
            fingerprintObjects(pageObjects, page.get(PdfName.Contents));
            pageObjects.update((byte) 'A');
            fingerprintObjects(pageObjects, page.get(PdfName.Annots));
        }

        Map<String, RevisionSignature> signatures = extractSignatures(doc);
        Map<String, String> formValues = extractFormValues(doc);
        Map<Integer, String> objectKinds = indexObjectKinds(doc);

        var previous = doc.getTrailer().getAsNumber(PdfName.Prev);
        return new RevisionSnapshot(
                byteEnd,
                doc.getReader().getLastXref(),
                previous == null ? -1L : previous.longValue(),
                pageCount,
                pdfVersion,
                xrefType,
                hasDss,
                pageObjects.digest(),
                signatures,
                formValues,
                objectKinds);
    }

    private static void fingerprintObjects(MessageDigest digest, PdfObject objects) {
        if (objects instanceof PdfArray array) {
            for (int i = 0; i < array.size(); i++) {
                fingerprintObject(digest, array.get(i, false));
            }
        } else if (objects != null) {
            fingerprintObject(digest, objects);
        }
    }

    // In an incremental PDF, a replacement has a new xref offset even if the
    // object number stays the same. No need to inflate page streams to compare them.
    private static void fingerprintObject(MessageDigest digest, PdfObject object) {
        PdfIndirectReference ref = object instanceof PdfIndirectReference indirect
                ? indirect : object.getIndirectReference();
        if (ref == null) {
            digest.update(object.toString().getBytes(StandardCharsets.UTF_8));
        } else {
            int container = ref.getObjStreamNumber();
            long offset = ref.getOffset();
            if (container > 0) {
                PdfObject stream = ref.getDocument().getPdfObject(container);
                if (stream != null && stream.getIndirectReference() != null) {
                    offset = stream.getIndirectReference().getOffset();
                }
            }
            String version = ref.getObjNumber() + ":" + ref.getGenNumber() + ":" + container + ":" + offset;
            digest.update(version.getBytes(StandardCharsets.US_ASCII));
        }
        digest.update((byte) 0);
    }

    private static Map<String, RevisionSignature> extractSignatures(PdfDocument doc) {
        Map<String, RevisionSignature> result = new LinkedHashMap<>();
        try {
            SignatureUtil util = new SignatureUtil(doc);
            List<String> names = util.getSignatureNames();
            for (String name : names) {
                PdfDictionary sigDict = util.getSignatureDictionary(name);
                String subFilter = null;
                if (sigDict != null && sigDict.getAsName(PdfName.SubFilter) != null) {
                    subFilter = sigDict.getAsName(PdfName.SubFilter).getValue();
                }
                String signerName = null;
                Instant signedAt = null;
                try {
                    PdfPKCS7 pkcs7 = util.readSignatureData(name);
                    if (pkcs7 != null) {
                        X509Certificate cert = pkcs7.getSigningCertificate();
                        signerName = extractPrincipalName(cert == null ? null : cert.getSubjectX500Principal());
                        if (signerName == null) {
                            signerName = blankToNull(pkcs7.getSignName());
                        }
                        signedAt = toInstant(pkcs7.getTimeStampDate());
                        if (signedAt == null) {
                            signedAt = toInstant(pkcs7.getSignDate());
                        }
                    }
                } catch (RuntimeException ignored) {
                    if (sigDict != null && sigDict.getAsString(PdfName.Name) != null) {
                        signerName = blankToNull(sigDict.getAsString(PdfName.Name).toUnicodeString());
                    }
                }
                boolean covers = false;
                try {
                    covers = util.signatureCoversWholeDocument(name);
                } catch (RuntimeException ignored) {
                    covers = false;
                }
                result.put(name, new RevisionSignature(name, signerName, signedAt, subFilter, covers));
            }
        } catch (RuntimeException ignored) {
            // Skip malformed signature dictionaries in intermediate probes.
        }
        return result;
    }

    private static Map<String, String> extractFormValues(PdfDocument doc) {
        Map<String, String> values = new LinkedHashMap<>();
        try {
            PdfAcroForm form = PdfAcroForm.getAcroForm(doc, false);
            if (form == null) {
                return values;
            }
            for (var entry : form.getAllFormFields().entrySet()) {
                PdfFormField field = entry.getValue();
                if (!field.getChildFormFields().isEmpty() || PdfName.Sig.equals(field.getFormType())) {
                    continue;
                }
                String value = field.getValueAsString();
                values.put(entry.getKey(), value == null ? "" : value);
            }
        } catch (RuntimeException ignored) {
            // Ignore malformed form entries.
        }
        return values;
    }

    private static Map<Integer, String> indexObjectKinds(PdfDocument doc) {
        Map<Integer, String> kinds = new HashMap<>();
        int total = doc.getNumberOfPdfObjects();
        int limit = Math.min(total, 10_000);
        for (int objNum = 1; objNum < limit; objNum++) {
            try {
                PdfObject obj = doc.getPdfObject(objNum);
                if (obj == null || obj.isNull()) {
                    continue;
                }
                kinds.put(objNum, describeObjectKind(obj));
            } catch (RuntimeException ignored) {
                // Skip unreadable indirect object.
            }
        }
        return kinds;
    }

    private static String describeObjectKind(PdfObject obj) {
        if (obj instanceof PdfStream stream) {
            PdfName type = stream.getAsName(PdfName.Type);
            PdfName subtype = stream.getAsName(PdfName.Subtype);
            if (subtype != null) {
                return "Stream/" + subtype.getValue();
            }
            if (type != null) {
                return "Stream/" + type.getValue();
            }
            return "Stream";
        }
        if (obj instanceof PdfDictionary dict) {
            PdfName type = dict.getAsName(PdfName.Type);
            PdfName subtype = dict.getAsName(PdfName.Subtype);
            if (type != null && subtype != null) {
                return type.getValue() + "/" + subtype.getValue();
            }
            if (type != null) {
                return type.getValue();
            }
            if (subtype != null) {
                return subtype.getValue();
            }
            if (dict.containsKey(PdfName.ByteRange)) {
                return "Sig";
            }
            return "Dictionary";
        }
        if (obj instanceof PdfArray) {
            return "Array";
        }
        return obj.getClass().getSimpleName();
    }

    private static List<RevisionSignature> diffSignatures(RevisionSnapshot prev, RevisionSnapshot curr) {
        if (prev == null) {
            return List.copyOf(curr.signatures().values());
        }
        List<RevisionSignature> added = new ArrayList<>();
        for (var entry : curr.signatures().entrySet()) {
            if (!prev.signatures().containsKey(entry.getKey())) {
                added.add(entry.getValue());
            }
        }
        return List.copyOf(added);
    }

    private static Classification classifyRevision(
            int index,
            int pageCount,
            long deltaBytes,
            List<RevisionSignature> addedSignatures,
            boolean dssAdded,
            boolean formChanged,
            boolean contentOrAnnotChanged) {
        if (index == 0) {
            String summary = addedSignatures.isEmpty()
                    ? String.format("初始合成文档（%d 页，%d 字节）", pageCount, deltaBytes)
                    : String.format("初始文档并包含 %d 处签章（%d 页）", addedSignatures.size(), pageCount);
            return new Classification("ORIGINAL", "原始合成文档", summary);
        }
        if (!addedSignatures.isEmpty()) {
            String names = addedSignatures.stream()
                    .map(sig -> sig.signerName() != null ? sig.signerName() : sig.fieldName())
                    .distinct()
                    .limit(2)
                    .reduce((a, b) -> a + "、" + b)
                    .orElse("");
            String summary = names.isEmpty()
                    ? String.format("新增 %d 处数字签名", addedSignatures.size())
                    : String.format("新增 %d 处数字签名（%s）", addedSignatures.size(), names);
            return new Classification("SIGNATURE", "签章增量", summary);
        }
        if (dssAdded) {
            return new Classification("DSS_LTV", "LTV 验签信息增量", "嵌入 /DSS 文档安全存储（OCSP / CRL / 证书）");
        }
        if (formChanged) {
            return new Classification("FORM_EDIT", "表单修改增量", "增量更新 AcroForm 表单字段值");
        }
        if (contentOrAnnotChanged) {
            return new Classification("CONTENT_UPDATE", "内容与批注增量", "增量修改页面内容流或批注/印章");
        }
        return new Classification("INCREMENTAL_UPDATE", "增量更新", "PDF 增量保存（更新对象或交叉引用）");
    }

    private static DeltaObjects extractDeltaObjects(String slice, Map<Integer, String> objectKinds) {
        Matcher matcher = OBJ_HEADER_PATTERN.matcher(slice);
        List<RevisionObject> items = new ArrayList<>();
        int count = 0;
        while (matcher.find()) {
            count++;
            if (items.size() < MAX_CHANGED_OBJECTS_DETAIL) {
                int objNum = Integer.parseInt(matcher.group(1));
                String gen = matcher.group(2);
                String kind = objectKinds.getOrDefault(objNum, "Object");
                items.add(new RevisionObject(objNum + " " + gen + " obj", kind));
            }
        }
        return new DeltaObjects(count, List.copyOf(items));
    }

    private static String buildDeltaPreview(String delta, long deltaBytes) {
        int scanLen = Math.min(delta.length(), 256 * 1024);
        String text = delta.substring(0, scanLen);
        StringBuilder out = new StringBuilder(Math.min(scanLen, MAX_DELTA_PREVIEW_CHARS));
        int cursor = 0;
        while (cursor < text.length() && out.length() < MAX_DELTA_PREVIEW_CHARS) {
            int streamIdx = text.indexOf("stream", cursor);
            if (streamIdx < 0) {
                appendPrintableSlice(out, text, cursor, text.length());
                break;
            }
            boolean validStart = (streamIdx == 0 || Character.isWhitespace(text.charAt(streamIdx - 1)))
                    && (streamIdx + 6 < text.length()
                            && (text.charAt(streamIdx + 6) == '\r' || text.charAt(streamIdx + 6) == '\n'));
            if (!validStart) {
                appendPrintableSlice(out, text, cursor, streamIdx + 6);
                cursor = streamIdx + 6;
                continue;
            }
            appendPrintableSlice(out, text, cursor, streamIdx + 6);
            int bodyStart = streamIdx + 6;
            if (bodyStart < text.length() && text.charAt(bodyStart) == '\r') {
                bodyStart++;
            }
            if (bodyStart < text.length() && text.charAt(bodyStart) == '\n') {
                bodyStart++;
            }
            int endStreamIdx = text.indexOf("endstream", bodyStart);
            if (endStreamIdx < 0) {
                out.append("\n<stream data truncated>\n");
                break;
            }
            int streamByteLen = Math.max(0, endStreamIdx - bodyStart);
            out.append("\n<stream ").append(streamByteLen).append(" bytes>\nendstream");
            cursor = endStreamIdx + "endstream".length();
        }
        if (deltaBytes > scanLen || out.length() >= MAX_DELTA_PREVIEW_CHARS) {
            if (out.length() > MAX_DELTA_PREVIEW_CHARS - 20) {
                out.setLength(MAX_DELTA_PREVIEW_CHARS - 20);
            }
            out.append("\n... (已省略后续字节)");
        }
        return out.toString();
    }

    private static void appendPrintableSlice(StringBuilder out, String text, int from, int to) {
        for (int i = from; i < to && out.length() < MAX_DELTA_PREVIEW_CHARS; i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || (c >= 0x20 && c <= 0x7E)) {
                out.append(c);
            } else {
                out.append('.');
            }
        }
    }

    private static List<OcgLayer> extractOcgLayers(PdfDocument doc) {
        PdfDictionary catalog = doc.getCatalog().getPdfObject();
        PdfDictionary ocProps = catalog.getAsDictionary(OC_PROPERTIES);
        if (ocProps == null) {
            return List.of();
        }
        PdfArray ocgs = ocProps.getAsArray(OCGS);
        if (ocgs == null || ocgs.isEmpty()) {
            return List.of();
        }

        PdfDictionary defaultConfig = ocProps.getAsDictionary(PdfName.D);
        boolean baseVisible = true;
        Set<PdfDictionary> onSet = new HashSet<>();
        Set<PdfDictionary> offSet = new HashSet<>();
        Set<PdfDictionary> lockedSet = new HashSet<>();
        if (defaultConfig != null) {
            PdfName baseState = defaultConfig.getAsName(BASE_STATE);
            if (OFF.equals(baseState)) {
                baseVisible = false;
            }
            collectOcgRefs(defaultConfig.getAsArray(ON), onSet);
            collectOcgRefs(defaultConfig.getAsArray(OFF), offSet);
            collectOcgRefs(defaultConfig.getAsArray(LOCKED), lockedSet);
        }

        List<OcgLayer> layers = new ArrayList<>(ocgs.size());
        for (int i = 0; i < ocgs.size(); i++) {
            PdfDictionary ocg = ocgs.getAsDictionary(i);
            if (ocg == null) {
                continue;
            }
            String id = formatPdfJsOcgId(ocg.getIndirectReference(), i);
            String name = ocg.getAsString(PdfName.Name) != null
                    ? blankToNull(ocg.getAsString(PdfName.Name).toUnicodeString())
                    : null;
            if (name == null) {
                name = "图层 " + (i + 1);
            }
            String intent = readIntent(ocg.get(PdfName.Intent));
            boolean visible = baseVisible ? !offSet.contains(ocg) : onSet.contains(ocg);
            boolean locked = lockedSet.contains(ocg);
            layers.add(new OcgLayer(id, name, intent, visible, locked));
        }
        return List.copyOf(layers);
    }

    private static void collectOcgRefs(PdfArray array, Set<PdfDictionary> target) {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.size(); i++) {
            PdfDictionary dict = array.getAsDictionary(i);
            if (dict != null) {
                target.add(dict);
            }
        }
    }

    private static String formatPdfJsOcgId(PdfIndirectReference ref, int index) {
        if (ref == null) {
            return "ocg-" + index;
        }
        return ref.getGenNumber() == 0
                ? ref.getObjNumber() + "R"
                : ref.getObjNumber() + "_" + ref.getGenNumber() + "R";
    }

    private static String readIntent(PdfObject intentObj) {
        if (intentObj instanceof PdfName name) {
            return name.getValue();
        }
        if (intentObj instanceof PdfArray array) {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                PdfName item = array.getAsName(i);
                if (item != null) {
                    parts.add(item.getValue());
                }
            }
            return parts.isEmpty() ? null : String.join(", ", parts);
        }
        return null;
    }

    private static String resolveCrossRefType(PdfDocument document) {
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
            return null;
        }
    }

    private static String extractPrincipalName(X500Principal principal) {
        if (principal == null) {
            return null;
        }
        String dn = principal.getName(X500Principal.RFC2253);
        try {
            LdapName ldap = new LdapName(dn);
            String cn = null;
            String org = null;
            String ou = null;
            for (Rdn rdn : ldap.getRdns()) {
                String type = rdn.getType().toUpperCase(Locale.ROOT);
                String value = rdn.getValue() == null ? null : rdn.getValue().toString().strip();
                if (value == null || value.isEmpty()) {
                    continue;
                }
                switch (type) {
                    case "CN" -> cn = value;
                    case "O" -> org = value;
                    case "OU" -> ou = value;
                    default -> {
                    }
                }
            }
            if (cn != null) {
                return cn;
            }
            if (org != null) {
                return org;
            }
            if (ou != null) {
                return ou;
            }
            return blankToNull(dn);
        } catch (InvalidNameException e) {
            return blankToNull(dn);
        }
    }

    private static Instant toInstant(Calendar calendar) {
        return calendar == null ? null : calendar.toInstant();
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private record RevisionSnapshot(
            long byteEnd,
            long xref,
            long previousXref,
            int pageCount,
            String pdfVersion,
            String xrefType,
            boolean hasDss,
            byte[] pageObjects,
            Map<String, RevisionSignature> signatures,
            Map<String, String> formValues,
            Map<Integer, String> objectKinds) {
    }

    private record Classification(String kind, String label, String summary) {
    }

    private record DeltaObjects(int totalCount, List<RevisionObject> items) {
    }

    public record RevisionSignature(
            String fieldName,
            String signerName,
            Instant signedAt,
            String subFilter,
            boolean coversRevision) {
    }

    public record RevisionObject(String objRef, String kind) {
    }

    public record RevisionLayer(
            int revision,
            String kind,
            String label,
            String summary,
            long byteStart,
            long byteEnd,
            long deltaBytes,
            long cumulativeBytes,
            int pageCount,
            String pdfVersion,
            String xrefType,
            List<RevisionSignature> addedSignatures,
            int changedObjectCount,
            List<RevisionObject> changedObjects,
            String deltaPreview,
            boolean extractable) {
        public RevisionLayer {
            addedSignatures = addedSignatures == null ? List.of() : List.copyOf(addedSignatures);
            changedObjects = changedObjects == null ? List.of() : List.copyOf(changedObjects);
        }
    }

    public record OcgLayer(
            String id,
            String name,
            String intent,
            boolean defaultVisible,
            boolean locked) {
    }

    public record Analysis(
            int pageCount,
            long totalBytes,
            int revisionCount,
            boolean historyTruncated,
            List<RevisionLayer> revisions,
            List<OcgLayer> ocgLayers) {
        public Analysis {
            revisions = revisions == null ? List.of() : List.copyOf(revisions);
            ocgLayers = ocgLayers == null ? List.of() : List.copyOf(ocgLayers);
        }
    }
}
