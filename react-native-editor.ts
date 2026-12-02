import type { Monaco } from '@monaco-editor/react';
import type { editor, IDisposable, IPosition, CancellationToken, languages } from 'monaco-editor';
import { invoke } from '@tauri-apps/api/core';
import { scriptLanguages } from './monaco-lsp';

export type InlineSettings = { endpoint: string; model: string; apiKey: string };
function componentNameFromPath(path: string): string {
  const filename = path.split(/[/\\]/).pop() ?? '';
  const stem = filename.replace(/\.[^.]*$/, '');
  const name = (stem.match(/[A-Za-z0-9]+/g) ?? [])
    .map((word) => word.charAt(0).toUpperCase() + word.slice(1))
    .join('');
  return /^[A-Z]/.test(name) ? name : 'Component';
}

function arrowComponent(name: string, imports: string[], styled = false): string {
  return [
    ...imports,
    '',
    'const ${1:' + name + '} = () => {',
    '\treturn (',
    styled ? '\t\t<View style={styles.container}>' : '\t\t<View>',
    '\t\t\t<Text>${2:' + name + '}</Text>',
    '\t\t</View>',
    '\t);',
    '};',
    '',
    'export default $1;',
    ...(styled ? [
      '',
      'const styles = StyleSheet.create({',
      '\tcontainer: {',
      '\t\tflex: 1,',
      '\t},',
      '});',
    ] : []),
    '$0',
  ].join('\n');
}

const reactImport = "import React from 'react';";
const nativeImport = "import { View, Text } from 'react-native';";
const nativeStyleImport = "import { StyleSheet, Text, View } from 'react-native';";
const componentSnippets: ReadonlyArray<readonly [string, string, (name: string) => string]> = [
  ['rafce', 'React arrow function export component', (name) => arrowComponent(name, [reactImport, nativeImport])],
  ['rnfe', 'React Native functional export component', (name) => arrowComponent(name, [nativeImport, reactImport])],
  ['rnfes', 'React Native functional export component with StyleSheet', (name) => arrowComponent(name, [nativeStyleImport, reactImport], true)],
  ['rnf', 'React Native function component', (name) => [
    nativeImport,
    '',
    'export default function ${1:' + name + '}() {',
    '\treturn (',
    '\t\t<View>',
    '\t\t\t<Text>${2:' + name + '}</Text>',
    '\t\t</View>',
    '\t);',
    '}',
    '$0',
  ].join('\n')],
  ['rfc', 'React function component', (name) => [
    reactImport,
    '',
    'export default function ${1:' + name + '}() {',
    '\treturn <div>${2:' + name + '}</div>;',
    '}',
    '$0',
  ].join('\n')],
];

const snippets = [
  ['imrn', 'Import from React Native', "import { $1 } from 'react-native';$0"],
  ['rnstyle', 'React Native StyleSheet', 'const styles = StyleSheet.create({\n\t${1:container}: {\n\t\t${2:flex: 1},\n\t},\n});'],
  ['usestate', 'React state hook', 'const [${1:value}, ${2:setValue}] = useState(${3:initialValue});'],
  ['useeffect', 'React effect hook', 'useEffect(() => {\n\t${1}\n}, [${2}]);'],
  ['pressable', 'React Native Pressable', '<Pressable onPress={${1:handlePress}}>\n\t<Text>${2:Label}</Text>\n</Pressable>'],
];

const allSnippets = [...componentSnippets, ...snippets];

function snippetText(insertText: string | ((name: string) => string), model: editor.ITextModel): string {
  return typeof insertText === 'function' ? insertText(componentNameFromPath(model.uri.path)) : insertText;
}

export function attachSnippetTab(pane: editor.IStandaloneCodeEditor, monaco: Monaco): IDisposable {
  const exactMatch = pane.createContextKey<boolean>('nativeCoreSnippetMatch', false);
  const findSnippet = () => {
    const model = pane.getModel();
    const position = pane.getPosition();
    if (!model || !position || !scriptLanguages.includes(model.getLanguageId())) return;
    const word = model.getWordUntilPosition(position);
    if (model.getWordAtPosition(position)?.endColumn !== position.column) return;
    const snippet = allSnippets.find(([label]) => label === word.word);
    if (snippet) return { model, word: word.word, template: snippet[2] };
  };
  const update = () => exactMatch.set(Boolean(findSnippet()));
  const listeners = [pane.onDidChangeCursorPosition(update), pane.onDidChangeModelContent(update), pane.onDidChangeModel(update)];
  update();
  const action = pane.addAction({
    id: 'nativecore.expandSnippet',
    label: 'Expand React or React Native Snippet',
    keybindings: [monaco.KeyCode.Tab],
    precondition: 'nativeCoreSnippetMatch && editorTextFocus && !editorReadonly && !editorTabMovesFocus && !editorHasSelection && !inSnippetMode && !suggestWidgetVisible && !inlineSuggestionVisible',
    run() {
      const match = findSnippet();
      if (!match) return;
      // Monaco's snippet controller preserves linked placeholders and undo.
      const controller = pane.getContribution<editor.IEditorContribution & {
        insert(template: string, options: { overwriteBefore: number }): void;
      }>('snippetController2');
      controller?.insert(snippetText(match.template, match.model), { overwriteBefore: match.word.length });
    },
  });
  return { dispose() {
    exactMatch.reset();
    action.dispose();
    for (const listener of listeners) listener.dispose();
  } };
}

