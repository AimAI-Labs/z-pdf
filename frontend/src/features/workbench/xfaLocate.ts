import type { PdfXfaResult, StreamHighlight, StreamPage, StreamTextEvent, XfaEntry } from "./api";
import type { PdfDocument } from "@/lib/pdfjs";

interface XfaNode {
  name?: string;
  value?: string;
  attributes?: {
    id?: string;
    xfaName?: string;
    class?: string[];
    value?: string;
    textContent?: string;
    checked?: boolean;
    xfaOn?: string;
    xfaOff?: string;
    style?: { display?: string; visibility?: string };
  };
  children?: XfaNode[];
}

export interface XfaPageField {
  pageNumber: number;
  elementId: string;
}

export interface XfaCanvasFieldInfo {
  elementId: string;
  name: string;
  somPath: string;
}

interface PathSegment {
  name: string;
  lower: string;
  index?: number;
}

interface TemplateBinding {
  templatePath: PathSegment[];
  dataRef?: PathSegment[];
}

const TEMPLATE_CACHE_LIMIT = 1;
const templateCache = new Map<string, TemplateBinding[]>();

function splitEscapedDots(raw: string): string[] {
  const parts: string[] = [];
  let current = "";
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i];
    if (ch === "\\" && raw[i + 1] === ".") {
      current += ".";
      i++;
    } else if (ch === ".") {
      if (current) parts.push(current);
      current = "";
    } else {
      current += ch;
    }
  }
  if (current) parts.push(current);
  return parts;
}

function parsePathSegments(path: string, stripLeadingDataRoots = false): PathSegment[] {
  const rawParts = splitEscapedDots(path.trim());
  const segments: PathSegment[] = [];
  for (const part of rawParts) {
    const trimmed = part.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;
    const match = /^(.*?)\[(\d+|\*)\]$/.exec(trimmed);
    const rawName = (match ? match[1] : trimmed) ?? "";
    const name = rawName.trim();
    if (!name || name.startsWith("#")) continue;
    const indexRaw = match?.[2];
    const index = indexRaw && indexRaw !== "*" ? Number.parseInt(indexRaw, 10) : undefined;
    segments.push({
      name,
      lower: name.toLowerCase(),
      index: Number.isInteger(index) ? index : undefined,
    });
  }
  if (stripLeadingDataRoots) {
    while (
      segments.length > 1 &&
      (segments[0]?.lower === "$record" ||
        segments[0]?.lower === "$data" ||
        segments[0]?.lower === "$" ||
        segments[0]?.lower === "xfa" ||
        segments[0]?.lower === "datasets" ||
        segments[0]?.lower === "data")
    ) {
      segments.shift();
    }
  }
  return segments;
}

function legacyFieldPath(path: string) {
  return path.replace(/\[\d+\]/g, "").split(".");
}

function matchingSuffix(a: string[], b: string[]) {
  let length = 0;
  while (length < Math.min(a.length, b.length) && a.at(-1 - length) === b.at(-1 - length)) {
    length++;
  }
  return length;
}

function normalizeValue(value: string) {
  return value.replace(/\s+/g, " ").trim();
}

function normalizeNumeric(value: string): string | null {
  const compact = value.replace(/[\s,]/g, "");
  if (!/^[+-]?\d+(\.\d+)?$/.test(compact)) return null;
  const parsed = Number(compact);
  return Number.isFinite(parsed) ? String(parsed) : null;
}

function valuesMatch(a: string | null | undefined, b: string | null | undefined): boolean {
  if (!a || !b) return false;
  const na = normalizeValue(a);
  const nb = normalizeValue(b);
  if (!na || !nb) return false;
  if (na === nb) return true;
  const numA = normalizeNumeric(na);
  const numB = normalizeNumeric(nb);
  return numA !== null && numB !== null && numA === numB;
}

function xfaValues(node: XfaNode, values = new Set<string>()) {
  const attributes = node.attributes;
  if (node.name === "input" || node.name === "textarea" || node.name === "select") {
    const value =
      attributes?.value ??
      attributes?.textContent ??
      (attributes?.checked ? attributes.xfaOn : attributes?.xfaOff);
    if (value !== undefined) values.add(normalizeValue(String(value)));
  }
  for (const child of node.children ?? []) xfaValues(child, values);
  return values;
}

