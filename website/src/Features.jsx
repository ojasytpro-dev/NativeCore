import { useEffect, useRef, useState } from 'react';
import { useSlidingIndicator } from './useMotion.js';

const SPOTLIGHT_PILLARS = [
  {
    id: 'emulator',
    index: '01',
    shortLabel: '01 Emulation',
    title: 'Pixel 10 Device Preview',
    description:
      'Reload JS, open the dev menu, switch Android themes, or test a deep link beside your code.',
    spec: 'ADB · Pixel 10 API 36.1 · Docked Tool Window',
    hud: 'FOCUS: DEVICE PREVIEW · PIXEL 10',
    camScale: 2.4,
    camX: '-29%',
    camY: '18%',
  },
  {
    id: 'metro',
    image: 'metro-preview.webp',
    alt: 'The same TSX text in the editor and on a connected Pixel 10',
    index: '02',
    shortLabel: '02 Fast Refresh',
    title: 'Direct Fast Refresh',
    description:
      'Save a TSX edit to refresh the preview. Metro uses two workers, and you can reset its cache from the IDE.',
    spec: 'localhost:8081 · Ctrl + S · Live Status Telemetry',
    hud: 'FOCUS: INDEX.TSX · FAST REFRESH',
    camScale: 1.3,
    camX: '-11%',
    camY: '11%',
  },
  {
    id: 'intellij',
    image: 'tsx-editor.webp',
    alt: 'TypeScript animation code and JSX in the One Dark editor',
    index: '03',
    shortLabel: '03 IntelliSense',
    title: 'Adaptive IntelliSense',
    description:
      'NativeCore learns from the suggestions you accept in each project. Frequently used props and hooks move up the completion list.',
    spec: 'On-device ranking · TypeScript · JSX',
    hud: 'FOCUS: ANIMATED-ICON.TSX · JSX',
    camScale: 1.95,
    camX: '4%',
    camY: '-9%',
  },
  {
    id: 'expo',
    image: 'expo-router.webp',
    alt: 'Expo app routes and the TabLayout component',
    index: '04',
    shortLabel: '04 Expo',
    title: 'Expo Router & NativeWind',
    description: (
      <>
        Parses Expo Router trees, NativeWind classes, and <code>React Native: Android</code> run
        configs out of the box.
      </>
    ),
    spec: 'Expo Router · NativeWind · One-Click Run',
    hud: 'FOCUS: EXPO ROUTER · TAB LAYOUT',
    camScale: 2.2,
    camX: '24%',
    camY: '24%',
  },
];

