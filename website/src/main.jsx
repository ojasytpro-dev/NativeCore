import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { ArrowUpRight, Check, Copy, Maximize2, Moon, Sun, X } from 'lucide-react';
import '@fontsource-variable/inter/wght.css';
import '@fontsource-variable/jetbrains-mono/wght.css';
import { installer, checksumFile, release, repo, publishedInstaller } from './releases.jsx';
import { useHeaderScrollSpy, usePageMotion, useCursorSpotlights } from './useMotion.js';
import Features from './Features.jsx';
import { WorkflowStrip, ReleaseRoadmap } from './WorkflowRoadmap.jsx';
import './styles.css';
import './showcase.css';
import './liquid-glass.css';

const THEME_STORAGE_KEY = 'nativecore-theme';
const SPY_SECTIONS = ['architecture', 'workflow', 'roadmap', 'release'];
const assets = import.meta.env.BASE_URL;
const screenshot = assets + 'desktop-screenshot.png';

function getStoredTheme() {
  try {
    const stored = localStorage.getItem(THEME_STORAGE_KEY);
    if (stored === 'light' || stored === 'dark') return stored;
  } catch {
    // Ignore storage access errors in restricted contexts
  }
  return null;
}

function getInitialTheme() {
  const datasetTheme = document.documentElement.dataset.theme;
  if (datasetTheme === 'light' || datasetTheme === 'dark') return datasetTheme;
  const stored = getStoredTheme();
  if (stored) return stored;
  if (typeof window !== 'undefined' && window.matchMedia?.('(prefers-color-scheme: dark)').matches) {
    return 'dark';
  }
  return 'light';
}

function Logo() {
  return <img src={assets + 'nativecore-prism.svg'} width="24" height="24" alt="" />;
}

function WindowsIcon() {
  return (
    <svg aria-hidden="true" width="15" height="15" viewBox="0 0 16 16" fill="currentColor">
      <path d="M1 1h6v6H1zm8 0h6v6H9zM1 9h6v6H1zm8 0h6v6H9z" />
    </svg>
  );
}

function Header({ theme, onToggleTheme, scrolled, activeSection }) {
  const isDark = theme === 'dark';
  const toggleLabel = isDark ? 'Switch to light mode' : 'Switch to dark mode';

  const navItems = [
    { id: 'architecture', label: 'Architecture', href: '#architecture' },
    { id: 'workflow', label: 'Workflow', href: '#workflow' },
    { id: 'roadmap', label: 'Roadmap', href: '#roadmap' },
    { id: 'release', label: 'Specs', href: '#release' },
  ];

  return (
    <header className={'site-header' + (scrolled ? ' is-scrolled' : '')}>
      <div className="shell topbar">
        <div className="brand-group">
          <a href="#main" className="brand">
            <Logo />
            <span>NativeCore</span>
          </a>
          <code className="nav-version">{release.tag_name}</code>
        </div>
        <div className="topbar-right">
          <nav aria-label="Main navigation">
            {navItems.map(item => (
              <a
                key={item.id}
                href={item.href}
                className={activeSection === item.id ? 'is-active' : undefined}
                aria-current={activeSection === item.id ? 'location' : undefined}
              >
                {item.label}
              </a>
            ))}
            <a
              className="nav-external"
              href={repo}
              target="_blank"
              rel="noopener noreferrer"
            >
              <span>GitHub</span>
              <ArrowUpRight size={12} className="nav-external-icon" aria-hidden="true" />
            </a>
          </nav>
          <div className="topbar-actions">
            <button
              type="button"
              className={"theme-toggle" + (isDark ? " is-dark" : "")}
              onClick={onToggleTheme}
              aria-label={toggleLabel}
              title={toggleLabel}
            >
              <span className="theme-thumb" aria-hidden="true" />
              <Sun size={14} aria-hidden="true" />
              <Moon size={14} aria-hidden="true" />
            </button>
            <a className="nav-download" href={installer.browser_download_url}>
              Download
            </a>
          </div>
        </div>
      </div>
    </header>
  );
}

