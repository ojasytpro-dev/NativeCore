import { useEffect, useState } from 'react';
import { Copy, Minus, Square, X } from 'lucide-react';
import { getCurrentWindow } from '@tauri-apps/api/window';
import { isTauriRuntime } from '../lib/tauri-bridge';

export function DesktopWindowControls() {
  const [maximized, setMaximized] = useState(false);
  const window = isTauriRuntime() ? getCurrentWindow() : null;
  useEffect(() => {
    if (!isTauriRuntime()) return;
    const current = getCurrentWindow();
    const sync = () => { void current.isMaximized().then(setMaximized).catch(() => {}); };
    sync();
    const resize = current.onResized(sync).catch(() => undefined);
    return () => { void resize.then((unlisten) => unlisten?.()); };
  }, []);
  const maximizeLabel = maximized ? 'Restore' : 'Maximize';
  return (
    <div className="hidden h-full shrink-0 items-center sm:flex">
      <button type="button" onClick={() => void window?.minimize()} aria-label="Minimize" data-tooltip="Minimize" className="window-button"><Minus size={14} /></button>
      <button type="button" onClick={() => void window?.toggleMaximize()} aria-label={maximizeLabel} data-tooltip={maximizeLabel} className="window-button">
        {maximized ? <Copy size={12} /> : <Square size={12} />}
      </button>
      <button type="button" onClick={() => void window?.close()} aria-label="Close NativeCore" data-tooltip="Close NativeCore" className="window-button window-close"><X size={14} /></button>
    </div>
  );
}
