export type PdfFormat = "ACROFORM" | "XFA" | "HYBRID_XFA" | "PLAIN";

export interface Health {
  features: {
    writeEnabled: boolean;
    signingEnabled: boolean;
    acceptsPlacement: boolean;
    cacheEnabled?: boolean;
    cacheTtlSeconds?: number;
    canOpenCacheDir?: boolean;
  };
}

export interface SignaturePlacement {
  pageIndex: number;
  rect: readonly [number, number, number, number];
}

export type MockStampLocateMode = "AUTO" | "UNSIGNED_FIELD" | "KEYWORD" | "PLACEMENT";

export type SigningRequest =
  | { kind: "SIGNED"; snapshotKey: string; placement?: SignaturePlacement }
  | { kind: "MOCK_STAMPED"; snapshotKey: string; options: MockStampOptions; image: File | null };

export interface MockStampOptions {
  locateMode?: MockStampLocateMode;
  stampKey?: string;
  allPage?: boolean;
  placement?: SignaturePlacement;
  attachSignature?: boolean;
  signatureFieldName?: string;
  sealText?: string;
  sealSubText?: string;
  signerName?: string;
  reason?: string;
  location?: string;
  stampWidth?: number;
  stampHeight?: number;
}

export interface StreamHighlight {
  pageNumber: number;
  rect: readonly [number, number, number, number];
  kind: StreamEvent["type"];
  /** 定位到的对象是否落在签章区域（仅签章对象显示对角定位线）。 */
  isSeal?: boolean;
}

