import React, { useRef, useState } from 'react';
import {
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  Crosshair,
  FilePlus,
  Folder,
  FolderOpen,
  FolderRoot,
  Image as ImageIcon,
  GitBranch,
  Minus,
  Play,
  Sparkles,
  TerminalSquare,
  Type,
} from 'lucide-react';
import type {
  AssetItem,
  EditorSymbol,
  EditorTab,
  FileNode,
  LeftToolTab,
  NpmScript,
} from '../types/ide';
import { FileTypeIcon } from './FileTypeIcon';
import { displayProjectPath } from '../lib/project-path';
import { WorkspaceDropdown } from './WorkspaceControls';
import { ComponentOutline } from './ReactNativeTools';
import type { RnNode } from '../lib/rn-source';
import type { MobileTask } from '../lib/mobile-tasks';

export const leftToolLabels: Record<LeftToolTab, string> = {
  project: 'Project',
  git: 'Commit / Git',
  npm: 'NPM Scripts',
  structure: 'Structure',
  assets: 'Assets',
};

type EntryAction = 'file' | 'folder' | 'rename' | 'delete' | 'reveal';

const entryActions: { id: EntryAction; label: string }[] = [
  { id: 'file', label: 'New File' },
  { id: 'folder', label: 'New Folder' },
  { id: 'rename', label: 'Rename' },
  { id: 'delete', label: 'Delete' },
  { id: 'reveal', label: 'Reveal in File Explorer' },
];

interface ProjectIslandProps {
  projectName: string;
  projectPath: string;
  gitBranch: string;
  activeTab: LeftToolTab;
  isVisible: boolean;
  files: FileNode[];
  activeFilePath: string | null;
  dirtyPaths: Set<string>;
  gitStatuses?: Readonly<Record<string, 'modified' | 'untracked'>>;
  npmScripts: NpmScript[];
  mobileTasks: readonly MobileTask[];
  onRunMobileTask: (task: MobileTask) => void;
  assets: AssetItem[];
  tabs: EditorTab[];
  symbols: EditorSymbol[];
  jsxOutline: RnNode[];
  onSelectComponent: (node: RnNode) => void;
  onHide: () => void;
  onSelectTool: (tab: LeftToolTab) => void;
  onOpenFile: (node: FileNode) => void;
  onProjectEntry?: (action: EntryAction, node: FileNode, name: string, destinationParent?: string) => Promise<void>;
  onSelectFile: (id: string) => void;
  onSelectSymbol: (symbol: EditorSymbol) => void;
  onRunScript: (script: NpmScript) => void;
}

