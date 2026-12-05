import type { StreamHighlight, StreamPage, XfaEntry } from "./api";
import type { PdfDocument } from "./pdfjs";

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

function fieldPath(path: string) {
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
  const path = fieldPath(entry.path);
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

export function findStaticXfaField(
  pages: readonly StreamPage[],
  entry: XfaEntry,
): StreamHighlight | undefined {
  const path = fieldPath(entry.path);
  const value = normalizeValue(entry.value);
  let bestWidget: { highlight: StreamHighlight; score: number; name: string } | undefined;
  let ambiguousWidget = false;
  let bestText: { highlight: StreamHighlight; score: number } | undefined;
  let ambiguousText = false;

  for (const page of pages) {
    for (const event of page.events) {
      if (!event.rect) continue;
      if (event.type === "WIDGET" && event.name) {
        const score = matchingSuffix(path, fieldPath(event.name));
        const highlight = { pageNumber: page.pageNumber, rect: event.rect, kind: event.type };
        if (score && (!bestWidget || score > bestWidget.score)) {
          bestWidget = { highlight, score, name: event.name };
          ambiguousWidget = false;
        } else if (bestWidget && score === bestWidget.score && event.name !== bestWidget.name) {
          ambiguousWidget = true;
        }
      } else if (event.type === "TEXT" && value) {
        const text = normalizeValue(event.text);
        const score = text === value ? 2 : value.length > 1 && text.includes(value) ? 1 : 0;
        const highlight = { pageNumber: page.pageNumber, rect: event.rect, kind: event.type };
        if (score && (!bestText || score > bestText.score)) {
          bestText = { highlight, score };
          ambiguousText = false;
        } else if (bestText && score === bestText.score) {
          ambiguousText = true;
        }
      }
    }
  }

  return (
    (!ambiguousWidget ? bestWidget?.highlight : undefined) ??
    (!ambiguousText ? bestText?.highlight : undefined)
  );
}
