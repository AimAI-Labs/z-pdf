package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.ReaderProperties;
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
        byte[] rawBytes = Files.readAllBytes(pdfPath);
        long totalBytes = rawBytes.length;

        List<Long> eofOffsets = scanEofOffsets(rawBytes);
        if (eofOffsets.isEmpty() || eofOffsets.getLast() < totalBytes) {
            List<Long> extended = new ArrayList<>(eofOffsets);
            extended.add(totalBytes);
            eofOffsets = extended;
        }

        List<RevisionSnapshot> snapshots = new ArrayList<>();
        for (long offset : eofOffsets) {
            if (snapshots.size() >= MAX_REVISIONS) {
                break;
            }
            RevisionSnapshot snapshot = probeRevision(rawBytes, offset);
            if (snapshot != null) {
                snapshots.add(snapshot);
            }
        }

        if (snapshots.isEmpty()) {
            RevisionSnapshot fallback = inspectCurrentAsSingleRevision(pdfPath, totalBytes);
            if (fallback != null) {
                snapshots.add(fallback);
            }
        }

        List<OcgLayer> ocgLayers = inspection.read(pdfPath, PdfLayerAnalyzer::extractOcgLayers);
        int finalPageCount = snapshots.isEmpty() ? 0 : snapshots.getLast().pageCount();

        List<RevisionLayer> layers = new ArrayList<>(snapshots.size());
        long prevEnd = 0L;
        RevisionSnapshot prev = null;
        for (int i = 0; i < snapshots.size(); i++) {
            RevisionSnapshot curr = snapshots.get(i);
            long byteStart = prevEnd;
            long byteEnd = curr.byteEnd();
            long deltaBytes = Math.max(0L, byteEnd - byteStart);

            List<RevisionSignature> addedSignatures = diffSignatures(prev, curr);
            boolean dssAdded = curr.hasDss() && (prev == null || !prev.hasDss());
            boolean formChanged = prev != null && !Objects.equals(prev.formValues(), curr.formValues());
            boolean contentOrAnnotChanged = prev != null && (prev.pageCount() != curr.pageCount()
                    || prev.totalContentStreams() != curr.totalContentStreams()
                    || prev.totalAnnotations() != curr.totalAnnotations());

            Classification classification = classifyRevision(
                    i,
                    curr.pageCount(),
                    deltaBytes,
                    addedSignatures,
                    dssAdded,
                    formChanged,
                    contentOrAnnotChanged);

            DeltaObjects deltaObjects = extractDeltaObjects(rawBytes, byteStart, byteEnd, curr.objectKinds());
            String deltaPreview = buildDeltaPreview(rawBytes, byteStart, byteEnd);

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

        return new Analysis(finalPageCount, totalBytes, layers.size(), List.copyOf(layers), ocgLayers);
    }

    private RevisionSnapshot inspectCurrentAsSingleRevision(Path pdfPath, long totalBytes) {
        return inspection.read(pdfPath, doc -> snapshotDocument(doc, totalBytes));
    }

    private RevisionSnapshot probeRevision(byte[] rawBytes, long endOffset) {
        int length = (int) Math.min(endOffset, rawBytes.length);
        if (length <= 0) {
            return null;
        }
        byte[] slice = length == rawBytes.length ? rawBytes : Arrays.copyOf(rawBytes, length);
        var memory = new MemoryLimitsAwareHandler()
                .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
        memory.setMaxNumberOfElementsInXrefStructure(250_000);
        try (PdfReader reader = new PdfReader(
                new RandomAccessSourceFactory().createSource(slice),
                new ReaderProperties().setMemoryLimitsAwareHandler(memory))) {
            reader.setMemorySavingMode(true);
            try (PdfDocument doc = new PdfDocument(reader)) {
                if (reader.isEncrypted() || reader.hasRebuiltXref() || reader.hasFixedXref()) {
                    return null;
                }
                if (doc.getNumberOfPages() < 1) {
                    return null;
                }
                return snapshotDocument(doc, endOffset);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static RevisionSnapshot snapshotDocument(PdfDocument doc, long byteEnd) {
        int pageCount = doc.getNumberOfPages();
        String pdfVersion = doc.getPdfVersion() == null
                ? null
                : doc.getPdfVersion().toString().replace("PDF-", "");
        String xrefType = resolveCrossRefType(doc);
        PdfDictionary catalog = doc.getCatalog().getPdfObject();
        boolean hasDss = catalog.containsKey(DSS);

        int totalContentStreams = 0;
        int totalAnnotations = 0;
        for (int p = 1; p <= pageCount; p++) {
            PdfPage page = doc.getPage(p);
            totalContentStreams += page.getContentStreamCount();
            PdfArray annots = page.getPdfObject().getAsArray(PdfName.Annots);
            if (annots != null) {
                totalAnnotations += annots.size();
            }
        }

        Map<String, RevisionSignature> signatures = extractSignatures(doc);
        Map<String, String> formValues = extractFormValues(doc);
        Map<Integer, String> objectKinds = indexObjectKinds(doc);

        return new RevisionSnapshot(
                byteEnd,
                pageCount,
                pdfVersion,
                xrefType,
                hasDss,
                totalContentStreams,
                totalAnnotations,
                signatures,
                formValues,
                objectKinds);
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

    private static DeltaObjects extractDeltaObjects(
            byte[] rawBytes,
            long byteStart,
            long byteEnd,
            Map<Integer, String> objectKinds) {
        int start = (int) Math.max(0L, Math.min(byteStart, rawBytes.length));
        int end = (int) Math.max(start, Math.min(byteEnd, rawBytes.length));
        int scanEnd = Math.min(end, start + MAX_DELTA_SCAN_BYTES);
        if (scanEnd <= start) {
            return new DeltaObjects(0, List.of());
        }
        String slice = new String(rawBytes, start, scanEnd - start, StandardCharsets.ISO_8859_1);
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

    private static String buildDeltaPreview(byte[] rawBytes, long byteStart, long byteEnd) {
        int start = (int) Math.max(0L, Math.min(byteStart, rawBytes.length));
        int end = (int) Math.max(start, Math.min(byteEnd, rawBytes.length));
        int scanLen = Math.min(end - start, 256 * 1024);
        if (scanLen <= 0) {
            return "";
        }
        String text = new String(rawBytes, start, scanLen, StandardCharsets.ISO_8859_1);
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
        if (end - start > scanLen || out.length() >= MAX_DELTA_PREVIEW_CHARS) {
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
            int pageCount,
            String pdfVersion,
            String xrefType,
            boolean hasDss,
            int totalContentStreams,
            int totalAnnotations,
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
            List<RevisionLayer> revisions,
            List<OcgLayer> ocgLayers) {
        public Analysis {
            revisions = revisions == null ? List.of() : List.copyOf(revisions);
            ocgLayers = ocgLayers == null ? List.of() : List.copyOf(ocgLayers);
        }
    }
}
