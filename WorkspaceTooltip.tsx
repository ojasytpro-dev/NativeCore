import { useEffect, useRef, useState } from 'react';

export function WorkspaceTooltip() {
  const [tip, setTip] = useState<{ label: string; shortcut?: string; anchor: DOMRect } | null>(null);
  const bubble = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const workspace = bubble.current?.closest('.workspace-shell');
    if (!workspace) return;
    let timer = 0;
    let trigger: HTMLElement | null = null;
    const hide = () => {
      window.clearTimeout(timer);
      trigger = null;
      setTip(null);
    };
    const show = (event: Event) => {
      const target = event.target instanceof Element ? event.target.closest<HTMLElement>('[data-tooltip]') : null;
      if (!target || target === trigger) return;
      hide();
      trigger = target;
      timer = window.setTimeout(() => {
        if (target.isConnected && target.dataset.tooltip) {
          setTip({ label: target.dataset.tooltip, shortcut: target.dataset.shortcut, anchor: target.getBoundingClientRect() });
        }
      }, 170);
    };
    const leave = (event: Event) => {
      const next = (event as PointerEvent | FocusEvent).relatedTarget;
      if (trigger && !(next instanceof Node && trigger.contains(next))) hide();
    };
    workspace.addEventListener('pointerover', show);
    workspace.addEventListener('pointerout', leave);
    workspace.addEventListener('focusin', show);
    workspace.addEventListener('focusout', leave);
    workspace.addEventListener('pointerdown', hide);
    workspace.addEventListener('keydown', hide);
    workspace.addEventListener('scroll', hide, true);
    window.addEventListener('resize', hide);
    return () => {
      window.clearTimeout(timer);
      workspace.removeEventListener('pointerover', show);
      workspace.removeEventListener('pointerout', leave);
      workspace.removeEventListener('focusin', show);
      workspace.removeEventListener('focusout', leave);
      workspace.removeEventListener('pointerdown', hide);
      workspace.removeEventListener('keydown', hide);
      workspace.removeEventListener('scroll', hide, true);
      window.removeEventListener('resize', hide);
    };
  }, []);

  const above = tip && tip.anchor.bottom + 36 > window.innerHeight;
  const center = tip ? tip.anchor.left + tip.anchor.width / 2 : 0;
  return (
    <div
      ref={bubble}
      role="tooltip"
      hidden={!tip}
      className="workspace-tooltip"
      style={tip ? {
        left: Math.max(7, Math.min(center, window.innerWidth - 7)),
        top: above ? tip.anchor.top - 6 : tip.anchor.bottom + 6,
        translate: `${center < 125 ? '0' : center > window.innerWidth - 125 ? '-100%' : '-50%'} ${above ? '-100%' : '0'}`,
      } : undefined}
    >
      {tip?.label}
      {tip?.shortcut && <kbd>{tip.shortcut}</kbd>}
    </div>
  );
}