function localCompletion(before: string, after: string) {
  if (/^\s*[A-Za-z_$]/.test(after)) return '';
  for (const [needle, completion] of [
    ['StyleSheet.create', 'StyleSheet.create({\n  container: { flex: 1 },\n})'],
    ['useState', 'useState()'],
    ['useEffect', 'useEffect(() => {\n  \n}, [])'],
  ]) {
    const fragment = before.match(/[A-Za-z.$]+$/)?.[0];
    if (fragment && fragment.length >= 4 && needle.startsWith(fragment)) {
      const head = needle.slice(fragment.length);
      return /^\s*\(/.test(after) ? head : completion.slice(fragment.length);
    }
  }
  const tag = before.match(/<(Vie?w?|Tex?t?|Pres?s?a?b?l?e?)$/)?.[1];
  const component = tag && ['View', 'Text', 'Pressable'].find((name) => name.startsWith(tag));
  if (component && !/^\s*[>/]/.test(after)) {
    const indent = before.match(/(?:^|\n)([ \t]*)[^\n]*$/)?.[1] ?? '';
    return component.slice(tag.length) + '>\n' + indent + '  \n' + indent + '</' + component + '>';
  }
  return '';
}

const jsxModel = (model: editor.ITextModel) => /\.(tsx|jsx)$/i.test(model.uri.path);
const sourceCache = new WeakMap<editor.ITextModel, { version: number; parsed: Promise<import('typescript').SourceFile> }>();
async function jsxSource(model: editor.ITextModel) {
  const ts = await import('typescript');
  if (model.isDisposed()) return;
  const version = model.getVersionId();
  let cache = sourceCache.get(model);
  if (cache?.version !== version) {
    cache = { version, parsed: Promise.resolve(ts.createSourceFile(model.uri.path, model.getValue(),
      ts.ScriptTarget.Latest, true, /\.tsx$/i.test(model.uri.path) ? ts.ScriptKind.TSX : ts.ScriptKind.JSX)) };
    sourceCache.set(model, cache);
  }
  return { ts, source: await cache.parsed, version };
}

export function attachJsxClose(pane: editor.IStandaloneCodeEditor): IDisposable {
  return pane.onDidChangeModelContent(async (event) => {
    if (event.isUndoing || event.isRedoing || event.changes.length !== 1 || event.changes[0].text !== '>') return;
    const changedModel = pane.getModel();
    await Promise.resolve();
    if (!changedModel || pane.getModel() !== changedModel || changedModel.getVersionId() !== event.versionId) return;
    const model = pane.getModel();
    const positions = pane.getSelections();
    const position = pane.getPosition();
    if (!model || !position || positions?.length !== 1 || !jsxModel(model)) return;
    const text = model.getValue();
    const offset = model.getOffsetAt(position);
    if (offset !== event.changes[0].rangeOffset + 1) return;
    const parsed = await jsxSource(model);
    const current = pane.getPosition();
    if (!parsed || pane.getModel() !== model || model.getValue() !== text || !current || model.getOffsetAt(current) !== offset) return;
    const { ts, source } = parsed;
    let closing = '';
    const visit = (node: import('typescript').Node) => {
      if (offset < node.pos || offset > node.end) return;
      if (ts.isJsxElement(node) && node.openingElement.end === offset) {
        const name = node.openingElement.tagName.getText(source);
        if (node.closingElement.tagName.getText(source) !== name) closing = '</' + name + '>';
      } else if (ts.isJsxFragment(node) && node.openingFragment.end === offset
        && node.closingFragment.getText(source) !== '</>') {
        closing = '</>';
      } else {
        ts.forEachChild(node, visit);
      }
    };
    visit(source);
    if (!closing) return;
    pane.executeEdits('nativecore-jsx-close', [{
      range: { startLineNumber: position.lineNumber, startColumn: position.column, endLineNumber: position.lineNumber, endColumn: position.column },
      text: closing,
    }], positions);
  });
}

export function attachReactNativeProviders(monaco: Monaco, settings: () => InlineSettings) {
  const disposables = [
    monaco.languages.registerCompletionItemProvider(scriptLanguages, {
      provideCompletionItems(model: editor.ITextModel, position: IPosition) {
        const word = model.getWordUntilPosition(position);
        const range = new monaco.Range(position.lineNumber, word.startColumn, position.lineNumber, word.endColumn);
        const matching = allSnippets.filter(([label]) => label.startsWith(word.word));
        return { suggestions: matching.map(([label, detail, insertText]) => ({
          label, detail, insertText: snippetText(insertText, model),
          range, kind: monaco.languages.CompletionItemKind.Snippet,
          sortText: label === word.word ? '0' : label,
          insertTextRules: monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet,
        })) };
      },
    }),
    monaco.languages.registerInlineCompletionsProvider(scriptLanguages, {
      async provideInlineCompletions(model: editor.ITextModel, position: IPosition, _context: languages.InlineCompletionContext, token: CancellationToken) {
        if (token.isCancellationRequested) return { items: [] };
        const offset = model.getOffsetAt(position);
        const version = model.getVersionId();
        const start = model.getPositionAt(Math.max(0, offset - 8000));
        const prefix = model.getValueInRange({
          startLineNumber: start.lineNumber,
          startColumn: start.column,
          endLineNumber: position.lineNumber, endColumn: position.column,
        });
        const suffixEnd = model.getPositionAt(offset + 2000);
        const suffix = model.getValueInRange({ startLineNumber: position.lineNumber, startColumn: position.column,
          endLineNumber: suffixEnd.lineNumber, endColumn: suffixEnd.column });
        const request = settings();
        let completion = localCompletion(prefix, suffix);
        if (request.endpoint.trim() && request.model.trim()) {
          await new Promise<void>((resolve) => {
            const timer = window.setTimeout(() => { subscription.dispose(); resolve(); }, 350);
            const subscription = token.onCancellationRequested(() => {
              window.clearTimeout(timer);
              subscription.dispose();
              resolve();
            });
          });
          if (token.isCancellationRequested || model.isDisposed() || version !== model.getVersionId()) return { items: [] };
          try {
            const result = await invoke<string>('request_inline_completion', { request: { ...request, prefix, suffix } });
            if (result.trim() && !result.trimStart().startsWith('\x60\x60\x60')) completion = result;
          } catch { /* Keep local suggestions when the optional endpoint is unavailable. */ }
        }
        if (!completion || token.isCancellationRequested || model.isDisposed() || version !== model.getVersionId()) return { items: [] };
        return { suppressSuggestions: true, items: [{ insertText: completion,
          range: new monaco.Range(position.lineNumber, position.column, position.lineNumber, position.column) }] };
      },
      freeInlineCompletions() {},
      disposeInlineCompletions() {},
    }),
    monaco.languages.registerLinkedEditingRangeProvider(scriptLanguages, {
      async provideLinkedEditingRanges(model: editor.ITextModel, position: IPosition, token: CancellationToken) {
        if (!jsxModel(model)) return;
        const parsed = await jsxSource(model);
        if (!parsed || token.isCancellationRequested || model.isDisposed() || model.getVersionId() !== parsed.version) return;
        const { ts, source } = parsed;
        const offset = model.getOffsetAt(position);
        const visit = (node: import('typescript').Node): import('monaco-editor').IRange[] | undefined => {
          if (offset < node.pos || offset > node.end) return;
          if (ts.isJsxElement(node)) {
            const opening = node.openingElement.tagName;
            const closing = node.closingElement.tagName;
            const inTag = (tag: import('typescript').Node) => offset >= tag.getStart(source) && offset <= tag.end;
            if ((inTag(opening) || inTag(closing)) && opening.getText(source) === closing.getText(source)) {
              return [opening, closing].map((tag) => monaco.Range.fromPositions(model.getPositionAt(tag.getStart(source)), model.getPositionAt(tag.end)));
            }
          }
          return ts.forEachChild(node, visit);
        };
        const ranges = visit(source);
        return ranges && { ranges, wordPattern: /[A-Za-z0-9_.$:-]+/ };
      },
    }),
  ];
  return () => disposables.forEach((element) => element.dispose());
}
