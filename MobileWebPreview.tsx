import { useLayoutEffect, useRef, useState } from 'react';
import { Play, Smartphone } from 'lucide-react';

export const webPreviewDevices = [
  { label: 'Compact phone', width: 375, height: 812 },
  { label: 'Standard phone', width: 390, height: 844 },
] as const;

export function MobileWebPreview({ port, running, starting, canStart, deviceIndex, revision, onStart, onPickProject }: {
  port: number;
  running: boolean;
  starting: boolean;
  canStart: boolean;
  deviceIndex: number;
  revision: number;
  onStart: () => Promise<boolean>;
  onPickProject: () => void;
}) {
  const [failed, setFailed] = useState(false);
  const [available, setAvailable] = useState({ width: 250, height: 510 });
  const stage = useRef<HTMLDivElement>(null);
  const device = webPreviewDevices[deviceIndex] ?? webPreviewDevices[0];
  const scale = Math.max(0, Math.min((available.width - 12) / device.width, (available.height - 12) / device.height));
  const url = 'http://localhost:' + port;
  const sameOrigin = url === window.location.origin;
  const showFrame = running && !starting && !sameOrigin;

  useLayoutEffect(() => {
    const host = stage.current;
    if (!host) return;
    const syncSize = (width: number, height: number) => {
      if (width > 0 && height > 0) {
        setAvailable((current) => current.width === width && current.height === height ? current : { width, height });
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
  }, []);

  return (
    <section className="mobile-web-preview flex-1 min-h-0 w-full flex flex-col overflow-hidden" aria-label="Mobile Web preview">
      <div className="mobile-preview-stage flex-1 min-h-0 w-full flex items-center justify-center p-2 overflow-hidden" ref={stage}>
        <div className="mobile-preview-phone" style={{ width: device.width * scale + 12, height: device.height * scale + 12 }}>
          <span className="mobile-preview-notch" aria-hidden />
          <div className="mobile-preview-screen">
            {showFrame ? (
              <iframe key={revision} title="Expo Web preview" src={url} sandbox="allow-scripts allow-same-origin allow-forms"
                style={{ width: device.width, height: device.height, transform: 'scale(' + scale + ')' }} />
            ) : (
              <div className="mobile-preview-empty">
                <Smartphone size={23} aria-hidden />
                <strong>Expo Web</strong>
                <span role="status">{sameOrigin ? 'Choose a Metro port other than the IDE port.' : starting
                  ? 'Waiting for Metro…' : failed ? 'Expo Web did not start. Check the Metro console.'
                    : canStart ? 'Preview your app in a mobile viewport.' : 'Open an Expo project to start.'}</span>
                {!sameOrigin && <button type="button" className="mobile-preview-start" disabled={starting}
                  onClick={() => {
                    if (!canStart) { onPickProject(); return; }
                    setFailed(false);
                    void onStart().then((started) => setFailed(!started));
                  }}>
                  <Play size={13} aria-hidden />{canStart ? 'Start Expo Web' : 'Open Expo project'}
                </button>}
              </div>
            )}
          </div>
        </div>
      </div>
    </section>
  );
}