export default function Features({ screenshot }) {
  const [activeIndex, setActiveIndex] = useState(0);
  const stepRefs = useRef([]);
  const pillRefs = useRef([]);
  const desktopIndicator = useRef(null);
  const mobileIndicator = useRef(null);
  useSlidingIndicator(desktopIndicator, stepRefs, activeIndex, true);
  useSlidingIndicator(mobileIndicator, pillRefs, activeIndex);
  const manualLockUntilRef = useRef(0);

  const imgSrc = screenshot || import.meta.env.BASE_URL + 'desktop-screenshot.png';
  const active = SPOTLIGHT_PILLARS[activeIndex];

  useEffect(() => {
    if (!('IntersectionObserver' in window)) return undefined;

    const nodes = stepRefs.current.filter(Boolean);
    if (!nodes.length) return undefined;

    const observer = new IntersectionObserver(
      (entries) => {
        if (window.innerWidth <= 1024) return;
        if (Date.now() < manualLockUntilRef.current) return;

        const visible = entries.filter((entry) => entry.isIntersecting);
        if (!visible.length) return;

        const centerY = window.innerHeight / 2;
        let bestEntry = visible[0];
        let bestDist = Infinity;

        for (const entry of visible) {
          const rect = entry.boundingClientRect;
          const dist = Math.abs(rect.top + rect.height / 2 - centerY);
          if (dist < bestDist) {
            bestDist = dist;
            bestEntry = entry;
          }
        }

        const nextIdx = Number(bestEntry.target.dataset.stepIndex);
        if (!Number.isNaN(nextIdx)) {
          setActiveIndex(nextIdx);
        }
      },
      {
        rootMargin: '-36% 0px -36% 0px',
        threshold: 0.05,
      }
    );

    nodes.forEach((node) => observer.observe(node));
    return () => observer.disconnect();
  }, []);

  function handleSelectStep(index) {
    manualLockUntilRef.current = Date.now() + 800;
    setActiveIndex(index);
  }

  function handleTabKeyDown(event, index, refs) {
    const count = SPOTLIGHT_PILLARS.length;
    let next = null;

    if (event.key === 'ArrowDown' || event.key === 'ArrowRight') {
      next = (index + 1) % count;
    } else if (event.key === 'ArrowUp' || event.key === 'ArrowLeft') {
      next = (index - 1 + count) % count;
    } else if (event.key === 'Home') {
      next = 0;
    } else if (event.key === 'End') {
      next = count - 1;
    }

    if (next !== null) {
      event.preventDefault();
      handleSelectStep(next);
      refs.current[next]?.focus();
    }
  }

  return (
    <section
      className="architecture-section"
      id="architecture"
      aria-labelledby="architecture-title"
    >
      <header className="architecture-header" data-reveal>
        <h2 id="architecture-title">Engineered on IntelliJ. Tuned for Expo.</h2>
        <span className="architecture-eyebrow">CORE ARCHITECTURE · ZERO ELECTRON OVERHEAD</span>
      </header>

      <div className="spotlight-layout">
        {/* Desktop Vertical Spotlight Tabs */}
        <div className="spotlight-list" role="tablist" aria-label="Architecture highlights" aria-orientation="vertical">
          <span className="desktop-indicator" ref={desktopIndicator} aria-hidden="true" />
          {SPOTLIGHT_PILLARS.map((item, idx) => {
            const isActive = idx === activeIndex;
            return (
              <button
                key={item.id}
                ref={(el) => {
                  stepRefs.current[idx] = el;
                }}
                type="button"
                role="tab"
                id={`arch-tab-${item.id}`}
                aria-selected={isActive}
                aria-controls="spotlight-viewport"
                tabIndex={isActive ? 0 : -1}
                data-spotlight
                data-reveal
                data-step-index={idx}
                className={'spotlight-step' + (isActive ? ' is-active' : '')}
                onClick={() => handleSelectStep(idx)}
                onKeyDown={(e) => handleTabKeyDown(e, idx, stepRefs)}
              >
                <span className="cursor-spotlight" aria-hidden="true" />
                <div className="step-head">
                  <span className="step-index">{item.index}</span>
                  <h3>{item.title}</h3>
                </div>
                <div className="step-expand" hidden={!isActive}>
                  <div className="step-expand-inner">
                    <p>{item.description}</p>
                    <div className="step-spec">
                      <code>{item.spec}</code>
                    </div>
                  </div>
                </div>
              </button>
            );
          })}
        </div>

        {/* Tablet & Mobile Compact Pill Tabs (<= 1024px) */}
        <div className="spotlight-mobile-tabs" data-reveal role="tablist" aria-label="Architecture views">
          <span className="mobile-indicator" ref={mobileIndicator} aria-hidden="true" />
          {SPOTLIGHT_PILLARS.map((item, idx) => {
            const isActive = idx === activeIndex;
            return (
              <button
                key={item.id}
                ref={(el) => {
                  pillRefs.current[idx] = el;
                }}
                type="button"
                role="tab"
                aria-selected={isActive}
                aria-controls="spotlight-viewport"
                tabIndex={isActive ? 0 : -1}
                className={'spotlight-pill-tab' + (isActive ? ' is-active' : '')}
                onClick={() => handleSelectStep(idx)}
                onKeyDown={(e) => handleTabKeyDown(e, idx, pillRefs)}
              >
                {item.shortLabel}
              </button>
            );
          })}
        </div>

        {/* Right Sticky Macro Viewport */}
        <div className="spotlight-right">
          <div
            className="spotlight-bezel" data-reveal
            id="spotlight-viewport"
            role="tabpanel"
            aria-label={active.title}
          >
            <div className="spotlight-stage">
              <img
                src={active.image ? import.meta.env.BASE_URL + active.image : imgSrc}
                alt={active.alt || "Docked Pixel 10 and device controls in NativeCore"}
                width="1920"
                height="1032"
                loading="lazy"
                className="spotlight-image"
                style={{
                  '--cam-scale': active.camScale,
                  '--cam-x': active.camX,
                  '--cam-y': active.camY,
                }}
              />
              <div className="spotlight-hud">
                <span className="hud-dot" aria-hidden="true" />
                <code>{active.hud}</code>
              </div>
            </div>
          </div>

          <div className="spotlight-mobile-detail">
            <h3>{active.title}</h3>
            <p>{active.description}</p>
            <div className="step-spec">
              <code>{active.spec}</code>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
