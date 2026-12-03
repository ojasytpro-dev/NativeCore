import React from 'react';
import {
  ChevronDown,
  Atom, Bell, EllipsisVertical, GitBranch, Menu,
  Play,
  Search,
  Settings,
  Smartphone,
  Square,
  Zap,
} from 'lucide-react';
import type { DeviceTarget, NpmScript, ProjectMetadata, RunPlatform } from '../types/ide';
import { WorkspaceDropdown } from './WorkspaceControls';
import { DesktopWindowControls } from './DesktopWindowControls';
import { ExpoGoPopover } from './ExpoGoPopover';

interface TitleBarProps {
  project: ProjectMetadata;
  devices: DeviceTarget[];
  selectedDeviceId: string;
  isMetroRunning: boolean;
  isMetroStarting: boolean;
  metroStatus: string;
  metroPort: number;
  showExpoQr: boolean;
  npmScripts: NpmScript[];
  onRunScript: (script: NpmScript) => void;
  onOpenMetro: () => void;
  onSelectPlatform: (platform: RunPlatform) => void;
  platform: RunPlatform;
  onOpenProjects: () => void;
  onSelectDevice: (deviceId: string) => void;
  onRun: () => void;
  onFastRefresh: () => void;
  onStop: () => void;
  onOpenSearch: () => void;
  onOpenGit: () => void;
  onOpenSettings: () => void;
  onResetCache: () => void;
  onNotifications: () => void;
  hasNotifications: boolean;
}

