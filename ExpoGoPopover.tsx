import { useEffect, useMemo, useState } from 'react';
import { Copy, QrCode } from 'lucide-react';
import { create } from 'qrcode';
import { expoGoUrl, isTauriRuntime } from '../lib/tauri-bridge';

export function ExpoGoPopover({ port, running, align = 'right' }: { port: number; running: boolean; align?: 'left' | 'right' }) {
  const [open, setOpen] = useState(false);
  const [url, setUrl] = useState('');
  const [message, setMessage] = useState('');
  useEffect(() => {
    if (!open) return;
    let current = true;
    setMessage('');
    setUrl('');
    void expoGoUrl(port).then((value) => { if (current) setUrl(value); })
      .catch(() => { if (current) setMessage('No LAN address is available.'); });
    return () => { current = false; };
  }, [open, port]);
  const qr = useMemo(() => {
    if (!url) return null;
    const { modules } = create(url, { errorCorrectionLevel: 'M' });
    const path = Array.from(modules.data).map((dark, index) =>
      dark ? `M${index % modules.size} ${Math.floor(index / modules.size)}h1v1h-1z` : '').join('');
    return { size: modules.size, path };
  }, [url]);

  return (
    <details className="workspace-dropdown relative" onToggle={(event) => setOpen(event.currentTarget.open)}
      onBlur={(event) => { if (!event.currentTarget.contains(event.relatedTarget)) event.currentTarget.open = false; }}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.currentTarget.open = false;
          event.currentTarget.querySelector('summary')?.focus();
        }
      }}>
      <summary aria-label="Expo Go QR Code" data-tooltip="Expo Go QR Code" className="icon-button text-icon"><QrCode size={15} /></summary>
      <div className={`workspace-menu ${align === 'left' ? 'left-0' : 'right-0'} grid w-[215px] justify-items-center gap-2 !p-3`}>
        <strong className="justify-self-start">Open in Expo Go</strong>
        {qr && <svg role="img" aria-label="Expo Go connection QR code" width="136" height="136" viewBox={`-4 -4 ${qr.size + 8} ${qr.size + 8}`} shapeRendering="crispEdges">
          <rect x="-4" y="-4" width={qr.size + 8} height={qr.size + 8} fill="white" /><path d={qr.path} fill="#111" />
        </svg>}
        {url && <code className="max-w-full break-all text-[11px] text-[#9bc1ff]">{url}</code>}
        <p className="text-center text-[10px] text-muted">{!isTauriRuntime() ? 'Demo address' : running ? 'Use the same network as this computer.' : 'Start Metro before scanning.'}</p>
        {url && <button type="button" className="rn-segment !w-auto" onClick={() => {
          void navigator.clipboard.writeText(url).then(() => setMessage('Copied')).catch(() => setMessage('Clipboard unavailable'));
        }}><Copy size={12} /> Copy URL</button>}
        {message && <p role="status" className="text-[11px] text-ink">{message}</p>}
      </div>
    </details>
  );
}