function Hero({ size, onInspect, inspectBtnRef }) {
  return (
    <section className="shell hero" aria-labelledby="hero-title">
      <div className="hero-top">
        <h1 id="hero-title">The React <br />Native IDE.</h1>
        <div className="hero-aside">
          <p>
            IntelliJ-native TypeScript editing, live Metro Fast Refresh, and a docked Pixel AVD in
            one window.
          </p>
          <div className="hero-actions">
            <a className="button button-cobalt" href={installer.browser_download_url}>
              <WindowsIcon />
              <span>Download for Windows{size && ' — ' + size}</span>
            </a>
            <a
              className="text-link"
              href={release.html_url}
              target="_blank"
              rel="noopener noreferrer"
            >
              Release notes <ArrowUpRight size={13} aria-hidden="true" />
            </a>
          </div>
          <p className="hero-spec-line">
            Windows 10/11 (x64) · Non-commercial license · <span>SHA-256 available</span>
          </p>
        </div>
      </div>

      <figure className="hero-showcase">
        <div className="showcase-glow" aria-hidden="true" />
        <div className="showcase-bezel" data-spotlight>
          <span className="cursor-spotlight" aria-hidden="true" />
          <div className="showcase-toolbar" aria-hidden="true">
            <div className="showcase-window-label"><Logo /><span>NativeCore</span></div>
            <span className="showcase-status"><span className="release-dot" /> Android workspace</span>
          </div>
          <div className="showcase-frame">
            <button
              type="button"
              ref={inspectBtnRef}
              className="showcase-trigger"
              onClick={onInspect}
              aria-label="Inspect NativeCore IDE screenshot at full scale"
            >
              <img
                src={screenshot}
                alt="NativeCore with an Expo project tree, a TypeScript editor, and a docked Pixel 10 emulator"
                width="1903"
                height="1018"
                fetchPriority="high"
              />
              <span className="showcase-inspect-pill" aria-hidden="true">
                <Maximize2 size={12} />
                <span>Inspect 100%</span>
              </span>
            </button>
          </div>
        </div>
        <figcaption className="showcase-caption"><span>One workspace for code, device and Metro.</span><span>TypeScript / Expo / Android</span></figcaption>
      </figure>
    </section>
  );
}

function Lightbox({ open, onClose, returnFocusRef }) {
  const closeBtnRef = useRef(null);
  const wasOpenRef = useRef(false);

  useEffect(() => {
    if (open) {
      wasOpenRef.current = true;
      closeBtnRef.current?.focus();
      const prevOverflow = document.body.style.overflow;
      document.body.style.overflow = 'hidden';

      function handleKey(event) {
        if (event.key === 'Escape') {
          event.preventDefault();
          onClose();
        }
      }

      window.addEventListener('keydown', handleKey);
      return () => {
        document.body.style.overflow = prevOverflow;
        window.removeEventListener('keydown', handleKey);
      };
    }

    if (wasOpenRef.current) {
      wasOpenRef.current = false;
      returnFocusRef.current?.focus();
    }
    return undefined;
  }, [open, onClose, returnFocusRef]);

  if (!open) return null;

  return (
    <div
      className="lightbox-backdrop" data-lenis-prevent
      role="dialog"
      aria-modal="true"
      aria-labelledby="lightbox-title"
      onClick={onClose}
    >
      <div className="lightbox-bezel" onClick={event => event.stopPropagation()}>
        <div className="lightbox-bar">
          <span id="lightbox-title" className="lightbox-title">
            NativeCore {release.tag_name} — IDE Workspace (1903×1018)
          </span>
          <div className="lightbox-controls">
            <kbd className="lightbox-kbd">ESC</kbd>
            <button
              type="button"
              ref={closeBtnRef}
              className="lightbox-close"
              onClick={onClose}
              aria-label="Close full-scale preview"
              title="Close (Esc)"
            >
              <X size={16} aria-hidden="true" />
            </button>
          </div>
        </div>
        <div className="lightbox-media">
          <img
            src={screenshot}
            alt="Full-scale NativeCore IDE workspace showing project tree, TypeScript editor, and docked Pixel 10 emulator"
            width="1903"
            height="1018"
          />
        </div>
      </div>
    </div>
  );
}

function Release({ copied, onCopy, size, sha256 }) {
  const shortSha = `${sha256.slice(0, 8)}...${sha256.slice(-4)}`;

  return (
    <section
      className="shell release-section"
      id="release"
      aria-labelledby="release-title"
    >
      <div className="ledger-grid">
        <div className="ledger-lead" data-reveal>
          <h2 id="release-title">Download {release.tag_name}</h2>
          <a className="button button-cobalt ledger-download" href={installer.browser_download_url}>
            <WindowsIcon />
            <span>{installer.name}</span>
          </a>
          <div className="ledger-links">
            <a
              className="text-link"
              href={repo + '/releases'}
              target="_blank"
              rel="noopener noreferrer"
            >
              GitHub Releases <ArrowUpRight size={13} aria-hidden="true" />
            </a>
            <a
              className="text-link"
              href={checksumFile.browser_download_url}
              title={checksumFile.name}
            >
              SHA-256 checksum
            </a>
          </div>
        </div>

        <dl className="spec-list" aria-label="Release specifications">
          <div className="spec-row" data-reveal data-spotlight>
            <span className="cursor-spotlight" aria-hidden="true" />
            <dt>PLATFORM</dt>
            <dd>Windows 10 / 11 (x64)</dd>
          </div>
          <div className="spec-row" data-reveal data-spotlight>
            <span className="cursor-spotlight" aria-hidden="true" />
            <dt>INSTALLER SIZE</dt>
            <dd>{size || 'See GitHub Releases'}</dd>
          </div>
          <div className="spec-row" data-reveal data-spotlight>
            <span className="cursor-spotlight" aria-hidden="true" />
            <dt>ENGINE</dt>
            <dd>IntelliJ Platform + Expo / Metro</dd>
          </div>
          <div className="spec-row" data-reveal data-spotlight>
            <span className="cursor-spotlight" aria-hidden="true" />
            <dt>REQUIREMENTS</dt>
            <dd>Android SDK / ADB · Node.js bundled</dd>
          </div>
          <div className="spec-row" data-reveal data-spotlight>
            <span className="cursor-spotlight" aria-hidden="true" />
            <dt>SHA-256</dt>
            <dd className="spec-sha">
              {!sha256 ? <a href={checksumFile.browser_download_url}>Download checksum</a> : <>
              <button
                type="button"
                className="spec-hash-trigger"
                onClick={onCopy}
                title={`Copy full SHA-256: ${sha256}`}
                aria-label={`Copy full SHA-256 checksum ${sha256}`}
              >
                <code>{shortSha}</code>
              </button>
              <button
                type="button"
                className={'spec-copy-btn' + (copied ? ' is-copied' : '')}
                onClick={onCopy}
                aria-label="Copy SHA-256 checksum"
              >
                <span className="copy-icon-morph" aria-hidden="true">
                  <Copy size={12} className="icon-copy" />
                  <Check size={12} className="icon-check" />
                </span>
                <span>{copied ? 'Copied' : 'Copy'}</span>
              </button>
              </>}
            </dd>
          </div>
        </dl>
      </div>
    </section>
  );
}