export async function findXfaPageField(
  document: PdfDocument,
  entry: XfaEntry,
  isCurrent: () => boolean,
): Promise<XfaPageField | undefined> {
  const path = legacyFieldPath(entry.path);
  const value = normalizeValue(entry.value);
  let best: { target: XfaPageField; score: number } | undefined;
  let ambiguous = false;

  for (let pageNumber = 1; pageNumber <= document.numPages && isCurrent(); pageNumber++) {
    const page = await document.getPage(pageNumber);
    if (!isCurrent()) return;
    const root = (await page.getXfa()) as XfaNode | null;
    if (!isCurrent()) return;
    if (root) visit(root, []);

    function visit(node: XfaNode, ancestors: string[]) {
      const style = node.attributes?.style;
      if (
        style?.display === "none" ||
        style?.visibility === "hidden" ||
        node.attributes?.class?.includes("xfaPrintOnly")
      )
        return;
      const fieldName = node.attributes?.xfaName;
      const names = fieldName ? [...ancestors, fieldName] : ancestors;
      const id = node.attributes?.id;
      const classes = node.attributes?.class;
      if (id && classes && (classes.includes("xfaField") || classes.includes("xfaExclgroup"))) {
        const suffix = fieldName ? matchingSuffix(path, names) : 0;
        const valueMatches = Boolean(value) && xfaValues(node).has(value);
        if (suffix || valueMatches) {
          const score = suffix * 4 + Number(valueMatches);
          if (!best || score > best.score) {
            best = { target: { pageNumber, elementId: id }, score };
            ambiguous = false;
          } else if (score === best.score && id !== best.target.elementId) {
            ambiguous = true;
          }
        }
      }
      for (const child of node.children ?? []) visit(child, names);
    }
  }

  return ambiguous ? undefined : best?.target;
}

export function collectXfaPageFieldMap(root: unknown): Map<string, XfaCanvasFieldInfo> {
  const map = new Map<string, XfaCanvasFieldInfo>();
  if (!root || typeof root !== "object") return map;

  const visit = (node: XfaNode, ancestors: string[]) => {
    const style = node.attributes?.style;
    if (
      style?.display === "none" ||
      style?.visibility === "hidden" ||
      node.attributes?.class?.includes("xfaPrintOnly")
    ) {
      return;
    }
    const rawName = node.attributes?.xfaName?.trim() ?? "";
    const validName = rawName && !rawName.startsWith("#") ? rawName : "";
    const nextAncestors = validName ? [...ancestors, validName] : ancestors;
    const id = node.attributes?.id;
    const classes = node.attributes?.class;
    if (id && classes && (classes.includes("xfaField") || classes.includes("xfaExclgroup"))) {
      map.set(id, {
        elementId: id,
        name: validName,
        somPath: nextAncestors.join("."),
      });
      if (classes.includes("xfaExclgroup")) {
        return;
      }
    }
    for (const child of node.children ?? []) {
      visit(child, nextAncestors);
    }
  };

  visit(root as XfaNode, []);
  return map;
}

export async function findXfaTemplatePageField(
  document: PdfDocument,
  target: { somPath: string; name: string },
  isCurrent: () => boolean,
): Promise<XfaPageField | undefined> {
  const candidates = parsePathSegments(target.somPath || target.name, false);
  if (candidates.length === 0) return undefined;

  let bestScore = 0;
  let bestTarget: XfaPageField | undefined;
  let tied = false;

  for (let pageNumber = 1; pageNumber <= document.numPages && isCurrent(); pageNumber++) {
    const page = await document.getPage(pageNumber);
    if (!isCurrent()) return;
    const root = (await page.getXfa()) as XfaNode | null;
    if (!isCurrent()) return;
    if (!root) continue;

    const fieldMap = collectXfaPageFieldMap(root);
    for (const info of fieldMap.values()) {
      const candidateSegments = parsePathSegments(info.somPath || info.name, false);
      const score = scorePathMatch(candidates, candidateSegments);
      if (score <= 0) continue;
      if (score > bestScore) {
        bestScore = score;
        bestTarget = { pageNumber, elementId: info.elementId };
        tied = false;
      } else if (score === bestScore && info.elementId !== bestTarget?.elementId) {
        tied = true;
      }
    }
  }

  return tied ? bestTarget : bestTarget;
}