export const ProjectIsland: React.FC<ProjectIslandProps> = ({
  projectName,
  projectPath,
  gitBranch,
  activeTab,
  isVisible,
  files,
  activeFilePath,
  dirtyPaths,
  gitStatuses,
  npmScripts,
  mobileTasks,
  onRunMobileTask,
  assets,
  tabs,
  symbols,
  jsxOutline,
  onSelectComponent,
  onHide,
  onSelectTool,
  onOpenFile,
  onProjectEntry,
  onSelectFile,
  onSelectSymbol,
  onRunScript,
}) => {
  const [expandedFolders, setExpandedFolders] = useState<Set<string>>(
    () => new Set(['src', 'src/screens', 'src/components', 'src/theme'])
  );
  const [selectedPaths, setSelectedPaths] = useState<Set<string>>(new Set());
  const draggedNode = useRef<FileNode | null>(null);
  const startMove = (event: React.DragEvent, node: FileNode) => {
    if (!onProjectEntry) return;
    draggedNode.current = node;
    event.dataTransfer.setData('text/plain', node.name);
    event.dataTransfer.effectAllowed = 'move';
  };
  const dropInto = async (event: React.DragEvent, parent: string) => {
    const node = draggedNode.current;
    if (!node || !onProjectEntry || entryBusy) return;
    event.preventDefault();
    draggedNode.current = null;
    if (parent === node.path || parent.startsWith(node.path + '/') || parent === node.path.split('/').slice(0, -1).join('/')) return;
    if (!window.confirm('Move ' + node.name + ' to ' + (parent || projectName) + '?')) return;
    setEntryBusy(true);
    setEntryError('');
    try {
      await onProjectEntry('rename', node, node.name, parent);
      setExpandedFolders((folders) => new Set([...folders, parent]));
      setSelectedPaths(new Set());
    } catch (error) {
      setEntryError(String(error));
    } finally {
      setEntryBusy(false);
    }
  };
  const [treeFilter, setTreeFilter] = useState('');
  const [selectedAsset, setSelectedAsset] = useState<string | null>(null);
  const [selectedScript, setSelectedScript] = useState<string | null>(null);
  const treeRef = useRef<HTMLDivElement>(null);
  const [entryMenu, setEntryMenu] = useState<{ node: FileNode; x: number; y: number } | null>(null);
  const [entryForm, setEntryForm] = useState<{ node: FileNode; action: EntryAction } | null>(null);
  const [entryName, setEntryName] = useState('');
  const [entryError, setEntryError] = useState('');
  const [entryBusy, setEntryBusy] = useState(false);
  const origin = useRef<HTMLButtonElement | null>(null);

  const openEntryMenu = onProjectEntry ? (event: React.MouseEvent<HTMLButtonElement>, node: FileNode) => {
    event.preventDefault();
    origin.current = event.currentTarget;
    setEntryMenu({ node, x: Math.max(4, Math.min(event.clientX, window.innerWidth - 193)),
      y: Math.max(4, Math.min(event.clientY, window.innerHeight - 150)) });
  } : undefined;

  const runEntryAction = async (action: EntryAction, node: FileNode, name = '') => {
    if (!onProjectEntry) return;
    setEntryBusy(true);
    setEntryError('');
    try {
      await onProjectEntry(action, node, name);
      if ((action === 'file' || action === 'folder') && node.kind === 'folder') {
        setExpandedFolders((folders) => new Set([...folders, node.path]));
      }
      setEntryForm(null);
    } catch (error) {
      setEntryError(String(error));
    } finally {
      setEntryBusy(false);
    }
  };

  const chooseEntryAction = (action: EntryAction, node: FileNode) => {
    setEntryMenu(null);
    setEntryError('');
    if (action === 'reveal') {
      void runEntryAction(action, node);
      return;
    }
    setEntryName(action === 'rename' ? node.name : '');
    setEntryForm({ node, action });
  };

  const locateOpenFile = () => {
    if (!activeFilePath) return;
    const findAncestors = (nodes: FileNode[]): string[] | null => {
      for (const node of nodes) {
        if (node.path === activeFilePath) return [];
        const parents = node.children && findAncestors(node.children);
        if (parents) return [node.path, ...parents];
      }
      return null;
    };
    const ancestors = findAncestors(files);
    if (!ancestors) return;
    setExpandedFolders((current) => new Set([...current, ...ancestors]));
    requestAnimationFrame(() => {
      const row = treeRef.current?.querySelector<HTMLButtonElement>('[aria-current="true"]');
      row?.scrollIntoView({ block: 'nearest' });
      row?.focus({ preventScroll: true });
    });
  };

  const toggleFolder = (path: string) => {
    setExpandedFolders((prev) => {
      const next = new Set(prev);
      if (next.has(path)) {
        next.delete(path);
      } else {
        next.add(path);
      }
      return next;
    });
  };

  return (
    <section id="workspace-tools" aria-labelledby="workspace-tools-title" className={`workspace-island tool-window project-island min-w-0 shrink-0 flex-col overflow-hidden ${isVisible ? 'flex' : 'hidden'}`}>
      <div className="tool-heading">
        <WorkspaceDropdown
          label="Project view"
          align="left"
          trigger={<><span id="workspace-tools-title" className="truncate font-semibold">{leftToolLabels[activeTab]}</span><ChevronDown className="size-3 shrink-0 text-muted" /></>}
        >
          {(close) => (Object.entries(leftToolLabels) as [LeftToolTab, string][]).map(([tab, label]) => (
            <button key={tab} type="button" aria-current={tab === activeTab ? 'true' : undefined} onClick={() => { close(); onSelectTool(tab); }}>{label}</button>
          ))}
        </WorkspaceDropdown>
        <div className="flex shrink-0 items-center gap-0.5 text-icon">
          {activeTab === 'project' && (
            <>
              {onProjectEntry && (
                <button type="button" className="icon-button !size-[22px]" title="New file in project root" onClick={() => chooseEntryAction('file', { id: '', name: projectName, path: '', kind: 'folder' })}>
                  <FilePlus aria-hidden className="size-[14px]" />
                </button>
              )}
              <button type="button" className="icon-button !size-[22px]" title="Locate open file" onClick={locateOpenFile} disabled={!activeFilePath}>
                <Crosshair aria-hidden className="size-[14px]" />
              </button>
              <button type="button" className="icon-button !size-[22px]" title="Collapse all folders" onClick={() => setExpandedFolders(new Set())} disabled={expandedFolders.size === 0}>
                <ChevronsDownUp aria-hidden className="size-[14px]" />
              </button>
            </>
          )}
          <button type="button" className="icon-button !size-[22px]" title="Hide tool window" onClick={onHide}>
            <Minus aria-hidden className="size-[14px]" />
          </button>
        </div>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto p-1" ref={treeRef}>
        {activeTab === 'project' && (
          <>
            <button type="button" aria-haspopup={onProjectEntry ? 'menu' : undefined}
              onDragOver={(event) => { if (draggedNode.current) event.preventDefault(); }}
              onDrop={(event) => void dropInto(event, '')}
              onContextMenu={openEntryMenu && ((event) => openEntryMenu(event, { id: '', name: projectName, path: '', kind: 'folder' }))}
              className="mb-1 flex h-[26px] w-full items-center gap-1.5 rounded-[5px] px-2 text-left hover:bg-hover">
              <FolderRoot className="size-3.5 shrink-0 text-accent" aria-hidden />
              <span className="shrink-0 text-[12px] font-semibold text-ink">{projectName}</span>
              <span className="min-w-0 truncate font-mono-ligatures text-[11px] text-meta" title={displayProjectPath(projectPath)}>{displayProjectPath(projectPath)}</span>
            </button>
            {selectedPaths.size > 0 && <div className="tree-selection-tools">
              <button type="button" onClick={() => {
                const pending = [...files];
                const selected: FileNode[] = [];
                while (pending.length) {
                  const node = pending.shift()!;
                  if (node.kind === 'file' && selectedPaths.has(node.path)) selected.push(node);
                  if (node.children) pending.push(...node.children);
                }
                void (async () => {
                  try { for (const node of selected) await onOpenFile(node); }
                  catch (error) { setEntryError(String(error)); }
                })();
                setSelectedPaths(new Set());
              }}>Open selected ({selectedPaths.size})</button>
              <button type="button" onClick={() => setSelectedPaths(new Set())}>Clear</button>
            </div>}
            <input aria-label="Filter project tree" placeholder="Filter files…" value={treeFilter}
              onChange={(event) => setTreeFilter(event.target.value)}
              className="mx-1 mb-1 h-6 w-[calc(100%-8px)] rounded border border-stroke bg-editor px-2 text-xs" />
            <FileTreeView
              selection={selectedPaths}
              onToggleSelection={(path) => setSelectedPaths((previous) => {
                const next = new Set(previous);
                if (next.has(path)) next.delete(path); else next.add(path);
                return next;
              })}
              onDragEntry={onProjectEntry ? startMove : undefined}
              onEndDrag={() => { draggedNode.current = null; }}
              onDragOverFolder={(event) => { if (draggedNode.current) event.preventDefault(); }}
              onDropEntry={dropInto}
              nodes={treeFilter.trim() ? filterTree(files, treeFilter.trim().toLowerCase()) : files}
              depth={0}
              expandedFolders={expandedFolders}
              expandAll={Boolean(treeFilter.trim())}
              activeFilePath={activeFilePath}
              dirtyPaths={dirtyPaths}
              gitStatuses={gitStatuses}
              onToggleFolder={toggleFolder}
              onOpenFile={onOpenFile}
              onEntryMenu={openEntryMenu}
              />
          </>
        )}

        {activeTab === 'git' && (
          <div className="px-2 py-1.5">
            <p className="flex items-center gap-2"><GitBranch aria-hidden className="size-3.5 text-muted" />{gitBranch}</p>
            <h2 className="mt-3 mb-1 text-xs font-medium text-muted">Unsaved editor changes</h2>
            {dirtyPaths.size === 0 && <p className="text-muted">No unsaved files.</p>}
            {tabs.filter((tab) => tab.isDirty).map((tab) => (
              <button key={tab.id} type="button" className="flex h-6 w-full items-center gap-1.5 rounded-md px-1 text-left hover:bg-hover" onClick={() => onSelectFile(tab.id)} title={tab.path}>
                <FileTypeIcon name={tab.name} />
                <span className="truncate">{tab.name}</span>
              </button>
            ))}
          </div>
        )}

        {activeTab === 'structure' && (jsxOutline.length > 0 ? (
          <ComponentOutline nodes={jsxOutline} onSelect={onSelectComponent} />
        ) : (
          <div className="flex flex-col">
            {symbols.length === 0 && <p className="px-2 py-1.5 text-muted">Open a TypeScript or JavaScript file to view its symbols.</p>}
            {symbols.map((symbol) => (
              <button key={`${symbol.name}:${symbol.line}:${symbol.kind}`} type="button" className="flex h-6 w-full items-center gap-2 rounded-md px-2 text-left hover:bg-hover" onClick={() => onSelectSymbol(symbol)}>
                <span className="font-mono-ligatures text-[#56a8f5]" aria-hidden>{symbol.kind.slice(0, 1).toUpperCase()}</span>
                <span className="min-w-0 flex-1 truncate">{symbol.name}</span>
                <span className="text-muted">{symbol.line}</span>
              </button>
            ))}
          </div>
        ))}

        {activeTab === 'npm' && (
          <div className="flex flex-col">
            {mobileTasks.length > 0 && (
              <section aria-label="React Native tasks" className="mb-2 border-b border-stroke pb-2">
                <h2 className="px-2 pb-1 text-xs font-medium text-secondary">React Native tasks</h2>
                {mobileTasks.map((task) => (
                  <button key={task.id} type="button" title={task.detail} onClick={() => onRunMobileTask(task)}
                    className="flex h-6 w-full items-center gap-2 rounded px-2 text-left hover:bg-hover">
                    <Play size={12} className="shrink-0 text-positive" aria-hidden />
                    <span className="truncate">{task.title}</span>
                  </button>
                ))}
              </section>
            )}
            {!npmScripts.length && <p className="px-2 py-3 text-secondary">No scripts in package.json</p>}
            {npmScripts.map((script) => (
              <div
                key={script.name}
                className={`flex h-[24px] items-center rounded-md ${selectedScript === script.name ? 'bg-selection' : 'hover:bg-hover'}`}
              >
                <button
                  type="button"
                  onClick={() => setSelectedScript(script.name)}
                  aria-pressed={selectedScript === script.name}
                  title={script.command}
                  className="flex h-full min-w-0 flex-1 cursor-pointer items-center gap-1.5 rounded-md px-2 text-left"
                >
                  <TerminalSquare aria-hidden className="size-[14px] shrink-0 text-muted" />
                  <span className="min-w-0 flex-1 truncate">{script.name}</span>
                  <span className="max-w-1/2 truncate text-right text-[11px] text-[#6f737a]">{script.command}</span>
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setSelectedScript(script.name);
                    onRunScript(script);
                  }}
                  title={`Run npm run ${script.name}`}
                  className="icon-button !size-[22px] text-positive"
                >
                  <Play aria-hidden className="size-[11px] fill-current" />
                </button>
              </div>
            ))}
          </div>
        )}

        {activeTab === 'assets' && (
          <div className="flex flex-col">
            {assets.map((asset) => (
              <button
                key={asset.id}
                type="button"
                onClick={() => setSelectedAsset(asset.id)}
                aria-pressed={selectedAsset === asset.id}
                title={`${asset.name} (${[asset.dimensions, asset.size].filter(Boolean).join(', ')})`}
                className={`flex h-[24px] cursor-pointer items-center gap-1.5 rounded-md px-2 text-left ${selectedAsset === asset.id ? 'bg-selection' : 'hover:bg-hover'}`}
              >
                {asset.type === 'image' && <ImageIcon aria-hidden className="size-[14px] shrink-0 text-accent" />}
                {asset.type === 'font' && <Type aria-hidden className="size-[14px] shrink-0 text-warning" />}
                {asset.type === 'lottie' && <Sparkles aria-hidden className="size-[14px] shrink-0 text-[#56a8f5]" />}
                <span className="min-w-0 flex-1 truncate">{asset.name}</span>
                <span className="shrink-0 text-right text-[11px] text-[#6f737a]">{asset.dimensions || asset.size}</span>
              </button>
            ))}
          </div>
        )}
      </div>
      {entryError && !entryForm && <p role="alert" className="px-2 py-1 text-danger">{entryError}</p>}
      {entryMenu && <>
        <div aria-hidden className="fixed inset-0 z-[79]" onPointerDown={() => { setEntryMenu(null); origin.current?.focus(); }} />
        <div role="menu" aria-label={`Actions for ${entryMenu.node.name}`} className="workspace-menu !fixed !z-[80] !mt-0 w-[185px] !bg-[#2B2D30]"
          style={{ left: entryMenu.x, top: entryMenu.y }}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              setEntryMenu(null);
              origin.current?.focus();
              return;
            }
            if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') return;
            event.preventDefault();
            const items = Array.from(event.currentTarget.querySelectorAll('button'));
            const next = items.indexOf(document.activeElement as HTMLButtonElement) + (event.key === 'ArrowDown' ? 1 : -1);
            items[(next + items.length) % items.length]?.focus();
          }}>
          {entryActions.filter(({ id }) => entryMenu.node.path || (id !== 'rename' && id !== 'delete')).map(({ id, label }, index) => (
            <button key={id} type="button" role="menuitem" ref={index === 0 ? (button) => { button?.focus(); } : undefined}
              onClick={() => chooseEntryAction(id, entryMenu.node)}>{label}</button>
          ))}
        </div>
      </>}
      {entryForm && (
        <div className="fixed inset-0 z-[81] grid place-items-center bg-black/50">
          <form role="dialog" aria-modal="true" aria-label={entryActions.find(({ id }) => id === entryForm.action)?.label}
            className="grid w-[320px] gap-3 rounded-md border border-stroke bg-workspace p-3"
            onKeyDown={(event) => { if (event.key === 'Escape' && !entryBusy) { setEntryForm(null); origin.current?.focus(); } }}
            onSubmit={(event) => { event.preventDefault(); if (!entryBusy) void runEntryAction(entryForm.action, entryForm.node, entryName.trim()); }}>
            <strong>{entryActions.find(({ id }) => id === entryForm.action)?.label}</strong>
            {entryForm.action === 'delete' ? (
              <p>Permanently delete {entryForm.node.name}{entryForm.node.kind === 'folder' ? ' and its contents' : ''}? Any unsaved changes to affected files will be lost.</p>
            ) : (
              <input autoFocus required aria-label="Name" value={entryName} onChange={(event) => setEntryName(event.target.value)}
                className="rounded border border-stroke bg-island px-2 py-1" />
            )}
            {entryError && <p role="alert" className="text-danger">{entryError}</p>}
            <div className="flex justify-end gap-2">
              <button autoFocus={entryForm.action === 'delete'} type="button" disabled={entryBusy}
                className="toolbar-button" onClick={() => { setEntryForm(null); origin.current?.focus(); }}>Cancel</button>
              <button type="submit" disabled={entryBusy} className="toolbar-button bg-selection">
                {entryForm.action === 'delete' ? 'Delete' : entryForm.action === 'rename' ? 'Rename' : 'Create'}
              </button>
            </div>
          </form>
        </div>
      )}
    </section>
  );
};

