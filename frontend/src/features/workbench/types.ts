export type PdfFormat = "ACROFORM" | "XFA" | "HYBRID_XFA" | "PLAIN";

export interface Health {
  features: {
    writeEnabled: boolean;
    signingEnabled: boolean;
    acceptsPlacement: boolean;
    cacheEnabled?: boolean;
    cacheTtlSeconds?: number;
  };
}

export interface SignaturePlacement {
  pageIndex: number;
  rect: readonly [number, number, number, number];
}

export type MockStampLocateMode = "AUTO" | "UNSIGNED_FIELD" | "KEYWORD" | "PLACEMENT";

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
  warnings: string[];
  cached?: boolean;
  cacheHit?: boolean;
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

export interface MockStampResult extends BinaryPdfResult {
  stampMode: string | null;
  stampPage: number | null;
  allPages: boolean;
}

export interface RecentPdf {
  sha256: string;
  name: string;
  byteLength: number;
  pageCount: number;
  format: PdfFormat;
  parsedAt: string;
}

export interface RecentPdfList {
  items: RecentPdf[];
}
