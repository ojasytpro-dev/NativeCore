import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useTerminal } from '../lib/use-terminal';
import { NetworkDock, PerformanceDock } from './ReactNativeTools';
import type { PreviewMetrics } from './ReactNativePreview';
import {
  ChevronDown,
  ChevronUp,
  ArrowDownToLine,
  RotateCw,
  Search,
  Square,
  Terminal as TerminalIcon,
  Trash2,
  WrapText,
} from 'lucide-react';
import type {
  BottomConsoleTab,
  LogEntry,
  LogLevel,
  MetroLine,
} from '../types/ide';

interface BottomConsoleIslandProps {
  activeTab: BottomConsoleTab;
  isCollapsed: boolean;
  height: number;
  projectPath: string;
  terminalFontSize: number;
  accent: string;
  theme: 'dark' | 'oled' | 'light';
  terminalShell: 'powershell' | 'cmd';
  metroLines: MetroLine[];
  onOpenLogLocation: (path: string, line: number, column: number) => void;
  logcatEntries: LogEntry[];
  onSelectTab: (tab: BottomConsoleTab) => void;
  onToggleCollapse: () => void;
  onClearMetro: () => void;
  onClearLogcat: () => void;
  onRerun: () => void;
  onStop: () => void;
  onReload: () => void;
  isMetroRunning: boolean;
  metrics: PreviewMetrics;
  demo: boolean;
}

