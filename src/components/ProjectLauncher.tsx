import { useEffect, useMemo, useRef, useState } from 'react';
import { revealItemInDir } from '@tauri-apps/plugin-opener';
import { Activity, ArrowUpRight, Check, Code2, Folder, FolderOpen, GitBranch, GitFork, Layers, PanelBottom, Pin, Plus, RefreshCw, Search, Settings2, Smartphone, Wind, X } from 'lucide-react';
import type { DeviceTarget, ProjectMetadata } from '../types/ide';
import { displayProjectPath, projectPathKey } from '../lib/project-path';
import { getLauncherEnvironment, getProjectPulse, isTauriRuntime, type LauncherEnvironment, type ProjectPulse } from '../lib/tauri-bridge';
import { DesktopWindowControls } from './DesktopWindowControls';
import { ProjectSetupDialog, templates, type ProjectSetup, type Template } from './ProjectSetupDialog';
import { version } from '../../package.json';

const recentKey = 'nativecore.recent-projects';

export type RecentProject = ProjectMetadata & { lastOpened?: number; pinned?: boolean };

export function normalizeRecentProjects(projects: RecentProject[]): RecentProject[] {
  const byPath = new Map<string, RecentProject>();
  for (const project of projects) {
    const path = displayProjectPath(project.path);
    const key = projectPathKey(path);
    if (!key) continue;
    const existing = byPath.get(key);
    if (!existing) byPath.set(key, { ...project, path });
    else if (project.pinned && !existing.pinned) byPath.set(key, { ...existing, pinned: true });
  }
  return [...byPath.values()].sort((a, b) => Number(Boolean(b.pinned)) - Number(Boolean(a.pinned))
    || (b.lastOpened ?? 0) - (a.lastOpened ?? 0)).slice(0, 12);
}

export function readRecentProjects(): RecentProject[] {
  try {
    const projects: unknown = JSON.parse(localStorage.getItem(recentKey) ?? '[]');
    return Array.isArray(projects) ? normalizeRecentProjects(projects.filter((project): project is RecentProject =>
      project && typeof project.name === 'string' && typeof project.path === 'string'
      && typeof project.gitBranch === 'string' && (project.framework === 'expo' || project.framework === 'react-native-cli')
      && (project.lastOpened === undefined || Number.isFinite(project.lastOpened))
      && (project.pinned === undefined || typeof project.pinned === 'boolean'))) : [];
  } catch {
    return [];
  }
}

export function storeRecentProjects(projects: RecentProject[]) {
  try { localStorage.setItem(recentKey, JSON.stringify(normalizeRecentProjects(projects))); } catch { /* storage can be disabled */ }
}

const tools = [['node', 'Node'], ['expo', 'Expo CLI'], ['android', 'ADB / Android SDK']] as const;
const templateIcons = { default: Smartphone, 'blank-typescript': Code2, tabs: PanelBottom, nativewind: Wind } as const;
const sections = [
  { id: 'projects', label: 'Projects', icon: Folder },
  { id: 'templates', label: 'Templates', icon: Layers },
  { id: 'environment', label: 'Environment', icon: Activity },
] as const;

const relativeTime = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
function formatOpened(timestamp?: number) {
  if (!timestamp) return '—';
  const minutes = Math.max(0, Math.floor((Date.now() - timestamp) / 60_000));
  if (minutes === 0) return 'Just now';
  if (minutes < 60) return relativeTime.format(-minutes, 'minute');
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return relativeTime.format(-hours, 'hour');
  const days = Math.floor(hours / 24);
  if (days < 30) return relativeTime.format(-days, 'day');
  return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' }).format(timestamp);
}

function frameworkLabel(project: ProjectMetadata) {
  return project.framework === 'expo' ? (project.nativewind ? 'Expo + Tailwind' : 'Expo') : 'React Native';
}

