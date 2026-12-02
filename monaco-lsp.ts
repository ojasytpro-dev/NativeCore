import type { Monaco } from '@monaco-editor/react';
import type { CancellationToken, IPosition, IRange, editor, languages } from 'monaco-editor';
import { projectDocumentUri, uriKey, type LspPosition, type LspRange, type TsLspClient } from './ts-lsp';

export const scriptLanguages = ['typescript', 'javascript', 'typescriptreact', 'javascriptreact'];
const owner = 'nativecore-typescript-lsp';
type Markup = string | { value: string; kind?: string; language?: string };
type TextEdit = { newText: string; range: LspRange } | { newText: string; insert: LspRange; replace: LspRange };
type Completion = {
  label: string; labelDetails?: { detail?: string; description?: string }; kind?: number; detail?: string;
  documentation?: Markup; sortText?: string; filterText?: string; insertText?: string; insertTextFormat?: number;
  textEdit?: TextEdit; additionalTextEdits?: { newText: string; range: LspRange }[];
  commitCharacters?: string[]; deprecated?: boolean; tags?: number[];
};
type Location = { uri: string; range: LspRange } | { targetUri: string; targetRange: LspRange; targetSelectionRange: LspRange; originSelectionRange?: LspRange };

function range(value: LspRange) {
  return {
    startLineNumber: value.start.line + 1, startColumn: value.start.character + 1,
    endLineNumber: value.end.line + 1, endColumn: value.end.character + 1,
  };
}

