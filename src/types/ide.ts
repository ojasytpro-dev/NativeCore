export type FileKind = 'file' | 'folder';

export interface FileNode {
  id: string;
  name: string;
  path: string;
  kind: FileKind;
  language?: string;
  children?: FileNode[];
}

export interface EditorTab {
  pinned?: boolean;
  readOnly?: boolean;
  id: string;
  path: string;
  name: string;
  language: string;
  content: string;
  isDirty: boolean;
}

export interface NpmScript {
  name: string;
  command: string;
  description?: string;
}

export interface AssetItem {
  id: string;
  name: string;
  path: string;
  type: 'image' | 'font' | 'lottie';
  size: string;
  dimensions?: string;
}

export type DevicePlatform = 'android' | 'ios';
export type RunPlatform = 'Android' | 'iOS' | 'Web';
export type AvdBootMode = 'normal' | 'cold' | 'wipe';
export type DeviceState = 'offline' | 'booting' | 'online';
export type EmulatorGpu = 'host' | 'auto';

export interface DeviceTarget {
  id: string;
  name: string;
  type: 'avd' | 'physical';
  platform: DevicePlatform;
  apiLevel?: string;
  systemImage?: string;
  state: DeviceState;
  resolution: string;
  gpuMode?: EmulatorGpu;
}

export type DeviceAction =
  | 'power'
  | 'vol_up'
  | 'vol_down'
  | 'rotate'
  | 'back'
  | 'home'
  | 'screenshot'
  | 'reload_js'
  | 'dev_menu';

export type LogLevel = 'info' | 'warn' | 'error' | 'js';

export interface LogEntry {
  id: string;
  timestamp: string;
  level: LogLevel;
  tag: string;
  message: string;
}

export interface MetroLine {
  id: string;
  timestamp: string;
  type: 'info' | 'bundle' | 'warn' | 'error';
  text: string;
}

export type LeftToolTab = 'project' | 'git' | 'npm' | 'structure' | 'assets';
export type RightToolTab = 'devices' | 'inspector';
export type BottomConsoleTab = 'metro' | 'logcat' | 'network' | 'performance' | 'terminal';

export interface EditorSymbol {
  name: string;
  line: number;
  kind: string;
}

export interface ProjectMetadata {
  name: string;
  path: string;
  gitBranch: string;
  framework: 'expo' | 'react-native-cli';
  nativewind?: boolean;
}
