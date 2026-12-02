import { useEffect, useRef, useState } from 'react';
import { Activity, Circle, Code2, Radio, Square } from 'lucide-react';
import type { RnNode, RnStyle, StyleValue } from '../lib/rn-source';
import { resolveStyleValue, type PreviewMetrics, type PreviewSelection } from './ReactNativePreview';

export function ComponentOutline({ nodes, onSelect, depth = 0 }: {
  nodes: RnNode[];
  onSelect: (node: RnNode) => void;
  depth?: number;
}) {
  return nodes.map((node) => (
    <div key={`${node.line}:${node.column}:${node.name}`}>
      <button type="button" onClick={() => onSelect(node)} style={{ paddingLeft: 7 + depth * 12 }}
        className="flex h-[24px] w-full min-w-0 items-center gap-1.5 pr-1 text-left hover:bg-selection">
        <Code2 size={13} aria-hidden className="shrink-0 text-[#56a8f5]" />
        <span className="truncate">{node.name}{node.style ? ` (styles.${node.style})` : ''}</span>
        {node.memo && <span title="Wrapped in React.memo" className="ml-auto shrink-0 text-[9px] text-[#e0a526]">Memo ✨</span>}
      </button>
      <ComponentOutline nodes={node.children.filter((child): child is RnNode => typeof child !== 'string')} onSelect={onSelect} depth={depth + 1} />
    </div>
  ));
}

