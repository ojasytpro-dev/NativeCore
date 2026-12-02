import { useRef, type ReactNode } from 'react';

export function WorkspaceDropdown({ label, trigger, align = 'right', placement = 'below', children }: {
  label: string;
  trigger: ReactNode;
  align?: 'left' | 'right';
  placement?: 'above' | 'below';
  children: (close: () => void) => ReactNode;
}) {
  const details = useRef<HTMLDetailsElement>(null);
  const summary = useRef<HTMLElement>(null);
  const close = () => {
    if (details.current) details.current.open = false;
    summary.current?.focus();
  };
  return (
    <details
      ref={details}
      className="workspace-dropdown relative"
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) event.currentTarget.open = false;
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape' && details.current?.open) {
          event.stopPropagation();
          close();
        }
      }}
    >
      <summary ref={summary} aria-label={label} data-tooltip={label} className="toolbar-button flex cursor-pointer !px-1.5 focus-visible:outline-2 focus-visible:outline-accent">
        {trigger}
      </summary>
      <div data-placement={placement} className={`workspace-menu ${align === 'right' ? 'right-0' : 'left-0'}`}>
        {children(close)}
      </div>
    </details>
  );
}

export function ToolStripe<T extends string>({ label, tools, active, controls, onSelect, top, more, bottom }: {
  label: string;
  tools: readonly { id: T; label: string; icon: ReactNode; shortcut?: string }[];
  active: T | null;
  top?: ReactNode;
  more?: ReactNode;
  bottom?: ReactNode;
  controls: string;
  onSelect: (id: T) => void;
}) {
  return (
    <nav aria-label={label} className="tool-stripe">
      {top}
      {tools.map((tool) => (
        <button
          key={tool.id}
          type="button"
          data-tooltip={tool.label}
          data-shortcut={tool.shortcut}
          aria-keyshortcuts={tool.shortcut}
          aria-label={tool.label}
          aria-pressed={tool.id === active}
          aria-controls={controls}
          onClick={() => onSelect(tool.id)}
        >
          {tool.icon}
        </button>
      ))}
      {more}
      {bottom && <div className="tool-stripe-bottom">{bottom}</div>}
    </nav>
  );
}

export function ResizeHandle({ label, controls, side, size, min, max, snap, onResize }: {
  label: string;
  controls: string;
  side: 'left' | 'right' | 'bottom';
  size: number;
  min: number;
  max: number;
  snap: number;
  onResize: (size: number) => void;
}) {
  const drag = useRef<{ pointerId: number; start: number; size: number } | null>(null);
  const vertical = side !== 'bottom';
  const sign = side === 'left' ? 1 : -1;
  const applySize = (next: number) => onResize(Math.round(Math.max(min, Math.min(max, next))));

  return (
    <div
      className={`resize-handle ${vertical ? 'resize-vertical' : 'resize-horizontal'}`}
      role="separator"
      tabIndex={0}
      aria-label={label}
      aria-controls={controls}
      aria-orientation={vertical ? 'vertical' : 'horizontal'}
      aria-valuemin={min}
      aria-valuemax={max}
      aria-valuenow={size}
      onPointerDown={(event) => {
        if (!event.isPrimary || event.button !== 0) return;
        event.preventDefault();
        event.currentTarget.focus({ preventScroll: true });
        event.currentTarget.setPointerCapture(event.pointerId);
        drag.current = { pointerId: event.pointerId, start: vertical ? event.clientX : event.clientY, size };
        event.currentTarget.dataset.dragging = 'true';
      }}
      onPointerMove={(event) => {
        const session = drag.current;
        if (session?.pointerId !== event.pointerId) return;
        const position = vertical ? event.clientX : event.clientY;
        applySize(session.size + sign * (position - session.start));
      }}
      onPointerUp={(event) => {
        const session = drag.current;
        if (session?.pointerId !== event.pointerId) return;
        const point = (vertical ? event.clientX : event.clientY) - session.start;
        const next = session.size + sign * point;
        const nearest = [min, snap, max].find((candidate) => Math.abs(candidate - next) <= 10);
        applySize(nearest ?? next);
      }}
      onDoubleClick={() => applySize(snap)}
      onLostPointerCapture={(event) => {
        if (drag.current?.pointerId !== event.pointerId) return;
        drag.current = null;
        delete event.currentTarget.dataset.dragging;
      }}
      onKeyDown={(event) => {
        const negative = vertical ? 'ArrowLeft' : 'ArrowUp';
        const positive = vertical ? 'ArrowRight' : 'ArrowDown';
        if (![negative, positive, 'Home', 'End'].includes(event.key)) return;
        event.preventDefault();
        if (event.key === 'Home' || event.key === 'End') {
          applySize(event.key === 'Home' ? min : max);
        } else {
          applySize(size + sign * (event.key === positive ? 10 : -10));
        }
      }}
    />
  );
}
