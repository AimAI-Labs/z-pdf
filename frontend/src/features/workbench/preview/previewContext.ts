import type { ComputedRef, InjectionKey, Ref } from "vue";
import type { Viewport } from "@/lib/pdfjs";
import type { Field, StreamHighlight, XRayOptions } from "../api";
import type { TextEditing } from "../edit/useTextEditing";
import type { XfaPageField } from "../xfaLocate";

export interface InspectedControl {
  key?: string;
  pageNumber: number;
  name: string;
  kind?: Field["kind"];
  rect: readonly number[];
  /** 检查目标来源：AcroForm 表单控件、XFA 控件或 Content Stream 文本切片。 */
  source?: "field" | "xfa" | "text-run";
  fontName?: string | null;
}

export interface DocumentSlideState {
  direction: -1 | 0 | 1;
  token: number;
}

export interface PreviewOverlayContext {
  activeField: ComputedRef<string | null | undefined>;
  /** 页面文本编辑工作区；仅在编辑标签页启用，未启用时各叠加层不应读取内容。 */
  textEdit: TextEditing;
  streamHighlight: ComputedRef<(StreamHighlight & { key?: string }) | undefined>;
  streamHover: ComputedRef<(StreamHighlight & { key?: string }) | undefined>;
  streamSyncEnabled: ComputedRef<boolean | undefined>;
  streamScrollToken: ComputedRef<number | undefined>;
  streamFlashToken: ComputedRef<number | undefined>;
  xfaTarget: ComputedRef<(XfaPageField & { token: number }) | undefined>;
  picking: Ref<boolean>;
  firstCorner: Ref<{ pageNumber: number; coords: readonly [number, number] } | undefined>;
  showGuides: Ref<boolean>;
  pinGuidesEnabled: Ref<boolean>;
  xray: Ref<XRayOptions>;
  inspectedControl: Ref<InspectedControl | undefined>;
  probeCrosshair: Ref<boolean>;
  probeDiagonal: Ref<boolean>;
  onInspectControl: (control: InspectedControl | undefined) => void;
  ocgVisibility: ComputedRef<ReadonlyMap<string, boolean> | undefined>;
  documentSlide: Ref<DocumentSlideState>;
  onSelectField: (name: string) => void;
  onStreamHover: (event: (StreamHighlight & { eventIndex: number }) | undefined) => void;
  onStreamSelect: (event: StreamHighlight & { eventIndex: number }) => void;
  onXfaSelect: (payload: {
    pageNumber: number;
    elementId: string;
    name: string;
    somPath: string;
  }) => void;
  onPickCorner: (payload: { pageNumber: number; viewport: Viewport; x: number; y: number }) => void;
  onOpenCoordinateForm: (pageNumber: number) => void;
  onCancelPicking: () => void;
}

export const PREVIEW_OVERLAY_KEY: InjectionKey<PreviewOverlayContext> =
  Symbol("PreviewOverlayContext");
