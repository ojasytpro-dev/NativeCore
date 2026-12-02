import { useEffect, useRef, useState, type RefObject } from 'react';
import { listen } from '@tauri-apps/api/event';
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { isTauriRuntime, killTerminal, resizeTerminal, spawnTerminal, writeTerminal } from './tauri-bridge';

export function useTerminal(container: RefObject<HTMLDivElement | null>, cwd: string, visible: boolean, fontSize: number, shell: 'powershell' | 'cmd', accent: string, theme: 'dark' | 'oled' | 'light') {
  const desktop = isTauriRuntime();
  const [mounted, setMounted] = useState(false);
  const [running, setRunning] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const lifecycle = useRef(Promise.resolve());
  const preferences = useRef({ fontSize, shell });
  preferences.current = { fontSize, shell };
  const controls = useRef<{
    term: Terminal;
    fit: () => void;
    restart: () => void;
    stop: () => void;
  } | null>(null);

  useEffect(() => {
    if (desktop && visible) setMounted(true);
  }, [desktop, visible]);

  useEffect(() => {
    const host = container.current;
    if (!mounted || !host) return;
    const term = new Terminal({
      cursorBlink: true,
      disableStdin: true,
      fontFamily: "'JetBrains Mono Variable', 'JetBrains Mono', 'Cascadia Mono', Consolas, monospace",
      fontSize: preferences.current.fontSize,
    });
    const fitAddon = new FitAddon();
    term.loadAddon(fitAddon);
    term.open(host);
    const fit = () => {
      if (host.clientWidth > 0 && host.clientHeight > 0) fitAddon.fit();
    };

    let disposed = false;
    let sessionId: string | null = null;
    let input = Promise.resolve();
    let sizing = Promise.resolve();
    const dataSubscription = listen<{ sessionId: string; data: number[] }>('terminal:data', ({ payload }) => {
      if (!disposed && payload.sessionId === sessionId) term.write(Uint8Array.from(payload.data));
    });
    const exitSubscription = listen<string>('terminal:exit', ({ payload }) => {
      if (disposed || payload !== sessionId) return;
      sessionId = null;
      term.options.disableStdin = true;
      setRunning(false);
      setMessage('Terminal exited. Restart Terminal to open a new shell.');
    });
    const ready = Promise.all([dataSubscription, exitSubscription]).then(
      () => null,
      (error: unknown) => ({ error }),
    );
    const resetSession = async () => {
      const id = sessionId;
      if (id) await killTerminal(id);
      sessionId = null;
      if (!disposed) setRunning(false);
    };
    const enqueue = (operation: () => Promise<void>) => {
      setBusy(true);
      term.options.disableStdin = true;
      lifecycle.current = lifecycle.current.then(async () => {
        if (disposed) return;
        try {
          await operation();
        } catch (error) {
          if (!disposed) setMessage(String(error));
        } finally {
          if (!disposed) {
            term.options.disableStdin = sessionId === null;
            setBusy(false);
          }
        }
      });
    };
    const restart = () => enqueue(async () => {
      await resetSession();
      if (disposed) return;
      setMessage('Starting terminal…');
      const subscriptionError = await ready;
      if (disposed) return;
      if (subscriptionError) throw subscriptionError.error;
      setMessage(null);
      term.reset();
      fit();
      const id = crypto.randomUUID();
      sessionId = id;
      const { cols, rows } = term;
      try {
        await spawnTerminal(cwd, cols, rows, id, preferences.current.shell);
      } catch (error) {
        if (sessionId === id) sessionId = null;
        throw error;
      }
      if (disposed || sessionId !== id) return;
      setRunning(true);
      if (cols !== term.cols || rows !== term.rows) await resizeTerminal(id, term.cols, term.rows);
      term.focus();
    });
    const stop = () => enqueue(async () => {
      await resetSession();
      if (!disposed) setMessage('Terminal stopped. Restart Terminal to open a new shell.');
    });

    term.onData((data) => {
      const id = sessionId;
      if (!id || term.options.disableStdin) return;
      input = input.then(async () => {
        if (!disposed && sessionId === id && !term.options.disableStdin) await writeTerminal(id, data);
      }).catch((error) => {
        if (!disposed && sessionId === id) setMessage(String(error));
      });
    });
    term.onResize(({ cols, rows }) => {
      const id = sessionId;
      if (!id || term.options.disableStdin) return;
      sizing = sizing.then(async () => {
        if (!disposed && sessionId === id && cols === term.cols && rows === term.rows) {
          await resizeTerminal(id, cols, rows);
        }
      }).catch((error) => {
        if (!disposed && sessionId === id) setMessage(String(error));
      });
    });

    controls.current = { term, fit, restart, stop };
    restart();
    return () => {
      disposed = true;
      controls.current = null;
      term.dispose();
      void dataSubscription.then((unlisten) => unlisten(), () => {});
      void exitSubscription.then((unlisten) => unlisten(), () => {});
      lifecycle.current = lifecycle.current.then(resetSession).catch((error) => {
        console.error('Could not close terminal session', error);
      });
    };
  }, [container, cwd, mounted]);

  useEffect(() => {
    if (!controls.current) return;
    controls.current.term.options.fontSize = fontSize;
    controls.current.fit();
  }, [fontSize, mounted]);

  useEffect(() => {
    const term = controls.current?.term;
    if (term) {
      const style = getComputedStyle(document.documentElement);
      const color = (token: string) => style.getPropertyValue(token).trim();
      term.options.theme = {
        background: color('--color-console'), foreground: color('--color-ink'), cursor: accent,
        selectionBackground: accent + '55', brightBlack: color('--color-meta'),
        green: color('--color-positive'), yellow: color('--color-warning'), red: color('--color-danger'), blue: color('--color-info'),
      };
    }
  }, [accent, cwd, mounted, theme]);

  useEffect(() => {
    const host = container.current;
    if (!visible || !mounted || !host) return;
    let frame = 0;
    const observer = new ResizeObserver(() => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(() => controls.current?.fit());
    });
    observer.observe(host);
    return () => {
      observer.disconnect();
      cancelAnimationFrame(frame);
    };
  }, [container, mounted, visible]);

  return {
    canRestart: desktop && mounted && !busy,
    canStop: running && !busy,
    canClear: desktop && mounted,
    message: desktop ? message : 'Open NativeCore Desktop to use the terminal.',
    restart: () => controls.current?.restart(),
    stop: () => controls.current?.stop(),
    clear: () => controls.current?.term.clear(),
    scrollToEnd: () => controls.current?.term.scrollToBottom(),
  };
}
