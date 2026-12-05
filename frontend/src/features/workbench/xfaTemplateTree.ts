import type { XfaBindMatch, XfaTemplateField } from "./api";

export interface EffectiveTemplateField {
  original: XfaTemplateField;
  modified: boolean;
  name: string;
  bindMatch: XfaBindMatch;
  bindRef: string;
  dataPattern: string;
  defaultValue: string;
}

export interface TemplateTreeNode {
  id: string;
  kind: "group" | "field";
  label: string;
  fieldCount: number;
  modifiedCount: number;
  field?: EffectiveTemplateField;
  children?: TemplateTreeNode[];
}

export interface TemplateTreeResult {
  roots: TemplateTreeNode[];
  allGroupIds: string[];
  defaultExpandedIds: string[];
  ancestorMap: Map<string, string[]>;
}

function summarizeTree(
  nodes: TemplateTreeNode[],
  depth: number,
  allGroupIds: string[],
  defaultExpandedIds: string[],
): { fields: number; modified: number } {
  let totalFields = 0;
  let totalModified = 0;

  for (const node of nodes) {
    if (node.kind === "field" && node.field) {
      node.fieldCount = 1;
      node.modifiedCount = node.field.modified ? 1 : 0;
      totalFields += 1;
      totalModified += node.modifiedCount;
      continue;
    }

    if (node.children) {
      allGroupIds.push(node.id);
      if (depth < 2) {
        defaultExpandedIds.push(node.id);
      }
      const counts = summarizeTree(node.children, depth + 1, allGroupIds, defaultExpandedIds);
      node.fieldCount = counts.fields;
      node.modifiedCount = counts.modified;
      totalFields += counts.fields;
      totalModified += counts.modified;
    }
  }

  return { fields: totalFields, modified: totalModified };
}

export function buildTemplateTree(items: readonly EffectiveTemplateField[]): TemplateTreeResult {
  const roots: TemplateTreeNode[] = [];
  const groupRegistry = new Map<string, TemplateTreeNode>();
  const ancestorMap = new Map<string, string[]>();

  for (const item of items) {
    const somParts = item.original.somPath
      .split(".")
      .map((s) => s.trim())
      .filter(Boolean);
    const groupParts = somParts.length > 1 ? somParts.slice(0, -1) : [];

    let currentChildren = roots;
    let prefix = "";
    const ancestors: string[] = [];

    for (const seg of groupParts) {
      prefix = prefix ? `${prefix}.${seg}` : seg;
      const groupId = `group:${prefix}`;
      let groupNode = groupRegistry.get(groupId);
      if (!groupNode) {
        groupNode = {
          id: groupId,
          kind: "group",
          label: seg,
          fieldCount: 0,
          modifiedCount: 0,
          children: [],
        };
        groupRegistry.set(groupId, groupNode);
        currentChildren.push(groupNode);
      }
      ancestors.push(groupId);
      currentChildren = groupNode.children!;
    }

    ancestorMap.set(item.original.nodePath, ancestors);
    currentChildren.push({
      id: `field:${item.original.nodePath}`,
      kind: "field",
      label: item.original.caption || item.name || "未命名字段",
      fieldCount: 1,
      modifiedCount: item.modified ? 1 : 0,
      field: item,
    });
  }

  const allGroupIds: string[] = [];
  const defaultExpandedIds: string[] = [];
  summarizeTree(roots, 0, allGroupIds, defaultExpandedIds);

  return { roots, allGroupIds, defaultExpandedIds, ancestorMap };
}