function localTagName(element: Element): string {
  const raw = element.localName || element.tagName;
  const colon = raw.indexOf(":");
  return (colon >= 0 ? raw.slice(colon + 1) : raw).toLowerCase();
}

function extractTemplateBindings(xfa?: PdfXfaResult): TemplateBinding[] {
  if (!xfa || typeof DOMParser === "undefined") return [];
  const cached = templateCache.get(xfa.sha256);
  if (cached) return cached;

  const packet =
    xfa.packets.find((item) => item.name.toLowerCase() === "template") ??
    xfa.packets.find((item) => item.name.toLowerCase() === "xdp:xdp");
  if (!packet?.xml) return [];

  const bindings: TemplateBinding[] = [];
  try {
    const doc = new DOMParser().parseFromString(packet.xml, "application/xml");
    if (doc.querySelector("parsererror")) {
      return [];
    }
    const root = doc.getElementsByTagNameNS("*", "template")[0] ?? doc.documentElement;
    if (!root) return [];

    const visit = (element: Element, ancestors: PathSegment[]) => {
      const tag = localTagName(element);
      const rawName = element.getAttribute("name")?.trim() ?? "";
      const isContainer =
        tag === "subform" || tag === "subformset" || tag === "exclgroup" || tag === "field";
      const nextAncestors =
        isContainer && rawName && !rawName.startsWith("#")
          ? [...ancestors, { name: rawName, lower: rawName.toLowerCase() }]
          : ancestors;

      if ((tag === "field" || tag === "exclgroup") && nextAncestors.length > 0) {
        let bindElement: Element | undefined;
        for (let i = 0; i < element.children.length; i++) {
          const child = element.children[i];
          if (child && localTagName(child) === "bind") {
            bindElement = child;
            break;
          }
        }
        const matchAttr = bindElement?.getAttribute("match")?.trim().toLowerCase();
        if (matchAttr !== "none") {
          const refAttr = bindElement?.getAttribute("ref")?.trim();
          const dataRef = refAttr ? parsePathSegments(refAttr, true) : undefined;
          bindings.push({
            templatePath: nextAncestors,
            dataRef: dataRef && dataRef.length > 0 ? dataRef : undefined,
          });
        }
      }

      for (let i = 0; i < element.children.length; i++) {
        const child = element.children[i];
        if (child) visit(child, nextAncestors);
      }
    };

    visit(root, []);
  } catch {
    return [];
  }

  if (templateCache.size >= TEMPLATE_CACHE_LIMIT) {
    templateCache.clear();
  }
  templateCache.set(xfa.sha256, bindings);
  return bindings;
}

function indexConflict(a: PathSegment, b: PathSegment): boolean {
  return a.index !== undefined && b.index !== undefined && a.index !== b.index;
}

function indexScore(a: PathSegment, b: PathSegment): number {
  if (a.index !== undefined && b.index !== undefined) {
    return a.index === b.index ? 80 : -1;
  }
  if (a.index === 0 || b.index === 0) {
    return 20;
  }
  return 0;
}

function scoreSegmentMatch(a: PathSegment, b: PathSegment): number {
  if (a.lower !== b.lower) return -1;
  const idx = indexScore(a, b);
  if (idx < 0) return -1;
  return (a.name === b.name ? 120 : 100) + idx;
}

function scorePathMatch(candidate: PathSegment[], widget: PathSegment[]): number {
  if (candidate.length === 0 || widget.length === 0) return 0;
  const lastC = candidate.at(-1)!;
  const lastW = widget.at(-1)!;
  const leafScore = scoreSegmentMatch(lastC, lastW);
  if (leafScore < 0) return 0;

  let suffixScore = leafScore;
  let offset = 1;
  while (offset < candidate.length && offset < widget.length) {
    const segC = candidate.at(-1 - offset)!;
    const segW = widget.at(-1 - offset)!;
    if (segC.lower !== segW.lower) break;
    const step = scoreSegmentMatch(segC, segW);
    if (step < 0) return 0;
    suffixScore += 100 + step;
    offset++;
  }

  // 保序祖先子序列匹配，支持跳过未绑定的布局容器（如 Page1）。
  let subseqScore = leafScore;
  let wCursor = widget.length - 2;
  for (let cCursor = candidate.length - 2; cCursor >= 0 && wCursor >= 0; cCursor--) {
    const segC = candidate[cCursor]!;
    for (let k = wCursor; k >= 0; k--) {
      const segW = widget[k]!;
      if (segC.lower === segW.lower) {
        if (indexConflict(segC, segW)) return 0;
        subseqScore += 90 + Math.max(0, indexScore(segC, segW));
        wCursor = k - 1;
        break;
      }
    }
  }

  return Math.max(suffixScore, subseqScore);
}