function filterTree(nodes: FileNode[], query: string): FileNode[] {
  return nodes.flatMap((node) => {
    if (node.name.toLowerCase().includes(query)) return [node];
    if (!node.children) return [];
    const children = filterTree(node.children, query);
    return children.length ? [{ ...node, children }] : [];
  });
}

interface FileTreeViewProps {
  selection: Set<string>;
  onToggleSelection: (path: string) => void;
  onDragEntry?: (event: React.DragEvent, node: FileNode) => void;
  onEndDrag: () => void;
  onDragOverFolder: (event: React.DragEvent) => void;
  onDropEntry: (event: React.DragEvent, parent: string) => Promise<void>;
  nodes: FileNode[];
  depth: number;
  expandedFolders: Set<string>;
  expandAll: boolean;
  activeFilePath: string | null;
  dirtyPaths: Set<string>;
  gitStatuses?: ProjectIslandProps['gitStatuses'];
  onToggleFolder: (path: string) => void;
  onOpenFile: (node: FileNode) => void;
  onEntryMenu?: (event: React.MouseEvent<HTMLButtonElement>, node: FileNode) => void;
}

const FileTreeView: React.FC<FileTreeViewProps> = ({
  nodes,
  selection, onToggleSelection, onDragEntry, onEndDrag, onDragOverFolder, onDropEntry,
  depth,
  expandedFolders,
  expandAll,
  activeFilePath,
  dirtyPaths,
  gitStatuses,
  onToggleFolder,
  onOpenFile,
  onEntryMenu,
}) => {
  return (
    <div
      className={`flex flex-col ${depth > 0 ? 'file-tree-branch' : ''}`}
      style={depth > 0 ? { '--tree-guide': `${depth * 14 + 2}px` } as React.CSSProperties : undefined}
    >
      {nodes.map((node) => {
        const isFolder = node.kind === 'folder';
        const isExpanded = expandAll || expandedFolders.has(node.path);
        const isActive = !isFolder && activeFilePath === node.path;
        const isDirty = !isFolder && dirtyPaths.has(node.path);
        const gitStatus = gitStatuses?.[node.path];
        const isSourcesRoot = isFolder && node.path === 'src';
        const isNoisy = isFolder && (node.name === '.expo' || node.name === 'node_modules');

        return (
          <div key={node.id}>
            <button
              type="button"
              onClick={(event) => {
                if (isFolder) onToggleFolder(node.path);
                else if (event.ctrlKey || event.metaKey) onToggleSelection(node.path);
                else void onOpenFile(node);
              }}
              aria-pressed={!isFolder && selection.size ? selection.has(node.path) : undefined}
              data-selected={selection.has(node.path)}
              draggable={Boolean(onDragEntry)}
              onDragStart={onDragEntry && ((event) => onDragEntry(event, node))}
              onDragEnd={onEndDrag}
              onDragOver={isFolder ? onDragOverFolder : undefined}
              onDrop={isFolder ? (event) => void onDropEntry(event, node.path) : undefined}
              onContextMenu={onEntryMenu && ((event) => onEntryMenu(event, node))}
              style={{ paddingLeft: `${depth * 14 + 8}px` }}
              aria-expanded={isFolder ? isExpanded : undefined}
              aria-current={isActive ? 'true' : undefined}
              className={`tree-row ${isNoisy ? 'tree-row-noisy' : ''}`}
            >
              {isFolder ? (
                <>
                  {isExpanded ? (
                    <ChevronDown className="w-3.5 h-3.5 text-muted shrink-0" />
                  ) : (
                    <ChevronRight className="w-3.5 h-3.5 text-muted shrink-0" />
                  )}
                  {isExpanded ? (
                    <FolderOpen className="w-3.5 h-3.5 text-muted shrink-0" />
                  ) : (
                    <Folder className="w-3.5 h-3.5 text-muted shrink-0" />
                  )}
                </>
              ) : (
                <>
                  <span className="w-3.5 shrink-0" />
                  <FileTypeIcon name={node.name} />
                </>
              )}
              <span className={`tree-file-name flex-1 truncate text-[12.5px] ${gitStatus === 'modified' ? 'text-modified' : gitStatus === 'untracked' ? 'text-added' : ''}`}
                title={gitStatus === 'modified' ? 'Modified' : gitStatus === 'untracked' ? 'Untracked' : undefined}>
                {node.name}
              </span>
              {isSourcesRoot && <span data-tooltip="Sources Root" aria-label="Sources Root" className="size-1.5 shrink-0 rounded-[2px] bg-[#5899e4]" />}
              {isDirty && (
                <span className="w-1.5 h-1.5 rounded-full bg-accent shrink-0" />
              )}
            </button>

            {isFolder && isExpanded && node.children && (
              <FileTreeView
                nodes={node.children}
                {...{ selection, onToggleSelection, onDragEntry, onEndDrag, onDragOverFolder, onDropEntry }}
                depth={depth + 1}
                expandedFolders={expandedFolders}
                expandAll={expandAll}
                activeFilePath={activeFilePath}
                dirtyPaths={dirtyPaths}
                gitStatuses={gitStatuses}
                onToggleFolder={onToggleFolder}
                onOpenFile={onOpenFile}
                onEntryMenu={onEntryMenu}
              />
            )}
          </div>
        );
      })}
    </div>
  );
};

