import { useEffect, useRef, useState } from 'react';
import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import type { EditorTab } from '../types/ide';
import { displayProjectPath } from './project-path';

export type LspPosition = { line: number; character: number };
export type LspRange = { start: LspPosition; end: LspPosition };
export type LspDiagnostic = { range: LspRange; severity?: number; message: string; source?: string; code?: number | string };
type Rpc = { id?: number | string; method?: string; params?: unknown; result?: unknown; error?: { code: number; message: string } };
type EventPayload = { sessionId: string; message: Rpc };

export function fileUri(path: string) {
  const normalized = displayProjectPath(path).replace(/\\/g, '/');
  const encode = (value: string) => value.split('/').map(encodeURIComponent).join('/');
  if (normalized.startsWith('//')) return 'file://' + encode(normalized.slice(2));
  if (/^[a-z]:\//i.test(normalized)) return 'file:///' + normalized.slice(0, 2) + encode(normalized.slice(2));
  return 'file://' + encode(normalized.startsWith('/') ? normalized : '/' + normalized);
}

export function uriKey(uri: string) {
  try {
    const url = new URL(uri);
    const path = decodeURIComponent((url.host ? '//' + url.host : '') + url.pathname);
    return /^(?:\/[a-z]:\/|\/\/)/i.test(path) ? path.toLowerCase() : path;
  } catch { return uri; }
}

export function projectDocumentUri(root: string, path: string) {
  return fileUri(root.replace(/[/\\]$/, '') + '/' + path);
}

export function relativeDocumentPath(root: string, uri: string) {
  const rootKey = uriKey(fileUri(root)).replace(/\/$/, '') + '/';
  if (!uri.startsWith('file:') || !uriKey(uri).startsWith(rootKey)) return null;
  const url = new URL(uri);
  return decodeURIComponent((url.host ? '//' + url.host : '') + url.pathname).slice(rootKey.length);
}

function documentLanguage(path: string) {
  return /\.(tsx)$/i.test(path) ? 'typescriptreact'
    : /\.(jsx)$/i.test(path) ? 'javascriptreact'
    : /\.ts$/i.test(path) ? 'typescript'
    : /\.js$/i.test(path) ? 'javascript'
    : null;
}

export class TsLspClient {
  readonly id = crypto.randomUUID();
  readonly rootUri: string;
  readonly diagnostics = new Map<string, LspDiagnostic[]>();
  capabilities: { completionProvider?: { triggerCharacters?: string[] }; textDocumentSync?: number | { save?: boolean | { includeText?: boolean } } } = {};
  private sequence = 0;
  private outbound = Promise.resolve();
  private disposed = false;
  private unsubscribers: UnlistenFn[] = [];
  private pending = new Map<number, { resolve: (value: unknown) => void; reject: (error: Error) => void }>();
  private open = new Map<string, { uri: string; version: number; text: string }>();
  private diagnosticListeners = new Set<(key: string) => void>();

  constructor(readonly root: string, private onExit: () => void) {
    this.rootUri = fileUri(root);
  }

  async start() {
    this.unsubscribers.push(await listen<EventPayload>('lsp:message', ({ payload }) => {
      if (payload.sessionId === this.id && !this.disposed) this.receive(payload.message);
    }));
    this.unsubscribers.push(await listen<{ sessionId: string }>('lsp:exit', ({ payload }) => {
      if (payload.sessionId === this.id && !this.disposed) this.onExit();
    }));
    if (this.disposed) return;
    await invoke('start_ts_lsp', { rootPath: this.root, sessionId: this.id });
    if (this.disposed) return;
    const response = await this.request<{ capabilities: TsLspClient['capabilities'] }>('initialize', {
      processId: null,
      clientInfo: { name: 'NativeCore' },
      rootUri: this.rootUri,
      workspaceFolders: [{ uri: this.rootUri, name: this.root.split(/[/\\]/).pop() || 'Project' }],
      initializationOptions: {
        preferences: { includeCompletionsForModuleExports: true, includeCompletionsWithInsertText: true },
      },
      capabilities: {
        general: { positionEncodings: ['utf-16'] },
        workspace: { workspaceFolders: true, configuration: true },
        textDocument: {
          synchronization: { didSave: true },
          completion: { completionItem: { snippetSupport: true, documentationFormat: ['markdown', 'plaintext'],
            resolveSupport: { properties: ['documentation', 'detail', 'additionalTextEdits'] } } },
          hover: { contentFormat: ['markdown', 'plaintext'] },
          definition: { linkSupport: true },
          publishDiagnostics: { versionSupport: true },
        },
      },
    }, undefined, 12_000);
    this.capabilities = response.capabilities;
    await this.send({ method: 'initialized', params: {} });
  }

  private send(message: Rpc) {
    const sent = this.outbound.then(() => {
      if (this.disposed) throw new Error('TypeScript language server stopped.');
      return invoke<void>('send_lsp_message', { sessionId: this.id, message: { jsonrpc: '2.0', ...message } });
    });
    this.outbound = sent.catch(() => {});
    return sent;
  }

  private notify(method: string, params: unknown) {
    void this.send({ method, params }).catch(() => {});
  }

  async request<T>(method: string, params: unknown, signal?: AbortSignal, milliseconds = 5000): Promise<T> {
    if (signal?.aborted || this.disposed) throw new Error('TypeScript request cancelled.');
    const id = ++this.sequence;
    const cancel = () => {
      const pending = this.pending.get(id);
      if (!pending) return;
      pending.reject(new Error('TypeScript request cancelled or timed out.'));
      this.notify('$/cancelRequest', { id });
    };
    const timer = window.setTimeout(cancel, milliseconds);
    signal?.addEventListener('abort', cancel, { once: true });
    try {
      return await new Promise<T>((resolve, reject) => {
        this.pending.set(id, { resolve: (value) => resolve(value as T), reject });
        void this.send({ id, method, params }).catch(reject);
      });
    } finally {
      this.pending.delete(id);
      window.clearTimeout(timer);
      signal?.removeEventListener('abort', cancel);
    }
  }

  private receive(message: Rpc) {
    if (message.method === 'textDocument/publishDiagnostics') {
      const { uri, diagnostics, version } = message.params as { uri: string; diagnostics: LspDiagnostic[]; version?: number };
      const key = uriKey(uri);
      const doc = this.open.get(key);
      if (!doc || (version !== undefined && version < doc.version)) return;
      this.diagnostics.set(key, diagnostics);
      for (const listener of this.diagnosticListeners) listener(key);
    } else if (message.method && message.id !== undefined) {
      const supported = ['workspace/configuration', 'workspace/workspaceFolders', 'window/workDoneProgress/create', 'client/registerCapability'];
      const result = message.method === 'workspace/configuration'
        ? (message.params as { items?: unknown[] })?.items?.map(() => null) ?? []
        : message.method === 'workspace/workspaceFolders' ? [{ uri: this.rootUri, name: 'Project' }] : null;
      void this.send(supported.includes(message.method) ? { id: message.id, result }
        : { id: message.id, error: { code: -32601, message: 'Unsupported client request.' } }).catch(() => {});
    } else if (typeof message.id === 'number') {
      const pending = this.pending.get(message.id);
      if (message.error) pending?.reject(new Error(message.error.message));
      else pending?.resolve(message.result);
    }
  }

  syncDocument(path: string, text: string) {
    const languageId = documentLanguage(path);
    if (!languageId) return null;
    const uri = projectDocumentUri(this.root, path);
    const key = uriKey(uri);
    const doc = this.open.get(key);
    if (!doc) {
      this.open.set(key, { uri, version: 1, text });
      this.notify('textDocument/didOpen', { textDocument: { uri, languageId, version: 1, text } });
    } else if (doc.text !== text) {
      doc.text = text;
      this.notify('textDocument/didChange', { textDocument: { uri, version: ++doc.version }, contentChanges: [{ text }] });
    }
    return uri;
  }

  syncTabs(tabs: EditorTab[]) {
    const keys = new Set(tabs.filter((tab) => documentLanguage(tab.path)).map((tab) => uriKey(projectDocumentUri(this.root, tab.path))));
    for (const [key, { uri }] of this.open) {
      if (keys.has(key)) continue;
      this.open.delete(key);
      this.diagnostics.delete(key);
      this.notify('textDocument/didClose', { textDocument: { uri } });
      for (const listener of this.diagnosticListeners) listener(key);
    }
    for (const tab of tabs) this.syncDocument(tab.path, tab.content);
  }

  saved(path: string, written: string, currentText: string) {
    if (!documentLanguage(path)) return;
    const uri = projectDocumentUri(this.root, path);
    if (!this.open.has(uriKey(uri))) return;
    this.syncDocument(path, currentText);
    const sync = this.capabilities.textDocumentSync;
    const includeText = typeof sync === 'object' && typeof sync.save === 'object' && sync.save.includeText;
    this.notify('textDocument/didSave', { textDocument: { uri }, ...(includeText ? { text: written } : {}) });
  }

  onDiagnostics(listener: (key: string) => void) {
    this.diagnosticListeners.add(listener);
    return () => { this.diagnosticListeners.delete(listener); };
  }

  async stop() {
    this.disposed = true;
    this.unsubscribers.splice(0).forEach((unsubscribe) => unsubscribe());
    for (const pending of this.pending.values()) pending.reject(new Error('TypeScript server stopped.'));
    this.pending.clear();
    await invoke('stop_ts_lsp', { sessionId: this.id }).catch(() => {});
  }
}

export function useTsLsp(root: string | null, tabs: EditorTab[]) {
  const [client, setClient] = useState<TsLspClient | null>(null);
  const lifecycle = useRef(Promise.resolve());
  const active = useRef<TsLspClient | null>(null);
  useEffect(() => {
    if (!root) return;
    let disposed = false;
    const server = new TsLspClient(root, () => {
      if (!disposed) setClient((current) => current === server ? null : current);
      void server.stop();
    });
    active.current = server;
    const started = lifecycle.current.then(async () => {
      if (disposed) return;
      try {
        await server.start();
        if (!disposed) setClient(server);
      } catch {
        await server.stop();
      }
    });
    return () => {
      disposed = true;
      active.current = null;
      setClient((current) => current === server ? null : current);
      void server.stop();
      lifecycle.current = started.then(() => server.stop());
    };
  }, [root]);
  const ready = client === active.current && client?.root === root ? client : null;
  useEffect(() => { ready?.syncTabs(tabs); }, [ready, tabs]);
  return ready;
}
