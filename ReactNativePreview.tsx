import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { Moon, PanelTop, Sun } from 'lucide-react';
import type { RnDocument, RnNode, RnStyle } from '../lib/rn-source';

export const HOME_SCREEN = 'src/screens/HomeScreen.tsx';
export const DEVICE_CARD = 'src/components/DeviceCard.tsx';
export type PreviewSelection = { path: string; stylePath?: string; style?: string; name: string; line: number; column: number };
export type PreviewMetrics = { ui: number; js: number };

const tokens: Record<string, string | number> = {
  'Colors.canvas': '#131417', 'Colors.surface': '#1e1f22', 'Colors.border': '#2b2d30',
  'Colors.accent': '#3574f0', 'Colors.textPrimary': '#ecedf0', 'Colors.textMuted': '#8b949e',
  'Spacing.sm': 8, 'Spacing.md': 14, 'Spacing.lg': 20,
};
const lightColors: Record<string, string> = {
  'Colors.canvas': '#f0f4fa', 'Colors.surface': '#ffffff', 'Colors.border': '#d3dcea',
  'Colors.textPrimary': '#19263c', 'Colors.textMuted': '#51627b',
};
export function resolveStyleValue(value: string | number, light = false) {
  return typeof value === 'string' ? (light ? lightColors[value] : undefined) ?? tokens[value] ?? value : value;
}

const allowedStyles = new Set([
  'alignItems', 'backgroundColor', 'borderColor', 'borderRadius', 'borderWidth', 'color', 'flexDirection', 'fontSize', 'fontWeight',
  'gap', 'height', 'justifyContent', 'letterSpacing', 'margin', 'marginBottom', 'marginTop', 'opacity', 'padding', 'paddingBottom',
  'paddingLeft', 'paddingRight', 'paddingTop', 'textAlign', 'width',
]);

function webStyle(style: RnStyle | undefined, light: boolean): CSSProperties {
  const mapped: Record<string, string | number> = {};
  for (const [key, value] of Object.entries(style ?? {})) {
    const resolved = resolveStyleValue(value, light);
    if (allowedStyles.has(key)) mapped[key] = resolved;
    if (key === 'paddingVertical') mapped.paddingBlock = resolved;
    if (key === 'paddingHorizontal') mapped.paddingInline = resolved;
    if (key === 'marginVertical') mapped.marginBlock = resolved;
    if (key === 'marginHorizontal') mapped.marginInline = resolved;
  }
  return mapped;
}

export function ReactNativePreview({ home, card, sourcePath, loading, selected, onSelect, platform, inspecting }: {
  home: RnDocument | null;
  card: RnDocument | null;
  sourcePath: string;
  loading: boolean;
  selected: PreviewSelection | null;
  onSelect: (selection: PreviewSelection) => void;
  platform: string;
  inspecting: boolean;
}) {
  const [light, setLight] = useState(false);
  const [safeArea, setSafeArea] = useState(false);
  const [pulse, setPulse] = useState(0);
  const [hover, setHover] = useState<{ selection: PreviewSelection; width: number; height: number } | null>(null);
  const [contentScale, setContentScale] = useState(1);
  const contentRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const content = contentRef.current;
    if (!content) return;
    const observer = new ResizeObserver(([entry]) => {
      if (entry.contentRect.width > 0) setContentScale(Math.min(1, entry.contentRect.width / 240));
    });
    observer.observe(content);
    return () => observer.disconnect();
  }, []);

  const renderNode = (node: RnNode, parentKey: string): ReactNode => {
    const key = parentKey + ':' + node.line + ':' + node.column;
    const isCard = node.name === 'DeviceCard';
    const externalCard = isCard && sourcePath === HOME_SCREEN;
    const styleName = externalCard ? 'card' : node.style;
    const selection = { path: sourcePath, stylePath: externalCard ? DEVICE_CARD : undefined, style: styleName, name: node.name,
      line: node.line, column: node.column };
    const source = externalCard ? card : home;
    const rawStyle = styleName ? source?.styles[styleName] : undefined;
    const style = webStyle(rawStyle, light);
    const highlight = inspecting && (hover ? hover.selection.line === selection.line && hover.selection.path === selection.path
      : selected?.line === selection.line && selected.path === selection.path);
    const inspectProps = inspecting ? {
      onPointerOver: (event: React.PointerEvent<HTMLElement>) => {
        event.stopPropagation();
        const bounds = event.currentTarget.getBoundingClientRect();
        setHover({ selection, width: Math.round(bounds.width), height: Math.round(bounds.height) });
      },
      onClick: (event: React.MouseEvent<HTMLElement>) => { event.stopPropagation(); onSelect(selection); },
    } : {};
    const children = node.children.map((child) => typeof child === 'string'
      ? child.replace(/\{pulseCount\}/g, String(pulse))
      : renderNode(child, key));
    const className = highlight ? 'rn-preview-highlight' : undefined;
    if (node.name === 'Text') return <span key={key} style={style} className={className} {...inspectProps}>{children}</span>;
    if (node.name === 'Pressable') return <button key={key} type="button" style={style} className={`rn-preview-button ${className ?? ''}`} onClick={() => setPulse((value) => value + 1)} {...inspectProps}>{children}</button>;
    if (isCard) return <div key={key} style={style} className={`rn-preview-card ${className ?? ''}`} {...inspectProps}>
      <strong><i /> NativeCore preview</strong><small>Fabric renderer · Hermes</small>
    </div>;
    return <div key={key} style={style} className={`rn-preview-layout ${className ?? ''}`} {...inspectProps}>{children}</div>;
  };

  const activeStyle = hover?.selection.style
    ? (hover.selection.stylePath === DEVICE_CARD ? card : home)?.styles[hover.selection.style] : undefined;
  return (
    <div className={`rn-preview ${light ? 'rn-preview-light' : ''}`} aria-label="Live React Native preview">
      <div className="rn-preview-status"><span>{new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span><span>{platform === 'Web' ? 'Web' : '5G ▰'}</span></div>
      <div ref={contentRef} className="rn-preview-content" onPointerLeave={() => setHover(null)}>
        <div style={{ zoom: contentScale }}>
        {home?.roots.length ? home.roots.map((node) => renderNode(node, 'home'))
          : <p className="p-3 text-xs">{loading ? 'Loading preview…' : 'Open a JSX component to preview its layout.'}</p>}
        </div>
      </div>
      {inspecting && hover && <div className="rn-inspect-label" role="status">
        {hover.selection.name} · {hover.width}×{hover.height}
        <span>Padding {resolveStyleValue(activeStyle?.padding ?? activeStyle?.paddingVertical ?? 0)} · Margin {resolveStyleValue(activeStyle?.margin ?? activeStyle?.marginBottom ?? 0)}</span>
      </div>}
      {safeArea && <div className="rn-safe-areas" aria-label="Safe area guides"><i /><i /></div>}
      <div role="toolbar" aria-label="Preview controls" className="rn-preview-hud">
        <button type="button" aria-label="Light appearance" aria-pressed={light} data-tooltip={light ? 'Use dark appearance' : 'Use light appearance'} onClick={() => setLight(!light)}>{light ? <Sun size={14} /> : <Moon size={14} />}</button>
        <button type="button" aria-label="Safe area overlay" aria-pressed={safeArea} data-tooltip="Safe area overlay" onClick={() => setSafeArea(!safeArea)}><PanelTop size={14} /></button>
      </div>
    </div>
  );
}
