import { cloneElement, useId, useState, type ReactElement, type RefObject } from 'react';
import { Bot, Code2, Palette, Search, Smartphone, Terminal, X } from 'lucide-react';
import { accents, type Settings } from '../lib/settings';

const sections = [
  { id: 'appearance', label: 'Appearance', icon: Palette },
  { id: 'editor', label: 'Editor', icon: Code2 },
  { id: 'mobile', label: 'React Native & Expo', icon: Smartphone },
  { id: 'terminal', label: 'Terminal', icon: Terminal },
  { id: 'ai', label: 'AI & Completions', icon: Bot },
] as const;
type Section = typeof sections[number]['id'];
type Field = { label: string; help?: string; control: ReactElement<{ 'aria-labelledby'?: string; 'aria-describedby'?: string }> };

export function SettingsDialog({ dialogRef, settings, update, apiKey, setApiKey, sdkError, onResetLayout }: {
  dialogRef: RefObject<HTMLDialogElement | null>;
  settings: Settings;
  update: <K extends keyof Settings>(key: K, value: Settings[K]) => void;
  apiKey: string;
  setApiKey: (value: string) => void;
  sdkError: string | null;
  onResetLayout: () => void;
}) {
  const fieldsId = useId();
  const [section, setSection] = useState<Section>('appearance');
  const [query, setQuery] = useState('');
  const [portDraft, setPortDraft] = useState<string | null>(null);
  const publishedPort = Number(portDraft ?? settings.metroPort);
  const portValid = Number.isInteger(publishedPort) && publishedPort >= 1 && publishedPort <= 65535;
  const select = <K extends keyof Settings>(key: K, options: readonly (readonly [Settings[K], string])[]) => (
    <select value={String(settings[key])} onChange={(event) => {
      const match = options.find(([value]) => String(value) === event.target.value);
      if (match) update(key, match[0]);
    }}>
      {options.map(([value, label]) => <option key={String(value)} value={String(value)}>{label}</option>)}
    </select>
  );
  type Toggle = 'wordWrap' | 'minimap' | 'formatOnSave' | 'lineNumbers' | 'clearCache' | 'inlineEnabled';
  const toggle = (key: Toggle) => <input type="checkbox" role="switch" checked={settings[key]} onChange={(event) => update(key, event.target.checked)} />;
  const sizes = (start: number, count: number) => Array.from({ length: count }, (_, i) => [start + i, (start + i) + ' px'] as const);
  const fields: Record<Section, Field[]> = {
    appearance: [
      { label: 'Theme', control: select('theme', [['dark', 'Dark'], ['oled', 'Darker / OLED'], ['light', 'Light']]) },
      { label: 'Accent color', control: select('accent', Object.entries(accents).map(([value, item]) => [value as Settings['accent'], item.label] as const)) },
      { label: 'UI density', control: select('density', [['compact', 'Compact'], ['comfortable', 'Comfortable']]) },
    ],
    editor: [
      { label: 'Font size', control: select('fontSize', sizes(12, 9)) },
      { label: 'Tab size', control: select('tabSize', [[2, '2 spaces'], [4, '4 spaces']]) },
      { label: 'Word wrap', control: toggle('wordWrap') },
      { label: 'Minimap', control: toggle('minimap') },
      { label: 'Format on save', control: toggle('formatOnSave') },
      { label: 'Line numbers', control: toggle('lineNumbers') },
    ],
    mobile: [
      { label: 'Metro port', help: portValid ? 'Used the next time Metro launches.' : 'Enter a port from 1 to 65535.', control:
        <input type="number" min={1} max={65535} aria-invalid={!portValid} value={portDraft ?? settings.metroPort}
          onChange={(event) => {
            const input = event.target.value;
            setPortDraft(input);
            const port = Number(input);
            if (Number.isInteger(port) && port >= 1 && port <= 65535) update('metroPort', port);
          }} onBlur={() => setPortDraft(null)} /> },
      { label: 'Bundler mode', control: select('bundlerMode', [['auto', 'Detect from project'], ['expo', 'Expo'], ['react-native-cli', 'RN CLI']]) },
      { label: 'Android SDK path', help: sdkError ?? 'Leave blank to use the SDK found on your system.', control:
        <input value={settings.androidSdkPath} aria-invalid={Boolean(sdkError)} placeholder="Android SDK folder"
          onChange={(event) => update('androidSdkPath', event.target.value)} /> },
      { label: 'Clear cache on start', control: toggle('clearCache') },
    ],
    terminal: [
      { label: 'Default shell', help: 'Used when a terminal session starts or restarts.', control: select('terminalShell', [['powershell', 'PowerShell'], ['cmd', 'CMD']]) },
      { label: 'Terminal font size', control: select('terminalFontSize', [...sizes(10, 3), [12.5, '12.5 px'], ...sizes(13, 8)]) },
    ],
    ai: [
      { label: 'Inline suggestions', control: toggle('inlineEnabled') },
      { label: 'Ollama / API endpoint', help: 'The endpoint receives nearby code for suggestions. A blank field uses local React Native suggestions.', control:
        <input type="url" placeholder="http://localhost:11434" value={settings.endpoint} onChange={(event) => update('endpoint', event.target.value)} /> },
      { label: 'Ollama model', control: <input value={settings.model} onChange={(event) => update('model', event.target.value)} /> },
      { label: 'API key', help: 'Optional and kept for this session.', control: <input type="password" autoComplete="off" value={apiKey}
        onChange={(event) => setApiKey(event.target.value)} /> },
    ],
  };
  const search = query.trim().toLowerCase();
  const visible = sections.flatMap((item) => {
    const matched = search && !item.label.toLowerCase().includes(search)
      ? fields[item.id].filter(({ label, help }) => (label + ' ' + (help ?? '')).toLowerCase().includes(search))
      : fields[item.id];
    return (search ? matched.length > 0 : item.id === section) ? [{ ...item, fields: matched }] : [];
  });

  return (
    <dialog ref={dialogRef} aria-labelledby="settings-title" className="settings-dialog" onClose={() => { setQuery(''); setPortDraft(null); }}>
      <div className="settings-window">
        <header className="settings-header">
          <h2 id="settings-title">Settings</h2>
          <button type="button" className="icon-button" aria-label="Close settings" onClick={() => dialogRef.current?.close()}><X size={16} /></button>
        </header>
        <div className="settings-columns">
          <nav aria-label="Settings sections" className="settings-sidebar">
            <label className="settings-search">
              <Search size={14} aria-hidden />
              <input type="search" autoFocus aria-label="Search settings" placeholder="Search settings" value={query} onChange={(event) => setQuery(event.target.value)} />
            </label>
            {sections.map(({ id, label, icon: Icon }) => (
              <button type="button" key={id} aria-current={!search && section === id ? 'true' : undefined}
                onClick={() => { setSection(id); setQuery(''); }}>
                <Icon size={15} aria-hidden />{label}
              </button>
            ))}
          </nav>
          <div className="settings-content">
            {visible.map(({ id, label, fields: rows }) => (
              <section key={id} aria-label={label}>
                <h3>{label}</h3>
                {rows.map(({ label, help, control }, index) => {
                  const idPrefix = fieldsId + '-' + id + '-' + index;
                  return <label className="settings-row" key={label}>
                    <span><strong id={idPrefix}>{label}</strong>{help && <small id={idPrefix + '-help'}>{help}</small>}</span>
                    {cloneElement(control, { 'aria-labelledby': idPrefix, 'aria-describedby': help ? idPrefix + '-help' : undefined })}
                  </label>;
                })}
                {id === 'appearance' && !search && (
                  <button type="button" className="toolbar-button mt-3 bg-raised" onClick={onResetLayout}>Reset panel sizes</button>
                )}
              </section>
            ))}
            {!visible.length && <p className="text-secondary">No settings match “{query}”.</p>}
          </div>
        </div>
      </div>
    </dialog>
  );
}
