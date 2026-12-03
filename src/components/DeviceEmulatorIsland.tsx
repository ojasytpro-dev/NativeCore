import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from 'react';
import { Camera, Crosshair, EllipsisVertical, Eraser, Home, Menu, Play, Power, RotateCw, Smartphone, Trash2, Undo2 } from 'lucide-react';
import { WorkspaceDropdown } from './WorkspaceControls';
import { MobileWebPreview, webPreviewDevices } from './MobileWebPreview';
import type { AvdBootMode, DeviceAction, DeviceTarget, RunPlatform } from '../types/ide';
import { decodeAndroidVideo } from '../lib/android-video';
import {
  checkScrcpy,
  isTauriRuntime,
  listenScrcpyExited,
  logEmulatorDiagnostic,
  sendDeviceTouch,
  startScrcpyDock,
  stopScrcpyDock,
  syncScrcpyBounds,
  watchDeviceFrames,
  type ScrcpyBounds,
  type ScrcpyInfo,
} from '../lib/tauri-bridge';

interface DeviceEmulatorIslandProps {
  visible: boolean;
  initialSourcePreview: boolean;
  reconnectRequest: number;
  previewTarget: 'Android' | 'Web';
  onStatus: (status: string) => void;
  overlayOpen?: boolean;
  hasPreview: boolean;
  preview: (inspecting: boolean) => ReactNode;
  devices: DeviceTarget[];
  selectedDeviceId: string;
  onSelectDevice: (id: string) => void;
  onRefreshDevices: () => Promise<void>;
  refreshingDevices: boolean;
  deviceError: string | null;
  onSelectPlatform: (platform: RunPlatform) => void;
  onDeviceAction: (deviceId: string, action: DeviceAction) => Promise<void>;
  metroStarting: boolean;
  onClearCache: () => void;
  webPort: number;
  webRunning: boolean;
  canStartWeb: boolean;
  onStartWeb: () => Promise<boolean>;
  onPickWebProject: () => void;
  onBootDevice: (deviceId: string, mode?: AvdBootMode) => Promise<void>;
}

