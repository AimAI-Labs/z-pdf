import type { ComputedRef, InjectionKey, Ref } from "vue";
import type { Viewport } from "@/lib/pdfjs";
import type { StreamHighlight } from "../api";
import type { XfaPageField } from "../xfaLocate";

export interface PreviewOverlayContext {
  activeField: ComputedRef<string | null | undefined>;
  streamHighlight: ComputedRef<(StreamHighlight & { key?: string }) | undefined>;
  streamHover: ComputedRef<(StreamHighlight & { key?: string }) | undefined>;
  streamSyncEnabled: ComputedRef<boolean | undefined>;
  streamScrollToken: ComputedRef<number | undefined>;
  streamFlashToken: ComputedRef<number | undefined>;
  xfaTarget: ComputedRef<(XfaPageField & { token: number }) | undefined>;
  picking: Ref<boolean>;
  firstCorner: Ref<{ pageNumber: number; coords: readonly [number, number] } | undefined>;
  showGuides: Ref<boolean>;
  railWidth: Ref<number | undefined>;
  pinGuidesEnabled: Ref<boolean>;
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
