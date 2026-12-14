import type { editor } from "monaco-editor";
import { onUnmounted, ref, watch } from "vue";
import { resolvedTheme } from "@/lib/theme";

export type MonacoLanguage = "xml" | "plaintext";

export interface UseMonacoEditorOptions {
  buildOptions: () => editor.IStandaloneEditorConstructionOptions;
  onUserChange?: (length: number) => void;
  onMouseDown?: (event: editor.IEditorMouseEvent) => void;
}

const DEFAULT_EDITOR_OPTIONS: editor.IStandaloneEditorConstructionOptions = {
  tabFocusMode: true,
  automaticLayout: true,
  // Simple wrapping keeps large minified XML/Base64 lines readable without DOM measurement.
  wordWrap: "on",
  wrappingStrategy: "simple",
  largeFileOptimizations: true,
  bracketPairColorization: { enabled: false },
  occurrencesHighlight: "off",
  selectionHighlight: false,
  folding: false,
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  links: false,
  fontSize: 12,
};

export function useMonacoEditor(options: UseMonacoEditorOptions) {
  const ready = ref(false);
  const failed = ref(false);
  /** 内容区左上角偏移与行高，供外部提示层与编辑器首行对齐。 */
  const contentLeft = ref(0);
  const lineHeight = ref(0);

  let editorApi: typeof editor | undefined;
  let instance: editor.IStandaloneCodeEditor | undefined;
  let model: editor.ITextModel | undefined;
  let decorations: editor.IEditorDecorationsCollection | undefined;
  let contentListener: { dispose: () => void } | undefined;
  let mouseDownListener: { dispose: () => void } | undefined;
  let layoutListener: { dispose: () => void } | undefined;
  let generation = 0;
  let applyingProgrammaticEdit = false;

  function applyTheme() {
    editorApi?.setTheme(resolvedTheme.value === "dark" ? "vs-dark" : "vs");
  }

  function syncLayoutInfo() {
    if (!instance) return;
    const info = instance.getLayoutInfo();
    contentLeft.value = info.contentLeft;
    lineHeight.value = editorApi ? instance.getOption(editorApi.EditorOption.lineHeight) : 0;
  }

  function resetScrollPosition() {
    instance?.setPosition({ lineNumber: 1, column: 1 });
    instance?.setScrollPosition({ scrollTop: 0, scrollLeft: 0 });
  }

  function bindModelListener(target: editor.ITextModel) {
    contentListener?.dispose();
    contentListener = undefined;
    if (!options.onUserChange) return;
    const onUserChange = options.onUserChange;
    contentListener = target.onDidChangeContent(() => {
      if (applyingProgrammaticEdit || model !== target) return;
      onUserChange(target.getValueLength());
    });
  }

  async function mount(
    host: HTMLElement,
    initial: { text: string | (() => string); language: MonacoLanguage; resetScroll?: boolean },
  ): Promise<boolean> {
    if (instance || failed.value) return false;
    const currentGen = ++generation;
    try {
      const { editor: api } = await import("./monaco");
      if (currentGen !== generation || !host.isConnected) return false;

      editorApi = api;
      const initialText = typeof initial.text === "function" ? initial.text() : initial.text;
      model = api.createModel(initialText, initial.language);
      instance = api.create(host, {
        ...DEFAULT_EDITOR_OPTIONS,
        ...options.buildOptions(),
        model,
      });
      applyTheme();
      bindModelListener(model);
      syncLayoutInfo();
      layoutListener = instance.onDidLayoutChange(syncLayoutInfo);
      if (options.onMouseDown) {
        mouseDownListener = instance.onMouseDown(options.onMouseDown);
      }
      if (initial.resetScroll) {
        resetScrollPosition();
      }
      ready.value = true;
      return true;
    } catch {
      if (currentGen === generation) {
        failed.value = true;
      }
      return false;
    }
  }

  function dispose() {
    generation++;
    contentListener?.dispose();
    contentListener = undefined;
    mouseDownListener?.dispose();
    mouseDownListener = undefined;
    layoutListener?.dispose();
    layoutListener = undefined;
    instance?.dispose();
    instance = undefined;
    decorations = undefined;
    model?.dispose();
    model = undefined;
    ready.value = false;
  }

  function setModel(text: string, language: MonacoLanguage, resetScroll = true) {
    if (!instance || !editorApi) return;
    const previous = model;
    const next = editorApi.createModel(text, language);
    model = next;
    instance.setModel(next);
    previous?.dispose();
    bindModelListener(next);
    if (resetScroll) {
      resetScrollPosition();
    }
  }

  function setValue(next: string, resetScroll = true): boolean {
    if (!model) return false;
    applyingProgrammaticEdit = true;
    try {
      model.setValue(next);
    } finally {
      applyingProgrammaticEdit = false;
    }
    if (resetScroll) {
      resetScrollPosition();
    }
    return true;
  }

  function getValue(): string {
    return model?.getValue() ?? "";
  }

  function hasModel(): boolean {
    return model !== undefined;
  }

  function updateOptions(next: editor.IEditorOptions) {
    instance?.updateOptions(next);
  }

  function setDecorations(next: readonly editor.IModelDeltaDecoration[], revealLine?: number) {
    if (!instance) return;
    if (next.length > 0) {
      decorations ??= instance.createDecorationsCollection();
      decorations.set([...next]);
    } else {
      decorations?.clear();
    }
    if (revealLine !== undefined) instance.revealLineInCenter(revealLine);
  }

  function selectAll(): boolean {
    if (!instance || !model) return false;
    instance.focus();
    instance.setSelection(model.getFullModelRange());
    return true;
  }

  function find() {
    instance?.focus();
    void instance?.getAction("actions.find")?.run();
  }

  watch(resolvedTheme, applyTheme);
  onUnmounted(dispose);

  return {
    ready,
    failed,
    contentLeft,
    lineHeight,
    mount,
    dispose,
    setModel,
    setValue,
    getValue,
    hasModel,
    updateOptions,
    setDecorations,
    selectAll,
    find,
  };
}