function App() {
  const [asset, setAsset] = useState(null);
  const size = asset?.size ? Math.round(asset.size / 1024 ** 2) + ' MB' : '';
  const sha256 = asset?.digest?.match(/^sha256:([a-f0-9]{64})$/i)?.[1] || '';
  useEffect(() => {
    const controller = new AbortController();
    publishedInstaller(controller.signal).then(setAsset).catch(() => {});
    return () => controller.abort();
  }, []);
  const [theme, setTheme] = useState(getInitialTheme);
  const [toast, setToast] = useState(null);
  const [copied, setCopied] = useState(false);
  const [lightboxOpen, setLightboxOpen] = useState(false);
  const timer = useRef(0);
  const inspectBtnRef = useRef(null);
  const { scrolled, activeId } = useHeaderScrollSpy(SPY_SECTIONS);
  usePageMotion();
  useCursorSpotlights();
  useEffect(() => () => clearTimeout(timer.current), []);

  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', theme === 'dark' ? '#09090b' : '#fafafa');
  }, [theme]);

  useEffect(() => {
    const media = window.matchMedia?.('(prefers-color-scheme: dark)');
    if (!media) return undefined;

    function handleSystemChange(event) {
      if (getStoredTheme()) return;
      setTheme(event.matches ? 'dark' : 'light');
    }

    media.addEventListener('change', handleSystemChange);
    return () => media.removeEventListener('change', handleSystemChange);
  }, []);

  function toggleTheme() {
    setTheme(prev => {
      const next = prev === 'dark' ? 'light' : 'dark';
      try {
        localStorage.setItem(THEME_STORAGE_KEY, next);
      } catch {
        // Ignore storage access errors in restricted contexts
      }
      return next;
    });
  }

  async function copyChecksum() {
    try {
      await navigator.clipboard.writeText(sha256);
      setCopied(true);
      setToast('SHA-256 copied to clipboard');
    } catch {
      setCopied(false);
      setToast(`SHA-256: ${sha256}`);
    }
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      setToast(null);
      setCopied(false);
    }, 2600);
  }

  return (
    <>
      <a className="skip-link" href="#main">
        Skip to content
      </a>
      <Header
        theme={theme}
        onToggleTheme={toggleTheme}
        scrolled={scrolled}
        activeSection={activeId}
      />
      <div className="swiss-frame">
        <main id="main">
          <Hero size={size} onInspect={() => setLightboxOpen(true)} inspectBtnRef={inspectBtnRef} />
          <Features />
          <WorkflowStrip />
          <ReleaseRoadmap />
          <Release size={size} sha256={sha256} copied={copied} onCopy={copyChecksum} />
        </main>
        <footer className="shell site-footer">
          <div className="footer-brand">
            <a className="brand" href="#main">
              <Logo />
              <span>NativeCore</span>
            </a>
            <code>{release.tag_name}</code>
          </div>
          <nav className="footer-links" aria-label="Footer navigation">
            <a href={repo} target="_blank" rel="noopener noreferrer">GitHub</a>
            <span aria-hidden="true">·</span>
            <a href={repo + '/releases'} target="_blank" rel="noopener noreferrer">Releases</a>
            <span aria-hidden="true">·</span>
            <a href={repo + '/blob/main/LICENSE'} target="_blank" rel="noopener noreferrer">License</a>
          </nav>
        </footer>
      </div>
      <Lightbox
        open={lightboxOpen}
        onClose={() => setLightboxOpen(false)}
        returnFocusRef={inspectBtnRef}
      />
      <div className={'toast' + (toast ? ' toast-visible' : '')} role="status" aria-live="polite">
        {copied && <Check size={15} aria-hidden="true" />}
        <span>{toast}</span>
      </div>
    </>
  );
}

createRoot(document.getElementById('root')).render(<App />);