export function StyleInspector({ accent, selection, properties, onChange }: {
  accent: string;
  selection: PreviewSelection | null;
  properties?: RnStyle;
  onChange: (key: string, value: StyleValue) => void;
}) {
  const number = (key: string) => Number(resolveStyleValue(properties?.[key] ?? 0)) || 0;
  const swatchKey = properties?.color != null && properties.backgroundColor == null ? 'color' : 'backgroundColor';
  const swatch = String(resolveStyleValue(properties?.[swatchKey] ?? accent));
  return (
    <section aria-label="StyleSheet and Flexbox Inspector" className="workspace-island tool-window flex min-h-0 flex-col overflow-hidden">
      <div className="tool-heading"><strong>StyleSheet &amp; Flexbox</strong><code className="truncate text-[10px] text-muted">{selection?.style ? `styles.${selection.style}` : selection?.name}</code></div>
      {!selection || !properties ? <p className="p-3 text-xs text-muted">Select a styled component from the preview or Structure.</p> : (
        <div className="flex min-h-0 flex-col gap-2 overflow-y-auto p-2 text-[11px]">
          <div className="rn-box-model" aria-label="Flexbox box model">
            <span>Margin {number('margin') || number('marginBottom')}</span>
            <div><span>Padding {number('padding') || number('paddingVertical')}</span><strong>Gap {number('gap')}</strong></div>
          </div>
          {[
            { key: 'flexDirection', label: 'Direction', values: ['column', 'row'] },
            { key: 'justifyContent', label: 'Justify', values: ['flex-start', 'center', 'space-between', 'flex-end'] },
            { key: 'alignItems', label: 'Align', values: ['stretch', 'flex-start', 'center', 'flex-end'] },
          ].map(({ key, label, values }) => (
            <div role="group" aria-label={label} key={key} className="flex items-center gap-1">
              <span className="w-12 shrink-0 text-muted">{label}</span>
              {values.map((value) => (
                <button key={value} type="button" aria-pressed={(properties[key] ?? values[0]) === value} onClick={() => onChange(key, value)}
                  className="rn-segment min-w-0 truncate px-1.5 py-1" title={value}>{value.replace('flex-', '').replace('space-', '')}</button>
              ))}
            </div>
          ))}
          <label className="flex items-center gap-2"><span className="w-12 text-muted">Color</span>
            <input aria-label="Style color" type="color" value={/^#[0-9a-f]{6}$/i.test(swatch) ? swatch : accent}
              onChange={(event) => onChange(swatchKey, event.target.value)} className="h-5 w-7 cursor-pointer" />
            <code className="truncate">{properties[swatchKey] ?? swatch}</code>
          </label>
          {([{ key: 'borderRadius', label: 'Radius' }, { key: 'padding', label: 'Padding' }, { key: 'gap', label: 'Gap' }] as const).map(({ key, label }) => (
            <label key={key} className="flex items-center gap-2">
              <span className="w-12 text-muted">{label}</span>
              <input type="range" min="0" max={Math.max(48, number(key))} value={number(key)} onChange={(event) => onChange(key, Number(event.target.value))}
                className="min-w-0 flex-1 accent-accent" />
              <output className="w-7 text-right font-mono-ligatures">{number(key)}</output>
            </label>
          ))}
        </div>
      )}
    </section>
  );
}

const requests = [
  { method: 'GET', status: 200, url: 'https://api.example.test/v1/profile', time: '84 ms', size: '310 B', body: { id: 'demo-user', name: 'Expo preview', theme: 'dark' } },
  { method: 'GET', status: 200, url: 'https://api.example.test/v1/feed', time: '132 ms', size: '1.4 KB', body: { items: [{ id: '1', title: 'New in NativeCore' }], next: null } },
  { method: 'POST', status: 201, url: 'https://api.example.test/v1/events', time: '51 ms', size: '148 B', body: { accepted: true, id: 'evt_demo_01' } },
  { method: 'GET', status: 404, url: 'https://api.example.test/v1/avatar', time: '46 ms', size: '82 B', body: { error: 'avatar_not_found' } },
];

export function NetworkDock({ demo }: { demo: boolean }) {
  const [selected, setSelected] = useState(0);
  if (!demo) return <p className="p-3 text-muted">No React Native network source is connected.</p>;
  return (
    <div className="grid h-full grid-cols-[minmax(0,1fr)_minmax(125px,30%)] overflow-hidden text-[11px]">
      <div className="overflow-auto">
        <table className="w-full table-fixed border-collapse text-left whitespace-nowrap">
          <thead className="sticky top-0 bg-island text-muted"><tr>
            <th className="w-14 px-2">Method</th><th className="w-12">Status</th><th>URL</th><th className="w-16">Time</th><th className="w-14">Size</th>
          </tr></thead>
          <tbody>{requests.map((entry, index) => (
            <tr key={entry.url} className={`h-[24px] border-b border-island ${selected === index ? 'bg-selection' : 'hover:bg-hover'}`} onClick={() => setSelected(index)}>
              <td className="px-2 font-mono-ligatures text-[#91b8f6]">{entry.method}</td>
              <td className={entry.status >= 400 ? 'text-danger' : 'text-[#83bb89]'}>{entry.status}</td>
              <td><button type="button" aria-pressed={selected === index} onClick={() => setSelected(index)} className="block w-full truncate text-left" title={entry.url}>{entry.url}</button></td>
              <td>{entry.time}</td><td>{entry.size}</td>
            </tr>
          ))}</tbody>
        </table>
      </div>
      <div className="min-w-0 overflow-auto border-l border-island px-2 py-1">
        <p className="mb-1 text-muted">Response · Demo data</p>
        <pre className="font-mono-ligatures whitespace-pre-wrap text-[#9bbbe9]">{JSON.stringify(requests[selected].body, null, 2)}</pre>
      </div>
    </div>
  );
}

export function usePreviewMetrics() {
  const [metrics, setMetrics] = useState<PreviewMetrics>({ ui: 0, js: 0 });
  useEffect(() => {
    let frame = 0;
    let ui = 0;
    let js = 0;
    let started = performance.now();
    const draw = () => { ui++; frame = requestAnimationFrame(draw); };
    frame = requestAnimationFrame(draw);
    const ticker = window.setInterval(() => js++, 1000 / 60);
    const sample = window.setInterval(() => {
      const now = performance.now();
      const elapsed = (now - started) / 1000;
      setMetrics({ ui: Math.round(ui / elapsed), js: Math.min(60, Math.round(js / elapsed)) });
      ui = js = 0;
      started = now;
    }, 1000);
    return () => { cancelAnimationFrame(frame); clearInterval(ticker); clearInterval(sample); };
  }, []);
  return metrics;
}

export function PerformanceDock({ metrics }: { metrics: PreviewMetrics }) {
  const [recording, setRecording] = useState(false);
  const recordingRef = useRef(false);
  const [live, setLive] = useState<PreviewMetrics[]>([]);
  const [profile, setProfile] = useState<PreviewMetrics[]>([]);
  useEffect(() => {
    if (!metrics.ui && !metrics.js) return;
    setLive((current) => [...current.slice(-29), metrics]);
    if (recordingRef.current) setProfile((current) => [...current.slice(-119), metrics]);
  }, [metrics]);
  const points = (key: keyof PreviewMetrics) => live.map((item, i) =>
    `${i * 6},${36 - 31 * Math.min(item[key], 120) / 120}`).join(' ');
  return (
    <div className="flex h-full min-w-0 flex-col gap-1 overflow-auto px-3 py-1.5 text-[11px]">
      <div className="flex items-center justify-between gap-2">
        <span className="flex items-center gap-1 text-muted"><Activity size={13} /> Web preview estimates</span>
        <button type="button" aria-pressed={recording} onClick={() => { if (!recording) setProfile([]); recordingRef.current = !recording; setRecording(!recording); }}
          className="rn-segment flex items-center gap-1 px-2 py-1">{recording ? <Square size={10} /> : <Circle size={10} className="fill-danger text-danger" />}{recording ? 'Stop profile' : 'Record Profile'}</button>
      </div>
      <div className="grid min-h-0 flex-1 grid-cols-2 gap-3">
        {([{ key: 'js', label: 'JS Thread', color: '#56a8f5' }, { key: 'ui', label: 'UI Thread', color: '#79b884' }] as const).map(({ key, label, color }) => (
          <div key={key} className="min-w-0 rounded border border-island px-2">
            <div className="flex items-center justify-between"><span className="flex items-center gap-1"><Radio size={11} />{label}</span><span style={{ color }}>{metrics[key] || '–'} FPS</span></div>
            <svg aria-label={`${label} frame history`} className="h-[35px] w-full" viewBox="0 0 174 38" preserveAspectRatio="none">
              <path d="M0 36H174 M0 21H174 M0 5H174" stroke="#36383c" fill="none" strokeWidth=".5" />
              <polyline fill="none" stroke={color} strokeWidth="1.5" vectorEffect="non-scaling-stroke" points={points(key)} />
            </svg>
          </div>
        ))}
      </div>
      {profile.length > 0 && <span aria-live="polite" className="text-muted">{profile.length} samples{!recording ? ' captured' : ' recording'}</span>}
    </div>
  );
}
