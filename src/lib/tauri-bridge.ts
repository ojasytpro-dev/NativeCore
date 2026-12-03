import type { AvdBootMode } from '../types/ide';
import { Channel, invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { open } from '@tauri-apps/plugin-dialog';

export function readProjectImage(rootPath: string, filePath: string): Promise<ArrayBuffer> {
  return invoke('read_project_image', { rootPath, filePath });
}
import type {
  DeviceAction,
  DeviceTarget,
  EmulatorGpu,
  FileNode,
  ProjectMetadata,
  RunPlatform,
} from '../types/ide';

/**
 * Returns true when running inside the Tauri desktop shell.
 * Falls back gracefully to mock mode when previewed in a standard browser.
 */
export function isTauriRuntime(): boolean {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
}

async function safeInvoke<T>(
  command: string,
  args?: Record<string, unknown>,
  fallback?: () => T | Promise<T>
): Promise<T> {
  if (!isTauriRuntime()) {
    if (fallback) return fallback();
    throw new Error(`Tauri runtime unavailable for command: ${command}`);
  }

  try {
    return await invoke<T>(command, args);
  } catch (err) {
    if (fallback) {
      return fallback();
    }
    throw err;
  }
}

export async function pickProjectFolder(initialPath?: string): Promise<ProjectMetadata | null> {
  if (isTauriRuntime()) {
    return invoke('pick_project_folder', { initialPath });
  }

  return {
    name: 'NativeCoreDemoApp',
    path: 'C:\\Users\\Dev\\Projects\\NativeCoreDemoApp',
    gitBranch: 'feat/islands-ui',
    framework: 'expo',
  };
}

export type LauncherEnvironment = Record<'node' | 'expo' | 'android', { ready: boolean; detail: string }>;

export const getLauncherEnvironment = () => invoke<LauncherEnvironment>('launcher_environment');
export interface ProjectPulse {
  fileStatuses?: Record<string, 'modified' | 'untracked'> | null;
  path: string;
  gitBranch: string | null;
  dirty: boolean | null;
  frameworkVersion: string | null;
}
export const getProjectPulse = (paths: string[], includeFiles = false) => invoke<ProjectPulse[]>('launcher_project_pulse', { paths, includeFiles });
export const chooseProjectParent = () =>
  open({ title: 'Choose project location', directory: true, multiple: false });
export type ProjectPackageManager = 'npm' | 'pnpm' | 'bun';
export const createExpoProject = (parent: string, name: string, template: string, packageManager: ProjectPackageManager, onProgress: (line: string) => void) =>
  invoke<string>('create_expo_project', { parent, name, template, packageManager, progress: new Channel<string>(onProgress) });
export const cloneProjectRepository = (parent: string, name: string, repository: string) =>
  invoke<string>('clone_project_repository', { parent, name, repository });

export async function listProjectFiles(
  rootPath: string,
  fallbackFiles: FileNode[]
): Promise<FileNode[]> {
  return isTauriRuntime() ? invoke('list_project_files', { rootPath }) : fallbackFiles;
}

export async function readProjectFile(
  filePath: string,
  fallbackContent: string
): Promise<string> {
  return safeInvoke<string>(
    'read_project_file',
    { filePath },
    () => fallbackContent
  );
}

export async function writeProjectFile(
  filePath: string,
  content: string,
  rootPath: string,
): Promise<void> {
  return invoke('write_project_file', { filePath, content, rootPath });
}

export const createProjectEntry = (rootPath: string, parent: string, name: string, folder: boolean) =>
  invoke<string>('create_project_entry', { rootPath, parent, name, folder });

export const renameProjectEntry = (rootPath: string, entryPath: string, name: string, destinationParent?: string) =>
  invoke<string>('rename_project_entry', { rootPath, entryPath, name, destinationParent });

export const deleteProjectEntry = (rootPath: string, entryPath: string) =>
  invoke<void>('delete_project_entry', { rootPath, entryPath });

export const revealProjectEntry = (rootPath: string, entryPath: string) =>
  invoke<void>('reveal_project_entry', { rootPath, entryPath });

export async function listDevices(
  fallbackDevices: DeviceTarget[]
): Promise<DeviceTarget[]> {
  return isTauriRuntime() ? invoke('list_devices') : fallbackDevices;
}

export async function bootAvdDevice(avdId: string, bootMode: AvdBootMode = 'normal'): Promise<{ gpuMode: EmulatorGpu }> {
  return invoke('boot_avd_device', { avdId, bootMode });
}

export async function startMetroAndRun(
  projectPath: string,
  deviceId: string,
  restart = false,
  platform: RunPlatform = 'Android',
  resetCache = false,
  port = 8081,
  bundlerMode = 'auto'
): Promise<{ pid: number; port: number; web: boolean; android_error?: string | null }> {
  if (isTauriRuntime()) {
    return invoke('start_metro_and_run', { projectPath, deviceId, restart, platform, resetCache, port, bundlerMode });
  }
  return safeInvoke<{ pid: number; port: number; web: boolean }>(
    'start_metro_and_run',
    { projectPath, deviceId, restart },
    () => ({ pid: 48210, port, web: false })
  );
}

export async function expoGoUrl(port: number): Promise<string> {
  return isTauriRuntime() ? invoke('expo_go_url', { port }) : `exp://192.168.1.42:${port}`;
}

export function startLogcat(deviceId: string | null): Promise<void> {
  return invoke('start_logcat', { deviceId });
}

export function logEmulatorDiagnostic(level: 'info' | 'warn' | 'error', message: string): void {
  if (!isTauriRuntime()) return;
  void invoke('log_emulator_diagnostic', { level, message }).catch(() => {});
}

export function sendDeviceTouch(deviceId: string, x: number, y: number, landscape: boolean, end?: [number, number], durationMs?: number): Promise<void> {
  return invoke('send_touch', { deviceId, x, y, landscape, end, durationMs });
}

export interface ScrcpyInfo {
  available: boolean;
  version: string | null;
  path: string | null;
}

export interface ScrcpyBounds {
  x: number;
  y: number;
  width: number;
  height: number;
  visible?: boolean;
}

export async function checkScrcpy(): Promise<ScrcpyInfo> {
  if (!isTauriRuntime()) return { available: false, version: null, path: null };
  try {
    return await invoke<ScrcpyInfo>('check_scrcpy');
  } catch {
    return { available: false, version: null, path: null };
  }
}

export function startScrcpyDock(deviceId: string, bounds: ScrcpyBounds, sessionId?: string): Promise<void> {
  return invoke('start_scrcpy_dock', { deviceId, ...bounds, sessionId });
}

export function syncScrcpyBounds(bounds: ScrcpyBounds): Promise<void> {
  return invoke('sync_scrcpy_bounds', { ...bounds });
}

export function stopScrcpyDock(sessionId?: string): Promise<void> {
  if (!isTauriRuntime()) return Promise.resolve();
  return invoke('stop_scrcpy_dock', sessionId ? { sessionId } : undefined);
}

export function listenScrcpyExited(onExit: (payload: { deviceId: string; message: string }) => void) {
  if (!isTauriRuntime()) return () => {};
  let active = true;
  const unlisten = listen<{ deviceId: string; message: string }>('scrcpy-exited', ({ payload }) => {
    if (active) onExit(payload);
  }).catch(() => undefined);
  return () => {
    active = false;
    void unlisten.then((fn) => fn?.());
  };
}

export function watchDeviceFrames(
  deviceId: string,
  onFrame: (bytes: Uint8Array) => void,
  onError: (message: string) => void,
  onReady: (source: 'scrcpy' | 'screenrecord') => void,
) {
  const streamId = crypto.randomUUID();
  let active = true;
  const frames = new Channel<ArrayBuffer | number[]>((payload) => {
    if (active) onFrame(payload instanceof ArrayBuffer ? new Uint8Array(payload) : Uint8Array.from(payload));
  });
  const errorListener = listen<{ streamId: string; message: string }>('device-stream-error', ({ payload }) => {
    if (active && payload.streamId === streamId) onError(payload.message);
  });
  const readyListener = listen<{ streamId: string; source: 'scrcpy' | 'screenrecord' }>('device-stream-ready', ({ payload }) => {
    if (active && payload.streamId === streamId) onReady(payload.source);
  });
  const listeners = [errorListener, readyListener];
  const started = Promise.all(listeners).then(() => active && invoke('start_device_stream', { deviceId, streamId, frames }))
    .catch((error) => { if (active) onError(String(error)); });
  return () => {
    active = false;
    for (const listener of listeners) {
      void listener.then((unlisten) => unlisten()).catch(() => {});
    }
    void started.then(() => invoke('stop_device_stream', { streamId })).catch(() => {});
  };
}

export async function fastRefreshMetro(): Promise<void> {
  if (isTauriRuntime()) return invoke('fast_refresh_metro');
  return safeInvoke<void>('fast_refresh_metro', undefined, () => undefined);
}

export async function stopAllProcesses(): Promise<void> {
  return safeInvoke<void>('stop_all_processes', undefined, () => undefined);
}

export async function sendDeviceAction(
  deviceId: string,
  action: DeviceAction
): Promise<void> {
  if (isTauriRuntime()) {
    if (action === 'rotate') return invoke('rotate_device', { deviceId });
    if (action === 'screenshot') { await invoke('take_screenshot', { deviceId }); return; }
    return invoke('send_key', { deviceId, key: action });
  }
  return safeInvoke<void>(
    'send_device_action',
    { deviceId, action },
    () => undefined
  );
}

export function runMobileTask(projectPath: string, task: import('./mobile-tasks').MobileTask['id'], deviceId?: string): Promise<void> {
  return invoke('run_mobile_task', { projectPath, task, deviceId });
}

export async function runNpmScript(
  projectPath: string,
  scriptName: string
): Promise<void> {
  return safeInvoke<void>(
    'run_npm_script',
    { projectPath, scriptName },
    () => undefined
  );
}

export function spawnTerminal(cwd: string, cols: number, rows: number, sessionId: string, shell: 'powershell' | 'cmd'): Promise<void> {
  return invoke('spawn_terminal', { cwd, cols, rows, sessionId, shell });
}

export const setAndroidSdkPath = (path: string) => invoke<void>('set_android_sdk_path', { path });

export function writeTerminal(sessionId: string, data: string): Promise<void> {
  return invoke('write_terminal', { sessionId, data });
}

export function resizeTerminal(sessionId: string, cols: number, rows: number): Promise<void> {
  return invoke('resize_terminal', { sessionId, cols, rows });
}

export function killTerminal(sessionId: string): Promise<void> {
  return invoke('kill_terminal', { sessionId });
}
