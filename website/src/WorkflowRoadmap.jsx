import { useEffect, useRef, useState } from 'react';
import { Check, Copy } from 'lucide-react';
import './workflow-roadmap.css';

const WORKFLOW_STEPS = [
  {
    num: '01',
    title: 'Install NativeCore',
    body: (
      <>
        Run <code>NativeCore-Setup-3.0.8-win64.exe</code>, then check Node.js and the Android SDK in the Launchpad.
      </>
    ),
    cmd: '> NativeCore-Setup-3.0.8-win64.exe',
    beamDelay: '0s',
  },
  {
    num: '02',
    title: 'Open a React Native project',
    body: (
      <>
        Open the folder containing your Expo or Bare React Native project’s <code>package.json</code>.
      </>
    ),
    cmd: '> nativecore ./my-expo-app',
    beamDelay: '0.8s',
  },
  {
    num: '03',
    title: 'Launch Docked AVD & Metro',
    body: (
      <>
        Select a device and run <code>React Native: Android</code>. Watch Metro output and open the device beside the editor.
      </>
    ),
    cmd: '> Metro :8081 · Connected',
    beamDelay: '1.6s',
    isFinal: true,
  },
];

const CHANGELOG_ITEMS = [
  'Adaptive IntelliSense ranks completions using the suggestions you accept in each project.',
  'The Windows installer bundles Node.js and npm, with optional command-line and Explorer shortcuts.',
  'Choose NativeCore Dark, Vesper, or One Dark for the workspace and TSX editor.',
  'NativeCore verifies the SHA-256 checksum of each update before staging it for the next restart.',
];

const PLATFORMS = [
  {
    name: 'Windows 10 / 11 (x64)',
    status: 'Available Now (v3.0.8)',
    tone: 'cobalt',
  },
  {
    name: 'Linux',
    status: 'No v3.0.8 installer',
    tone: 'neutral',
  },
  {
    name: 'macOS',
    status: 'No v3.0.8 installer',
    tone: 'neutral',
  },
];

function CopySnippet({ text, isStatus }) {
  const [state, setState] = useState('idle');
  const timer = useRef(0);
  useEffect(() => () => clearTimeout(timer.current), []);
  async function copy() {
    clearTimeout(timer.current);
    try {
      await navigator.clipboard.writeText(text.replace(/^> /, ''));
      setState('copied');
    } catch {
      setState('failed');
    }
    timer.current = setTimeout(() => setState('idle'), 2200);
  }
  const label = isStatus ? 'Copy status' : 'Copy command';
  return (
    <button type="button" onClick={copy} className={'pipeline-cmd' + (state === 'copied' ? ' is-copied' : '')} aria-label={label + ': ' + text}>
      <code>{text}</code>
      <span className="copy-icon-morph" aria-hidden="true">
        <Copy size={13} className="icon-copy" />
        <Check size={13} className="icon-check" />
      </span>
      <span className="sr-only" role="status">{state === 'copied' ? 'Copied' : state === 'failed' ? 'Unable to copy' : ''}</span>
      {state === 'failed' && <span className="snippet-error" aria-hidden="true">Unable to copy</span>}
    </button>
  );
}

export function WorkflowStrip() {
  return (
    <section
      className="workflow-section"
      id="workflow"
      aria-labelledby="workflow-title"
    >
      <header className="workflow-header" data-reveal>
        <h2 id="workflow-title">From install to running app.</h2>
      </header>

      <div className="pipeline-grid">
        {WORKFLOW_STEPS.map((item) => (
          <article
            key={item.num}
            className="pipeline-step"
            data-reveal data-spotlight
            style={{ '--beam-delay': item.beamDelay }}
          >
            <span className="cursor-spotlight" aria-hidden="true" />
            <div className="pipeline-node-row" aria-hidden="true">
              <span className="pipeline-node">{item.num}</span>
              <span className="pipeline-track">
                <span className="pipeline-beam" />
              </span>
              {item.isFinal && <span className="pipeline-terminal-dot" />}
            </div>

            <h3>{item.title}</h3>
            <p>{item.body}</p>

            <CopySnippet text={item.cmd} isStatus={item.isFinal} />
          </article>
        ))}
      </div>
    </section>
  );
}

export function ReleaseRoadmap() {
  return (
    <section
      className="roadmap-section"
      id="roadmap"
      aria-labelledby="roadmap-title"
    >
      <div className="roadmap-grid">
        <div className="roadmap-col roadmap-col-notes" data-reveal data-spotlight>
          <span className="cursor-spotlight" aria-hidden="true" />
          <span className="section-mono-eyebrow">RELEASE NOTES · WINDOWS</span>
          <h2 id="roadmap-title">What’s new in v3.0.4</h2>
          <ul className="roadmap-changelog">
            {CHANGELOG_ITEMS.map((entry) => (
              <li key={entry}>{entry}</li>
            ))}
          </ul>
          <p className="release-followup">
            <strong>v3.0.5</strong> adds Floating Islands across all three themes,
            dedicated TSX and JSX icons, and restored project avatars.
          </p>
        </div>

        <div className="roadmap-col roadmap-col-platforms" data-reveal data-spotlight>
          <span className="cursor-spotlight" aria-hidden="true" />
          <span className="section-mono-eyebrow">TARGET MATRIX</span>
          <h3>Platform Availability</h3>
          <dl className="platform-ledger" aria-label="Platform availability matrix">
            {PLATFORMS.map((platform) => (
              <div key={platform.name} className="platform-row">
                <dt>{platform.name}</dt>
                <dd>
                  <span
                    className={
                      'platform-badge ' +
                      (platform.tone === 'cobalt' ? 'platform-badge-cobalt' : 'platform-badge-neutral')
                    }
                  >
                    {platform.status}
                  </span>
                </dd>
              </div>
            ))}
          </dl>
        </div>
      </div>
    </section>
  );
}
