import type { FileNode, NpmScript } from '../types/ide';
import { projectPathKey } from './project-path';

const entryFiles = [
  'src/app/index.tsx', 'app/index.tsx', 'src/app/(tabs)/index.tsx', 'app/(tabs)/index.tsx',
  'App.tsx', 'src/App.tsx', 'App.jsx', 'App.js', 'src/app/_layout.tsx', 'app/_layout.tsx',
  'index.tsx', 'index.js', 'README.md', 'package.json',
];

function sessionKey(root: string) {
  return 'nativecore.tabs.' + projectPathKey(root);
}

export function workspaceStartup(root: string, tree: FileNode[]) {
  const files = new Map<string, FileNode>();
  function visit(nodes: FileNode[]) {
    for (const node of nodes) {
      if (node.kind === 'file') files.set(node.path.replace(/\\/g, '/'), node);
      else if (node.children) visit(node.children);
    }
  }
  visit(tree);

  try {
    const saved = JSON.parse(localStorage.getItem(sessionKey(root)) ?? 'null');
    if (saved && Array.isArray(saved.paths)) {
      const restored = [...new Set<unknown>(saved.paths.slice(0, 12))]
        .flatMap((path) => typeof path === 'string' && files.has(path) ? [files.get(path)!] : []);
      if (restored.length || saved.paths.length === 0) {
        return { files: restored, pinned: new Set<string>(Array.isArray(saved.pinned) ? saved.pinned.filter((path: unknown): path is string => typeof path === 'string') : []), selected: typeof saved.selected === 'string' ? saved.selected : null };
      }
    }
  } catch { /* Use a project entry point when session storage is unavailable. */ }

  const entry = entryFiles.map((path) => files.get(path)).find(Boolean);
  return { files: entry ? [entry] : [], pinned: new Set<string>(), selected: entry?.path ?? null };
}

export function saveWorkspaceTabs(root: string, paths: string[], selected: string | null, pinned: string[]) {
  try {
    const retained = paths.slice(-12);
    if (selected && !retained.includes(selected)) retained.unshift(selected);
    localStorage.setItem(sessionKey(root), JSON.stringify({
      paths: retained.slice(0, 12).map((path) => path.replace(/\\/g, '/')),
      selected,
      pinned,
    }));
  } catch { /* Tabs remain usable when storage is unavailable. */ }
}

export function packageScripts(source: string): NpmScript[] {
  try {
    const scripts: unknown = JSON.parse(source)?.scripts;
    return scripts && typeof scripts === 'object' && !Array.isArray(scripts)
      ? Object.entries(scripts).flatMap(([name, command]) => typeof command === 'string' ? [{ name, command }] : [])
      : [];
  } catch { return []; }
}