export const BottomConsoleIsland: React.FC<BottomConsoleIslandProps> = ({
  activeTab,
  isCollapsed,
  height,
  projectPath,
  terminalFontSize,
  accent,
  theme,
  terminalShell,
  metroLines,
  onOpenLogLocation,
  logcatEntries,
  onSelectTab,
  onToggleCollapse,
  onClearMetro,
  onClearLogcat,
  onRerun,
  onStop,
  onReload,
  isMetroRunning,
  metrics,
  demo,
}) => {
  const [logFilter, setLogFilter] = useState<'all' | LogLevel>('all');
  const [logSearch, setLogSearch] = useState('');
  const [metroSearch, setMetroSearch] = useState('');
  const [autoScroll, setAutoScroll] = useState(true);
  const renderLogMessage = (message: string) => {
    const location = /((?:[a-z]:)?[\w@./\\-]+\.[cm]?[jt]sx?):(\d+)(?::(\d+))?/i.exec(message);
    if (!location) return message;
    return <>{message.slice(0, location.index)}<button type="button" className="log-location"
      onClick={() => onOpenLogLocation(location[1], Number(location[2]), Number(location[3] ?? 1))}>{location[0]}</button>{message.slice(location.index + location[0].length)}</>;
  };
  const [wrapOutput, setWrapOutput] = useState(false);
  const outputRef = useRef<HTMLDivElement>(null);
  const followOutput = useRef(true);
  const terminalContainerRef = useRef<HTMLDivElement | null>(null);
  const isTerminal = activeTab === 'terminal';
  const terminal = useTerminal(terminalContainerRef, demo ? '' : projectPath, isTerminal && !isCollapsed, terminalFontSize, terminalShell, accent, theme);

  const filteredLogs = useMemo(() => {
    return logcatEntries.filter((entry) => {
      if (logFilter === 'js' && entry.tag !== 'ReactNativeJS') return false;
      if (logFilter !== 'all' && logFilter !== 'js' && entry.level !== logFilter) return false;
      if (logSearch.trim()) {
        const q = logSearch.toLowerCase();
        return (
          entry.tag.toLowerCase().includes(q) ||
          entry.message.toLowerCase().includes(q)
        );
      }
      return true;
    });
  }, [logcatEntries, logFilter, logSearch]);

  const scrollToEnd = () => {
    if (activeTab === 'terminal') {
      terminal.scrollToEnd();
    } else {
      followOutput.current = true;
      const output = outputRef.current;
      if (output) output.scrollTop = output.scrollHeight;
    }
  };

  useEffect(() => {
    const output = outputRef.current;
    if (output && autoScroll && followOutput.current && !isCollapsed) output.scrollTop = output.scrollHeight;
  }, [activeTab, autoScroll, filteredLogs, isCollapsed, metroLines, metroSearch]);

  const trackScroll = (event: React.UIEvent<HTMLDivElement>) => {
    const output = event.currentTarget;
    followOutput.current = output.scrollHeight - output.scrollTop - output.clientHeight < 4;
  };

  const tabs: { id: BottomConsoleTab; label: string }[] = [
    { id: 'metro', label: 'Metro Bundler' },
    { id: 'logcat', label: 'Android Logcat' },
    { id: 'network', label: 'Network' },
    { id: 'performance', label: 'Performance' },
    { id: 'terminal', label: 'Terminal' },
  ];

  const logPills: { id: 'all' | LogLevel; label: string; color: string }[] = [
    { id: 'all', label: 'All', color: 'text-ink' },
    { id: 'info', label: 'Info', color: 'text-accent' },
    { id: 'warn', label: 'Warn', color: 'text-warning' },
    { id: 'error', label: 'Error', color: 'text-danger' },
    { id: 'js', label: 'ReactNativeJS', color: 'text-positive' },
  ];
  const outputClass = `console-output font-mono-ligatures h-full overflow-auto px-2.5 py-1.5 select-text ${wrapOutput ? 'whitespace-pre-wrap [overflow-wrap:anywhere]' : 'whitespace-pre'}`;
  const isLogTab = activeTab === 'metro' || activeTab === 'logcat';

  return (
    <section
      id="workspace-console"
      style={{ height: isCollapsed ? 34 : height }}
      aria-label="RN DevTools"
      className="workspace-island tool-window flex shrink-0 flex-col overflow-hidden"
    >
      {/* Console Tab Bar */}
      <div className="island-header flex h-[36px] shrink-0 items-center justify-between gap-1 overflow-x-auto border-b border-raised bg-island px-1.5">
        <div className="flex items-center gap-1 h-full">
          {tabs.map((tab) => {
            const isActive = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={() => {
                  onSelectTab(tab.id);
                  if (isCollapsed || isActive) onToggleCollapse();
                }}
                aria-current={isActive ? 'true' : undefined}
                aria-expanded={isActive && !isCollapsed}
                className={`island-tab relative flex h-full shrink-0 cursor-pointer items-center gap-1.5 whitespace-nowrap rounded-t-[6px] px-2.5 text-xs font-medium ${
                  isActive
                    ? 'bg-tab-active text-ink'
                    : 'text-muted hover:text-ink'
                }`}
              >
                {tab.id === 'terminal' && <TerminalIcon className="w-3.5 h-3.5" />}
                <span>{tab.label}</span>
                {isActive && (
                  <span className="absolute inset-x-1.5 bottom-0 h-[2.5px] rounded-full bg-accent" />
                )}
              </button>
            );
          })}
        </div>

        {/* Right Toolbar */}
        <div className="flex items-center gap-2">
          {!isCollapsed && activeTab === 'metro' && <input className="h-6 w-32 rounded border border-stroke bg-editor px-2 text-xs"
            aria-label="Search Metro logs" placeholder="Search Metro logs" value={metroSearch} onChange={(event) => setMetroSearch(event.target.value)} />}
          {!isCollapsed && activeTab === 'logcat' && (
            <div className="flex items-center gap-1.5">
              <div className="flex items-center gap-1 bg-workspace p-0.5 rounded-lg border border-stroke">
                {logPills.map((pill) => (
                  <button
                    key={pill.id}
                    type="button"
                    onClick={() => setLogFilter(pill.id)}
                    aria-pressed={logFilter === pill.id}
                    className={`px-2 py-0.5 rounded-md text-[11px] font-medium transition-colors cursor-pointer ${
                      logFilter === pill.id
                        ? `bg-selection ${pill.color}`
                        : 'text-muted hover:text-ink'
                    }`}
                  >
                    {pill.label}
                  </button>
                ))}
              </div>

              <div className="relative flex items-center">
                <Search className="w-3 h-3 text-muted absolute left-2 pointer-events-none" />
                <input
                  type="text"
                  value={logSearch}
                  onChange={(e) => setLogSearch(e.target.value)}
                  placeholder="Filter tag or message..."
                  aria-label="Search Logcat"
                  className="h-[22px] w-32 rounded border border-[#3c3f45] bg-workspace pr-2 pl-6 text-[11.5px] text-ink placeholder:text-muted"
                />
              </div>
            </div>
          )}

          <button
            type="button"
            onClick={onToggleCollapse}
            title={isCollapsed ? 'Expand Console' : 'Collapse Console'}
            className="p-1 rounded-md text-muted hover:bg-stroke hover:text-ink transition-colors cursor-pointer"
          >
            {isCollapsed ? (
              <ChevronUp className="w-3.5 h-3.5" />
            ) : (
              <ChevronDown className="w-3.5 h-3.5" />
            )}
          </button>
        </div>
      </div>

      {/* Console Body */}
      <div className={`min-h-0 flex-1 overflow-hidden ${isCollapsed ? 'hidden' : 'flex'}`}>
        <div role="toolbar" aria-label="Console actions" className="flex w-[30px] shrink-0 flex-col items-center gap-0.5 overflow-y-auto border-r border-raised py-1 text-icon [scrollbar-width:none]">
          <button type="button" aria-label={isTerminal ? 'Restart Terminal' : 'Rerun Metro'} data-tooltip={isTerminal ? 'Restart Terminal' : 'Rerun Metro'}
            disabled={isTerminal && !terminal.canRestart} onClick={isTerminal ? terminal.restart : onRerun} className="icon-button !size-[24px] text-positive"><RotateCw className="size-[14px]" /></button>
          <button type="button" aria-label={isTerminal ? 'Stop Terminal' : 'Stop Metro and child processes'} data-tooltip={isTerminal ? 'Stop Terminal' : 'Stop Metro and child processes'}
            disabled={isTerminal ? !terminal.canStop : !isMetroRunning} onClick={isTerminal ? terminal.stop : onStop} className="icon-button !size-[24px] text-danger"><Square className="size-[12px] fill-current" /></button>
          <button type="button" aria-label={isTerminal ? 'Clear Terminal' : 'Clear console'} data-tooltip={isTerminal ? 'Clear Terminal' : 'Clear console'}
            className="icon-button !size-[24px]" disabled={isTerminal ? !terminal.canClear : !isLogTab}
            onClick={activeTab === 'metro' ? onClearMetro : activeTab === 'logcat' ? onClearLogcat : terminal.clear}>
            <Trash2 className="size-[14px]" />
          </button>
          <button type="button" aria-label="Soft wrap logs" data-tooltip="Soft wrap logs" aria-pressed={wrapOutput} disabled={!isLogTab}
            onClick={() => setWrapOutput((value) => !value)} className={`icon-button !size-[24px] ${wrapOutput ? 'bg-selection text-ink' : ''}`}><WrapText className="size-[14px]" /></button>
          <button type="button" aria-label={isLogTab ? 'Follow new logs' : 'Scroll to end'} data-tooltip={isLogTab ? 'Follow new logs' : 'Scroll to end'} aria-pressed={isLogTab ? autoScroll : undefined} disabled={!isLogTab && activeTab !== 'terminal'} onClick={() => { if (!isLogTab || !autoScroll) scrollToEnd(); if (isLogTab) setAutoScroll(!autoScroll); }} className="icon-button !size-[24px]"><ArrowDownToLine className="size-[14px]" /></button>
        </div>
        <div className="min-h-0 min-w-0 flex-1 bg-console">
        <div className={`h-full ${activeTab === 'network' ? '' : 'hidden'}`}><NetworkDock demo={demo} /></div>
        <div className={`h-full ${activeTab === 'performance' ? '' : 'hidden'}`}><PerformanceDock metrics={metrics} /></div>
        {activeTab === 'metro' && (
          <div key="metro" ref={outputRef} onScroll={trackScroll} className={outputClass}>
            {metroLines.filter((line) => line.text.toLowerCase().includes(metroSearch.trim().toLowerCase())).map((line) => (
              <div key={line.id} className="flex items-start gap-2.5">
                <span className="shrink-0 text-muted">{line.timestamp}</span>
                <span
                  className={
                    line.text.startsWith('METRO')
                      ? 'font-semibold text-[#7ca7ed]'
                      : line.type === 'bundle'
                      ? 'text-positive'
                      : line.type === 'warn'
                      ? 'text-warning'
                      : line.type === 'error'
                      ? 'text-danger'
                      : 'text-secondary'
                  }
                >
                  {renderLogMessage(line.text)}
                </span>
              </div>
            ))}
            {isMetroRunning && (
              <button type="button" onClick={onReload} className="mt-1 inline-flex cursor-pointer items-center gap-1.5 rounded text-muted">
                <span>Press</span>
                <kbd className="font-mono-ligatures rounded bg-raised px-1.5 py-0.5 text-[11px] leading-none text-ink">r</kbd>
                <span>to reload</span>
              </button>
            )}
          </div>
        )}

        {activeTab === 'logcat' && (
          <div key="logcat" ref={outputRef} onScroll={trackScroll} className={outputClass}>
            {filteredLogs.length === 0 && <p className="text-muted">No matching log entries.</p>}
            {filteredLogs.map((entry) => (
              <div
                key={entry.id}
                className="flex items-baseline gap-2.5 px-2 py-0.5 rounded hover:bg-stroke/50"
              >
                <span className="shrink-0 text-muted">
                  {entry.timestamp}
                </span>
                <span
                  className={`w-10 shrink-0 text-center rounded px-1 py-0.2 text-[10px] font-semibold uppercase ${
                    entry.level === 'error'
                      ? 'bg-danger/15 text-danger'
                      : entry.level === 'warn'
                      ? 'bg-warning/15 text-warning'
                      : entry.level === 'js'
                      ? 'bg-positive/15 text-positive'
                      : 'bg-accent/15 text-accent'
                  }`}
                >
                  {entry.level}
                </span>
                <span className="shrink-0 w-28 truncate text-accent">
                  {entry.tag}
                </span>
                <span className="text-ink">{renderLogMessage(entry.message)}</span>
              </div>
            ))}
          </div>
        )}

        <div className={`h-full min-w-0 flex-col ${isTerminal ? 'flex' : 'hidden'}`}>
          {terminal.message && <div role="status" className="shrink-0 border-b border-stroke px-2 py-1 text-xs text-secondary">{terminal.message}</div>}
          <div ref={terminalContainerRef} className="terminal-host min-h-0 min-w-0 flex-1 overflow-hidden bg-console" />
        </div>
        </div>
      </div>
    </section>
  );
};