export function ProjectLauncher({ projects, workspace, busy, error, onOpen, onRemove, onPin, onResume, onSettings, devices, metroLabel, onResumeDevice }: {
  projects: RecentProject[];
  workspace?: ProjectMetadata;
  busy: boolean;
  error: string | null;
  onOpen: (path?: string) => void;
  onRemove: (path: string) => void;
  onPin: (path: string) => void;
  onResume: () => void;
  onSettings: () => void;
  devices: DeviceTarget[];
  metroLabel: string;
  onResumeDevice: (id: string) => void;
}) {
  const [section, setSection] = useState<(typeof sections)[number]['id']>('projects');
  const [query, setQuery] = useState('');
  const [selection, setSelection] = useState(0);
  const [pulse, setPulse] = useState<Record<string, ProjectPulse>>({});
  const [environment, setEnvironment] = useState<LauncherEnvironment | null>(null);
  const [checking, setChecking] = useState(false);
  const [environmentError, setEnvironmentError] = useState(false);
  const [checkRevision, setCheckRevision] = useState(0);
  const [setup, setSetup] = useState<ProjectSetup | null>(null);
  const [template, setTemplate] = useState<Template>('default');
  const [creating, setCreating] = useState(false);
  const [revealError, setRevealError] = useState<string | null>(null);
  const search = useRef<HTMLInputElement>(null);
  const desktop = isTauriRuntime();
  const filter = query.trim().toLowerCase();
  const paths = useMemo(() => projects.map((project) => project.path), [projects]);
  const online = devices.filter((device) => device.state === 'online');
  const matches = projects.filter((project) => [project.name, project.path, pulse[projectPathKey(project.path)]?.gitBranch ?? project.gitBranch, frameworkLabel(project)]
    .some((value) => value.toLowerCase().includes(filter)));

  useEffect(() => {
    if (!desktop) return;
    let current = true;
    let pending = false;
    function refresh() {
      if (pending || document.hidden) return;
      pending = true;
      setChecking(true);
      void Promise.allSettled([getLauncherEnvironment(), paths.length ? getProjectPulse(paths) : Promise.resolve([])])
        .then(([tools, projects]) => {
          if (!current) return;
          setEnvironmentError(tools.status === 'rejected');
          if (tools.status === 'fulfilled') setEnvironment(tools.value);
          if (projects.status === 'fulfilled') setPulse(Object.fromEntries(projects.value.map((item) => [projectPathKey(item.path), item])));
          setChecking(false);
        }).finally(() => { pending = false; });
    }
    refresh();
    const timer = window.setInterval(refresh, 15000);
    document.addEventListener('visibilitychange', refresh);
    return () => {
      current = false;
      window.clearInterval(timer);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [checkRevision, desktop, paths, workspace?.path]);

  const activeIndex = Math.min(selection, Math.max(0, matches.length - 1));

  useEffect(() => {
    if (section === 'projects') search.current?.focus();
  }, [section]);

  useEffect(() => {
    function keyboard(event: KeyboardEvent) {
      if (section !== 'projects' || setup || busy || event.defaultPrevented || event.isComposing
        || event.ctrlKey || event.metaKey || document.querySelector('dialog[open]')) return;
      const filtering = event.target === search.current;
      const textInput = event.target instanceof HTMLElement && event.target.closest('input, textarea, select, [contenteditable="true"]');
      if (event.key === '/' && !textInput && !event.altKey) {
        event.preventDefault();
        search.current?.focus();
      } else if (!event.altKey && (filtering || (!textInput && !(event.target instanceof HTMLButtonElement))) &&
        (event.key === 'ArrowUp' || event.key === 'ArrowDown')) {
        event.preventDefault();
        const next = Math.max(0, Math.min(matches.length - 1, activeIndex + (event.key === 'ArrowUp' ? -1 : 1)));
        setSelection(next);
        document.getElementById('recent-project-' + next)?.scrollIntoView({ block: 'nearest' });
      } else if (filtering && event.key === 'Enter' && matches[activeIndex]) {
        event.preventDefault();
        onOpen(matches[activeIndex].path);
      } else if (/^[1-9]$/.test(event.key) && !event.repeat && (event.altKey || !textInput || (filtering && !query))) {
        const target = matches[Number(event.key) - 1];
        if (target) {
          event.preventDefault();
          onOpen(target.path);
        }
      }
    }
    window.addEventListener('keydown', keyboard);
    return () => window.removeEventListener('keydown', keyboard);
  }, [activeIndex, busy, matches, onOpen, query, section, setup]);

  const health = (compact: boolean) => (
    <section className={compact ? 'launcher-health' : 'launcher-health launcher-health-full'} aria-label="Environment health" aria-busy={checking}>
      <strong>Environment</strong>
      <dl>
        {tools.map(([key, label]) => {
          const status = environmentError ? undefined : environment?.[key];
          const detail = checking && !status ? 'Checking…' : status?.detail ?? (environmentError ? 'Check unavailable' : 'Available in NativeCore Desktop');
          return <div key={key} title={detail}>
            <dt><span className="launcher-tool-dot" data-ready={checking ? undefined : status?.ready} aria-hidden />{label}</dt>
            <dd>{compact && status && !status.ready ? 'Unavailable' : detail}</dd>
          </div>;
        })}
      </dl>
      {!compact && desktop && environment && !environmentError && <ul className="launcher-environment-help">
        {!environment.node.ready && <li>Install Node.js LTS and reopen NativeCore to refresh its PATH.</li>}
        {!environment.expo.ready && <li>Open an Expo project and install its package dependencies to use the project’s Expo CLI.</li>}
        {!environment.android.ready && <li>Set the Android SDK location in <button type="button" onClick={onSettings}>Settings</button>, then refresh.</li>}
      </ul>}
      {compact && <div className="launcher-live-tools">
        <span>{metroLabel}</span>
        {online.length > 0 ? online.map((device) => <button type="button" key={device.id} onClick={() => onResumeDevice(device.id)} disabled={busy}
          title={device.type === 'avd' ? 'Open running emulator' : 'Open connected device'}><Smartphone size={12} />{device.name}</button>)
          : <span>No connected devices</span>}
      </div>}
      {desktop && <button type="button" className="icon-button" aria-label="Refresh environment check" data-tooltip="Refresh environment"
        disabled={checking} onClick={() => setCheckRevision((value) => value + 1)}><RefreshCw size={15} /></button>}
    </section>
  );

  return (
    <div className="project-launcher">
      <div className="launcher-body">
        <header className="launcher-sidebar" data-tauri-drag-region>
          <div className="launcher-brand">
            <img className="nativecore-logo" src="/nativecore.svg" alt="" width={40} height={40} />
            <div><strong>NativeCore</strong><span>React Native &amp; Expo</span></div>
          </div>
          <nav aria-label="Launchpad" className="launcher-navigation">
            {sections.slice(0, 2).map(({ id, label, icon: Icon }) => (
              <button key={id} type="button" aria-current={section === id ? 'page' : undefined}
                disabled={creating} onClick={() => setSection(id)}><Icon size={16} aria-hidden /><span>{label}</span></button>
            ))}
            <button type="button" aria-current={section === 'environment' ? 'page' : undefined}
              disabled={creating} onClick={() => setSection('environment')}><Activity size={16} aria-hidden /><span>Environment</span></button>
          </nav>
          <footer className="launcher-sidebar-footer">
            <span className="launcher-version">v{version}</span>
            <button type="button" onClick={onSettings} className="icon-button" aria-label="Customize" data-tooltip="Customize" data-shortcut="Ctrl+,"><Settings2 size={16} /></button>

          </footer>
        </header>
        <div className="launcher-window-bar" data-tauri-drag-region><DesktopWindowControls /></div>
        <main aria-label={sections.find(({ id }) => id === section)?.label} className="launcher-main">
          <div className="launcher-canvas">
            <header className="launcher-intro">
              <h1>{section === 'projects' ? 'Projects' : section === 'templates' ? 'Expo templates' : 'Environment'}</h1>
              {section === 'templates' && <p>Choose a starter, then configure your Expo app.</p>}
            </header>
            {error && <p role="alert" className="launcher-error">{error}</p>}
            {section === 'projects' && <>
              <div className="launcher-project-toolbar">
                <label className="launcher-search"><Search size={15} aria-hidden />
                  <input ref={search} type="search" value={query} onChange={(event) => { setQuery(event.target.value); setSelection(0); }}
                    placeholder="Filter projects…" aria-label="Filter projects" aria-keyshortcuts="/" /><kbd aria-hidden>↑ ↓</kbd>
                </label>
                <div className="launcher-actions">
                  <button type="button" className="launcher-button launcher-submit" disabled={busy}
                    onClick={() => setSection('templates')}><Plus size={15} />New Project</button>
                  <button type="button" className="launcher-button" onClick={() => onOpen()} disabled={busy}><FolderOpen size={15} />Open</button>
                  {workspace ? <button type="button" className="launcher-button" onClick={onResume} disabled={busy} title={workspace.name}>
                    <ArrowUpRight size={15} /><span>Return to {workspace.name}</span></button>
                    : <button type="button" className="launcher-button" onClick={() => setSetup({ type: 'clone' })} disabled={busy || !desktop}><GitFork size={15} />Clone</button>}
                </div>
              </div>
              {revealError && <p role="alert" className="launcher-error">{revealError}</p>}
              <div className="launcher-project-layout">
              <div className="launcher-project-content">
              <section className="launcher-recents" aria-labelledby="recent-title">
                <div className="launcher-list-heading"><h2 id="recent-title">Recent projects</h2><span>{matches.length}</span><span className="launcher-key-hint">↑ ↓ Select · Enter Open · 1–9 Jump</span></div>
                {matches.map((project, index) => {
                  const metadata = pulse[projectPathKey(project.path)];
                  const branch = metadata ? metadata.gitBranch : project.gitBranch;
                  return <div key={projectPathKey(project.path)} id={'recent-project-' + index} className="launcher-project" data-active={index === activeIndex}>
                    <button type="button" className="launcher-project-link" onClick={() => onOpen(project.path)} disabled={busy}>
                      <span className="launcher-project-key" aria-hidden>
                        {project.name.replace(/[^a-z0-9]/gi, '').slice(0, 2).toUpperCase() || <Folder size={14} />}
                        {index < 9 && <kbd>{index + 1}</kbd>}
                      </span>
                      <span className="launcher-project-info"><strong>{project.name}{project.pinned && <Pin size={11} aria-label="Pinned" />}</strong>
                        <small title={project.path}>{project.path}</small></span>
                      <span className="launcher-project-tags">
                        <span className="launcher-framework">{frameworkLabel(project)}{metadata?.frameworkVersion ? ' ' + metadata.frameworkVersion : ''}</span>
                        {branch && branch !== '—' && <span className="launcher-branch" title={branch}><GitBranch size={12} aria-hidden /><span>{branch}</span></span>}
                        {metadata?.dirty != null && <span className="launcher-git-state" data-dirty={metadata.dirty}>{metadata.dirty ? 'Dirty' : 'Clean'}</span>}
                      </span>
                      <time className="launcher-opened" dateTime={project.lastOpened ? new Date(project.lastOpened).toISOString() : undefined}>{formatOpened(project.lastOpened)}</time>
                    </button>
                    <div className="launcher-row-actions">
                      <button type="button" className="icon-button" aria-label={project.pinned ? 'Unpin project' : 'Pin to top'}
                        aria-pressed={Boolean(project.pinned)} data-tooltip={project.pinned ? 'Unpin project' : 'Pin to top'} onClick={() => onPin(project.path)}><Pin size={14} /></button>
                      {desktop && <button type="button" className="icon-button" aria-label="Reveal in Explorer" data-tooltip="Reveal in Explorer"
                        onClick={() => { setRevealError(null); void revealItemInDir(project.path).catch((reason) => setRevealError(String(reason))); }}><FolderOpen size={14} /></button>}
                      <button type="button" className="icon-button" onClick={() => onRemove(project.path)} data-tooltip="Remove from recent projects"
                        aria-label={'Remove ' + project.name + ' from recent projects'}><X size={14} /></button>
                    </div>
                  </div>;
                })}
                {matches.length === 0 && <div className="launcher-empty"><Folder size={21} aria-hidden />
                  <span>{filter ? 'No projects match your filter.' : 'Open a folder to start building.'}</span>
                  {filter ? <button type="button" className="launcher-button" onClick={() => { setQuery(''); search.current?.focus(); }}>Clear filter</button> : <button type="button" className="launcher-button" onClick={() => onOpen()}>Open folder</button>}</div>}
              </section>
              <section className="launcher-getting-started" aria-labelledby="launcher-getting-started">
                <h2 id="launcher-getting-started">Getting started</h2>
                <button type="button" className="launcher-example" disabled={busy} onClick={() => setSection('templates')}>Browse Expo templates <ArrowUpRight size={14} /></button>
                {!workspace && <button type="button" className="launcher-example" disabled={busy} onClick={onResume}>Explore the example workspace <ArrowUpRight size={14} /></button>}
                <button type="button" className="launcher-example" onClick={() => setSection('environment')}>Check your development environment <ArrowUpRight size={14} /></button>
              </section>
              </div>
              <aside className="launcher-utility" aria-label="Local development status">{health(true)}</aside>
              </div>
            </>}
            {section === 'templates' && <div className="launcher-template-layout">
              <div className="launcher-templates" role="group" aria-label="Expo starter templates">
                {templates.map((starter) => {
                  const Icon = templateIcons[starter.id];
                  return <button key={starter.id} type="button" className="launcher-template" aria-pressed={template === starter.id}
                    disabled={busy || creating} onClick={() => setTemplate(starter.id)}>
                    <div className="launcher-template-top"><span><Icon size={19} aria-hidden /></span>{template === starter.id && <Check size={16} aria-hidden />}</div>
                    <strong>{starter.name}</strong><p>{starter.description}</p>
                    <div className="launcher-template-tags">{starter.tags.map((tag) => <span key={tag}>{tag}</span>)}</div>
                  </button>;
                })}
              </div>
              <ProjectSetupDialog setup={{ type: 'create', template }} onOpen={onOpen} onBusyChange={setCreating} />
            </div>}
            {section === 'environment' && health(false)}
          </div>
        </main>
      </div>
      {setup && <ProjectSetupDialog setup={setup} onClose={() => setSetup(null)} onOpen={onOpen} />}
    </div>
  );
}