function mergeTemplateIndices(
  templatePath: PathSegment[],
  entrySegments: PathSegment[],
): PathSegment[] {
  const indexByName = new Map<string, number>();
  for (const seg of entrySegments) {
    if (seg.index !== undefined && !indexByName.has(seg.lower)) {
      indexByName.set(seg.lower, seg.index);
    }
  }
  return templatePath.map((seg) => ({
    ...seg,
    index: seg.index ?? indexByName.get(seg.lower),
  }));
}

function buildCandidatePaths(entry: XfaEntry, xfa?: PdfXfaResult): PathSegment[][] {
  const entrySegments = parsePathSegments(entry.path, true);
  const candidates: PathSegment[][] = [];
  if (entrySegments.length > 0) {
    candidates.push(entrySegments);
  }

  const bindings = extractTemplateBindings(xfa);
  for (const binding of bindings) {
    if (!binding.dataRef) continue;
    if (scorePathMatch(entrySegments, binding.dataRef) > 0) {
      candidates.push(mergeTemplateIndices(binding.templatePath, entrySegments));
    }
  }
  return candidates;
}

function isVisibleRect(rect: readonly [number, number, number, number]): boolean {
  const [x1, y1, x2, y2] = rect;
  return Math.abs(x2 - x1) >= 0.5 && Math.abs(y2 - y1) >= 0.5;
}

function sameSuffixOccurrenceIndex(entry: XfaEntry, xfa?: PdfXfaResult): number {
  if (!xfa?.entries.length) return -1;
  const target = parsePathSegments(entry.path, true)
    .map((s) => s.lower)
    .join(".");
  let count = 0;
  for (const item of xfa.entries) {
    const normalized = parsePathSegments(item.path, true)
      .map((s) => s.lower)
      .join(".");
    if (normalized === target) {
      if (item.path === entry.path) return count;
      count++;
    }
  }
  return -1;
}

function findLineMergedTextHighlight(
  pages: readonly StreamPage[],
  value: string,
  occurrenceIndex: number,
): StreamHighlight | undefined {
  const normalizedTarget = normalizeValue(value);
  if (normalizedTarget.length < 2) return undefined;

  const hits: StreamHighlight[] = [];
  for (const page of pages) {
    const textEvents = page.events.filter(
      (event): event is StreamTextEvent =>
        event.type === "TEXT" && isVisibleRect(event.rect) && event.text.length > 0,
    );
    if (textEvents.length === 0) continue;

    const lines: StreamTextEvent[][] = [];
    for (const event of textEvents) {
      const tol = Math.max(2.5, (event.fontSize ?? 10) * 0.45);
      const group = lines.find(
        (line) => Math.abs((line[0]?.baseline.y ?? 0) - event.baseline.y) <= tol,
      );
      if (group) group.push(event);
      else lines.push([event]);
    }

    for (const line of lines) {
      line.sort((a, b) => a.baseline.x - b.baseline.x);
      let combined = "";
      const spans: {
        start: number;
        end: number;
        rect: readonly [number, number, number, number];
      }[] = [];
      for (const chunk of line) {
        const piece = normalizeValue(chunk.text);
        if (!piece) continue;
        if (combined.length > 0) {
          const prev = spans.at(-1);
          const prevRight = prev ? prev.rect[2] : chunk.baseline.x;
          if (chunk.baseline.x - prevRight > Math.max(1.5, (chunk.fontSize ?? 10) * 0.2)) {
            combined += " ";
          }
        }
        const start = combined.length;
        combined += piece;
        spans.push({ start, end: combined.length, rect: chunk.rect });
      }
      const matchIndex = combined.indexOf(normalizedTarget);
      if (matchIndex < 0) continue;
      const matchEnd = matchIndex + normalizedTarget.length;
      const covered = spans.filter((s) => s.end > matchIndex && s.start < matchEnd);
      if (covered.length === 0) continue;
      const minX = Math.min(...covered.map((s) => s.rect[0]));
      const minY = Math.min(...covered.map((s) => s.rect[1]));
      const maxX = Math.max(...covered.map((s) => s.rect[2]));
      const maxY = Math.max(...covered.map((s) => s.rect[3]));
      hits.push({
        pageNumber: page.pageNumber,
        rect: [minX, minY, maxX, maxY],
        kind: "TEXT",
      });
    }
  }

  if (hits.length === 1) return hits[0];
  if (hits.length > 1 && occurrenceIndex >= 0 && occurrenceIndex < hits.length) {
    return hits[occurrenceIndex];
  }
  return undefined;
}