export function DeviceEmulatorIsland({
  visible, initialSourcePreview, reconnectRequest, previewTarget, onStatus, overlayOpen = false, hasPreview, preview, devices, selectedDeviceId, onSelectDevice, onRefreshDevices, refreshingDevices,
  deviceError, onSelectPlatform, onDeviceAction, onBootDevice, metroStarting, onClearCache, webPort, webRunning,
  canStartWeb, onStartWeb, onPickWebProject,
}: DeviceEmulatorIslandProps) {
  const [dockMode, setDockMode] = useState<'web' | 'emulator'>('emulator');
  const [mode, setMode] = useState<'list' | 'preview' | 'avd'>(initialSourcePreview ? 'preview' : 'list');
  const [inspecting, setInspecting] = useState(false);
  const [streamMessage, setStreamMessage] = useState<string | null>(null);
  const [streamVersion, setStreamVersion] = useState(0);
  const [webRevision, setWebRevision] = useState(0);
  const [webDevice, setWebDevice] = useState(0);
  const [fps, setFps] = useState(0);
  const [decodedFps, setDecodedFps] = useState(0);
  const [streamSource, setStreamSource] = useState<'scrcpy' | 'screenrecord' | null>(null);
  const fpsSamples = useRef<number[]>([]);
  const [pageVisible, setPageVisible] = useState(() => !document.hidden);
  const [failure, setFailure] = useState<{ device: string; message: string } | null>(null);
  const [isLandscape, setIsLandscape] = useState(false);
  const [stageSize, setStageSize] = useState({ width: 0, height: 0 });
  const [videoSize, setVideoSize] = useState<{ width: number; height: number } | null>(null);
  const desktop = isTauriRuntime();
  const [scrcpyInfo, setScrcpyInfo] = useState<ScrcpyInfo & { checked: boolean }>(() => ({
    checked: !desktop, available: false, version: null, path: null,
  }));
  const [preferWebView, setPreferWebView] = useState(true);
  const [scrcpyFailedDevice, setScrcpyFailedDevice] = useState<string | null>(null);
  const [h264FailedDevice, setH264FailedDevice] = useState<string | null>(null);
  const [scrcpyActive, setScrcpyActive] = useState(false);
  const [overlayDetected, setOverlayDetected] = useState(false);
  const stageRef = useRef<HTMLDivElement>(null);
  const screenRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const gesture = useRef<{ id: number; device: string; x: number; y: number; time: number } | null>(null);
  const lastScrcpyBounds = useRef<ScrcpyBounds | null>(null);
  const handledRequest = useRef(reconnectRequest);
  const live = mode === 'preview';
  const web = dockMode === 'web';
  const device = devices.find((candidate) => candidate.id === selectedDeviceId) ?? devices[0];
  const online = desktop && device?.state === 'online';
  const canBoot = desktop && device?.state === 'offline' && device.id.startsWith('avd:');
  const nativeId = visible && pageVisible && !web && mode === 'avd' && online ? device.id : null;
  const canTryScrcpy = desktop && scrcpyInfo.checked && scrcpyInfo.available && scrcpyFailedDevice !== nativeId;
  const useScrcpy = Boolean(nativeId && !preferWebView && canTryScrcpy);
  const scrcpyId = nativeId && useScrcpy && stageSize.width > 0 && stageSize.height > 0 ? nativeId : null;
  const h264Id = nativeId && !useScrcpy && h264FailedDevice !== nativeId ? nativeId : null;
  const canvasDeviceId = nativeId && !useScrcpy ? nativeId : null;
  const overlayHidden = overlayOpen || overlayDetected;
  const screenMessage = !desktop ? 'Open NativeCore Desktop to connect an Android device.'
    : !device ? 'No Android device'
      : device.state === 'booting' ? 'Starting emulator…'
        : !online ? 'Device is offline or disconnected' : null;
  const actionError = !web && (deviceError ?? (failure?.device === device?.id ? failure?.message : null));
  const canReload = web ? webRunning && !metroStarting && window.location.origin !== 'http://localhost:' + webPort : online;
  const landscape = isLandscape && (live || !screenMessage);
  const status = visible && !web && !live && nativeId
    ? streamMessage ? (h264FailedDevice === nativeId ? 'Stream interrupted' : 'Connecting…')
      : scrcpyActive ? 'scrcpy connected' : streamSource ? (fps <= 1 ? 'H.264 ready' : fps + ' FPS · H.264') : 'Connecting…'
    : device?.state === 'online' ? 'Connected' : device?.state === 'booting' ? 'Booting…' : 'No online device';

  useEffect(() => { onStatus(status); }, [onStatus, status]);
  useEffect(() => { fpsSamples.current = []; }, [h264Id, reconnectRequest]);
  const fpsPoints = fpsSamples.current
    .map((value, index) => (index * 3) + ',' + (18 - Math.min(value, 120) / 120 * 18)).join(' ');
  useEffect(() => {
    if (handledRequest.current === reconnectRequest) return;
    handledRequest.current = reconnectRequest;
    setDockMode(previewTarget === 'Web' ? 'web' : 'emulator');
    if (previewTarget === 'Web') return;
    setMode(desktop ? 'avd' : 'preview');
    setScrcpyFailedDevice(null);
    setH264FailedDevice(null);
    setStreamVersion((version) => version + 1);
  }, [desktop, previewTarget, reconnectRequest]);

  const aspect = !live && videoSize && videoSize.width > 0 && videoSize.height > 0
    ? videoSize.width / videoSize.height
    : landscape ? 19.5 / 9 : 9 / 19.5;
  const maxScreenW = Math.max(0, stageSize.width - 12);
  const maxScreenH = Math.max(0, stageSize.height - 12);
  const screenW = Math.min(maxScreenW, maxScreenH * aspect);
  const screenH = screenW / aspect;
  const shellStyle = stageSize.width > 0 && stageSize.height > 0
    ? { width: Math.floor(screenW + 12), height: Math.floor(screenH + 12) }
    : undefined;

  useEffect(() => {
    const update = () => setPageVisible(!document.hidden);
    document.addEventListener('visibilitychange', update);
    return () => document.removeEventListener('visibilitychange', update);
  }, []);

  useEffect(() => {
    if (!desktop) return;
    let active = true;
    void checkScrcpy().then((info) => {
      if (active) setScrcpyInfo({ ...info, checked: true });
    });
    return () => { active = false; };
  }, [desktop]);

  useLayoutEffect(() => {
    const host = stageRef.current;
    if (!host || web || mode === 'list') {
      setStageSize({ width: 0, height: 0 });
      return;
    }
    const syncSize = (width: number, height: number) => {
      if (width > 0 && height > 0) {
        setStageSize((current) => current.width === width && current.height === height ? current : { width, height });
      }
    };
    const style = getComputedStyle(host);
    const padX = parseFloat(style.paddingLeft) + parseFloat(style.paddingRight);
    const padY = parseFloat(style.paddingTop) + parseFloat(style.paddingBottom);
    syncSize(host.clientWidth - padX, host.clientHeight - padY);
    const observer = new ResizeObserver(([entry]) => {
      syncSize(entry.contentRect.width, entry.contentRect.height);
    });
    observer.observe(host);
    return () => observer.disconnect();
  }, [web, mode]);

  useEffect(() => {
    if (!scrcpyId) {
      setOverlayDetected(false);
      return;
    }
    const detect = () => Boolean(document.querySelector('dialog[open], [role="dialog"], details.workspace-dropdown[open]'));
    setOverlayDetected(detect());
    const observer = new MutationObserver(() => {
      setOverlayDetected(detect());
    });
    observer.observe(document.body, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['open', 'role', 'hidden'],
    });
    return () => observer.disconnect();
  }, [scrcpyId]);

  useEffect(() => {
    if (!scrcpyId) {
      setScrcpyActive(false);
      return;
    }
    const screen = screenRef.current;
    if (!screen) return;
    const rect = screen.getBoundingClientRect();
    if (rect.width <= 16 || rect.height <= 16) return;
    const sessionId = crypto.randomUUID();
    let canceled = false;
    setScrcpyActive(false);
    setVideoSize(null);
    setFps(0);
    setStreamMessage('Starting scrcpy…');

    const unlistenExit = listenScrcpyExited((payload) => {
      if (canceled) return;
      if (!payload.deviceId || payload.deviceId === scrcpyId) {
        setScrcpyActive(false);
        setScrcpyFailedDevice(scrcpyId);
      }
    });

    const initialBounds: ScrcpyBounds = {
      x: Math.round(rect.left),
      y: Math.round(rect.top),
      width: Math.round(rect.width),
      height: Math.round(rect.height),
      visible: !Boolean(overlayOpen || document.querySelector('dialog[open], [role="dialog"], details.workspace-dropdown[open]')),
    };
    const started = startScrcpyDock(scrcpyId, initialBounds, sessionId)
      .then(() => {
        if (canceled) return;
        lastScrcpyBounds.current = initialBounds;
        setStreamMessage(null);
        setScrcpyActive(true);
      })
      .catch(() => {
        if (canceled) return;
        setScrcpyActive(false);
        setScrcpyFailedDevice(scrcpyId);
      });

    return () => {
      canceled = true;
      unlistenExit();
      setScrcpyActive(false);
      lastScrcpyBounds.current = null;
      void started.finally(() => {
        void stopScrcpyDock(sessionId).catch(() => {});
      });
    };
  }, [scrcpyId, streamVersion]);

  useLayoutEffect(() => {
    if (!scrcpyActive) {
      lastScrcpyBounds.current = null;
      return;
    }
    let frame = 0;
    const pushBounds = () => {
      frame = 0;
      const screen = screenRef.current;
      if (!screen) return;
      const rect = screen.getBoundingClientRect();
      if (rect.width <= 16 || rect.height <= 16) return;
      const next: ScrcpyBounds = {
        x: Math.round(rect.left),
        y: Math.round(rect.top),
        width: Math.round(rect.width),
        height: Math.round(rect.height),
        visible: !overlayHidden,
      };
      const prev = lastScrcpyBounds.current;
      if (prev && prev.x === next.x && prev.y === next.y && prev.width === next.width && prev.height === next.height && prev.visible === next.visible) {
        return;
      }
      lastScrcpyBounds.current = next;
      void syncScrcpyBounds(next).catch(() => {});
    };
    const scheduleSync = () => {
      if (!frame) frame = requestAnimationFrame(pushBounds);
    };
    pushBounds();
    const observer = screenRef.current ? new ResizeObserver(scheduleSync) : null;
    if (observer && screenRef.current) observer.observe(screenRef.current);
    window.addEventListener('resize', scheduleSync);
    return () => {
      if (frame) cancelAnimationFrame(frame);
      observer?.disconnect();
      window.removeEventListener('resize', scheduleSync);
    };
  }, [scrcpyActive, overlayHidden, stageSize, isLandscape, actionError, visible]);

  useEffect(() => {
    setFps(0);
    if (!h264Id) {
      if (!scrcpyId && h264FailedDevice !== nativeId) {
        setStreamMessage(null);
        setVideoSize(null);
      }
      return;
    }
    setStreamMessage(null);
    setStreamSource(null);
    setVideoSize(null);
    const canvas = canvasRef.current;
    const context = canvas?.getContext('2d', { alpha: false });
    if (!canvas || !context) return;
    if (!('VideoDecoder' in window)) {
      const reason = 'WebView2 VideoDecoder is unavailable.';
      logEmulatorDiagnostic('error', `H.264 stream (${h264Id}): ${reason}`);
      setStreamMessage(reason);
      setH264FailedDevice(h264Id);
      return;
    }
    setStreamMessage('Connecting to Android…');
    const readyFrames: VideoFrame[] = [];
    let animation = 0;
    let firstFrame = true;
    let rendered = 0;
    let decoded = 0;
    let lastWidth = 0;
    let lastHeight = 0;
    let liveStream = true;
    let stop = () => {};

    const fail = (message: string) => {
      if (!liveStream) return;
      liveStream = false;
      stop();
      cancelAnimationFrame(animation);
      animation = 0;
      for (const frame of readyFrames.splice(0)) frame.close();
      video.close();
      setFps(0);
      const detail = message.trim() || 'H.264 stream failed.';
      logEmulatorDiagnostic('error', `H.264 stream (${h264Id}): ${detail}`);
      setStreamMessage(detail);
      setH264FailedDevice(h264Id);
    };
    const render = () => {
      animation = 0;
      const frame = readyFrames.shift();
      if (!frame) return;
      try {
        const { displayWidth: width, displayHeight: height } = frame;
        if (canvas.width !== width) canvas.width = width;
        if (canvas.height !== height) canvas.height = height;
        context.drawImage(frame, 0, 0);
        rendered++;
        if (firstFrame) {
          firstFrame = false;
          setStreamMessage(null);
        }
        if (width !== lastWidth || height !== lastHeight) {
          lastWidth = width;
          lastHeight = height;
          setVideoSize({ width, height });
          setIsLandscape(width > height);
        }
      } finally {
        frame.close();
      }
      if (readyFrames.length) animation = requestAnimationFrame(render);
    };
    const video = decodeAndroidVideo((frame) => {
      if (!liveStream) { frame.close(); return; }
      decoded++;
      // One extra frame absorbs short decode bursts without building a visible backlog.
      if (readyFrames.length === 2) readyFrames.shift()?.close();
      readyFrames.push(frame);
      if (!animation) animation = requestAnimationFrame(render);
    }, fail);
    stop = watchDeviceFrames(h264Id, (bytes) => {
      try { video.push(bytes); } catch (error) { fail(error instanceof Error ? error.message : String(error)); }
    }, fail, (source) => {
      if (!liveStream) return;
      setStreamSource(source);
      setStreamMessage(null);
    });
    let measuredAt = performance.now();
    const counter = window.setInterval(() => {
      const now = performance.now();
      if (liveStream) {
        const sample = Math.round(rendered * 1000 / (now - measuredAt));
        fpsSamples.current = [...fpsSamples.current, sample].slice(-24);
        setFps(sample);
        setDecodedFps(Math.round(decoded * 1000 / (now - measuredAt)));
      }
      measuredAt = now;
      rendered = 0;
      decoded = 0;
    }, 1000);

    return () => {
      liveStream = false;
      stop();
      cancelAnimationFrame(animation);
      window.clearInterval(counter);
      for (const frame of readyFrames.splice(0)) frame.close();
      video.close();
    };
  }, [h264Id, scrcpyId, h264FailedDevice, nativeId, streamVersion]);



  function launch(target: DeviceTarget, bootMode: AvdBootMode = 'normal') {
    if (bootMode === 'wipe' && !window.confirm(`Erase all apps and data on ${target.name}?`)) return;
    setFailure(null);
    setScrcpyFailedDevice(null);
    setH264FailedDevice(null);
    onSelectDevice(target.id);
    onSelectPlatform('Android');
    setIsLandscape(false);
    setMode(desktop ? 'avd' : 'preview');
    if (desktop && target.state === 'offline' && target.id.startsWith('avd:')) {
      void onBootDevice(target.id, bootMode).catch((error) => setFailure({ device: target.id, message: String(error) }));
    }
  }

  function refresh() {
    setFailure(null);
    void onRefreshDevices();
  }

  function reconnect() {
    setScrcpyFailedDevice(null);
    setH264FailedDevice(null);
    setStreamVersion((version) => version + 1);
    refresh();
  }

  function trigger(action: DeviceAction) {
    if (action === 'rotate' && live) {
      setIsLandscape((current) => !current);
      return;
    }
    if (!online) return;
    setFailure(null);
    void onDeviceAction(device.id, action)
      .then(() => {
        if (action === 'rotate') {
          if (scrcpyActive) {
            setIsLandscape((current) => !current);
          } else if (h264Id) {
            setStreamVersion((version) => version + 1);
          }
        }
      })
      .catch((error) => setFailure({ device: device.id, message: String(error) }));
  }

  function reload() {
    if (web) setWebRevision((revision) => revision + 1);
    else trigger('reload_js');
  }

  function shortcuts(event: KeyboardEvent<HTMLElement>) {
    if (event.ctrlKey || event.altKey || event.metaKey || event.repeat
      || (event.target as HTMLElement).closest('input, select, textarea, [contenteditable]')) return;
    if (event.key.toLowerCase() === 'r' && canReload) {
      event.preventDefault();
      reload();
    }
    if (event.key.toLowerCase() === 'd' && !web && online) {
      event.preventDefault();
      trigger('dev_menu');
    }
  }

  function pointerDown(event: PointerEvent<HTMLCanvasElement>) {
    if (!canvasDeviceId || streamMessage || !event.isPrimary || event.button !== 0) return;
    event.currentTarget.setPointerCapture(event.pointerId);
    gesture.current = { id: event.pointerId, device: canvasDeviceId, x: event.clientX, y: event.clientY, time: performance.now() };
  }

  function pointerUp(event: PointerEvent<HTMLCanvasElement>) {
    const start = gesture.current;
    if (!start || start.id !== event.pointerId) return;
    gesture.current = null;
    if (!canvasDeviceId || start.device !== canvasDeviceId || streamMessage) return;
    const canvas = event.currentTarget;
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    const scale = Math.min(rect.width / canvas.width, rect.height / canvas.height);
    const width = canvas.width * scale;
    const height = canvas.height * scale;
    const left = rect.left + (rect.width - width) / 2;
    const top = rect.top + (rect.height - height) / 2;
    if (start.x < left || start.x > left + width || start.y < top || start.y > top + height) return;
    const clamp = (value: number) => Math.max(0, Math.min(1, value));
    const x = (value: number) => clamp((value - left) / width);
    const y = (value: number) => clamp((value - top) / height);
    const swipe = Math.hypot(event.clientX - start.x, event.clientY - start.y) > 5;
    const end: [number, number] | undefined = swipe ? [x(event.clientX), y(event.clientY)] : undefined;
    const duration = swipe ? Math.round(performance.now() - start.time) : undefined;
    void sendDeviceTouch(canvasDeviceId, x(start.x), y(start.y), isLandscape, end, duration)
      .catch((error) => setFailure({ device: canvasDeviceId, message: String(error) }));
  }

  const nativeControls = [
    { action: 'dev_menu', label: 'Dev Menu', shortcut: 'D', icon: Menu },
    { action: 'back', label: 'Back', icon: Undo2 },
    { action: 'home', label: 'Home', icon: Home },
    { action: 'screenshot', label: 'Screenshot', icon: Camera },
  ] as const;
  const nativeButton = ({ action, label, shortcut, icon: Icon }: {
    action: DeviceAction; label: string; shortcut?: string; icon: typeof Camera;
  }) => <button key={action} type="button" className="icon-button" aria-label={label} data-tooltip={label}
    aria-keyshortcuts={shortcut} data-shortcut={shortcut} disabled={web || !online} onClick={() => trigger(action)}><Icon /></button>;

  const showFpsBadge = Boolean(h264Id && streamSource && !streamMessage);
  const showScrcpyBadge = Boolean(scrcpyId && scrcpyActive && !streamMessage);
  const showGpuBadge = Boolean(device?.gpuMode);
  const showStreamBadge = !live && (showFpsBadge || showScrcpyBadge || showGpuBadge);

  return (
    <aside aria-label="Running Devices" className="workspace-island device-workbench flex h-full min-h-0 min-w-0 flex-col overflow-hidden" onKeyDown={shortcuts}>
      <div className="device-island-title">
        <strong>Running Devices</strong>
        <span title={live ? 'React Native source preview' : web ? 'Expo Web' : device?.name}>
          {live ? 'Source preview' : web ? 'Expo Web' : device?.name ?? 'Android'}
        </span>
      </div>
      <div className="device-workbench-header">
        <div className="device-dock-switch" role="group" aria-label="Device preview mode">
          <button type="button" aria-pressed={!web} onClick={() => {
            setDockMode('emulator');
            if (web && online && mode === 'list') setMode('avd');
          }}>Emulator</button>
          <button type="button" aria-pressed={web} onClick={() => setDockMode('web')}>Web Frame</button>
        </div>
        <div className="device-quick-actions" role="group" aria-label="Device actions">
          <button type="button" className="icon-button" aria-label="Reload" data-tooltip={web ? 'Reload Web Frame' : 'Reload React Native'}
            aria-keyshortcuts="R" data-shortcut="R" disabled={!canReload} onClick={reload}><RotateCw /></button>
          {nativeButton(nativeControls[0])}
          <button type="button" className="icon-button" aria-label="Clear Metro cache" data-tooltip="Clear Metro cache and restart"
            disabled={metroStarting} onClick={onClearCache}><Eraser /></button>
          {nativeControls.slice(1).map(nativeButton)}
          <button type="button" className="icon-button" aria-label={canBoot ? 'Boot selected AVD' : 'Power'} data-tooltip={canBoot ? 'Boot selected AVD' : 'Power'}
            disabled={web || (!online && !canBoot)} onClick={() => canBoot ? launch(device) : trigger('power')}><Power /></button>
          <WorkspaceDropdown label={web ? 'Web Frame options' : 'Device manager actions'} trigger={<EllipsisVertical />}>
            {(close) => web ? webPreviewDevices.map(({ label, width, height }, index) => <button key={label} type="button"
              onClick={() => { close(); setWebDevice(index); }}>{label} · {width} × {height}{webDevice === index ? ' ✓' : ''}</button>) : <>
              <button type="button" onClick={() => { close(); setMode('list'); }}>Show device list</button>
              <button type="button" disabled={refreshingDevices} onClick={() => { close(); refresh(); }}>Refresh devices</button>
              <button type="button" disabled={!hasPreview} onClick={() => { close(); setIsLandscape(false); setMode('preview'); }}>Open Live Preview</button>
              <button type="button" disabled={live ? !hasPreview : !online || mode !== 'avd'} onClick={() => { close(); trigger('rotate'); }}>Rotate</button>
              {live && <button type="button" onClick={() => { close(); setInspecting((value) => !value); }}>
                <Crosshair size={13} />{inspecting ? 'Turn off element inspector' : 'Inspect element'}
              </button>}
              {desktop && scrcpyInfo.available && !live && (() => {
                const usingScrcpyMode = !preferWebView && scrcpyFailedDevice !== nativeId;
                return (
                  <button type="button" onClick={() => {
                    close();
                    setScrcpyFailedDevice(null);
                    setPreferWebView(usingScrcpyMode);
                  }}>{usingScrcpyMode ? 'Use WebView H.264 stream' : 'Use scrcpy window'}</button>
                );
              })()}
              {desktop && !live && h264FailedDevice === nativeId && (
                <button type="button" onClick={() => {
                  close();
                  setH264FailedDevice(null);
                  setStreamVersion((version) => version + 1);
                }}>Retry H.264 stream</button>
              )}
              {canBoot && <button type="button" onClick={() => { close(); launch(device, 'cold'); }}>Cold boot selected AVD</button>}
            </>}
          </WorkspaceDropdown>
        </div>
      </div>
      {actionError && <div className="device-notice" role="alert">{actionError}</div>}
      <div className="device-dock-body">
        {web ? <MobileWebPreview port={webPort} running={webRunning} starting={metroStarting} canStart={canStartWeb}
          deviceIndex={webDevice} revision={webRevision} onStart={onStartWeb} onPickProject={onPickWebProject} />
          : mode === 'list' ? (
            devices.length ? <ul aria-label="Android devices" className="device-list">
              <li><button type="button" className="rn-segment px-2 py-1" disabled={refreshingDevices} onClick={refresh}>Refresh devices</button></li>
              {devices.map((target) => (
                <li key={target.id} data-selected={device?.id === target.id}>
                  <Smartphone size={16} strokeWidth={1.5} className="shrink-0 text-icon" />
                  <button type="button" className="device-list-item" onClick={() => { onSelectDevice(target.id); setFailure(null); }}>
                    <strong className="truncate font-medium">{target.name.replace(/_/g, ' ')}</strong>
                    {target.systemImage && <small className="truncate" title={target.systemImage}>{target.systemImage}</small>}
                    <small className="truncate">{[
                      target.apiLevel,
                      target.type === 'avd' ? 'Virtual' : 'Physical',
                      desktop ? target.state : 'Example',
                      target.gpuMode ? `GPU: ${target.gpuMode === 'host' ? 'Host' : 'Auto'}` : null,
                    ].filter(Boolean).join(' · ')}</small>
                  </button>
                  <button type="button" className="icon-button text-positive" data-tooltip={desktop ? 'Start or connect' : 'Open Live Preview'}
                    aria-label={`Start ${target.name.replace(/_/g, ' ')}`} disabled={desktop && target.state === 'offline' && !target.id.startsWith('avd:')}
                    onClick={() => launch(target)}><Play size={14} /></button>
                  <WorkspaceDropdown label={`Actions for ${target.name.replace(/_/g, ' ')}`} trigger={<EllipsisVertical size={14} />}>
                    {(close) => <button type="button" disabled={!desktop || target.state !== 'offline' || !target.id.startsWith('avd:')}
                      onClick={() => { close(); launch(target, 'wipe'); }}><Trash2 size={13} /> Wipe AVD data</button>}
                  </WorkspaceDropdown>
                </li>
              ))}
            </ul> : <div className="workbench-empty flex-1">
              <Smartphone size={28} strokeWidth={1.5} aria-hidden />
              <strong>{refreshingDevices ? 'Finding devices…' : 'No Android devices'}</strong>
              <p>Connect a USB device or create an AVD in Android Studio, then refresh the list.</p>
              <button type="button" className="launcher-button" disabled={refreshingDevices} onClick={refresh}>Refresh devices</button>
            </div>
          ) : (
            <div ref={stageRef} className="device-stage flex-1 min-h-0 w-full flex items-center justify-center p-2 overflow-hidden">
              <div className={`device-shell ${landscape ? 'device-shell-landscape' : 'device-shell-portrait'}`} style={shellStyle}>
                <div ref={screenRef} className="device-screen">
                  {live && hasPreview ? preview(inspecting) : (
                    <canvas ref={canvasRef} onPointerDown={pointerDown} onPointerUp={pointerUp} tabIndex={0}
                      onLostPointerCapture={() => { gesture.current = null; }} aria-label="Android device preview"
                      className="device-video touch-none" />
                  )}
                  {((live && !hasPreview) || (!live && (screenMessage || streamMessage))) && (
                    <div className="device-screen-message" role="status">
                      <Smartphone size={20} className="shrink-0" aria-hidden />
                      {live ? 'Open a React Native component to preview it.' : screenMessage ?? streamMessage}
                      {!live && canBoot && <button className="rn-segment px-2 py-1" type="button" onClick={() => launch(device)}>Boot Headless AVD</button>}
                      {!live && desktop && screenMessage && <button className="rn-segment px-2 py-1" type="button"
                        disabled={refreshingDevices} onClick={refresh}>Refresh devices</button>}
                      {!live && !screenMessage && h264FailedDevice === nativeId && nativeId &&
                        <button className="rn-segment px-2 py-1" type="button" onClick={reconnect}>Reconnect</button>}
                    </div>
                  )}
                </div>
              </div>
              {showStreamBadge && <div className="device-stream-badge" title={showFpsBadge ? `${streamSource}: ${decodedFps} decoded / ${fps} rendered FPS. Updates follow Android screen changes.` : 'Emulator GPU mode'}>
                {showFpsBadge && <><svg viewBox="0 0 69 19" width="50" height="14" aria-label="Recent rendered FPS"><polyline points={fpsPoints} fill="none" stroke="currentColor" strokeWidth="1.5" /></svg><span>{fps <= 1 ? 'H.264 ready' : `${fps} FPS · H.264`}</span></>}
                {showScrcpyBadge && <span>scrcpy</span>}
                {showGpuBadge && <span>GPU: {device?.gpuMode === 'host' ? 'Host' : 'Auto'}</span>}
              </div>}
            </div>
          )}
      </div>
    </aside>
  );
}
