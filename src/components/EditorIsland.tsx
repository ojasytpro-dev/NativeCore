import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import Editor, { type BeforeMount, type Monaco, type OnMount } from '@monaco-editor/react';
import { Check, ChevronRight, Columns2, EllipsisVertical, Pin, Search, TriangleAlert, X } from 'lucide-react';
import type { editor, IPosition, IRange, Uri } from 'monaco-editor';
import type { EditorSymbol, EditorTab, FileNode } from '../types/ide';
import type { SearchMode } from './SearchEverywhereModal';
import { WorkspaceDropdown } from './WorkspaceControls';
import { attachMonacoLsp, configureScriptDefaults } from '../lib/monaco-lsp';
import { attachJsxClose, attachReactNativeProviders, attachSnippetTab, type InlineSettings } from '../lib/react-native-editor';
import { projectDocumentUri, relativeDocumentPath, type TsLspClient } from '../lib/ts-lsp';
import { themeAccent, type Settings } from '../lib/settings';
import { ImagePreview, projectImageType } from './ImagePreview';
import { FileTypeIcon } from './FileTypeIcon';

interface EditorIslandProps {
  tabs: EditorTab[];
  files: FileNode[];
  onOpenFile: (file: FileNode) => void;
  symbols: EditorSymbol[];
  onSelectSymbol: (symbol: EditorSymbol) => void;
  onPinTab: (id: string) => void;
  onReorderTab: (source: string, target: string) => void;
  projectRoot: string | null;
  tsLsp: TsLspClient | null;
  inlineSettings: InlineSettings;
  onOpenDefinition: (uri: string, line: number, column: number) => Promise<boolean>;
  activeTabId: string | null;
  onSelectTab: (tabId: string) => void;
  onCloseTab: (tabId: string) => void;
  onChangeContent: (tabId: string, content: string) => void;
  onSaveTab: (tabId: string) => void;
  onOpenSearch: (mode?: SearchMode) => void;
  onOpenNavigation: () => void;
  onCursorChange: (cursor: { tabId: string; line: number; column: number }) => void;
  settings: Pick<Settings, 'fontSize' | 'tabSize' | 'wordWrap' | 'minimap' | 'lineNumbers' | 'inlineEnabled' | 'accent' | 'theme'>;
  onWordWrapChange: (enabled: boolean) => void;
  showStructure: boolean;
  onSymbolsChange: (symbols: EditorSymbol[]) => void;
  goToLine: number;
  symbolToReveal: { tabId: string; line: number; column?: number } | null;
  showDemoChanges: boolean;
}

