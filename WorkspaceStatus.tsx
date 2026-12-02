import { ChevronRight, Folder, GitBranch, RotateCw, Smartphone } from 'lucide-react';
import type { EditorTab } from '../types/ide';
import { WorkspaceDropdown } from './WorkspaceControls';
import { projectImageType } from './ImagePreview';
import { editorLanguage } from '../lib/editor-language';

export function WorkspaceStatus({ projectName, gitBranch, metroLabel, metroRunning, deviceStatus, tab, cursor, unsavedCount,
  onNavigate, onGit, onMetro, onReload, onDevice, onGoToLine, onSettings }: {
  projectName: string;
  gitBranch: string;
  metroLabel: string;
  metroRunning: boolean;
  deviceStatus: string;
  tab?: EditorTab;
  cursor: { line: number; column: number } | null;
  unsavedCount: number;
  onNavigate: () => void;
  onGit: () => void;
  onMetro: () => void;
  onReload: () => void;
  onDevice: () => void;
  onGoToLine: () => void;
  onSettings: () => void;
}) {
  const segments = tab?.path.split(/[\\/]/).filter(Boolean) ?? [];
  const image = Boolean(tab && projectImageType(tab.path));
  const language = tab && (image ? 'Image' : editorLanguage(tab.name, tab.language).label);

  return (
    <footer className="workspace-status">
      <nav aria-label="Workspace path" className="status-breadcrumb font-mono-ligatures flex min-w-0 items-center gap-1">
        <button type="button" aria-keyshortcuts="Alt+Home" onClick={onNavigate} className="flex min-w-0 shrink-0 items-center gap-1 rounded hover:bg-hover">
          <Folder aria-hidden size={13} strokeWidth={1.5} />{projectName}
        </button>
        {segments.map((segment, index) => (
          <span key={index} className="flex min-w-0 items-center gap-1">
            <ChevronRight aria-hidden size={11} className="shrink-0 text-dim" /><span className="truncate">{segment}</span>
          </span>
        ))}
      </nav>
      <div className="workspace-telemetry">
        {gitBranch && gitBranch !== '—' && <WorkspaceDropdown label="Git branch" placement="above" trigger={<><GitBranch size={13} />{gitBranch}</>}>
          {(close) => <button type="button" onClick={() => { close(); onGit(); }}>Show changes on {gitBranch}</button>}
        </WorkspaceDropdown>}
        <WorkspaceDropdown label="Metro status" placement="above" trigger={<>
          <i className="telemetry-dot" data-state={metroLabel.includes('error') ? 'error' : /bundling|starting/.test(metroLabel) ? 'starting' : metroRunning ? 'running' : 'idle'} />{metroLabel}
        </>}>
          {(close) => <><button type="button" onClick={() => { close(); onMetro(); }}>Show Metro logs</button>
            {metroRunning && <button type="button" onClick={() => { close(); onReload(); }}><RotateCw size={12} /> Reload bundle</button>}</>}
        </WorkspaceDropdown>
        <WorkspaceDropdown label="Device connection" placement="above" trigger={<><Smartphone size={13} />{deviceStatus}</>}>
          {(close) => <button type="button" onClick={() => { close(); onDevice(); }}>Open or reconnect device</button>}
        </WorkspaceDropdown>
        {unsavedCount > 0 && <span className="hidden sm:inline">{unsavedCount} unsaved</span>}
        {tab && !image && <>
          <button type="button" className="telemetry-action" data-tooltip="Go to line" data-shortcut="Ctrl+G" onClick={onGoToLine}>Ln {cursor?.line ?? 1}, Col {cursor?.column ?? 1}</button>
          <WorkspaceDropdown label="File encoding" placement="above" trigger={<span>UTF-8</span>}>
            {() => <span className="workspace-menu-note">Files are read and saved as UTF-8.</span>}
          </WorkspaceDropdown>
        </>}
        {tab && <WorkspaceDropdown label="File language" placement="above" trigger={<span>{language}</span>}>
          {(close) => <button type="button" onClick={() => { close(); onSettings(); }}>Editor settings</button>}
        </WorkspaceDropdown>}
      </div>
    </footer>
  );
}
