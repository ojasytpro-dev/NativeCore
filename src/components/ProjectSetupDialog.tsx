import { useEffect, useRef, useState, type FormEvent } from 'react';
import { X } from 'lucide-react';
import { displayProjectPath } from '../lib/project-path';
import { chooseProjectParent, cloneProjectRepository, createExpoProject, isTauriRuntime, type ProjectPackageManager } from '../lib/tauri-bridge';

export const templates = [
  { id: 'default', name: 'Expo Starter', description: 'A ready-to-run app with file-based routing.', tags: ['Expo Router', 'TypeScript'] },
  { id: 'blank-typescript', name: 'Blank TypeScript', description: 'A minimal app with one screen and room to grow.', tags: ['Expo', 'TypeScript'] },
  { id: 'tabs', name: 'Tabs', description: 'A multi-screen app with bottom tab navigation.', tags: ['Expo Router', 'TypeScript'] },
  { id: 'nativewind', name: 'Expo + Tailwind CSS', description: 'Expo Router and TypeScript with NativeWind and Tailwind CSS already configured.', tags: ['Expo Router', 'TypeScript', 'NativeWind v4'] },
] as const;

export type Template = (typeof templates)[number]['id'];
export type ProjectSetup = { type: 'create'; template: Template } | { type: 'clone' };

const runners = { npm: 'npx --yes', pnpm: 'pnpm dlx', bun: 'bun x' } as const;

export function ProjectSetupDialog({ setup, onClose, onOpen, onBusyChange }: {
  setup: ProjectSetup;
  onClose?: () => void;
  onOpen: (path: string) => void;
  onBusyChange?: (busy: boolean) => void;
}) {
  const create = setup.type === 'create';
  const [name, setName] = useState<string | null>(null);
  const [parent, setParent] = useState('');
  const [repository, setRepository] = useState('');
  const template = create ? setup.template : 'default';
  const [manager, setManager] = useState<ProjectPackageManager>('npm');
  const [busy, setBusy] = useState(false);
  const [choosing, setChoosing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [logs, setLogs] = useState<string[]>([]);
  const output = useRef<HTMLPreElement>(null);
  const dialog = useRef<HTMLDialogElement>(null);
  const inferredName = repository.trim().replace(/\/+$/, '').split(/[/:]/).pop()?.replace(/\.git$/i, '') ?? '';
  const projectName = name ?? (create ? '' : inferredName);
  const locked = busy || choosing;
  const desktop = isTauriRuntime();
  const validName = /^[a-z][a-z0-9-]*$/.test(projectName.trim());
  const starter = template === 'nativewind' ? 'default' : template;
  const preview = [runners[manager], 'create-expo-app@latest', validName ? projectName.trim() : 'my-app', '--template', starter, '--yes', '--no-install'].join(' ');

  useEffect(() => {
    const element = dialog.current;
    if (element && !element.open) element.showModal();
  }, []);

  useEffect(() => {
    if (output.current) output.current.scrollTop = output.current.scrollHeight;
  }, [logs]);

  const browse = async () => {
    setChoosing(true);
    setError(null);
    try {
      const selected = await chooseProjectParent();
      if (selected) setParent(displayProjectPath(selected));
    } catch (reason) {
      setError(String(reason));
    } finally {
      setChoosing(false);
    }
  };

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (locked || !desktop || (create && !validName)) return;
    setBusy(true);
    onBusyChange?.(true);
    setError(null);
    setLogs([]);
    const folder = displayProjectPath(parent.trim());
    try {
      const path = create
        ? await createExpoProject(folder, projectName.trim(), template, manager, (line) => {
          setLogs((current) => [...current.slice(-149), line]);
        })
        : await cloneProjectRepository(folder, projectName.trim(), repository.trim());
      dialog.current?.close();
      onOpen(displayProjectPath(path));
    } catch (reason) {
      setError(String(reason));
    } finally {
      setBusy(false);
      onBusyChange?.(false);
    }
  };

  const form = (
      <form className="launcher-setup" onSubmit={submit}>
        <header>
          <h2 id="launcher-task-title">{create ? 'Create project' : 'Clone repository'}</h2>
          {!create && <button type="button" className="icon-button" aria-label="Close project setup" disabled={locked}
            onClick={() => dialog.current?.close()}><X size={16} /></button>}
        </header>
        {!create && <label>Repository URL
          <input autoFocus required value={repository} placeholder="https://github.com/owner/repository.git" disabled={locked}
            onChange={(event) => setRepository(event.target.value)} />
        </label>}
        <label>{create ? 'Project name' : 'Folder name'}
          <input required value={projectName} placeholder="my-app" disabled={locked}
            pattern={create ? '[a-z][a-z0-9\x2D]*' : undefined} title={create ? 'Use lowercase letters, numbers, and hyphens. Start with a letter.' : undefined}
            onChange={(event) => setName(event.target.value)} />
        </label>
        <div className="launcher-location">
          <label htmlFor="launcher-parent-folder">Location</label>
          <div className="launcher-folder-field">
            <input id="launcher-parent-folder" required value={parent} placeholder="Choose a folder" disabled={locked}
              onChange={(event) => setParent(event.target.value)} />
            <button type="button" className="toolbar-button" disabled={locked || !desktop} onClick={() => void browse()}>Browse…</button>
          </div>
        </div>
        {create && <>
          <label>Package manager
            <select value={manager} disabled={locked} onChange={(event) => setManager(event.target.value as ProjectPackageManager)}>
              {Object.keys(runners).map((option) => <option key={option}>{option}</option>)}
            </select>
          </label>
          <div className="launcher-command">
            <span>CLI preview</span>
            <code>{preview}<br />{manager} install</code>
          </div>
        </>}
        {busy && <p role="status">{create ? 'Creating the Expo app and installing dependencies…' : 'Cloning the repository…'}</p>}
        {logs.length > 0 && <pre className="launcher-setup-log" ref={output} aria-label="Project setup output" tabIndex={0}>{logs.join('\n')}</pre>}
        {error && <p role="alert" className="launcher-error">{error}</p>}
        <footer>
          {!create && <button type="button" className="toolbar-button" disabled={locked} onClick={() => dialog.current?.close()}>Cancel</button>}
          <button type="submit" className="toolbar-button launcher-submit" disabled={locked || !desktop}>{create ? 'Create & Open' : 'Clone'}</button>
        </footer>
      </form>
  );
  return create ? <section className="launcher-config" aria-labelledby="launcher-task-title">{form}</section> : (
    <dialog ref={dialog} className="launcher-dialog" aria-labelledby="launcher-task-title"
      onCancel={(event) => { if (locked) event.preventDefault(); }} onClose={onClose}>
      {form}
    </dialog>
  );
}