export const TitleBar: React.FC<TitleBarProps> = ({
  project,
  devices,
  selectedDeviceId,
  isMetroRunning,
  isMetroStarting,
  metroStatus,
  metroPort,
  showExpoQr,
  npmScripts,
  onRunScript,
  onOpenMetro,
  onSelectPlatform,
  platform,
  onOpenProjects,
  onSelectDevice,
  onRun,
  onFastRefresh,
  onStop,
  onOpenSearch,
  onOpenGit,
  onOpenSettings,
  onResetCache,
  onNotifications,
  hasNotifications,
}) => {
  const activeDevice = devices.find((d) => d.id === selectedDeviceId);
  const metroState = metroStatus.replace(/^Metro /, '');

  return (
    <header data-tauri-drag-region className="workspace-titlebar">
      <div className="workspace-title-context" data-tauri-drag-region>
        <WorkspaceDropdown label="Main menu" align="left" trigger={<Menu className="text-icon" />}>
          {(close) => <>
            <button type="button" onClick={() => { close(); onOpenProjects(); }}>Projects</button>
            <button type="button" onClick={() => { close(); onOpenSettings(); }}>Preferences</button>
          </>}
        </WorkspaceDropdown>
        <WorkspaceDropdown label="Project options" align="left" trigger={<>
          <img className="nativecore-logo" src="/nativecore.svg" alt="" width={20} height={20} />
          <span className="hidden max-w-32 truncate font-semibold sm:inline">{project.name}</span>
          <ChevronDown className="!size-3 text-icon" />
        </>}>
          {(close) => <button type="button" onClick={() => { close(); onOpenProjects(); }}>Open or switch project</button>}
        </WorkspaceDropdown>
        <div className="hidden text-secondary md:block">
          <WorkspaceDropdown label="Version Control" align="left" trigger={<><GitBranch className="!size-3.5 text-icon" /><span className="max-w-28 truncate text-ink">{project.gitBranch || 'main'}</span><ChevronDown className="!size-3 text-icon" /></>}>
            {(close) => <button type="button" onClick={() => { close(); onOpenGit(); }}>Show Git · {project.gitBranch || 'main'}</button>}
          </WorkspaceDropdown>
        </div>
      </div>
      <div className="workspace-drag-space" data-tauri-drag-region>
        <button type="button" className="workspace-command-trigger" onClick={onOpenSearch}
          aria-label="Search Everywhere" aria-keyshortcuts="Control+K Meta+K">
          <Search /><span>Search Everywhere</span><kbd>Shift+Shift</kbd>
        </button>
      </div>
      <div className="workspace-title-actions" data-tauri-drag-region>
        <div className="metro-toolbar">
          <button type="button" className="metro-indicator" data-state={metroState === 'error' ? 'error' : isMetroStarting || metroState.startsWith('bundling') ? 'starting' : isMetroRunning ? 'running' : 'stopped'}
            aria-label={'Metro ' + metroState} data-tooltip={'Metro ' + metroState} onClick={onOpenMetro}>
            <span className="metro-dot" aria-hidden />
            <span className="metro-state" aria-live="polite">{metroState}</span>
          </button>
          {showExpoQr && <ExpoGoPopover port={metroPort} running={isMetroRunning && !isMetroStarting} />}
        </div>
        <div className="workspace-run-group">
          <div className="relative hidden items-center text-icon sm:flex">
            <Smartphone className="pointer-events-none absolute left-1.5 !size-3.5" />
            <select aria-label="Target Device" value={selectedDeviceId} disabled={platform !== 'Android'}
              onChange={(event) => onSelectDevice(event.target.value)}
              className="device-target min-w-0 cursor-pointer appearance-none truncate pl-6 pr-5 text-xs text-ink">
              {devices.length === 0 && <option value="">No devices</option>}
              {devices.map((device) => <option key={device.id} value={device.id}>{device.name.replace(/_/g, ' ')}</option>)}
            </select>
            <ChevronDown className="pointer-events-none absolute right-1 !size-3" />
          </div>
          <WorkspaceDropdown label="Run configuration" trigger={<><Atom className="run-config-glyph" /><span className="hidden sm:inline">{platform}</span><ChevronDown className="!size-3 text-icon" /></>}>
            {(close) => <>{(['Android', 'iOS', 'Web'] as const).map((target) => (
              <button key={target} type="button" aria-pressed={platform === target} onClick={() => { close(); onSelectPlatform(target); }}>
                {target}{platform === target ? ' ✓' : ''}
              </button>
            ))}
              {npmScripts.length > 0 && <div className="run-menu-scripts" aria-label="Package scripts">
                {npmScripts.map((script) => (
                  <button type="button" key={script.name} title={script.command} onClick={() => { close(); onRunScript(script); }}>
                    <Play size={12} /> npm run {script.name}
                  </button>
                ))}
              </div>}
            </>}
          </WorkspaceDropdown>
          <span className="workspace-run-divider hidden sm:block" aria-hidden />
          <button type="button" onClick={onRun} aria-label={`Run on ${platform === 'Android' ? activeDevice?.name ?? 'Android' : platform}`}
            disabled={isMetroStarting}
            aria-keyshortcuts="Shift+F10" data-tooltip="Run App" data-shortcut="Shift+F10" className="run-primary">
            <Play className="fill-current" /><span>Run</span>
          </button>
          <button type="button" onClick={onFastRefresh} disabled={!isMetroRunning || isMetroStarting}
            aria-label="Fast Refresh" data-tooltip="Fast Refresh" className="icon-button text-icon hidden sm:grid">
            <Zap size={14} />
          </button>
          {(isMetroRunning || isMetroStarting) && <button type="button" onClick={onStop} aria-label="Stop Metro" data-tooltip="Stop Metro" className="icon-button text-danger">
            <Square size={14} />
          </button>}
          <WorkspaceDropdown label="Run actions" trigger={<EllipsisVertical className="text-icon" />}>
            {(close) => <>
              <button type="button" onClick={() => { close(); onResetCache(); }}>Reset Metro cache</button>
              <button type="button" onClick={() => { close(); onFastRefresh(); }}>Fast Refresh</button>
              <button type="button" onClick={() => { close(); onOpenGit(); }}>Git changes</button>
              <button type="button" onClick={() => { close(); onOpenSettings(); }}><Settings size={14} /> Settings <kbd>Ctrl+,</kbd></button>
            </>}
          </WorkspaceDropdown>
        </div>
        <div className="workspace-title-utilities">
          <button type="button" onClick={onNotifications} aria-label="Notifications" data-tooltip="Notifications" className="icon-button text-icon relative"><Bell />{hasNotifications && <span aria-hidden className="absolute right-1 top-1 size-1.5 rounded-full bg-accent" />}</button>
          <button type="button" onClick={onOpenSettings} aria-label="Settings" data-tooltip="Settings" data-shortcut="Ctrl+," className="icon-button text-icon"><Settings /></button>
        </div>
        <DesktopWindowControls />
      </div>
    </header>
  );
};
