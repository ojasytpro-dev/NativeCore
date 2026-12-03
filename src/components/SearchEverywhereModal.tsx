import React, { useEffect, useMemo, useRef, useState } from 'react';
import { FileCode2, Play, Search, Smartphone, Terminal, Zap } from 'lucide-react';
import type { EditorTab, FileNode, NpmScript } from '../types/ide';

export type SearchMode = 'all' | 'files' | 'recent';

interface SearchEverywhereModalProps {
  mode: SearchMode | null;
  recent: EditorTab[];
  files: FileNode[];
  npmScripts: NpmScript[];
  onClose: () => void;
  onOpenFile: (node: FileNode) => void;
  onRunScript: (script: NpmScript) => void;
  onRunApp: () => void;
  onFastRefresh: () => void;
  actions: SearchResult[];
  previewFile: (path: string) => Promise<string>;
}

export interface SearchResult {
  id: string;
  category: 'File' | 'Script' | 'Action' | 'Device' | 'Symbol' | 'Setting' | 'Project';
  shortcut?: string;
  title: string;
  subtitle: string;
  onSelect: () => void;
}

function flattenFiles(nodes: FileNode[]): FileNode[] {
  const out: FileNode[] = [];
  for (const node of nodes) {
    if (node.kind === 'file') {
      out.push(node);
    } else if (node.children) {
      out.push(...flattenFiles(node.children));
    }
  }
  return out;
}

function matchScore(text: string, query: string): number {
  const value = text.toLowerCase();
  const exact = value.indexOf(query);
  if (exact === 0) return query === value ? 1000 : 500;
  if (exact > 0) return 300 - Math.min(exact, 200);
  const pattern = query.replace(/\s+/g, '');
  let end = -1;
  let start = -1;
  for (const character of pattern) {
    end = value.indexOf(character, end + 1);
    if (end < 0) return 0;
    if (start < 0) start = end;
  }
  return Math.max(1, 90 - start - 2 * (end - start - pattern.length + 1));
}

