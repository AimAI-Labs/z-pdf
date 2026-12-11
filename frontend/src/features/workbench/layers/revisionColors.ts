import "./revisionColors.css";

export interface RevisionColorSpec {
  slot: number;
  light: string;
  dark: string;
  rulerMutedLight: string;
  rulerMutedDark: string;
  rulerActiveLight: string;
  rulerActiveDark: string;
}

const PALETTE_BASE = [
  { light: "#0071e3", dark: "#409cff" }, // Blue
  { light: "#16a34a", dark: "#34d399" }, // Emerald
  { light: "#d97706", dark: "#fbbf24" }, // Amber
  { light: "#7c3aed", dark: "#a78bfa" }, // Violet
  { light: "#e11d48", dark: "#fb7185" }, // Rose
  { light: "#0891b2", dark: "#22d3ee" }, // Cyan
  { light: "#ea580c", dark: "#fb923c" }, // Orange
  { light: "#4f46e5", dark: "#818cf8" }, // Indigo
] as const;

export const REVISION_COLOR_PALETTE: readonly RevisionColorSpec[] = PALETTE_BASE.map(
  (pair, slot) => ({
    slot,
    light: pair.light,
    dark: pair.dark,
    rulerMutedLight: `${pair.light}59`,
    rulerMutedDark: `${pair.dark}59`,
    rulerActiveLight: `${pair.light}e6`,
    rulerActiveDark: `${pair.dark}e6`,
  }),
);

export const UNKNOWN_REVISION_COLOR: RevisionColorSpec = {
  slot: -1,
  light: "#64748b",
  dark: "#94a3b8",
  rulerMutedLight: "#64748b59",
  rulerMutedDark: "#94a3b859",
  rulerActiveLight: "#64748be6",
  rulerActiveDark: "#94a3b8e6",
};

export function getRevisionColorSlot(revision: number): number {
  return (Math.max(1, Math.trunc(revision)) - 1) % REVISION_COLOR_PALETTE.length;
}

export function getRevisionColor(revision?: number): RevisionColorSpec {
  if (revision === undefined || !Number.isFinite(revision)) {
    return UNKNOWN_REVISION_COLOR;
  }
  return REVISION_COLOR_PALETTE[getRevisionColorSlot(revision)] ?? UNKNOWN_REVISION_COLOR;
}

export function revisionSlotClass(revision?: number): string {
  if (revision === undefined || !Number.isFinite(revision)) {
    return "zpdf-rev-slot-unknown";
  }
  return `zpdf-rev-slot-${getRevisionColorSlot(revision)}`;
}