function defineEditorTheme(monaco: Monaco, accent: string, theme: Settings['theme']) {
  const style = getComputedStyle(document.documentElement);
  const color = (token: string) => style.getPropertyValue(token).trim();
  const syntax = (token: string) => color(token).replace(/^#/, '');
  monaco.editor.defineTheme('nativecore-dark', {
    base: theme === 'light' ? 'vs' : 'vs-dark',
    inherit: true,
    rules: [
      { token: 'comment', foreground: syntax('--color-meta'), fontStyle: 'italic' },
      { token: 'keyword', foreground: syntax('--nc-code-keyword') },
      { token: 'string', foreground: syntax('--nc-code-string') },
      { token: 'number', foreground: syntax('--nc-code-number') },
      { token: 'function', foreground: syntax('--nc-code-function') },
      { token: 'constant', foreground: syntax('--nc-code-constant') },
      { token: 'constant.language', foreground: syntax('--nc-code-constant') },
      { token: 'type', foreground: syntax('--nc-code-type') },
      { token: 'type.identifier', foreground: syntax('--nc-code-type') },
      { token: 'identifier', foreground: syntax('--color-ink') },
    ],
    colors: {
      'editor.background': color('--color-editor'),
      'editor.foreground': color('--color-ink'),
      'editorGutter.background': color('--color-editor'),
      'editorLineNumber.foreground': color('--color-meta'),
      'editorLineNumber.activeForeground': color('--color-ink'),
      'editor.lineHighlightBackground': color('--color-raised') + '88',
      'editor.lineHighlightBorder': '#00000000',
      'editor.selectionBackground': accent + '46',
      'editorBracketMatch.background': accent + '26',
      'editorBracketMatch.border': accent + '66',
      'editorCursor.foreground': accent,
      'editorWidget.background': color('--color-raised'),
      'editorWidget.border': color('--color-stroke'),
      'editorSuggestWidget.background': color('--color-raised'),
      'editorSuggestWidget.border': color('--color-elevated-border'),
      'editorSuggestWidget.selectedBackground': color('--color-selection'),
      'editorHoverWidget.background': color('--color-raised'),
      'editorHoverWidget.border': color('--color-elevated-border'),
      'editorStickyScroll.background': color('--color-editor'),
      'editorStickyScrollHover.background': color('--color-hover'),
      'scrollbar.shadow': '#00000000',
      'scrollbarSlider.background': color('--color-stroke'),
      'scrollbarSlider.hoverBackground': color('--color-elevated-border'),
      'scrollbarSlider.activeBackground': color('--color-meta'),
      'editorIndentGuide.background1': color('--color-stroke'),
      'editorIndentGuide.activeBackground1': color('--color-meta'),
      'editorBracketHighlight.foreground1': color('--nc-code-type'),
      'editorBracketHighlight.foreground2': color('--nc-code-function'),
      'editorBracketHighlight.foreground3': color('--nc-code-string'),
      'editorBracketHighlight.foreground4': color('--nc-code-keyword'),
      'editorBracketHighlight.foreground5': color('--nc-code-number'),
      'editorBracketHighlight.foreground6': color('--nc-code-constant'),
    },
  });
}

interface NavigationItem {
  text: string;
  kind: string;
  spans: { start: number }[];
  childItems?: NavigationItem[];
}

export const EditorIsland: React.FC<EditorIslandProps> = ({
  tabs, files, onOpenFile, symbols, onSelectSymbol, onPinTab, onReorderTab,
  projectRoot,
  tsLsp,
  inlineSettings,
  onOpenDefinition,
  activeTabId,
  onSelectTab,
  onCloseTab,
  onChangeContent,
  onSaveTab,
  onOpenSearch,
  onOpenNavigation,
  onCursorChange,
  settings,
  onWordWrapChange,
  showStructure,
  onSymbolsChange,
  symbolToReveal,
  goToLine,
  showDemoChanges,
}) => {
  const activeTab = tabs.find((t) => t.id === activeTabId) ?? null;
  const imageType = activeTab && projectImageType(activeTab.path);
  const [mounted, setMounted] = useState<{ id: string; editor: editor.IStandaloneCodeEditor; monaco: Monaco } | null>(null);
  const saveTab = useRef(onSaveTab);
  saveTab.current = onSaveTab;
  const [split, setSplit] = useState<'right' | 'down' | null>(null);
  const isSplit = split !== null;
  const dragTab = useRef<string | null>(null);
  const { fontSize, tabSize, wordWrap, minimap, lineNumbers, inlineEnabled } = settings;
  const [inspection, setInspection] = useState<{ tabId: string; markers: editor.IMarker[] } | null>(null);
  const splitContainer = useRef<HTMLDivElement>(null);
  const splitEditor = useRef<editor.IStandaloneCodeEditor | null>(null);
  const preferences = useRef(inlineSettings);
  preferences.current = inlineSettings;
  const definition = useRef(onOpenDefinition);
  definition.current = onOpenDefinition;
  const monacoApi = mounted?.monaco;
  const accent = themeAccent(settings);

  const options = useMemo<editor.IStandaloneEditorConstructionOptions>(() => ({
    fontFamily: "'JetBrains Mono Variable', 'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    fontLigatures: true,
    fontSize,
    lineHeight: Math.round(fontSize * 1.55),
    minimap: { enabled: minimap, renderCharacters: false, maxColumn: 80, scale: 1 },
    scrollbar: { vertical: 'visible', horizontal: 'auto', verticalScrollbarSize: 10, horizontalScrollbarSize: 10, useShadows: false },
    overviewRulerBorder: false,
    overviewRulerLanes: 3,
    scrollBeyondLastLine: true,
    renderLineHighlight: 'line',
    renderLineHighlightOnlyWhenFocus: isSplit,
    occurrencesHighlight: 'off',
    selectionHighlight: false,
    padding: { top: 10, bottom: 10 },
    tabSize,
    lineNumbers: lineNumbers ? 'on' : 'off',
    automaticLayout: true,
    folding: true,
    showFoldingControls: 'always',
    guides: { indentation: true, highlightActiveIndentation: true },
    stickyScroll: { enabled: true },
    linkedEditing: true,
    colorDecorators: true,
    defaultColorDecorators: 'always',
    smoothScrolling: true,
    cursorSmoothCaretAnimation: 'on',
    inlineSuggest: { enabled: inlineEnabled, suppressSuggestions: true },
    readOnly: Boolean(activeTab?.readOnly),
    wordWrap: wordWrap ? 'on' : 'off',
    bracketPairColorization: { enabled: true },
  }), [activeTab?.readOnly, fontSize, inlineEnabled, isSplit, lineNumbers, minimap, tabSize, wordWrap]);
  const currentOptions = useRef(options);
  currentOptions.current = options;

  const handleBeforeMount: BeforeMount = useCallback((monaco) => {
    if (!monaco.languages.getLanguages().some(({ id }: { id: string }) => id === 'groovy')) {
      monaco.languages.register({ id: 'groovy', extensions: ['.gradle', '.groovy'] });
      monaco.languages.setMonarchTokensProvider('groovy', {
        keywords: ['abstract', 'as', 'assert', 'break', 'case', 'catch', 'class', 'continue', 'def',
          'default', 'do', 'else', 'enum', 'extends', 'final', 'finally', 'for', 'if', 'implements',
          'import', 'in', 'instanceof', 'interface', 'new', 'package', 'private', 'protected',
          'public', 'return', 'static', 'super', 'switch', 'this', 'throw', 'throws', 'trait',
          'try', 'var', 'void', 'while'],
        tokenizer: {
          root: [
            [/\/\/.*$/, 'comment'],
            [/\/\*/, 'comment', '@comment'],
            [/"""/, 'string', '@tripleDouble'],
            [/'''/, 'string', '@tripleSingle'],
            [/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'/, 'string'],
            [/\b(?:true|false|null)\b/, 'constant.language'],
            [/[a-zA-Z_$][\w$]*/, { cases: { '@keywords': 'keyword', '@default': 'identifier' } }],
            [/\b(?:0[xX][0-9a-fA-F_]+|\d[\d_]*(?:\.\d[\d_]*)?(?:[eE][+-]?\d+)?)[gGdDfFlLiI]?\b/, 'number'],
            [/[{}()[\]]/, '@brackets'],
            [/[=<>!~?:&|+\-*\/%^]+/, 'operator'],
            [/[;,.]/, 'delimiter'],
          ],
          comment: [[/\*\//, 'comment', '@pop'], [/./, 'comment']],
          tripleDouble: [[/"""/, 'string', '@pop'], [/\\./, 'string.escape'], [/./, 'string']],
          tripleSingle: [[/'''/, 'string', '@pop'], [/\\./, 'string.escape'], [/./, 'string']],
        },
      });
    }
    defineEditorTheme(monaco, accent, settings.theme);
    configureScriptDefaults(monaco);
  }, [accent, settings.theme]);

  useEffect(() => {
    if (monacoApi) defineEditorTheme(monacoApi, accent, settings.theme);
  }, [accent, monacoApi, settings.theme]);

  useEffect(() => {
    if (!monacoApi) return;
    const detach = attachReactNativeProviders(monacoApi, () => preferences.current);
    const opener = monacoApi.editor.registerEditorOpener({
      openCodeEditor(_source: editor.ICodeEditor, resource: Uri, selection?: IRange | IPosition) {
        const line = selection && ('startLineNumber' in selection ? selection.startLineNumber : selection.lineNumber);
        const column = selection && ('startColumn' in selection ? selection.startColumn : selection.column);
        return definition.current(resource.toString(), line ?? 1, column ?? 1);
      },
    });
    return () => { detach(); opener.dispose(); };
  }, [monacoApi]);

  useEffect(() => {
    if (!monacoApi || !tsLsp || !projectRoot) return;
    return attachMonacoLsp(monacoApi, tsLsp, (model) => relativeDocumentPath(projectRoot, model.uri.toString()) ?? undefined);
  }, [monacoApi, projectRoot, tsLsp]);

  useEffect(() => {
    if (!mounted || mounted.id !== activeTabId) return;
    const capture = () => {
      const model = mounted.editor.getModel();
      if (!model) return;
      const markers = mounted.monaco.editor.getModelMarkers({ resource: model.uri });
      setInspection({ tabId: mounted.id, markers: markers.filter((marker: editor.IMarker) => marker.severity >= mounted.monaco.MarkerSeverity.Warning) });
    };
    capture();
    const markers = mounted.monaco.editor.onDidChangeMarkers(capture);
    const tags = attachJsxClose(mounted.editor);
    return () => { markers.dispose(); tags.dispose(); };
  }, [activeTabId, mounted]);

  const handleMount: OnMount = useCallback(
    (editor, monaco) => {
      if (!activeTabId) return;
      const snippets = attachSnippetTab(editor, monaco);
      editor.onDidDispose(() => snippets.dispose());
      setMounted({ id: activeTabId, editor, monaco });
      editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, () => {
        saveTab.current(activeTabId);
      });
      const publishPosition = () => {
        const position = editor.getPosition();
        if (position) onCursorChange({ tabId: activeTabId, line: position.lineNumber, column: position.column });
      };
      publishPosition();
      editor.onDidChangeCursorPosition(publishPosition);
    },
    [activeTabId, onCursorChange]
  );

  useEffect(() => {
    if (!isSplit || !mounted || mounted.id !== activeTabId || !splitContainer.current) return;
    const { monaco } = mounted;
    const model = mounted.editor.getModel();
    if (!model) return;
    const secondary: editor.IStandaloneCodeEditor = monaco.editor.create(splitContainer.current, { ...currentOptions.current, model, ariaLabel: 'Right editor split' });
    splitEditor.current = secondary;
    const tags = attachJsxClose(secondary);
    const snippets = attachSnippetTab(secondary, monaco);
    secondary.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, () => saveTab.current(mounted.id));
    secondary.onDidChangeCursorPosition(({ position }: { position: IPosition }) => {
      onCursorChange({ tabId: mounted.id, line: position.lineNumber, column: position.column });
    });
    return () => {
      splitEditor.current = null;
      tags.dispose();
      snippets.dispose();
      secondary.dispose();
    };
  }, [isSplit, activeTabId, mounted, onCursorChange]);

  useEffect(() => {
    splitEditor.current?.updateOptions(options);
  }, [options]);
  useEffect(() => { mounted?.editor.getModel()?.updateOptions({ tabSize, insertSpaces: true }); }, [mounted, tabSize]);

  useEffect(() => {
    if (!showDemoChanges || activeTab?.path !== 'src/screens/HomeScreen.tsx' || !mounted || mounted.id !== activeTabId) return;
    const { monaco } = mounted;
    const ranges = [
      { from: 7, to: 9, className: 'git-gutter-changed', label: 'Modified in demo' },
      { from: 19, to: 23, className: 'git-gutter-added', label: 'Added in demo' },
    ];
    const decorations = [mounted.editor, splitEditor.current].filter((pane) => pane !== null).map((pane) =>
      pane.createDecorationsCollection(ranges.map(({ from, to, className, label }) => ({
        range: new monaco.Range(from, 1, to, 1),
        options: { isWholeLine: true, linesDecorationsClassName: className, linesDecorationsTooltip: label },
      })))
    );
    return () => decorations.forEach((collection) => collection.clear());
  }, [activeTab?.path, activeTabId, mounted, showDemoChanges, isSplit]);

  useEffect(() => {
    if (!mounted || mounted.id !== activeTabId) return;
    const { monaco } = mounted;
    const model = mounted.editor.getModel();
    const language = model?.getLanguageId();
    if (!model || (language !== 'typescript' && language !== 'javascript')) return;
    const getWorker = language === 'typescript'
      ? monaco.languages.typescript.getTypeScriptWorker
      : monaco.languages.typescript.getJavaScriptWorker;
    let cancelled = false;
    const timer = window.setTimeout(async () => {
      try {
        const worker = await (await getWorker())(model.uri);
        const tree: NavigationItem | undefined = await worker.getNavigationTree(model.uri.toString());
        if (cancelled || model.isDisposed()) return;
        const symbols: EditorSymbol[] = [];
        const collect = (items: NavigationItem[]) => {
          for (const item of items) {
            const span = item.spans[0];
            if (span && item.kind !== 'alias') {
              symbols.push({ name: item.text, kind: item.kind, line: model.getPositionAt(span.start).lineNumber });
            }
            if (item.childItems) collect(item.childItems);
          }
        };
        collect(tree?.childItems ?? []);
        onSymbolsChange(symbols.sort((a, b) => a.line - b.line));
      } catch {
        if (!cancelled) onSymbolsChange([]);
      }
    }, 160);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [mounted, activeTabId, activeTab?.content, showStructure, onSymbolsChange]);

  useEffect(() => {
    if (!symbolToReveal || !mounted || symbolToReveal.tabId !== mounted.id || mounted.id !== activeTabId) return;
    mounted.editor.setPosition({ lineNumber: symbolToReveal.line, column: symbolToReveal.column ?? 1 });
    mounted.editor.revealLineInCenterIfOutsideViewport(symbolToReveal.line);
    mounted.editor.focus();
  }, [activeTabId, mounted, symbolToReveal]);

  useEffect(() => {
    if (!goToLine) return;
    const pane = mounted?.editor;
    pane?.focus();
    void pane?.getAction('editor.action.gotoLine')?.run();
    // A status bar click is an edge-triggered request.
  }, [goToLine]);

  const breadcrumbs = activeTab ? activeTab.path.split(/[/\\]/) : [];
  let siblings = files;
  for (const name of breadcrumbs.slice(0, -1)) siblings = siblings.find((node) => node.kind === 'folder' && node.name === name)?.children ?? [];
  const problems = inspection?.tabId === activeTabId ? inspection.markers : [];
  const problemCount = problems.length;

  return (
    <section aria-label="Editor" className="workspace-island editor-island flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-editor">
      {/* Multi-Tab Bar */}
      {tabs.length > 0 && <div className="editor-tab-bar island-header flex h-[36px] shrink-0 items-end border-b border-stroke bg-island px-1.5">
        <div className="flex min-w-0 flex-1 items-end gap-0.5 overflow-x-auto">
        {[...tabs].sort((a, b) => Number(Boolean(b.pinned)) - Number(Boolean(a.pinned))).map((tab) => {
          const isActive = tab.id === activeTabId;
          return (
            <div
              key={tab.id}
              draggable
              onDragStart={(event) => { dragTab.current = tab.id; event.dataTransfer.setData('text/plain', tab.name); event.dataTransfer.effectAllowed = 'move'; }}
              onDragEnd={() => { dragTab.current = null; }}
              onDragOver={(event) => { if (dragTab.current) event.preventDefault(); }}
              onDrop={(event) => { event.preventDefault(); if (dragTab.current) onReorderTab(dragTab.current, tab.id); dragTab.current = null; }}
              className={`island-tab group relative flex h-[32px] shrink-0 items-center rounded-t-[7px] pr-1 transition-colors ${
                isActive
                  ? 'bg-tab-active text-ink'
                  : 'text-muted hover:bg-hover/70 hover:text-ink'
              }`}
            >
              {isActive && (
                <span className="pointer-events-none absolute inset-x-1.5 bottom-0 h-[2.5px] rounded-full bg-accent" />
              )}
              <button
                type="button"
                onClick={() => onSelectTab(tab.id)}
                aria-current={isActive ? 'true' : undefined}
                title={tab.path}
                className="flex h-full cursor-pointer items-center gap-1.5 pl-2.5 pr-1.5 font-medium"
              >
                {tab.pinned ? <Pin size={13} aria-label="Pinned" /> : <FileTypeIcon name={tab.name} />}
                <span>{tab.name}</span>
                {tab.isDirty && (
                  <span className="size-1.5 rounded-full bg-accent" title="Unsaved changes" />
                )}
              </button>
              <button
                type="button"
                onClick={() => onCloseTab(tab.id)}
                title={`Close ${tab.name}`}
                className={`grid size-5 cursor-pointer place-items-center rounded-sm text-icon hover:bg-stroke hover:text-ink focus-visible:opacity-100 ${isActive ? 'opacity-100' : 'opacity-0 group-hover:opacity-100'}`}
              >
                <X aria-hidden strokeWidth={1.5} className="size-3" />
              </button>
            </div>
          );
        })}
        </div>
        {!imageType && <div className="flex shrink-0 items-center gap-px border-l border-[#383a3f] pl-1">
          {activeTab && (
            <button
              type="button"
              aria-label={problemCount ? `${problemCount} inspection problems` : 'No inspection problems'}
              data-tooltip={problemCount ? 'Go to next inspection problem' : 'No inspection problems'}
              onClick={() => mounted?.editor.trigger('inspection', 'editor.action.marker.next', null)}
              className={`editor-inspection flex h-[21px] items-center gap-1 px-1.5 text-[11px] hover:bg-hover ${problemCount ? 'text-warning' : 'text-positive'}`}
            >
              {problemCount ? (
                <><TriangleAlert aria-hidden className="size-[13px]" />{problemCount}</>
              ) : (
                <><Check aria-hidden className="size-[13px]" /><span className="hidden sm:inline">No problems</span></>
              )}
            </button>
          )}
          <button type="button" aria-label="Split editor right" aria-pressed={split === 'right'} data-tooltip={split === 'right' ? 'Close right editor split' : 'Split editor right'}
            disabled={!activeTab} onClick={() => setSplit((value) => value === 'right' ? null : 'right')} className={`icon-button !size-6 ${isSplit ? 'bg-selection text-ink' : 'text-icon'}`}>
            <Columns2 className="size-3.5" />
          </button>
          <WorkspaceDropdown label="More editor actions" trigger={<EllipsisVertical size={14} className="text-icon" />}>
            {(close) => <>
              <button type="button" onClick={() => { onWordWrapChange(!wordWrap); close(); }}>{wordWrap ? 'Disable soft wrap' : 'Enable soft wrap'}</button>
              {activeTab && <>
                <button type="button" onClick={() => { close(); onSaveTab(activeTab.id); }}>Save current file</button>
                <button type="button" onClick={() => { close(); onPinTab(activeTab.id); }}>{activeTab.pinned ? 'Unpin tab' : 'Pin tab'}</button>
                <button type="button" onClick={() => { close(); setSplit(split === 'down' ? null : 'down'); }}>{split === 'down' ? 'Close horizontal split' : 'Split editor down'}</button>
              </>}
              <button type="button" onClick={() => { close(); onOpenSearch(); }}>Search Everywhere</button>
              {problems.slice(0, 50).map((problem, index) => <button type="button" key={index} title={problem.message} onClick={() => {
                close();
                mounted?.editor.setPosition({ lineNumber: problem.startLineNumber, column: problem.startColumn });
                mounted?.editor.revealLineInCenter(problem.startLineNumber);
                mounted?.editor.focus();
              }}>Line {problem.startLineNumber} · {problem.message}</button>)}
            </>}
          </WorkspaceDropdown>
        </div>}
      </div>

      }

      {/* Breadcrumbs */}
      {activeTab && (
        <div className="flex h-[26px] shrink-0 items-center gap-0.5 border-b border-stroke/60 bg-editor px-3 text-[11.5px] text-secondary">
          {breadcrumbs.map((segment, idx) => {
            const isLast = idx === breadcrumbs.length - 1;
            return (
              <React.Fragment key={`${segment}-${idx}`}>
                {idx > 0 && <ChevronRight className="w-3 h-3 text-dim" />}
                {isLast ? <WorkspaceDropdown align="left" label="Sibling files" trigger={<span className="editor-crumb truncate font-medium text-ink">{segment}</span>}>
                  {(close) => siblings.filter((node) => node.kind === 'file').slice(0, 100).map((node) => <button key={node.id} type="button" onClick={() => { close(); onOpenFile(node); }}><FileTypeIcon name={node.name} />{node.name}</button>)}
                </WorkspaceDropdown> : <span className="editor-crumb truncate">{segment}</span>}
              </React.Fragment>
            );
          })}
          {symbols.length > 0 && <><ChevronRight size={12} className="text-dim" /><WorkspaceDropdown align="left" label="File symbols" trigger={<span className="inline-flex items-center gap-1"><Braces className="size-3 text-accent" />Symbols</span>}>
            {(close) => symbols.map((symbol) => <button key={symbol.name + ':' + symbol.line} type="button" onClick={() => { close(); onSelectSymbol(symbol); }}>{symbol.name}</button>)}
          </WorkspaceDropdown></>}
        </div>
      )}

      {/* Monaco Editor Surface */}
      <div className="relative flex min-h-0 min-w-0 flex-1 overflow-hidden">
        {activeTab && imageType ? (
          <ImagePreview key={(projectRoot ?? '') + activeTab.path} root={projectRoot} path={activeTab.path} name={activeTab.name} type={imageType} />
        ) : activeTab ? (
          <div className={`flex min-h-0 min-w-0 flex-1 overflow-hidden ${split === 'down' ? 'flex-col' : ''}`}>
          <div className="flex min-h-0 min-w-0 flex-1 overflow-hidden">
          <Editor
            key={activeTab.id}
            path={projectRoot ? projectDocumentUri(projectRoot, activeTab.path) : activeTab.path}
            language={activeTab.language}
            value={activeTab.content}
            theme="nativecore-dark"
            beforeMount={handleBeforeMount}
            onMount={handleMount}
            onChange={(val) => onChangeContent(activeTab.id, val ?? '')}
            options={options}
            wrapperProps={{ className: 'min-h-0 min-w-0 flex-1 overflow-hidden' }}
          />
          </div>
          {isSplit && <div ref={splitContainer} aria-label="Secondary editor" className={`min-h-0 min-w-0 flex-1 overflow-hidden border-stroke ${split === 'down' ? 'border-t' : 'border-l'}`} />}
          </div>
        ) : (
          <div className="workbench-empty editor-empty">
            <div className="editor-welcome">
              <img className="nativecore-logo opacity-85" src="/nativecore.svg" width={48} height={48} alt="" />
              <div className="text-center">
                <h2>No files are open</h2>
                <p className="mt-1 text-[12px] text-secondary">Jump to any file or command to start coding</p>
              </div>
              <div className="editor-shortcut-grid">
                <button type="button" className="editor-shortcut-row" onClick={() => onOpenSearch('files')}>
                  <span className="inline-flex items-center gap-2"><Search size={14} className="text-accent" /> Find File</span>
                  <kbd>Ctrl+Shift+N</kbd>
                </button>
                <button type="button" className="editor-shortcut-row" onClick={() => onOpenSearch('all')}>
                  <span className="inline-flex items-center gap-2"><Search size={14} className="text-accent" /> Search Everywhere</span>
                  <kbd>Ctrl+K</kbd>
                </button>
                <button type="button" className="editor-shortcut-row" onClick={() => onOpenSearch('recent')}>
                  <span className="inline-flex items-center gap-2"><History size={14} className="text-icon" /> Recent Files</span>
                  <kbd>Ctrl+E</kbd>
                </button>
                <button type="button" className="editor-shortcut-row" onClick={onOpenNavigation}>
                  <span className="inline-flex items-center gap-2"><FolderTree size={14} className="text-icon" /> Project Tree</span>
                  <kbd>Alt+1</kbd>
                </button>
              </div>
            </div>
          </div>
        )}
      </div>
    </section>
  );
};