export interface StreamBaseline {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface StreamTextEvent {
  index: number;
  type: "TEXT";
  text: string;
  baseline: StreamBaseline;
  rect: readonly [number, number, number, number];
  fontName: string | null;
  fontSize: number | null;
  rawContent?: string | null;
  rawOmissions?: readonly string[];
}

export interface StreamImageEvent {
  index: number;
  type: "IMAGE";
  resourceName: string | null;
  inline: boolean;
  baseline: null;
  rect: readonly [number, number, number, number];
  pixelWidth: number | null;
  pixelHeight: number | null;
  rawContent?: string | null;
  rawOmissions?: readonly string[];
}

export interface StreamLineEvent {
  index: number;
  type: "LINE" | "PATH";
  baseline: null;
  rect: readonly [number, number, number, number];
  segments: readonly (readonly number[])[];
  closed: boolean;
  stroke: boolean;
  fill: boolean;
  lineWidth: number | null;
  segmentsTruncated: boolean;
  shape?: "CURVE" | "RECTANGLE" | "POLYGON" | "LINE" | "POLYLINE";
  clip?: boolean;
  pattern?: boolean;
  fillRule?: number | null;
  clipRule?: number | null;
  rawContent?: string | null;
  rawOmissions?: readonly string[];
}

export interface StreamSignatureInfo {
  signed: boolean;
  widgetObjRef: string | null;
  signatureObjRef: string | null;
  filter: string | null;
  subFilter: string | null;
  signerName: string | null;
  signingTime: string | null;
  reason: string | null;
  location: string | null;
  contactInfo: string | null;
  byteRange: number[];
  contentsBytes: number | null;
  contentsSlotBytes: number | null;
  appearanceObjRef: string | null;
  appearanceBBox: number[];
  appearanceStreamBytes: number | null;
  hasSealImage: boolean;
  sealImageWidth: number | null;
  sealImageHeight: number | null;
  flags: string[];
}

export interface StreamObjectEvent {
  index: number;
  type: "ANNOTATION" | "WIDGET" | "SHADING" | "XOBJECT";
  baseline: null;
  rect: StreamHighlight["rect"] | null;
  subtype: string | null;
  name: string | null;
  value?: string | null;
  rawContent?: string | null;
  rawOmissions?: readonly string[];
  signatureInfo?: StreamSignatureInfo | null;
}

export type StreamEvent = StreamTextEvent | StreamImageEvent | StreamLineEvent | StreamObjectEvent;

export interface StreamPage {
  pageNumber: number;
  width: number;
  height: number;
  events: StreamEvent[];
  contentStream: string;
  contentStreamByteLength: number | null;
  contentStreamTruncated: boolean;
}

export interface PdfStreamResult {
  sha256: string;
  pageCount: number;
  totalEvents: number;
  eventsTruncated: boolean;
  pages: StreamPage[];
  cacheHit?: boolean;
}

export interface RawStreamPageSection {
  pageNumber: number;
  contentStreamCount: number;
  formXObjectCount: number;
  annotationCount: number;
  byteLength: number;
  content: string;
}

export interface PdfRawStreamResult {
  sha256: string;
  pageCount: number;
  totalObjects: number;
  totalStreams: number;
  totalChars: number;
  truncated: boolean;
  documentHeader: string;
  pages: RawStreamPageSection[];
  cacheHit?: boolean;
}

export type RevisionLayerKind =
  | "BASELINE"
  | "ORIGINAL"
  | "SIGNATURE"
  | "DSS_LTV"
  | "FORM_EDIT"
  | "CONTENT_UPDATE"
  | "INCREMENTAL_UPDATE";

export interface PdfRevisionSignature {
  fieldName: string;
  signerName: string | null;
  signedAt: string | null;
  subFilter: string | null;
  coversRevision: boolean;
}

export interface PdfRevisionObject {
  objRef: string;
  kind: string;
}

export interface PdfRevisionLayer {
  revision: number;
  kind: RevisionLayerKind;
  label: string;
  summary: string;
  byteStart: number;
  byteEnd: number;
  deltaBytes: number;
  cumulativeBytes: number;
  pageCount: number;
  pdfVersion: string | null;
  xrefType: string | null;
  addedSignatures: PdfRevisionSignature[];
  changedObjectCount: number;
  changedObjects: PdfRevisionObject[];
  deltaPreview: string;
  extractable: boolean;
}

export interface PdfOcgLayer {
  id: string;
  name: string;
  intent: string | null;
  defaultVisible: boolean;
  locked: boolean;
}

export interface PdfLayersResult {
  sha256: string;
  pageCount: number;
  totalBytes: number;
  revisionCount: number;
  historyTruncated: boolean;
  revisions: PdfRevisionLayer[];
  ocgLayers: PdfOcgLayer[];
  cacheHit?: boolean;
}

export interface XfaEntry {
  path: string;
  name: string;
  value: string;
}

export interface XfaPacket {
  name: string;
  byteLength: number;
  xml: string;
  truncated: boolean;
}

export type XfaBindMatch = "once" | "dataRef" | "global" | "none";

export interface XfaTemplateField {
  nodePath: string;
  somPath: string;
  name: string;
  tag: "field" | "exclGroup";
  uiKind: string;
  caption: string;
  bindMatch: XfaBindMatch;
  bindRef: string | null;
  dataPattern: string | null;
  defaultValue: string | null;
  valueType: string | null;
  editableValue: boolean;
  presence: string;
  access: string;
}

export interface XfaBindingChange {
  nodePath: string;
  expectedName: string;
  name: string;
  bindMatch: XfaBindMatch;
  bindRef: string | null;
  dataPattern: string | null;
  updateDefaultValue: boolean;
  defaultValue: string | null;
}

export interface PdfXfaResult {
  sha256: string;
  present: boolean;
  dataRoot: string | null;
  dataXml: string | null;
  dataXmlTruncated: boolean;
  entries: XfaEntry[];
  entriesTruncated: boolean;
  packets: XfaPacket[];
  templateEditable?: boolean;
  templateFields?: XfaTemplateField[];
  templateFieldsTruncated?: boolean;
  cacheHit?: boolean;
}

export type FieldValue = string | boolean;

export interface Field {
  fullName: string;
  kind: "TEXT" | "CHECKBOX" | "RADIO" | "SELECT" | "SIGNATURE" | "UNSUPPORTED";
  value: FieldValue | null;
  readOnly: boolean;
  required: boolean;
  multiline: boolean;
  maxLength: number | null;
  options: { value: string; label: string }[];
  widgets: { pageIndex: number; rect: number[] }[];
}

export type SignatureLocateMethod =
  | "PREEXISTING_FIELD"
  | "KEYWORD_ANCHORED"
  | "COORDINATE"
  | "PERFORATION_SEAL"
  | "MULTI_PAGE_FIELD"
  | "SIGNATURE_FIELD"
  | "INVISIBLE"
  | "DOC_PERMS_ONLY";

export type SignatureKind = "APPROVAL" | "CERTIFICATION" | "USAGE_RIGHTS";

export type SignaturePagePosition =
  | "TOP_LEFT"
  | "TOP_CENTER"
  | "TOP_RIGHT"
  | "MIDDLE_LEFT"
  | "CENTER"
  | "MIDDLE_RIGHT"
  | "BOTTOM_LEFT"
  | "BOTTOM_CENTER"
  | "BOTTOM_RIGHT"
  | "LEFT_EDGE"
  | "RIGHT_EDGE";

export interface SignatureRegionInfo {
  pageIndex: number;
  rect: number[];
  width: number;
  height: number;
  pagePosition: SignaturePagePosition;
}

export interface SignatureLocation {
  fieldName: string;
  locateMethod: SignatureLocateMethod;
  inferred: boolean;
  signatureKind: SignatureKind;
  visible: boolean;
  hasAppearance: boolean;
  hasSealImage: boolean;
  anchorText: string | null;
  evidence: string;
  regions: SignatureRegionInfo[];
}

export interface PdfVersionInfo {
  effectiveVersion: string | null;
  headerVersion: string | null;
  catalogVersion: string | null;
  standardLabel: string | null;
  extensions: string[];
  conformance: string | null;
  xfaVersion: string | null;
  producer: string | null;
  creator: string | null;
  crossRefType: string | null;
  linearized: boolean;
  title?: string | null;
  author?: string | null;
  subject?: string | null;
  keywords?: string | null;
  creationDate?: string | null;
  modDate?: string | null;
  trapped?: string | null;
  language?: string | null;
  tagged?: boolean;
  hasXmpMetadata?: boolean;
  hasOutlines?: boolean;
  hasOptionalContent?: boolean;
  objectCount?: number;
}

export interface PageGeometry {
  pageNumber: number;
  rotation: number;
  mediaBox: readonly number[] | null;
  cropBox: readonly number[] | null;
  trimBox: readonly number[] | null;
  bleedBox: readonly number[] | null;
  artBox: readonly number[] | null;
}

export interface XRayOptions {
  boxes: boolean;
  fields: boolean;
  textRuns: boolean;
  hotspots: boolean;
}

export interface InspectResult {
  name: string;
  sha256: string;
  byteLength: number;
  pageCount: number;
  format: PdfFormat;
  hasSignature: boolean;
  editable: boolean;
  reason: string | null;
  fields: Field[];
  signatures?: SignatureLocation[];
  warnings: string[];
  cached?: boolean;
  cacheHit?: boolean;
  versionInfo?: PdfVersionInfo | null;
  pages?: PageGeometry[];
  capabilities: {
    canEdit: boolean;
    canSign: boolean;
    canPlaceSignature: boolean;
    canVerify: boolean;
  };
}

export type VerificationState =
  | "UNSIGNED"
  | "SIGNATURE_DETECTED"
  | "INTEGRITY_ONLY"
  | "VERIFIED"
  | "REJECTED"
  | "VERIFIER_UNAVAILABLE";

export type VerificationMode = "NONE" | "LOCAL" | "EXTERNAL";

export type CertificateStatus = "TRUSTED" | "UNTRUSTED" | "EXPIRED" | "INVALID";

export interface SignatureCertificateInfo {
  subjectName: string | null;
  subjectDn: string | null;
  issuerName: string | null;
  issuerDn: string | null;
  serialNumber: string | null;
  version: number;
  notBefore: string | null;
  notAfter: string | null;
  publicKeyAlgorithm: string | null;
  publicKeyBits: number | null;
  signatureAlgorithm: string | null;
  signatureAlgorithmOid: string | null;
  sha256Fingerprint: string | null;
  keyUsage: string[];
  extendedKeyUsage: string[];
  isCa: boolean;
  selfSigned: boolean;
  basicConstraints?: number | null;
  extendedKeyUsageOids?: string[];
}

export interface SignatureRawDetails {
  filter: string | null;
  subFilter: string | null;
  signatureObjRef: string | null;
  rawSignDate: string | null;
  contactInfo: string | null;
  byteRange: number[];
  contentsBytes: number | null;
  contentsSlotBytes: number | null;
  cmsVersion: number | null;
  signerInfoVersion: number | null;
  digestAlgorithmOid: string | null;
  signatureMechanismName: string | null;
  signatureMechanismOid: string | null;
  docMdpPermission: number | null;
  signingTimeSource: "TIMESTAMP" | "SIGNER_CLOCK" | "NONE" | string;
  timestampSignature: boolean;
  hasTimestamp: boolean;
  timestampAt: string | null;
  timestampImprintValid: boolean | null;
  timestampAuthority: string | null;
  ocspCount: number;
  crlCount: number;
  signingCertificate: SignatureCertificateInfo | null;
  certificateChain: SignatureCertificateInfo[];
  rawSigDictionary?: string | null;
  contentsHexPreview?: string | null;
}

export interface SignatureDetail {
  fieldName: string;
  signerName: string | null;
  issuerName: string | null;
  signedAt: string | null;
  integrityValid: boolean;
  coversWholeDocument: boolean;
  revision: number;
  totalRevisions: number;
  digestAlgorithm: string | null;
  encryptionAlgorithm: string | null;
  reason: string | null;
  location: string | null;
  certificateStatus: CertificateStatus;
  certNotBefore: string | null;
  certNotAfter: string | null;
  failureReason: string | null;
  sigLocation?: SignatureLocation | null;
  rawDetails?: SignatureRawDetails | null;
}

export interface VerifyResult {
  sha256: string;
  pageCount: number;
  hasSignature: boolean;
  state: VerificationState;
  mode: VerificationMode;
  signatures: SignatureDetail[];
  checkedAt: string;
  cacheHit?: boolean;
}

export interface BinaryPdfResult {
  bytes: Uint8Array;
  sha256: string;
  pageCount: number;
  signatureState: VerificationState | null;
  filename: string;
  cached: boolean;
  cacheHit: boolean;
}

/** PDF 用户空间矩形（左下/右上两点）。 */
export interface PdfRect2D {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
}

/** 单条页面文本编辑：命中区域（为空且非删除表示自由新增文本）、新文本、目标基线起点、字号及可选颜色/旋转。 */
export interface TextEditChange {
  original: string;
  pageIndex: number;
  rects: PdfRect2D[];
  text: string;
  x: number;
  y: number;
  fontSize: number;
  removed: boolean;
  color?: [number, number, number];
  rotation?: number;
}

export interface TextEditResult extends BinaryPdfResult {
  erased: number;
  covered: number;
  added: number;
  drawn: number;
  coverFallback: boolean;
  fontFallback: boolean;
}

export interface MockStampResult extends BinaryPdfResult {
  signatureAdded: boolean;
  stampMode: string | null;
  stampPage: number | null;
  allPages: boolean;
}

export interface RecentPdf {
  sha256: string;
  name: string;
  byteLength: number;
  pageCount: number;
  format: PdfFormat | null;
  parsedAt: string;
  hasSignature?: boolean;
  signatureLocateMethods?: SignatureLocateMethod[];
}

export interface RecentPdfList {
  items: RecentPdf[];
}

export interface ResourceSizeBucket {
  key: string;
  label: string;
  compressedBytes: number;
  uncompressedBytes: number;
  objectCount: number;
}

export interface ResourceLargeObject {
  objNum: number;
  genNum: number;
  objRef: string;
  category: string;
  subtype: string | null;
  compressedBytes: number;
  uncompressedBytes: number;
}

export interface ResourceFontEntry {
  objRef: string | null;
  name: string;
  subtype: string;
  encoding: string | null;
  embedded: boolean;
  subset: boolean;
  hasToUnicode: boolean;
  standard14: boolean;
  streamBytes: number;
  pages: number[];
  pageCount: number;
}

export interface ResourceImageEntry {
  objRef: string | null;
  resourceName: string;
  pageNumber: number;
  pixelWidth: number;
  pixelHeight: number;
  bitsPerComponent: number | null;
  colorSpace: string | null;
  filter: string | null;
  compressedBytes: number;
}

export interface PdfResourcesResult {
  sha256: string;
  fileBytes: number;
  pageCount: number;
  totalObjects: number;
  totalStreamBytes: number;
  buckets: ResourceSizeBucket[];
  topObjects: ResourceLargeObject[];
  fonts: ResourceFontEntry[];
  images: ResourceImageEntry[];
  cacheHit?: boolean;
}

export interface CosEntry {
  key: string;
  valueType: string;
  summary: string;
  refObjNum: number | null;
  refGenNum: number | null;
  refLabel: string | null;
  inlineEntries: CosEntry[];
}

export interface CosPageRef {
  pageNumber: number;
  objNum: number;
  genNum: number;
  objRef: string;
}

export interface CosStreamPreview {
  filter: string | null;
  compressedBytes: number;
  decodedBytes: number;
  binary: boolean;
  truncated: boolean;
  content: string;
}

export interface CosObjectSummary {
  objNum: number;
  genNum: number;
  objRef: string;
  type: string;
  summary: string;
  expandable: boolean;
  streamBytes: number | null;
}

export interface PdfCosRootResult {
  sha256: string;
  xrefType: string;
  objectCount: number;
  catalogObjNum: number | null;
  catalogGenNum: number | null;
  infoObjNum: number | null;
  infoGenNum: number | null;
  trailerEntries: CosEntry[];
  pages: CosPageRef[];
  objects: CosObjectSummary[];
  objectsTruncated: boolean;
  cacheHit?: boolean;
}

export interface PdfCosNodeResult {
  sha256: string;
  objNum: number;
  genNum: number;
  objRef: string;
  type: string;
  summary: string;
  entries: CosEntry[];
  stream: CosStreamPreview | null;
  cacheHit?: boolean;
}

export type PreflightSeverity = "PASS" | "WARN" | "FAIL";

export interface PreflightCheckItem {
  id: string;
  category: string;
  severity: PreflightSeverity;
  title: string;
  detail: string;
  suggestion: string | null;
  anchorPage: number | null;
  anchorField: string | null;
  anchorObjRef: string | null;
}

export interface PdfPreflightResult {
  sha256: string;
  score: number;
  passCount: number;
  warnCount: number;
  failCount: number;
  items: PreflightCheckItem[];
  cacheHit?: boolean;
}

export interface PdfTransformOptions {
  flattenForm: boolean;
  flattenFieldNames?: string[];
  stripInfo: boolean;
  stripXmp: boolean;
  stripJavaScriptAndActions: boolean;
  stripAnnotations: boolean;
  flattenRevisions: true;
  allowInvalidateSignature: boolean;
}

export interface PageCropMargin {
  top: number;
  right: number;
  bottom: number;
  left: number;
  targetPages?: number[];
}

export interface PageOperateRequest {
  pages?: number[];
  rotations?: Record<number, number>;
  crop?: PageCropMargin;
}
