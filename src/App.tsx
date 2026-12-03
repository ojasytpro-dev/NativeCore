import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { getCurrentWebview } from '@tauri-apps/api/webview';
import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { EllipsisVertical, Focus, Folder, GitCommitHorizontal, ListTree, Smartphone, TerminalSquare } from 'lucide-react';
import { BottomConsoleIsland } from './components/BottomConsoleIsland';
import { DeviceEmulatorIsland } from './components/DeviceEmulatorIsland';
import { EditorIsland } from './components/EditorIsland';
import { normalizeRecentProjects, ProjectLauncher, readRecentProjects, storeRecentProjects } from './components/ProjectLauncher';
import { leftToolLabels, ProjectIsland } from './components/LeftRailAndIsland';
import { SearchEverywhereModal, type SearchMode } from './components/SearchEverywhereModal';
import { SettingsDialog } from './components/SettingsDialog';
import { projectImageType } from './components/ImagePreview';
import { TitleBar } from './components/TitleBar';
import { ResizeHandle, ToolStripe, WorkspaceDropdown } from './components/WorkspaceControls';
import { WorkspaceStatus } from './components/WorkspaceStatus';
import { WorkspaceTooltip } from './components/WorkspaceTooltip';
import { DEVICE_CARD, HOME_SCREEN, ReactNativePreview, type PreviewSelection } from './components/ReactNativePreview';
import { StyleInspector, usePreviewMetrics } from './components/ReactNativeTools';
import type { RnNode, StyleValue } from './lib/rn-source';
import { editorLanguage } from './lib/editor-language';
import { formatEditorFile } from './lib/format-editor-file';
import { readSettings, settingsKey, themeAccent, type Settings } from './lib/settings';
import { relativeDocumentPath, useTsLsp } from './lib/ts-lsp';
import { displayProjectPath, projectPathKey } from './lib/project-path';
import { packageScripts, saveWorkspaceTabs, workspaceStartup } from './lib/workspace-session';
import {
  DEFAULT_PROJECT,
  DEMO_GIT_STATUS,
  INITIAL_LOGCAT_ENTRIES,
  INITIAL_METRO_LINES,
  MOCK_ASSETS,
  MOCK_DEVICES,
  MOCK_FILE_CONTENTS,
  MOCK_FILE_TREE,
  MOCK_NPM_SCRIPTS,
} from './data/mockProject';
import {
  bootAvdDevice,
  createProjectEntry,
  deleteProjectEntry,
  fastRefreshMetro,
  getProjectPulse,
  isTauriRuntime,
  listDevices,
  listProjectFiles,
  pickProjectFolder,
  readProjectFile,
  renameProjectEntry,
  revealProjectEntry,
  runMobileTask,
  runNpmScript,
  sendDeviceAction,
  setAndroidSdkPath,
  startLogcat,
  startMetroAndRun,
  stopAllProcesses,
  writeProjectFile,
} from './lib/tauri-bridge';
import { mobileTasks, type MobileTask } from './lib/mobile-tasks';
import type {
  AvdBootMode,
  BottomConsoleTab,
  DeviceAction,
  DeviceTarget,
  EditorSymbol,
  EditorTab,
  FileNode,
  LeftToolTab,
  LogEntry,
  MetroLine,
  NpmScript,
  ProjectMetadata,
  RightToolTab,
  RunPlatform,
} from './types/ide';

const DEFAULT_LAYOUT = { project: 260, devices: 318, console: 234 };
const layoutKey = 'nativecore.layout';
function readLayout() {
  try {
    const saved = JSON.parse(localStorage.getItem(layoutKey) ?? '{}') ?? {};
    const dimension = (key: 'project' | 'devices' | 'console', min: number, max: number) =>
      Number.isFinite(saved[key]) ? Math.max(min, Math.min(max, saved[key])) : DEFAULT_LAYOUT[key];
    return {
      project: dimension('project', 180, 360),
      devices: dimension('devices', 226, 620),
      console: dimension('console', 120, 460),
      projectHidden: saved.projectHidden === true,
      devicesHidden: saved.devicesHidden === true,
      consoleHidden: saved.consoleHidden === true,
    };
  } catch {
    return { ...DEFAULT_LAYOUT, projectHidden: false, devicesHidden: true, consoleHidden: false };
  }
}
const MIN_PROJECT_WIDTH = 180;
const MAX_PROJECT_WIDTH = 360;
const MIN_DEVICE_WIDTH = 226;
const MIN_EDITOR_WIDTH = 260;
const MIN_CONSOLE_HEIGHT = 120;
const metroSetupLine: MetroLine = {
  id: 'metro-setup', timestamp: '', type: 'info',
  text: 'Open a React Native or Expo project to start Metro.',
};

const leftTools = [
  { id: 'project', label: leftToolLabels.project, shortcut: 'Alt+1', icon: <Folder className="size-4" /> },
  { id: 'git', label: leftToolLabels.git, shortcut: 'Alt+2', icon: <GitCommitHorizontal /> },
  { id: 'structure', label: leftToolLabels.structure, shortcut: 'Alt+7', icon: <ListTree className="size-4" /> },
] as const;
const rightTools = [
  { id: 'devices', label: 'Running Devices', shortcut: 'Alt+4', icon: <Smartphone className="size-4" /> },
  { id: 'inspector', label: 'Layout Inspector', shortcut: 'Alt+6', icon: <Focus className="size-4" /> },
] as const;

function currentTimestamp(): string {
  return new Date().toTimeString().slice(0, 8);
}