export const SearchEverywhereModal: React.FC<SearchEverywhereModalProps> = ({
  mode,
  recent,
  files,
  npmScripts,
  onClose,
  onOpenFile,
  onRunScript,
  onRunApp,
  onFastRefresh,
  actions,
  previewFile,
}) => {
  const lastFocus = useRef<HTMLElement | null>(null);
  const [query, setQuery] = useState('');
  const [preview, setPreview] = useState<{path: string; text: string} | null>(null);
  const [selectedIndex, setSelectedIndex] = useState(0);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const resultList = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (mode) {
      setQuery('');
      setSelectedIndex(0);
      if (!lastFocus.current) lastFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      const frame = requestAnimationFrame(() => inputRef.current?.focus());
      return () => cancelAnimationFrame(frame);
    }
    if (document.activeElement === document.body) lastFocus.current?.focus();
    lastFocus.current = null;
  }, [mode]);

  const allItems = useMemo<SearchResult[]>(() => {
    const fileItems: SearchResult[] = flattenFiles(files).map((f) => ({
      id: `file-${f.path}`,
      category: 'File',
      title: f.name,
      subtitle: f.path,
      onSelect: () => onOpenFile(f),
    }));

    const scriptItems: SearchResult[] = npmScripts.map((s) => ({
      id: `script-${s.name}`,
      category: 'Script',
      title: `npm run ${s.name}`,
      subtitle: s.command,
      onSelect: () => onRunScript(s),
    }));

    const actionItems: SearchResult[] = [
      {
        id: 'action-run',
        category: 'Action',
        title: 'Run App on Target Device',
        subtitle: 'Start Metro bundler & launch active device',
        onSelect: onRunApp,
        shortcut: 'Shift+F10',
      },
      {
        id: 'action-refresh',
        category: 'Action',
        title: 'Fast Refresh / Reload JS',
        subtitle: 'Send reload signal to Metro',
        onSelect: onFastRefresh,
      },
    ];

    if (mode === 'recent') return recent.map((tab) => ({
      id: tab.id, category: 'File', title: tab.name, subtitle: tab.path,
      onSelect: () => onOpenFile({ id: tab.id, path: tab.path, name: tab.name, kind: 'file', language: tab.language }),
    }));
    return mode === 'files' ? fileItems : [...actionItems, ...actions, ...fileItems, ...scriptItems];
  }, [files, mode, recent, npmScripts, onOpenFile, onRunScript, onRunApp, onFastRefresh, actions]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return allItems.slice(0, 10);
    return allItems
      .map((item) => ({ item, score: Math.max(matchScore(item.title, q), matchScore(item.subtitle, q) / 2) }))
      .filter(({ score }) => score > 0)
      .sort((a, b) => b.score - a.score)
      .slice(0, 12)
      .map(({ item }) => item);
  }, [allItems, query]);

  useEffect(() => {
    resultList.current?.querySelector('[data-selected="true"]')?.scrollIntoView({ block: 'nearest' });
  }, [selectedIndex]);

  const previewPath = mode === 'files' ? filtered[selectedIndex]?.subtitle : undefined;
  useEffect(() => {
    if (!previewPath) return;
    let active = true;
    const timer = window.setTimeout(() => {
      void previewFile(previewPath).then(
        (text) => { if (active) setPreview({ path: previewPath, text: text.slice(0, 3200) }); },
        () => { if (active) setPreview({ path: previewPath, text: 'Preview unavailable' }); },
      );
    }, 160);
    return () => { active = false; window.clearTimeout(timer); };
  }, [previewPath, previewFile]);

  if (!mode) return null;
  const title = mode === 'recent' ? 'Recent Files' : mode === 'files' ? 'Go to File' : 'Search Everywhere';

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') {
      onClose();
    } else if (e.key === 'Tab') {
      e.preventDefault();
      inputRef.current?.focus();
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      setSelectedIndex((i) => Math.max(0, Math.min(filtered.length - 1, i + 1)));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setSelectedIndex((i) => Math.max(0, i - 1));
    } else if (e.key === 'Enter' && filtered[selectedIndex]) {
      e.preventDefault();
      filtered[selectedIndex].onSelect();
      onClose();
    }
  };

  return (
    <div
      onClick={onClose}
      className="fixed inset-0 z-50 flex items-start justify-center bg-black/60 px-3 pt-[14vh]"
    >
      <div
        onClick={(e) => e.stopPropagation()}
        onKeyDown={handleKeyDown}
        role="dialog"
        aria-label={title}
        aria-modal="true"
        className="command-palette w-full max-w-[580px] overflow-hidden rounded-[8px] border border-stroke bg-island"
      >
        {/* Search Input */}
        <div className="flex items-center gap-2.5 border-b border-stroke bg-raised px-3.5 py-2.5">
          <Search className="w-4 h-4 text-accent shrink-0" />
          <input
            ref={inputRef}
            type="text"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setSelectedIndex(0);
            }}
            aria-label="Search files, actions, symbols, settings, and projects"
            placeholder={mode === 'recent' ? 'Filter recent files' : mode === 'files' ? 'Search project files' : 'Search files, actions, symbols, settings, and projects'}
            className="min-w-0 flex-1 bg-transparent text-[13.5px] text-ink placeholder:text-muted focus:outline-none"
          />
          <kbd className="px-1.5 py-0.5 rounded bg-workspace border border-stroke text-[10px] font-mono-ligatures text-muted">
            ESC
          </kbd>
        </div>

        {/* Results */}
        <div ref={resultList} className="max-h-[340px] overflow-y-auto p-1.5">
          {filtered.length === 0 ? (
            <div className="py-8 text-center text-muted text-[12.5px]">
              No matching files, scripts, or actions found.
            </div>
          ) : (
            filtered.map((item, idx) => {
              const isSelected = idx === selectedIndex;
              return (
                <button
                  key={item.id}
                  data-selected={isSelected}
                  type="button"
                  onMouseEnter={() => setSelectedIndex(idx)}
                  onClick={() => {
                    item.onSelect();
                    onClose();
                  }}
                  className={`w-full flex items-center justify-between gap-3 px-3 py-2 rounded-lg text-left transition-colors cursor-pointer ${
                    isSelected ? 'bg-selection' : 'hover:bg-raised'
                  }`}
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    {item.category === 'File' && (
                      <FileCode2 className="w-4 h-4 text-accent shrink-0" />
                    )}
                    {item.category === 'Script' && (
                      <Terminal className="w-4 h-4 text-icon shrink-0" />
                    )}
                    {item.category === 'Device' && <Smartphone className="w-4 h-4 text-icon shrink-0" />}
                    {item.category === 'Action' &&
                      (item.id.includes('run') ? (
                        <Play className="w-4 h-4 text-icon shrink-0" />
                      ) : (
                        <Zap className="w-4 h-4 text-icon shrink-0" />
                      ))}
                    <div className="min-w-0">
                      <div className="text-[13px] font-medium text-ink truncate">
                        {item.title}
                      </div>
                      <div className="text-[11px] text-muted truncate font-mono-ligatures">
                        {item.subtitle}
                      </div>
                    </div>
                  </div>

                  <span className="px-2 py-0.5 rounded bg-workspace border border-stroke text-[10.5px] text-muted shrink-0">
                    {item.shortcut ?? item.category}
                  </span>
                </button>
              );
            })
          )}
        </div>
        {previewPath && <pre aria-label="File preview" className="max-h-36 overflow-auto border-t border-stroke bg-editor p-3 text-xs text-secondary">{preview?.path === previewPath ? preview.text : 'Loading preview…'}</pre>}
      </div>
    </div>
  );
};