export function findStaticXfaField(
  pages: readonly StreamPage[],
  entry: XfaEntry,
  xfa?: PdfXfaResult,
): StreamHighlight | undefined {
  const candidates = buildCandidatePaths(entry, xfa);
  const value = normalizeValue(entry.value);
  const occurrenceIndex = sameSuffixOccurrenceIndex(entry, xfa);

  interface WidgetCandidate {
    highlight: StreamHighlight;
    name: string | null;
    score: number;
    pathMatched: boolean;
    valueMatched: boolean;
  }

  let bestWidgetScore = 0;
  let topWidgets: WidgetCandidate[] = [];

  interface TextCandidate {
    highlight: StreamHighlight;
    score: number;
  }

  let bestTextScore = 0;
  let topTexts: TextCandidate[] = [];

  for (const page of pages) {
    for (const event of page.events) {
      if (!event.rect || !isVisibleRect(event.rect)) continue;

      if (event.type === "WIDGET") {
        let pathScore = 0;
        if (event.name) {
          const widgetSegments = parsePathSegments(event.name, false);
          for (const candidate of candidates) {
            const score = scorePathMatch(candidate, widgetSegments);
            if (score > pathScore) pathScore = score;
          }
        }
        const valueMatched = valuesMatch(entry.value, event.value);
        let totalScore = pathScore;
        if (pathScore > 0) {
          if (valueMatched) totalScore += 1500;
          else if (value && event.value && normalizeValue(event.value) !== "") totalScore -= 50;
        } else if (valueMatched) {
          totalScore = 100;
        }

        if (totalScore > 0) {
          const candidate: WidgetCandidate = {
            highlight: { pageNumber: page.pageNumber, rect: event.rect, kind: event.type },
            name: event.name,
            score: totalScore,
            pathMatched: pathScore > 0,
            valueMatched,
          };
          if (totalScore > bestWidgetScore) {
            bestWidgetScore = totalScore;
            topWidgets = [candidate];
          } else if (totalScore === bestWidgetScore) {
            topWidgets.push(candidate);
          }
        }
      } else if (event.type === "TEXT" && value) {
        const text = normalizeValue(event.text);
        const score = text === value ? 2 : value.length > 1 && text.includes(value) ? 1 : 0;
        if (score > 0) {
          const candidate: TextCandidate = {
            highlight: { pageNumber: page.pageNumber, rect: event.rect, kind: event.type },
            score,
          };
          if (score > bestTextScore) {
            bestTextScore = score;
            topTexts = [candidate];
          } else if (score === bestTextScore) {
            topTexts.push(candidate);
          }
        }
      }
    }
  }

  if (topWidgets.length === 1) {
    return topWidgets[0]!.highlight;
  }
  if (topWidgets.length > 1) {
    const distinctNames = new Set(topWidgets.map((item) => item.name ?? ""));
    if (distinctNames.size === 1 && topWidgets[0]!.name) {
      return (topWidgets.find((item) => item.valueMatched) ?? topWidgets[0]!).highlight;
    }
    if (topWidgets[0]!.pathMatched && occurrenceIndex >= 0 && occurrenceIndex < topWidgets.length) {
      return topWidgets[occurrenceIndex]!.highlight;
    }
  }

  if (topTexts.length === 1) {
    return topTexts[0]!.highlight;
  }
  if (topTexts.length > 1 && occurrenceIndex >= 0 && occurrenceIndex < topTexts.length) {
    return topTexts[occurrenceIndex]!.highlight;
  }

  return value ? findLineMergedTextHighlight(pages, value, occurrenceIndex) : undefined;
}