function markup(content: Markup) {
  if (typeof content === 'string') return { value: content };
  if (content.language) return { value: '\x60\x60\x60' + content.language + '\n' + content.value + '\n\x60\x60\x60' };
  return { value: content.kind === 'plaintext' ? content.value.replace(/[\\\x60*_{}[\]()#+.!<>]/g, '\\$&') : content.value };
}

function compilerDefaults(monaco: Monaco) {
  return [monaco.languages.typescript.typescriptDefaults, monaco.languages.typescript.javascriptDefaults];
}

export function configureScriptDefaults(monaco: Monaco) {
  const ts = monaco.languages.typescript;
  for (const defaults of compilerDefaults(monaco)) {
    defaults.setCompilerOptions({
      target: ts.ScriptTarget.ESNext, module: ts.ModuleKind.ESNext, moduleResolution: ts.ModuleResolutionKind.NodeJs,
      jsx: ts.JsxEmit.ReactJSX, allowJs: true, allowSyntheticDefaultImports: true, allowNonTsExtensions: true,
      esModuleInterop: true, noEmit: true, strict: true,
    });
    defaults.setDiagnosticsOptions({ noSemanticValidation: true, noSyntaxValidation: false, noSuggestionDiagnostics: true });
  }
}

export function attachMonacoLsp(monaco: Monaco, lsp: TsLspClient, pathFor: (model: editor.ITextModel) => string | undefined) {
  const defaults = compilerDefaults(monaco);
  const modes = defaults.map((defaults) => defaults.modeConfiguration);
  defaults.forEach((configuration, index) => configuration.setModeConfiguration({
    ...modes[index], completionItems: false, hovers: false, definitions: false,
  }));
  const kindKeys = [
    'Text', 'Method', 'Function', 'Constructor', 'Field', 'Variable', 'Class', 'Interface', 'Module', 'Property',
    'Unit', 'Value', 'Enum', 'Keyword', 'Snippet', 'Color', 'File', 'Reference', 'Folder', 'EnumMember', 'Constant',
    'Struct', 'Event', 'Operator', 'TypeParameter',
  ] as const;
  const kind = monaco.languages.CompletionItemKind;
  const originals = new WeakMap<languages.CompletionItem, { item: Completion; fallback: languages.CompletionItemRanges | IRange }>();
  const convert = (item: Completion, fallback: languages.CompletionItemRanges | IRange): languages.CompletionItem => ({
    label: item.labelDetails ? { label: item.label, ...item.labelDetails } : item.label,
    kind: kind[kindKeys[(item.kind ?? 1) - 1] ?? 'Text'],
    detail: item.detail, documentation: item.documentation && markup(item.documentation),
    sortText: item.sortText, filterText: item.filterText, commitCharacters: item.commitCharacters,
    insertText: item.textEdit?.newText ?? item.insertText ?? item.label,
    insertTextRules: item.insertTextFormat === 2 ? monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet : undefined,
    range: item.textEdit ? ('range' in item.textEdit ? range(item.textEdit.range)
      : { insert: range(item.textEdit.insert), replace: range(item.textEdit.replace) }) : fallback,
    additionalTextEdits: item.additionalTextEdits?.map((edit) => ({ range: range(edit.range), text: edit.newText })),
    tags: item.deprecated || item.tags?.includes(1) ? [monaco.languages.CompletionItemTag.Deprecated] : undefined,
  });
  const send = async <T,>(method: string, params: unknown, token: CancellationToken) => {
    if (token.isCancellationRequested) return undefined;
    const controller = new AbortController();
    const subscription = token.onCancellationRequested(() => controller.abort());
    try { return await lsp.request<T>(method, params, controller.signal); }
    catch { return undefined; }
    finally { subscription.dispose(); }
  };
  const coordinates = (model: editor.ITextModel, position: IPosition) => {
    const path = pathFor(model);
    const uri = path && lsp.syncDocument(path, model.getValue());
    if (!uri) return;
    const lspPosition: LspPosition = { line: position.lineNumber - 1, character: position.column - 1 };
    return { textDocument: { uri }, position: lspPosition };
  };
  const refreshMarkers = (model: editor.ITextModel) => {
    const path = pathFor(model);
    if (!path) return;
    const diagnostics = lsp.diagnostics.get(uriKey(projectDocumentUri(lsp.root, path))) ?? [];
    const markerSeverity = monaco.MarkerSeverity;
    monaco.editor.setModelMarkers(model, owner, diagnostics.map((diagnostic) => ({
      ...range(diagnostic.range), message: diagnostic.message, source: diagnostic.source,
      code: diagnostic.code?.toString(),
      severity: [markerSeverity.Error, markerSeverity.Warning, markerSeverity.Info, markerSeverity.Hint][(diagnostic.severity ?? 1) - 1] ?? markerSeverity.Error,
    })));
  };
  const unlisten = lsp.onDiagnostics((key) => {
    for (const model of monaco.editor.getModels()) {
      if (uriKey(model.uri.toString()) === key) refreshMarkers(model);
    }
  });
  monaco.editor.getModels().forEach(refreshMarkers);
  const disposables = [
    monaco.editor.onDidCreateModel(refreshMarkers),
    monaco.languages.registerCompletionItemProvider(scriptLanguages, {
      triggerCharacters: lsp.capabilities.completionProvider?.triggerCharacters ?? ['.', '"', "'", '/', '@'],
      async provideCompletionItems(model: editor.ITextModel, position: IPosition, context: languages.CompletionContext, token: CancellationToken) {
        const params = coordinates(model, position);
        if (!params) return;
        const result = await send<Completion[] | { items: Completion[]; isIncomplete?: boolean } | null>('textDocument/completion', {
          ...params, context: { triggerKind: context.triggerKind === monaco.languages.CompletionTriggerKind.TriggerCharacter ? 2
            : context.triggerKind === monaco.languages.CompletionTriggerKind.TriggerForIncompleteCompletions ? 3 : 1, triggerCharacter: context.triggerCharacter },
        }, token);
        if (!result) return;
        const word = model.getWordAtPosition(position);
        const insert = new monaco.Range(position.lineNumber, word?.startColumn ?? position.column, position.lineNumber, position.column);
        const replace = new monaco.Range(position.lineNumber, insert.startColumn, position.lineNumber, word?.endColumn ?? position.column);
        const fallback = { insert, replace };
        const suggestions = (Array.isArray(result) ? result : result.items).map((item) => {
          const suggestion = convert(item, fallback);
          originals.set(suggestion, { item, fallback });
          return suggestion;
        });
        return { suggestions, incomplete: !Array.isArray(result) && Boolean(result.isIncomplete) };
      },
      async resolveCompletionItem(item: languages.CompletionItem, token: CancellationToken) {
        const original = originals.get(item);
        if (!original) return item;
        const resolved = await send<Completion>('completionItem/resolve', original.item, token);
        return resolved ? { ...item, ...convert({ ...original.item, ...resolved }, original.fallback) } : item;
      },
    }),
    monaco.languages.registerHoverProvider(scriptLanguages, {
      async provideHover(model: editor.ITextModel, position: IPosition, token: CancellationToken) {
        const params = coordinates(model, position);
        if (!params) return;
        const result = await send<{ contents: Markup | Markup[]; range?: LspRange } | null>('textDocument/hover', params, token);
        if (!result) return;
        return { contents: (Array.isArray(result.contents) ? result.contents : [result.contents]).map(markup),
          range: result.range && range(result.range) };
      },
    }),
    monaco.languages.registerDefinitionProvider(scriptLanguages, {
      async provideDefinition(model: editor.ITextModel, position: IPosition, token: CancellationToken) {
        const params = coordinates(model, position);
        if (!params) return;
        const result = await send<Location | Location[] | null>('textDocument/definition', params, token);
        if (!result) return;
        return (Array.isArray(result) ? result : [result]).map((location): languages.LocationLink => {
          if ('targetUri' in location) return { uri: monaco.Uri.parse(location.targetUri), range: range(location.targetRange),
            targetSelectionRange: range(location.targetSelectionRange), originSelectionRange: location.originSelectionRange && range(location.originSelectionRange) };
          return { uri: monaco.Uri.parse(location.uri), range: range(location.range) };
        });
      },
    }),
  ];
  return () => {
    unlisten();
    for (const disposable of disposables) disposable.dispose();
    for (const model of monaco.editor.getModels()) monaco.editor.setModelMarkers(model, owner, []);
    defaults.forEach((configuration, index) => configuration.setModeConfiguration(modes[index]));
  };
}