export function App(): React.JSX.Element {
  const [project, setProject] = useState<ProjectMetadata>(DEFAULT_PROJECT);
  const [files, setFiles] = useState<FileNode[]>(MOCK_FILE_TREE);
  const [npmScripts, setNpmScripts] = useState<NpmScript[]>(MOCK_NPM_SCRIPTS);
  const [devices, setDevices] = useState<DeviceTarget[]>(() => isTauriRuntime() ? [] : MOCK_DEVICES);
  const [selectedDeviceId, setSelectedDeviceId] = useState(() => isTauriRuntime() ? '' : MOCK_DEVICES[0].id);

  // Left Tool Island
  const [savedLayout] = useState(readLayout);
  const [leftTab, setLeftTab] = useState<LeftToolTab>('project');
  const [isLeftCollapsed, setIsLeftCollapsed] = useState(savedLayout.projectHidden);
  const [rightTab, setRightTab] = useState<RightToolTab | null>(savedLayout.devicesHidden ? null : 'devices');
  const [platform, setPlatform] = useState<RunPlatform>('Android');
  const [rnSource, setRnSource] = useState<typeof import('./lib/rn-source') | null>(null);
  const [previewSelection, setPreviewSelection] = useState<PreviewSelection | null>(null);
  const metrics = usePreviewMetrics();
  const [projectWidth, setProjectWidth] = useState(savedLayout.project);
  const [deviceWidth, setDeviceWidth] = useState(savedLayout.devices);
  const mainRef = useRef<HTMLElement>(null);
  const settingsRef = useRef<HTMLDialogElement>(null);
  const [workbench, setWorkbench] = useState({ width: 1200, height: 800 });

  // Center Editor Island
  const [tabs, setTabs] = useState<EditorTab[]>(() => [
    {
      id: 'App.tsx',
      path: 'App.tsx',
      name: 'App.tsx',
      language: 'typescript',
      content: MOCK_FILE_CONTENTS['App.tsx'],
      isDirty: false,
    },
    {
      id: 'src/screens/HomeScreen.tsx',
      path: 'src/screens/HomeScreen.tsx',
      name: 'HomeScreen.tsx',
      language: 'typescript',
      content: MOCK_FILE_CONTENTS['src/screens/HomeScreen.tsx'],
      isDirty: false,
    },
  ]);
  const [activeTabId, setActiveTabId] = useState<string | null>(
    'src/screens/HomeScreen.tsx'
  );
  const projectRoot = project.path !== DEFAULT_PROJECT.path && isTauriRuntime() ? project.path : null;
  const tsLsp = useTsLsp(projectRoot, tabs);
  const currentTabs = useRef(tabs);
  currentTabs.current = tabs;
  const openTabPaths = tabs.map((tab) => tab.path).join('\0');
  const pinnedTabPaths = tabs.filter((tab) => tab.pinned).map((tab) => tab.path).join('\0');
  useEffect(() => {
    if (projectRoot) saveWorkspaceTabs(projectRoot, openTabPaths ? openTabPaths.split('\0') : [], activeTabId, pinnedTabPaths ? pinnedTabPaths.split('\0') : []);
  }, [activeTabId, openTabPaths, pinnedTabPaths, projectRoot]);
  const [settings, setSettings] = useState(readSettings);
  const accent = themeAccent(settings);
  useLayoutEffect(() => { document.documentElement.dataset.theme = settings.theme; }, [settings.theme]);
  const [apiKey, setApiKey] = useState('');
  const [sdkError, setSdkError] = useState<string | null>(null);
  const sdkQueue = useRef(Promise.resolve());
  const inlineSettings = { endpoint: settings.endpoint, model: settings.model, apiKey };
  const updateSettings = <K extends keyof Settings>(key: K, value: Settings[K]) => {
    setSettings((current) => ({ ...current, [key]: value }));
  };
  useEffect(() => {
    try { localStorage.setItem(settingsKey, JSON.stringify(settings)); } catch { /* storage can be disabled */ }
  }, [settings]);
  const [cursor, setCursor] = useState<{ tabId: string; line: number; column: number } | null>(null);
  const [outline, setOutline] = useState<{ tabId: string | null; symbols: EditorSymbol[] } | null>(null);
  const [symbolToReveal, setSymbolToReveal] = useState<{ tabId: string; line: number; column?: number } | null>(null);
  const handleSymbolsChange = useCallback((symbols: EditorSymbol[]) => {
    setOutline({ tabId: activeTabId, symbols });
  }, [activeTabId]);

  // Bottom Console Island
  const [bottomTab, setBottomTab] = useState<BottomConsoleTab>('metro');
  const [isBottomCollapsed, setIsBottomCollapsed] = useState(savedLayout.consoleHidden);
  const [bottomHeight, setBottomHeight] = useState(savedLayout.console);
  useEffect(() => {
    const timer = window.setTimeout(() => {
      try { localStorage.setItem(layoutKey, JSON.stringify({
        project: projectWidth, devices: deviceWidth, console: bottomHeight,
        projectHidden: isLeftCollapsed, devicesHidden: rightTab === null, consoleHidden: isBottomCollapsed,
      })); } catch { /* Layout is still usable without local storage. */ }
    }, 220);
    return () => window.clearTimeout(timer);
  }, [projectWidth, deviceWidth, bottomHeight, isLeftCollapsed, rightTab, isBottomCollapsed]);
  const [isMetroRunning, setIsMetroRunning] = useState(() => !isTauriRuntime());
  const [isMetroStarting, setIsMetroStarting] = useState(false);
  const [metroError, setMetroError] = useState(false);
  const [webProject, setWebProject] = useState<string | null>(null);
  const [metroPort, setMetroPort] = useState(settings.metroPort);
  const displayedMetroPort = isMetroRunning ? metroPort : settings.metroPort;
  const bundlerMode = settings.bundlerMode === 'auto' ? project.framework : settings.bundlerMode;
  const [expoRunning, setExpoRunning] = useState(bundlerMode === 'expo');
  const showExpoQr = isMetroRunning ? expoRunning : bundlerMode === 'expo';
  const metroPending = useRef(false);
  const [metroLines, setMetroLines] = useState<MetroLine[]>(() => isTauriRuntime() ? [metroSetupLine] : INITIAL_METRO_LINES);
  const [logcatEntries, setLogcatEntries] = useState<LogEntry[]>(
    INITIAL_LOGCAT_ENTRIES
  );

  // Search Everywhere Modal
  const [recentFiles, setRecentFiles] = useState<EditorTab[]>([]);
  const [searchMode, setSearchMode] = useState<SearchMode | null>(null);
  const isSearchOpen = searchMode !== null;
  const [showLauncher, setShowLauncher] = useState(true);
  const [enteredWorkspace, setEnteredWorkspace] = useState(false);
  const [recentProjects, setRecentProjects] = useState(readRecentProjects);
  const [openingProject, setOpeningProject] = useState(false);
  const [deviceError, setDeviceError] = useState<string | null>(null);
  const [refreshingDevices, setRefreshingDevices] = useState(false);
  const [launcherError, setLauncherError] = useState<string | null>(null);
  const [windowFocused, setWindowFocused] = useState(() => document.hasFocus());
  const [focusPane, setFocusPane] = useState('editor');
  const [deviceStatus, setDeviceStatus] = useState('No online device');
  const [streamRequest, setStreamRequest] = useState(0);
  const [previewTarget, setPreviewTarget] = useState<'Android' | 'Web'>('Android');
  const [worktreeBranch, setWorktreeBranch] = useState<{ path: string; branch: string | null; files?: Record<string, 'modified' | 'untracked'> | null }>();
  const [notice, setNotice] = useState<{ message: string }>();
  const [notifications, setNotifications] = useState<{ message: string; time: number }[]>([]);
  const [unreadNotifications, setUnreadNotifications] = useState(false);
  const notificationDialog = useRef<HTMLDialogElement>(null);
  const tourModal = useRef<HTMLDialogElement>(null);
  const [tourStep, setTourStep] = useState(0);
  const [tourSeen, setTourSeen] = useState(() => localStorage.getItem('nativecore.tour-seen') === 'yes');
  const showTour = () => {
    setTourStep(0);
    setTourSeen(true);
    localStorage.setItem('nativecore.tour-seen', 'yes');
    tourModal.current?.showModal();
  };
  const [goToLine, setGoToLine] = useState(0);
  const announce = useCallback((message: string) => {
    setNotice({ message });
    setUnreadNotifications(true);
    setNotifications((items) => [{ message, time: Date.now() }, ...items].slice(0, 50));
  }, []);
  useEffect(() => {
    if (!notice) return;
    const timer = window.setTimeout(() => setNotice(undefined), 3200);
    return () => window.clearTimeout(timer);
  }, [notice]);
  useEffect(() => {
    if (!isTauriRuntime() || showLauncher || project.path === DEFAULT_PROJECT.path) return;
    let active = true;
    let pending = false;
    const refresh = () => {
      if (pending || document.hidden) return;
      pending = true;
      void getProjectPulse([project.path], true).then(([metadata]) => {
        if (active && metadata) setWorktreeBranch({ path: project.path, branch: metadata.gitBranch, files: metadata.fileStatuses });
      }).catch(() => {}).finally(() => { pending = false; });
    };
    refresh();
    const timer = window.setInterval(refresh, 15000);
    window.addEventListener('focus', refresh);
    return () => {
      active = false;
      window.clearInterval(timer);
      window.removeEventListener('focus', refresh);
    };
  }, [project.path, showLauncher]);
  const lastShiftPressRef = useRef<number>(0);
  useEffect(() => { storeRecentProjects(recentProjects); }, [recentProjects]);
  useEffect(() => {
    const syncFocus = () => setWindowFocused(document.hasFocus());
    window.addEventListener('focus', syncFocus);
    window.addEventListener('blur', syncFocus);
    return () => {
      window.removeEventListener('focus', syncFocus);
      window.removeEventListener('blur', syncFocus);
    };
  }, []);

  useEffect(() => {
    let current = true;
    void import('./lib/rn-source').then((source) => { if (current) setRnSource(source); });
    return () => { current = false; };
  }, []);

  const deviceRequest = useRef(0);
  const bootingDevices = useRef(new Set<string>());
  const knownOnline = useRef(new Map<string, string>());
  const refreshDevices = useCallback(async () => {
    const request = ++deviceRequest.current;
    setRefreshingDevices(true);
    setDeviceError(null);
    try {
      const next = await listDevices(MOCK_DEVICES);
      if (request === deviceRequest.current) {
        const online = next.filter((device) => device.state === 'online');
        const connected = online.find((device) => !knownOnline.current.has(device.id));
        const nextOnline = new Map(online.map((device) => [device.id, device.name]));
        if (isTauriRuntime()) {
          if (connected) announce(connected.name + ' connected');
          for (const [id, name] of knownOnline.current) {
            if (!nextOnline.has(id)) announce(name + ' disconnected');
          }
        }
        knownOnline.current = nextOnline;
        const booting = new Set(bootingDevices.current);
        setDevices(next.map((device) => booting.has(device.id) && device.state === 'offline'
          ? { ...device, state: 'booting' } : device));
      }
    } catch (error) {
      if (request === deviceRequest.current) setDeviceError(String(error));
    } finally {
      if (request === deviceRequest.current) setRefreshingDevices(false);
    }
  }, [announce]);

  useEffect(() => {
    if (!isTauriRuntime()) return;
    let canceled = false;
    const timer = window.setTimeout(() => {
      sdkQueue.current = sdkQueue.current.then(async () => {
        if (canceled) return;
        try {
          await setAndroidSdkPath(settings.androidSdkPath);
          if (!canceled) {
            setSdkError(null);
            void refreshDevices();
          }
        } catch (error) {
          if (!canceled) setSdkError(String(error));
        }
      });
    }, 250);
    return () => { canceled = true; window.clearTimeout(timer); };
  }, [settings.androidSdkPath, refreshDevices]);

  useEffect(() => {
    if (!showLauncher || !isTauriRuntime()) return;
    const timer = window.setInterval(() => { if (!document.hidden) void refreshDevices(); }, 15000);
    return () => window.clearInterval(timer);
  }, [refreshDevices, showLauncher]);

  useEffect(() => {
    const openSettings = (event: KeyboardEvent) => {
      if (!(event.ctrlKey || event.metaKey) || event.key !== ',' || event.altKey || event.shiftKey || event.repeat) return;
      event.preventDefault();
      if (!settingsRef.current?.open) settingsRef.current?.showModal();
    };
    window.addEventListener('keydown', openSettings, true);
    return () => window.removeEventListener('keydown', openSettings, true);
  }, []);


  useEffect(() => {
    if (!isTauriRuntime()) return;
    let active = true;
    const listeners = [
      listen<boolean>('metro-running', ({ payload }) => {
        if (active) setIsMetroRunning(payload);
      }),
      listen<Omit<MetroLine, 'timestamp'>>('metro-log', ({ payload }) => {
        if (!active) return;
        setMetroLines((lines) => [...lines.slice(-999), { ...payload, timestamp: currentTimestamp() }]);
        if (/^\s*(Android|iOS|Web) Bundled\b/i.test(payload.text)) announce('Bundle built successfully');
      }),
      listen<LogEntry>('logcat-line', ({ payload }) => {
        if (active) setLogcatEntries((lines) => [...lines.slice(-999), payload]);
      }),
      listen('devices-changed', () => {
        if (active) void refreshDevices();
      }),
    ].map((listener) => listener.catch(() => undefined));
    return () => {
      active = false;
      listeners.forEach((listener) => { void listener.then((unlisten) => unlisten?.()); });
    };
  }, [announce, refreshDevices]);

  const logcatDeviceId = devices.find((device) => device.id === selectedDeviceId && device.state === 'online' && device.platform === 'android')?.id ?? null;
  useEffect(() => {
    if (isTauriRuntime()) void startLogcat(logcatDeviceId).catch(() => {});
  }, [logcatDeviceId]);

  useEffect(() => {
    const main = mainRef.current;
    if (!main) return;
    const observer = new ResizeObserver(([entry]) => {
      setWorkbench({ width: Math.floor(entry.contentRect.width), height: Math.floor(entry.contentRect.height) });
    });
    observer.observe(main);
    return () => observer.disconnect();
  }, []);

  useEffect(() => { void refreshDevices(); }, [refreshDevices]);

  useEffect(() => {
    setSelectedDeviceId((selected) => devices.some((device) => device.id === selected)
      ? selected : devices.find((device) => device.state === 'online')?.id ?? devices[0]?.id ?? '');
  }, [devices]);

  // Shift+Shift and Ctrl+K global listener
  useEffect(() => {
    if (showLauncher) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (settingsRef.current?.open) return;
      const key = e.key.toLowerCase();
      if ((e.ctrlKey && (key === 'e' || (e.shiftKey && key === 'n'))) || (e.altKey && key === 'home')) {
        e.preventDefault();
        if (e.altKey) document.querySelector<HTMLElement>('.status-breadcrumb button')?.focus();
        else setSearchMode(key === 'e' ? 'recent' : 'files');
        return;
      }
      if ((e.ctrlKey || e.metaKey) && (key === 'k' || key === 'p')) {
        e.preventDefault();
        const next = key === 'p' && !e.shiftKey ? 'files' : 'all';
        setSearchMode((mode) => mode === next ? null : next);
        return;
      }

      if (e.key === 'Shift' && !e.repeat && !e.ctrlKey && !e.altKey && !e.metaKey) {
        const now = performance.now();
        if (now - lastShiftPressRef.current < 340) {
          e.preventDefault();
          setSearchMode('all');
          lastShiftPressRef.current = 0;
        } else {
          lastShiftPressRef.current = now;
        }
      } else {
        lastShiftPressRef.current = 0;
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [showLauncher]);

  const appendMetroLine = useCallback(
    (type: MetroLine['type'], text: string) => {
      setMetroLines((prev) => [
        ...prev,
        {
          id: `m-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          timestamp: currentTimestamp(),
          type,
          text,
        },
      ]);
    },
    []
  );

  const handleSelectLeftTab = (tab: LeftToolTab) => {
    if (leftTab === tab) {
      setIsLeftCollapsed((prev) => !prev);
    } else {
      setLeftTab(tab);
      setIsLeftCollapsed(false);
    }
  };

  const handleOpenFile = useCallback(
    async (node: FileNode) => {
      if (node.kind !== 'file') return;
      const existing = tabs.find((t) => t.path === node.path);
      if (existing) {
        setActiveTabId(existing.id);
        return;
      }

      const fallbackContent =
        MOCK_FILE_CONTENTS[node.path] ??
        `// ${node.path}\nexport {};\n`;
      const content = projectImageType(node.path) ? '' : await readProjectFile(node.path, fallbackContent);

      const newTab: EditorTab = {
        id: node.path,
        path: node.path,
        name: node.name,
        language: editorLanguage(node.name, node.language).id,
        content,
        isDirty: false,
      };
      setTabs((prev) => prev.some((tab) => tab.id === newTab.id) ? prev : [...prev, newTab]);
      setActiveTabId(newTab.id);
    },
    [tabs]
  );

  const previewFile = useCallback(async (path: string) => {
    const current = tabs.find((tab) => tab.path === path);
    if (current) return current.content;
    if (projectImageType(path)) return 'Open the file to view the image.';
    return readProjectFile(path, MOCK_FILE_CONTENTS[path] ?? 'Preview unavailable');
  }, [tabs]);

  const openDefinition = async (uri: string, line: number, column: number) => {
    if (!projectRoot) return false;
    const path = relativeDocumentPath(projectRoot, uri);
    if (!path) return false;
    const known = tabs.find((tab) => tab.path === path);
    if (!known) {
      try {
        const content = await invoke<string>('read_lsp_document', { rootPath: projectRoot, path });
        const name = path.split('/').pop() ?? path;
        const readOnly = path.split('/').some((entry) => entry.toLowerCase() === 'node_modules');
        setTabs((current) => current.some((tab) => tab.id === path) ? current : [
          ...current, { id: path, name, path, content, language: editorLanguage(name).id, readOnly, isDirty: false },
        ]);
      } catch {
        return false;
      }
    }
    setActiveTabId(path);
    setSymbolToReveal({ tabId: path, line, column });
    return true;
  };

  useEffect(() => {
    if (showLauncher || project.path === DEFAULT_PROJECT.path || !isTauriRuntime()) return;
    const windowsPath = /^(?:[a-z]:|\\\\)/i.test(project.path);
    const normalize = (path: string) => {
      const normalized = displayProjectPath(path).replace(/\\/g, '/');
      return windowsPath ? normalized.toLowerCase() : normalized;
    };
    const root = normalize(project.path).replace(/\/$/, '');
    const indexed = new Map<string, FileNode>();
    const indexFiles = (nodes: FileNode[]) => {
      for (const node of nodes) {
        if (node.kind === 'file') indexed.set(normalize(node.path).replace(/^\//, ''), node);
        else if (node.children) indexFiles(node.children);
      }
    };
    indexFiles(files);
    let current = true;
    const listener = getCurrentWebview().onDragDropEvent(({ payload }) => {
      if (!current || payload.type !== 'drop') return;
      for (const path of payload.paths) {
        const normalized = normalize(path);
        if (!normalized.startsWith(root + '/')) continue;
        const file = indexed.get(normalized.slice(root.length + 1)) ?? indexed.get(normalized.replace(/^\//, ''));
        if (file) void handleOpenFile(file);
      }
    }).catch(() => undefined);
    return () => { current = false; void listener.then((unlisten) => unlisten?.()); };
  }, [files, handleOpenFile, project.path, showLauncher]);

  const handleCloseTab = (tabId: string) => {
    const index = tabs.findIndex((tab) => tab.id === tabId);
    if (index < 0) return;
    const tab = tabs[index];
    if (tab.isDirty && !window.confirm(`Close ${tab.name} and discard unsaved changes?`)) return;
    const next = tabs.filter((item) => item.id !== tabId);
    setTabs(next);
    if (activeTabId === tabId) setActiveTabId((next[index] ?? next[index - 1])?.id ?? null);
  };

  const handleChangeTabContent = (tabId: string, content: string) => {
    currentTabs.current = currentTabs.current.map((tab) => tab.id === tabId ? { ...tab, content, isDirty: true } : tab);
    setTabs((prev) =>
      prev.map((t) =>
        t.id === tabId ? { ...t, content, isDirty: true } : t
      )
    );
  };

  const saveQueue = useRef(Promise.resolve());
  const handleSaveTab = useCallback(
    async (tabId: string) => {
      const tab = currentTabs.current.find((t) => t.id === tabId);
      if (!tab || tab.readOnly || !tab.isDirty) return;
      saveQueue.current = saveQueue.current.then(async () => {
        try {
          if (!isTauriRuntime() || project.path === DEFAULT_PROJECT.path) {
            throw new Error('Open a project folder in NativeCore Desktop to save files.');
          }
          let content = tab.content;
          if (settings.formatOnSave) {
            try {
              content = await formatEditorFile(tab.path, content);
            } catch {
              appendMetroLine('warn', 'Prettier could not format ' + tab.name + '. Saved the original text.');
            }
          }
          await writeProjectFile(tab.path, content, project.path);
          const live = currentTabs.current.find((item) => item.id === tabId);
          if (live) tsLsp?.saved(tab.path, content, live.content === tab.content ? content : live.content);
          setTabs((prev) => prev.map((item) => item.id === tabId && item.content === tab.content
            ? { ...item, content, isDirty: false } : item));
        } catch (error) {
          appendMetroLine('error', `Could not save ${tab.name}. ${String(error)}`);
          setBottomTab('metro');
          setIsBottomCollapsed(false);
        }
      });
      await saveQueue.current;
    },
    [appendMetroLine, project.path, settings.formatOnSave, tsLsp]
  );

  useEffect(() => {
    if (showLauncher || !activeTabId || isSearchOpen) return;
    const shortcut = (event: KeyboardEvent) => {
      if (!(event.ctrlKey || event.metaKey) || event.altKey || event.shiftKey || event.repeat || settingsRef.current?.open
        || (event.target instanceof HTMLElement && event.target.closest('.xterm, dialog, [role="menu"]'))) return;
      const key = event.key.toLowerCase();
      if (key !== 's' && key !== 'w') return;
      event.preventDefault();
      event.stopPropagation();
      if (key === 's') void handleSaveTab(activeTabId);
      else handleCloseTab(activeTabId);
    };
    window.addEventListener('keydown', shortcut, true);
    return () => window.removeEventListener('keydown', shortcut, true);
  });

  const handleProjectEntry = async (action: 'file' | 'folder' | 'rename' | 'delete' | 'reveal', node: FileNode, name: string, destinationParent?: string) => {
    const root = project.path;
    const matches = (path: string) => path === node.path || path.startsWith(node.path + '/');
    if (action === 'reveal') {
      await revealProjectEntry(root, node.path);
      return;
    }
    await saveQueue.current;
    if (action === 'rename') {
      const path = await renameProjectEntry(root, node.path, name, destinationParent);
      const rename = (tab: EditorTab) => {
        if (!matches(tab.path)) return tab;
        const renamedPath = path + tab.path.slice(node.path.length);
        const renamedName = renamedPath.slice(renamedPath.lastIndexOf('/') + 1) ?? tab.name;
        return { ...tab, path: renamedPath, id: renamedPath, name: renamedName, language: editorLanguage(renamedName).id };
      };
      setTabs((current) => current.map(rename));
      setRecentFiles((current) => current.map(rename));
      setActiveTabId((id) => id && matches(id) ? path + id.slice(node.path.length) : id);
    } else if (action === 'delete') {
      await deleteProjectEntry(root, node.path);
      setTabs((current) => current.filter((tab) => !matches(tab.path)));
      setRecentFiles((current) => current.filter((tab) => !matches(tab.path)));
      setActiveTabId((id) => id && matches(id) ? tabs.find((tab) => !matches(tab.path))?.id ?? null : id);
    } else {
      const parent = node.kind === 'folder' ? node.path : node.path.split('/').slice(0, -1).join('/');
      await createProjectEntry(root, parent, name, action === 'folder');
    }
    setFiles(await listProjectFiles(root, []));
  };

  const enterWorkspace = () => {
    setEnteredWorkspace(true);
    setShowLauncher(false);
  };

  const handlePickProject = async (initialPath?: string) => {
    if (openingProject) return;
    if (!isTauriRuntime() || (enteredWorkspace && initialPath && projectPathKey(initialPath) === projectPathKey(project.path))) {
      enterWorkspace();
      return;
    }
    if (isTauriRuntime() && tabs.some((tab) => tab.isDirty) && !window.confirm('Open another workspace and discard unsaved editor changes?')) return;
    setOpeningProject(true);
    setLauncherError(null);
    try {
      const selected = await pickProjectFolder(initialPath && displayProjectPath(initialPath));
      if (!selected) return;
      const picked = { ...selected, path: displayProjectPath(selected.path) };
      const tree = await listProjectFiles(picked.path, []).then(
        (files) => ({ files, error: null }),
        (reason) => ({ files: [], error: String(reason) }),
      );
      const loadedFiles = tree.files;
      const startup = workspaceStartup(picked.path, loadedFiles);
      const manifest = invoke<string>('read_project_file', { filePath: 'package.json' }).catch(() => '');
      const entries = await Promise.allSettled(startup.files.map(async (node): Promise<EditorTab> => ({
        id: node.path,
        path: node.path,
        name: node.name,
        language: editorLanguage(node.name, node.language).id,
        pinned: startup.pinned.has(node.path),
        content: projectImageType(node.path) ? '' : await invoke<string>('read_project_file', { filePath: node.path }),
        isDirty: false,
      })));
      const projectTabs = entries.flatMap((entry) => entry.status === 'fulfilled' ? [entry.value] : []);
      setNpmScripts(packageScripts(await manifest));
      if (projectPathKey(picked.path) !== projectPathKey(project.path)) {
        setTabs(projectTabs);
        setRecentFiles([]);
        setActiveTabId(projectTabs.find((tab) => tab.path === startup.selected)?.id ?? projectTabs[0]?.id ?? null);
        setBottomTab('metro');
      }
      setProject(picked);
      setFiles(loadedFiles);
      setPreviewSelection(null);
      if (isTauriRuntime()) {
        setMetroLines([]);
        setLogcatEntries([]);
      }
      const lastOpened = Date.now();
      setRecentProjects((current) => normalizeRecentProjects([{ ...picked, lastOpened }, ...current]));
      appendMetroLine('info', `Opened workspace: ${picked.path}`);
      if (tree.error) appendMetroLine('error', tree.error);
      for (const entry of entries) {
        if (entry.status === 'rejected') appendMetroLine('warn', String(entry.reason));
      }
      enterWorkspace();
    } catch (error) {
      setLauncherError(String(error));
    } finally {
      setOpeningProject(false);
    }
  };

  const launchMetro = useCallback(async (restart: boolean, resetCache = false, targetPlatform: RunPlatform = platform) => {
    if (metroPending.current) return false;
    setBottomTab('metro');
    setIsBottomCollapsed(false);
    if (isTauriRuntime() && project.path === DEFAULT_PROJECT.path) {
      setMetroLines((lines) => lines.some((line) => line.id === metroSetupLine.id) ? lines : [...lines, metroSetupLine]);
      return false;
    }
    metroPending.current = true;
    setIsMetroStarting(true);
    setMetroError(false);
    const cache = resetCache || settings.clearCache;
    const mode = targetPlatform === 'Web' ? 'expo' : bundlerMode;
    const target = devices.find((device) => device.id === selectedDeviceId && device.platform === 'android');
    if (targetPlatform !== 'iOS') {
      setRightTab('devices');
      setPreviewTarget(targetPlatform);
      setStreamRequest((version) => version + 1);
    }
    appendMetroLine(
      'info',
      `${cache ? 'Resetting Metro cache and starting' : restart ? 'Restarting Metro' : 'Launching Metro'} for ${targetPlatform}…`
    );
    try {
      const { port, web, android_error: androidError } = await startMetroAndRun(project.path, target?.id ?? '',
        restart || cache,
        targetPlatform, cache, settings.metroPort, mode);
      setWebProject((current) => !web ? null : targetPlatform === 'Web' ? project.path : current);
      setExpoRunning(mode === 'expo');
      setMetroPort(port);
      setIsMetroRunning(true);
      appendMetroLine('bundle', `Metro listening on :${port}`);
      if (androidError) {
        appendMetroLine('error', androidError);
        announce('Android launch failed. Open Metro logs for details.');
        return false;
      }
      if (isTauriRuntime()) announce(`Metro ready on :${port}`);
      return true;
    } catch (error) {
      appendMetroLine('error', String(error));
      setMetroError(true);
      announce('Metro failed to start. Open Metro logs for details.');
      return false;
    } finally {
      metroPending.current = false;
      setIsMetroStarting(false);
    }
  }, [announce, appendMetroLine, bundlerMode, devices, platform, project.path, selectedDeviceId, settings.clearCache, settings.metroPort]);
  const handleRun = () => launchMetro(false);

  useEffect(() => {
    const onRunShortcut = (event: KeyboardEvent) => {
      if (!showLauncher && event.key === 'F10' && event.shiftKey && !event.repeat && !event.defaultPrevented && !settingsRef.current?.open && !isSearchOpen) {
        event.preventDefault();
        void launchMetro(false);
      }
    };
    window.addEventListener('keydown', onRunShortcut);
    return () => window.removeEventListener('keydown', onRunShortcut);
  }, [isSearchOpen, launchMetro, showLauncher]);

  const handleFastRefresh = async () => {
    try {
      await fastRefreshMetro();
      appendMetroLine('bundle', 'Fast Refresh triggered — JS bundle reloaded');
      if (isTauriRuntime()) announce('Reload sent to Metro');
    } catch (error) {
      appendMetroLine('error', String(error));
    }
  };

  const handleStop = async () => {
    await stopAllProcesses();
    setIsMetroRunning(false);
    setMetroError(false);
    appendMetroLine('warn', 'Stopped Metro bundler and child processes.');
  };

  const handleRunScript = async (script: NpmScript) => {
    setBottomTab('metro');
    setIsBottomCollapsed(false);
    appendMetroLine('info', `> npm run ${script.name} (${script.command})`);
    try { await runNpmScript(project.path, script.name); }
    catch (error) { appendMetroLine('error', String(error)); }
  };

  const availableMobileTasks = projectRoot ? mobileTasks.filter((task) =>
    task.requires === 'expo' ? project.framework === 'expo' : files.some((file) => file.path === 'tsconfig.json')
  ) : [];

  const handleMobileTask = async (task: MobileTask) => {
    setBottomTab('metro');
    setIsBottomCollapsed(false);
    try {
      await runMobileTask(project.path, task.id, task.id === 'build-android' ? selectedDeviceId : undefined);
      appendMetroLine('info', task.title + ' started.');
    } catch (error) {
      appendMetroLine('error', String(error));
    }
  };

  const handleBootDevice = async (deviceId: string, bootMode?: AvdBootMode) => {
    if (bootingDevices.current.has(deviceId)) return;
    bootingDevices.current.add(deviceId);
    ++deviceRequest.current;
    setRefreshingDevices(false);
    setDeviceError(null);
    setDevices((prev) =>
      prev.map((d) => (d.id === deviceId ? { ...d, state: 'booting' } : d))
    );
    try {
      const { gpuMode } = await bootAvdDevice(deviceId, bootMode);
      setDevices((prev) => prev.map((d) => (d.id === deviceId ? { ...d, state: 'online', gpuMode } : d)));
      appendMetroLine('info', `AVD ${deviceId} booted headlessly (GPU: ${gpuMode})`);
    } catch (error) {
      setDevices((prev) => prev.map((d) => (d.id === deviceId ? { ...d, state: 'offline' } : d)));
      appendMetroLine('error', String(error));
      throw error;
    } finally {
      bootingDevices.current.delete(deviceId);
      void refreshDevices();
    }
  };

  const handleDeviceAction = async (deviceId: string, action: DeviceAction) => {
    try {
      await sendDeviceAction(deviceId, action);
      if (action === 'reload_js') appendMetroLine('bundle', `Reloaded JS bundle on ${deviceId}`);
      if (action === 'dev_menu') appendMetroLine('info', `Opened React Native Dev Menu on ${deviceId}`);
    } catch (error) {
      appendMetroLine('error', String(error));
      throw error;
    }
  };

  useEffect(() => {
    const onDevMenu = (event: KeyboardEvent) => {
      if (showLauncher) return;
      if (event.key.toLowerCase() !== 'm' || !(event.ctrlKey || event.metaKey) || event.repeat
        || platform !== 'Android' || !selectedDeviceId || settingsRef.current?.open || isSearchOpen) return;
      event.preventDefault();
      void sendDeviceAction(selectedDeviceId, 'dev_menu').then(() =>
        appendMetroLine('info', `Opened React Native Dev Menu on ${selectedDeviceId}`)
      ).catch((error) => appendMetroLine('error', String(error)));
    };
    window.addEventListener('keydown', onDevMenu);
    return () => window.removeEventListener('keydown', onDevMenu);
  }, [appendMetroLine, isSearchOpen, platform, selectedDeviceId, showLauncher]);

  const dirtyPaths = useMemo(
    () => new Set(tabs.filter((t) => t.isDirty).map((t) => t.path)),
    [tabs]
  );
  const activeTab = tabs.find((tab) => tab.id === activeTabId);
  useEffect(() => {
    if (!activeTab) return;
    setRecentFiles((current) => current[0]?.id === activeTab.id
      ? current : [activeTab, ...current.filter((file) => file.id !== activeTab.id)].slice(0, 24));
  }, [activeTab]);

  const activeCursor = cursor?.tabId === activeTabId ? cursor : null;
  const isDemoProject = project.path === DEFAULT_PROJECT.path;
  const homeContent = tabs.find((tab) => tab.path === HOME_SCREEN)?.content ?? (isDemoProject ? MOCK_FILE_CONTENTS[HOME_SCREEN] : undefined);
  const cardContent = tabs.find((tab) => tab.path === DEVICE_CARD)?.content ?? (isDemoProject ? MOCK_FILE_CONTENTS[DEVICE_CARD] : undefined);
  const homeDocument = useMemo(() => homeContent && rnSource ? rnSource.readRnSource(HOME_SCREEN, homeContent) : null, [homeContent, rnSource]);
  const cardDocument = useMemo(() => cardContent && rnSource ? rnSource.readRnSource(DEVICE_CARD, cardContent) : null, [cardContent, rnSource]);
  const activeDocument = useMemo(() => activeTab && rnSource && /\.[jt]sx?$/i.test(activeTab.path)
    ? rnSource.readRnSource(activeTab.path, activeTab.content) : null, [activeTab, rnSource]);
  const previewDocument = homeDocument?.roots.length ? homeDocument : activeDocument;
  const previewPath = homeDocument?.roots.length ? HOME_SCREEN : activeTab?.path ?? HOME_SCREEN;
  const defaultNode = previewDocument?.roots[0]?.children.find((node): node is RnNode => typeof node !== 'string');
  const styleTarget: PreviewSelection | null = previewSelection ?? (defaultNode ? { ...defaultNode, path: previewPath } : null);
  const styledPath = styleTarget?.stylePath ?? styleTarget?.path;
  const styledSource = styledPath === HOME_SCREEN ? homeDocument : styledPath === DEVICE_CARD ? cardDocument
    : styledPath === activeTab?.path ? activeDocument : null;

  const revealPreview = (selection: PreviewSelection) => {
    setPreviewSelection(selection);
    const existing = tabs.find((tab) => tab.path === selection.path);
    const demoContent = isDemoProject ? MOCK_FILE_CONTENTS[selection.path] : undefined;
    if (!existing && demoContent == null) return;
    const tabId = existing?.id ?? selection.path;
    if (!existing && demoContent != null) setTabs((current) => [...current, {
      id: tabId, path: selection.path, name: selection.path.split('/').pop() ?? selection.path,
      language: 'typescript', content: demoContent, isDirty: false,
    }]);
    setActiveTabId(tabId);
    setSymbolToReveal({ tabId, line: selection.line, column: selection.column });
  };

  const editStyle = (key: string, value: StyleValue) => {
    const style = styleTarget?.style;
    if (!rnSource || !styledPath || !style) return;
    setTabs((current) => {
      const existing = current.find((tab) => tab.path === styledPath);
      const original = existing?.content ?? (isDemoProject ? MOCK_FILE_CONTENTS[styledPath] : undefined);
      if (original == null) return current;
      const content = rnSource.updateRnStyle(styledPath, original, style, key, value);
      if (content === original) return current;
      if (existing) return current.map((tab) => tab.id === existing.id ? { ...tab, content, isDirty: true } : tab);
      return [...current, { id: styledPath, path: styledPath, name: styledPath.split('/').pop() ?? styledPath, language: 'typescript', content, isDirty: true }];
    });
  };
  const openConsole = (tab: BottomConsoleTab) => {
    setIsBottomCollapsed(!isBottomCollapsed && bottomTab === tab);
    setBottomTab(tab);
  };
  useEffect(() => {
    if (showLauncher) return;
    function selectTool(event: KeyboardEvent) {
      if (event.defaultPrevented || !event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.repeat
        || document.querySelector('dialog[open]') || (event.target instanceof HTMLElement && event.target.closest('.xterm'))) return;
      const shortcut = 'Alt+' + event.key;
      const left = leftTools.find((tool) => tool.shortcut === shortcut);
      const right = rightTools.find((tool) => tool.shortcut === shortcut);
      if (!left && !right && event.key !== 'F12') return;
      event.preventDefault();
      if (left) {
        setIsLeftCollapsed(leftTab === left.id && !isLeftCollapsed);
        setLeftTab(left.id);
      } else if (right) {
        setRightTab((current) => current === right.id ? null : right.id);
      } else {
        setIsBottomCollapsed(bottomTab === 'terminal' && !isBottomCollapsed);
        setBottomTab('terminal');
      }
    }
    window.addEventListener('keydown', selectTool);
    return () => window.removeEventListener('keydown', selectTool);
  }, [showLauncher, leftTab, isLeftCollapsed, bottomTab, isBottomCollapsed]);
  const splitterSpace = (Number(!isLeftCollapsed) + Number(rightTab !== null)) * 6;
  const sideRoom = workbench.width - 2 * (38 + 6) - MIN_EDITOR_WIDTH - splitterSpace;
  const actualProjectWidth = Math.max(MIN_PROJECT_WIDTH, Math.min(projectWidth, MAX_PROJECT_WIDTH, sideRoom - (rightTab ? MIN_DEVICE_WIDTH : 0)));
  const actualDeviceWidth = Math.max(MIN_DEVICE_WIDTH, Math.min(deviceWidth, sideRoom - (isLeftCollapsed ? 0 : actualProjectWidth)));
  const maxBottomHeight = Math.max(MIN_CONSOLE_HEIGHT, Math.min(460, workbench.height - 180));
  const actualBottomHeight = Math.min(bottomHeight, maxBottomHeight);
  let latestBundle: MetroLine | undefined;
  for (let i = metroLines.length - 1; i >= 0; i--) {
    const line = metroLines[i];
    if (/Bundl(?:ing|ed)|Metro listening|Launching Metro|Restarting Metro/.test(line.text)) { latestBundle = line; break; }
  }
  const bundleProgress = latestBundle && /Bundling.+?(\d{1,3}(?:\.\d+)?)%/i.exec(latestBundle.text)?.[1];
  const metroLabel = isTauriRuntime() && project.path === DEFAULT_PROJECT.path ? 'Metro idle'
    : metroError ? 'Metro error' : bundleProgress ? 'Metro bundling ' + bundleProgress + '%' : isMetroStarting ? 'Metro starting' : isMetroRunning ? 'Metro :' + displayedMetroPort : 'Metro stopped';
  const liveBranch = worktreeBranch?.path === project.path ? worktreeBranch.branch ?? '' : project.gitBranch;
  const onlineDevice = devices.find((device) => device.id === selectedDeviceId && device.state === 'online');
  function openDevice(id?: string) {
    if (id) setSelectedDeviceId(id);
    setRightTab('devices');
    setPlatform('Android');
    setPreviewTarget('Android');
    setFocusPane('device');
    setStreamRequest((version) => version + 1);
    if (showLauncher) enterWorkspace();
  }
  function selectPane(target: EventTarget) {
    if (!(target instanceof Element)) return;
    if (target.closest('.editor-island')) setFocusPane('editor');
    else if (target.closest('#workspace-console')) setFocusPane('console');
    else if (target.closest('.device-workbench')) setFocusPane('device');
    else if (target.closest('.project-island')) setFocusPane('project');
  }

  return (
    <div className="workspace-shell" data-density={settings.density} data-window-focused={windowFocused}
      style={{ '--accent-primary': accent } as React.CSSProperties}>
      {showLauncher && (
        <ProjectLauncher projects={recentProjects} workspace={enteredWorkspace ? project : undefined} busy={openingProject} error={launcherError}
          devices={isTauriRuntime() ? devices : []} metroLabel={metroLabel} onResumeDevice={openDevice}
          onOpen={(path) => void handlePickProject(path)}
          onRemove={(path) => setRecentProjects((current) => current.filter((recent) => projectPathKey(recent.path) !== projectPathKey(path)))}
          onPin={(path) => setRecentProjects((current) => normalizeRecentProjects(current.map((recent) =>
            projectPathKey(recent.path) === projectPathKey(path) ? { ...recent, pinned: !recent.pinned } : recent)))}
          onResume={enterWorkspace} onSettings={() => settingsRef.current?.showModal()} />
      )}
      <div className="workspace-workbench" hidden={showLauncher} data-focus-pane={focusPane}
        onFocusCapture={(event) => selectPane(event.target)} onPointerDownCapture={(event) => selectPane(event.target)}>
      {!showLauncher && <TitleBar
        project={{ ...project, gitBranch: liveBranch }}
        devices={devices}
        selectedDeviceId={selectedDeviceId}
        isMetroRunning={isMetroRunning}
        isMetroStarting={isMetroStarting}
        metroStatus={metroLabel}
        metroPort={displayedMetroPort}
        showExpoQr={showExpoQr}
        npmScripts={npmScripts}
        onRunScript={handleRunScript}
        onOpenMetro={() => { setBottomTab('metro'); setIsBottomCollapsed(false); }}
        onSelectPlatform={setPlatform}
        platform={platform}
        onOpenProjects={() => setShowLauncher(true)}
        onSelectDevice={setSelectedDeviceId}
        onRun={handleRun}
        onResetCache={() => void launchMetro(true, true)}
        onFastRefresh={handleFastRefresh}
        onStop={handleStop}
        onOpenSearch={() => setSearchMode('all')}
        onOpenGit={() => { setLeftTab('git'); setIsLeftCollapsed(false); }}
        onOpenSettings={() => settingsRef.current?.showModal()}
        onNotifications={() => { setUnreadNotifications(false); notificationDialog.current?.showModal(); }}
        hasNotifications={unreadNotifications}
      />}

      <main ref={mainRef} className="workspace-main"
        data-project-visible={!isLeftCollapsed} data-device-visible={rightTab !== null}
        style={{ '--project-width': `${actualProjectWidth}px`, '--device-width': `${actualDeviceWidth}px` } as React.CSSProperties}>
        <ToolStripe label="Left tool windows" tools={leftTools} active={isLeftCollapsed ? null : leftTab} controls="workspace-tools" onSelect={handleSelectLeftTab} more={
          <WorkspaceDropdown label="More project tools" align="left" trigger={<EllipsisVertical className="text-icon" />}>
            {(close) => (['npm', 'assets'] as const).map((tool) => <button key={tool} type="button" onClick={() => { close(); handleSelectLeftTab(tool); }}>{leftToolLabels[tool]}</button>)}
          </WorkspaceDropdown>
        } bottom={<>
          <button type="button" aria-label="Terminal" aria-keyshortcuts="Alt+F12" data-tooltip="Terminal" data-shortcut="Alt+F12" aria-pressed={!isBottomCollapsed && bottomTab === 'terminal'} onClick={() => openConsole('terminal')}><TerminalSquare /></button>
        </>} />
        
        <ProjectIsland
          projectName={project.name}
          projectPath={project.path}
          gitBranch={liveBranch}
          activeTab={leftTab}
          isVisible={!isLeftCollapsed}
          files={files}
          activeFilePath={activeTabId}
          dirtyPaths={dirtyPaths}
          gitStatuses={isDemoProject ? DEMO_GIT_STATUS : worktreeBranch?.path === project.path ? worktreeBranch.files ?? undefined : undefined}
          npmScripts={npmScripts}
          assets={MOCK_ASSETS}
          mobileTasks={availableMobileTasks}
          onRunMobileTask={handleMobileTask}
          tabs={tabs}
          symbols={outline?.tabId === activeTabId ? outline.symbols : []}
          jsxOutline={activeDocument?.roots ?? []}
          onSelectComponent={(node) => {
            if (activeTab) revealPreview({ ...node, path: activeTab.path, ...(node.name === 'DeviceCard' && activeTab.path === HOME_SCREEN
              ? { stylePath: DEVICE_CARD, style: 'card' } : {}) });
          }}
          onHide={() => setIsLeftCollapsed(true)}
          onSelectTool={setLeftTab}
          onOpenFile={handleOpenFile}
          onProjectEntry={isTauriRuntime() && project.path !== DEFAULT_PROJECT.path ? handleProjectEntry : undefined}
          onSelectFile={setActiveTabId}
          onSelectSymbol={(symbol) => {
            if (activeTabId) setSymbolToReveal({ tabId: activeTabId, line: symbol.line });
          }}
          onRunScript={handleRunScript}
        />
        {!isLeftCollapsed && (
          <ResizeHandle label="Resize project island" controls="workspace-tools" side="left" size={actualProjectWidth} min={MIN_PROJECT_WIDTH}
            max={Math.max(MIN_PROJECT_WIDTH, Math.min(MAX_PROJECT_WIDTH, sideRoom - (rightTab ? actualDeviceWidth : 0)))} snap={DEFAULT_LAYOUT.project} onResize={setProjectWidth} />
        )}
        <div className="workspace-center">
          <EditorIsland
            tabs={tabs}
            projectRoot={projectRoot}
            tsLsp={tsLsp}
            inlineSettings={inlineSettings}
            onOpenDefinition={openDefinition}
            activeTabId={activeTabId}
            onSelectTab={setActiveTabId}
            onPinTab={(id) => setTabs((items) => items.map((tab) => tab.id === id ? { ...tab, pinned: !tab.pinned } : tab))}
            onReorderTab={(source, target) => setTabs((items) => {
              const from = items.findIndex((tab) => tab.id === source);
              const to = items.findIndex((tab) => tab.id === target);
              if (from < 0 || to < 0 || items[from].pinned !== items[to].pinned) return items;
              const next = [...items];
              next.splice(from, 1);
              next.splice(to, 0, items[from]);
              return next;
            })}
            files={files}
            onOpenFile={handleOpenFile}
            symbols={outline?.tabId === activeTabId ? outline.symbols : []}
            onSelectSymbol={(symbol) => activeTabId && setSymbolToReveal({ tabId: activeTabId, line: symbol.line })}
            onCloseTab={handleCloseTab}
            onChangeContent={handleChangeTabContent}
            onSaveTab={handleSaveTab}
            onOpenSearch={(mode = 'all') => setSearchMode(mode)}
            onOpenNavigation={() => {
              setLeftTab('project');
              setIsLeftCollapsed(false);
              setFocusPane('project');
              requestAnimationFrame(() => document.querySelector<HTMLElement>('#workspace-tools summary')?.focus());
            }}
            onCursorChange={setCursor}
            settings={settings}
            onWordWrapChange={(enabled) => updateSettings('wordWrap', enabled)}
            showStructure={leftTab === 'structure' && !isLeftCollapsed && !activeDocument?.roots.length}
            onSymbolsChange={handleSymbolsChange}
            symbolToReveal={symbolToReveal}
            goToLine={goToLine}
            showDemoChanges={isDemoProject}
          />
          {isBottomCollapsed ? <div className="island-gap" /> : (
            <ResizeHandle label="Resize console" controls="workspace-console" side="bottom" size={actualBottomHeight} min={MIN_CONSOLE_HEIGHT}
              max={maxBottomHeight} snap={DEFAULT_LAYOUT.console} onResize={setBottomHeight} />
          )}
          <BottomConsoleIsland
            activeTab={bottomTab}
            isCollapsed={isBottomCollapsed}
            height={actualBottomHeight}
            projectPath={project.path}
            terminalFontSize={settings.terminalFontSize}
            theme={settings.theme}
            accent={accent}
            terminalShell={settings.terminalShell}
            metroLines={metroLines}
            onOpenLogLocation={(path, line, column) => {
              const candidate = path.replace(/\\/g, '/').replace(/^\.\//, '');
              const root = displayProjectPath(project.path).replace(/\\/g, '/').replace(/\/$/, '');
              const matchKey = (value: string) => /^[a-z]:/i.test(root) ? value.toLowerCase() : value;
              const relative = matchKey(candidate).startsWith(matchKey(root + '/')) ? candidate.slice(root.length + 1) : candidate;
              const pending = [...files];
              let match: FileNode | undefined;
              while (pending.length) {
                const node = pending.pop()!;
                if (node.kind === 'file' && matchKey(node.path.replace(/\\/g, '/')) === matchKey(relative)) { match = node; break; }
                if (node.children) pending.push(...node.children);
              }
              if (match) {
                const file = match;
                void handleOpenFile(file).then(() => setSymbolToReveal({ tabId: file.path, line, column })).catch((error) => announce(String(error)));
              } else announce('The stack frame is outside the indexed project.');
            }}
            logcatEntries={logcatEntries}
            onSelectTab={setBottomTab}
            onToggleCollapse={() => setIsBottomCollapsed((prev) => !prev)}
            onClearMetro={() => setMetroLines([])}
            onClearLogcat={() => setLogcatEntries([])}
            onRerun={() => launchMetro(true)}
            onStop={handleStop}
            onReload={handleFastRefresh}
            isMetroRunning={isMetroRunning}
            metrics={metrics}
            demo={isDemoProject}
          />
        </div>
        {rightTab && (
          <ResizeHandle label="Resize device island" controls="right-workspace-tools" side="right" size={actualDeviceWidth} min={MIN_DEVICE_WIDTH}
            max={Math.max(MIN_DEVICE_WIDTH, Math.min(620, sideRoom - (isLeftCollapsed ? 0 : actualProjectWidth)))} snap={DEFAULT_LAYOUT.devices} onResize={setDeviceWidth} />
        )}

        <div id="right-workspace-tools" className={`right-island-slot min-h-0 ${rightTab ? '' : 'hidden'}`}>
          <div className={`h-full ${rightTab === 'inspector' ? 'grid grid-rows-[minmax(0,1fr)_minmax(170px,45%)] gap-[6px]' : rightTab !== 'devices' ? 'hidden' : ''}`}>
            <DeviceEmulatorIsland
              key={project.path}
              initialSourcePreview={isDemoProject}
              reconnectRequest={streamRequest}
              previewTarget={previewTarget}
              onStatus={setDeviceStatus}
              visible={!showLauncher && rightTab !== null}
              overlayOpen={isSearchOpen}
              hasPreview={Boolean(previewDocument?.roots.length)}
              preview={(inspecting) => <ReactNativePreview home={previewDocument} card={cardDocument} sourcePath={previewPath} loading={!rnSource}
                selected={previewSelection} onSelect={revealPreview} platform={platform} inspecting={inspecting} />}
              devices={devices}
              selectedDeviceId={selectedDeviceId}
              onSelectDevice={setSelectedDeviceId}
              onRefreshDevices={refreshDevices}
              refreshingDevices={refreshingDevices}
              deviceError={deviceError}
              onSelectPlatform={setPlatform}
              onDeviceAction={handleDeviceAction}
              onBootDevice={handleBootDevice}
              metroStarting={isMetroStarting}
              onClearCache={() => void launchMetro(true, true)}
              webPort={displayedMetroPort}
              webRunning={isMetroRunning && webProject === project.path}
              canStartWeb={project.path !== DEFAULT_PROJECT.path && project.framework === 'expo'}
              onStartWeb={() => launchMetro(false, false, 'Web')}
              onPickWebProject={() => setShowLauncher(true)}
            />
            {rightTab === 'inspector' && <StyleInspector accent={accent} selection={styleTarget} properties={styleTarget?.style ? styledSource?.styles[styleTarget.style] : undefined} onChange={editStyle} />}
          </div>

        </div>
        <ToolStripe label="Right tool windows" tools={rightTools} active={rightTab} controls="right-workspace-tools"
          onSelect={(tab) => setRightTab((current) => current === tab ? null : tab)} />
      </main>

      <WorkspaceStatus
        projectName={project.name}
        gitBranch={liveBranch}
        metroLabel={metroLabel}
        metroRunning={isMetroRunning && metroLabel !== 'Metro idle'}
        deviceStatus={deviceStatus}
        onGit={() => { setLeftTab('git'); setIsLeftCollapsed(false); setFocusPane('project'); }}
        onMetro={() => { setBottomTab('metro'); setIsBottomCollapsed(false); setFocusPane('console'); }}
        onReload={handleFastRefresh}
        onDevice={() => openDevice()}
        onGoToLine={() => setGoToLine((request) => request + 1)}
        onSettings={() => settingsRef.current?.showModal()}
        onNavigate={() => { setIsLeftCollapsed(false); setLeftTab('project'); }}
        tab={activeTab}
        cursor={activeCursor}
        unsavedCount={dirtyPaths.size}
      />
      </div>
      <WorkspaceTooltip />
      {!showLauncher && !tourSeen && <aside className="workspace-tour-prompt" aria-label="First-run help">
        <button type="button" onClick={showTour}>Take the workspace tour</button>
        <button type="button" aria-label="Dismiss tour prompt" onClick={() => { setTourSeen(true); localStorage.setItem('nativecore.tour-seen', 'yes'); }}>×</button>
      </aside>}
      <dialog ref={tourModal} className="workspace-notifications workspace-tour" aria-labelledby="tour-title">
        <header><h2 id="tour-title">Workspace tour</h2><form method="dialog"><button>Close</button></form></header>
        <p>{['Open commands, files, and workspace actions with Ctrl+K.', 'Open Metro output or a project shell from the bottom dock.', 'Use Running Devices to preview Expo Web or connect an Android device.'][tourStep]}</p>
        <footer><span>{tourStep + 1} of 3</span>
          {tourStep > 0 && <button type="button" onClick={() => setTourStep(tourStep - 1)}>Back</button>}
          <button type="button" onClick={() => {
            if (tourStep < 2) setTourStep(tourStep + 1);
            else { tourModal.current?.close(); setSearchMode('all'); }
          }}>{tourStep < 2 ? 'Next' : 'Open command palette'}</button>
        </footer>
      </dialog>
      <dialog ref={notificationDialog} className="workspace-notifications" aria-labelledby="notifications-title">
        <header><h2 id="notifications-title">Notifications</h2>
          <form method="dialog"><button type="submit" aria-label="Close notifications">Close</button></form>
        </header>
        {notifications.length ? <ol>{notifications.map(({ message, time }, index) =>
          <li key={time + ':' + index}><span>{message}</span><time dateTime={new Date(time).toISOString()}>{new Date(time).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</time></li>)}</ol>
          : <p>No notifications this session.</p>}
        {notifications.length > 0 && <footer>
          <button type="button" onClick={() => { notificationDialog.current?.close(); setBottomTab('metro'); setIsBottomCollapsed(false); }}>Open Metro logs</button>
          <button type="button" onClick={() => setNotifications([])}>Clear history</button>
        </footer>}
      </dialog>
      <div className="workspace-feedback" role="status" aria-live="polite">{notice && <span key={notice.message}>{notice.message}</span>}</div>

      <SettingsDialog dialogRef={settingsRef} settings={settings} update={updateSettings}
        apiKey={apiKey} setApiKey={setApiKey} sdkError={sdkError} onResetLayout={() => {
          setProjectWidth(DEFAULT_LAYOUT.project);
          setDeviceWidth(DEFAULT_LAYOUT.devices);
          setBottomHeight(DEFAULT_LAYOUT.console);
        }} />

      <SearchEverywhereModal
        mode={searchMode}
        recent={recentFiles}
        files={files}
        npmScripts={npmScripts}
        onClose={() => setSearchMode(null)}
        onOpenFile={handleOpenFile}
        onRunScript={handleRunScript}
        onRunApp={handleRun}
        onFastRefresh={handleFastRefresh}
        previewFile={previewFile}
        actions={[
          ...availableMobileTasks.map((task) => ({
            category: 'Action' as const, id: task.id, title: task.title, subtitle: task.detail,
            onSelect: () => void handleMobileTask(task),
          })),
          { category: 'Action', id: 'workspace-tour', title: 'Take the workspace tour', subtitle: 'Command palette, consoles and devices', onSelect: showTour },
          { category: 'Setting', id: 'settings', title: 'Preferences', subtitle: 'Theme, editor, terminal, React Native and Expo', shortcut: 'Ctrl+,', onSelect: () => settingsRef.current?.showModal() },
          ...recentProjects.map((recent) => ({ category: 'Project' as const, id: 'project-' + recent.path, title: recent.name, subtitle: recent.path, onSelect: () => void handlePickProject(recent.path) })),
          ...(outline?.tabId === activeTabId ? outline.symbols.map((symbol) => ({
            category: 'Symbol' as const, id: 'symbol-' + symbol.name + ':' + symbol.line, title: symbol.name, subtitle: symbol.kind + ' · line ' + symbol.line,
            onSelect: () => activeTabId && setSymbolToReveal({ tabId: activeTabId, line: symbol.line }),
          })) : []),
          { category: 'Device', id: 'device-dock', title: 'Open Running Devices', subtitle: 'Show or reconnect the Android preview', onSelect: () => openDevice() },
          { category: 'Device' as const, id: 'device-refresh', title: 'Refresh Android devices', subtitle: 'Find connected devices and running emulators', onSelect: () => { setRightTab('devices'); void refreshDevices(); } },
          ...(onlineDevice ? [
            { category: 'Device' as const, id: 'device-reload', title: 'Reload JavaScript on Android', subtitle: onlineDevice.name, onSelect: () => { void handleDeviceAction(onlineDevice.id, 'reload_js').catch(() => {}); } },
            { category: 'Device' as const, id: 'device-menu', title: 'Open React Native Dev Menu', subtitle: onlineDevice.name, onSelect: () => { void handleDeviceAction(onlineDevice.id, 'dev_menu').catch(() => {}); } },
          ] : []),
          { category: 'Action', id: 'terminal', shortcut: 'Alt+F12', title: 'Toggle Terminal', subtitle: 'Open the terminal tool window', onSelect: () => openConsole('terminal') },
          { category: 'Action', id: 'projects', title: 'Open Launchpad', subtitle: 'Switch workspaces', onSelect: () => setShowLauncher(true) },
        ]}
      />
    </div>
  );
}

export default App;
