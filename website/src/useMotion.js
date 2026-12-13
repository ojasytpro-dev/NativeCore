import { useEffect, useLayoutEffect, useState } from 'react';
import { gsap } from 'gsap';
import { ScrollTrigger } from 'gsap/ScrollTrigger';
import { useGSAP } from '@gsap/react';
import Lenis from 'lenis';
import 'lenis/dist/lenis.css';

gsap.registerPlugin(useGSAP, ScrollTrigger);

export function usePageMotion() {
  useGSAP(() => {
    const media = gsap.matchMedia();
    media.add('(prefers-reduced-motion: no-preference)', () => {
      const lenis = new Lenis({ anchors: true });
      const tick = seconds => lenis.raf(seconds * 1000);
      lenis.on('scroll', ScrollTrigger.update);
      gsap.ticker.add(tick);

      // Animate the figure separately so the scrub owns the bezel transform.
      gsap.timeline().from(['#hero-title', '.hero-aside', '.hero-showcase'], {
        opacity: 0, y: 22, stagger: 0.11, duration: 1, ease: 'power4.out',
        clearProps: 'opacity,transform',
      });
      gsap.timeline({
        defaults: { ease: 'none' },
        scrollTrigger: {
          trigger: '.hero', start: 0, end: 'clamp(bottom top)', scrub: 0.6,
        },
      })
        .fromTo('.showcase-bezel', { rotationX: 3, scale: 0.975 },
          { rotationX: 0, scale: 1, duration: 0.4 }, 0)
        .to('.showcase-glow', { yPercent: 8, opacity: 0, duration: 1 }, 0);

      for (const section of document.querySelectorAll('main section')) {
        const cards = section.querySelectorAll('[data-reveal]');
        if (!cards.length) continue;
        gsap.from(cards, {
          y: 22, opacity: 0, duration: 0.85, ease: 'expo.out', stagger: 0.08,
          clearProps: 'opacity,transform',
          scrollTrigger: { trigger: section, start: 'top 90%', once: true },
        });
      }

      return () => {
        gsap.ticker.remove(tick);
        lenis.destroy();
      };
    });
    return () => media.revert();
  });
}

export function useHeaderScrollSpy(sectionIds) {
  const [scrolled, setScrolled] = useState(false);
  const [activeId, setActiveId] = useState(null);

  useEffect(() => {
    let ticket = 0;

    function update() {
      ticket = 0;
      const y = window.scrollY;
      setScrolled(y > 20);

      const elements = sectionIds
        .map(id => document.getElementById(id))
        .filter(Boolean);

      if (!elements.length) {
        setActiveId(null);
        return;
      }

      const nearBottom =
        window.innerHeight + y >= document.documentElement.scrollHeight - 16;
      if (nearBottom) {
        setActiveId(elements[elements.length - 1].id);
        return;
      }

      const probe = y + 168;
      let current = null;
      for (const el of elements) {
        const top = el.getBoundingClientRect().top + y;
        if (probe >= top) {
          current = el.id;
        }
      }
      setActiveId(current);
    }

    function schedule() {
      if (!ticket) ticket = requestAnimationFrame(update);
    }

    update();
    window.addEventListener('scroll', schedule, { passive: true });
    window.addEventListener('resize', schedule, { passive: true });

    return () => {
      cancelAnimationFrame(ticket);
      window.removeEventListener('scroll', schedule);
      window.removeEventListener('resize', schedule);
    };
  }, [sectionIds]);

  return { scrolled, activeId };
}

// The static gradient is moved as a composited layer. No React updates on pointer movement.
export function useCursorSpotlights() {
  useEffect(() => {
    const fine = matchMedia('(hover: hover) and (pointer: fine)');
    const reduced = matchMedia('(prefers-reduced-motion: reduce)');
    const cards = Array.from(document.querySelectorAll('[data-spotlight]'));
    const cleanups = cards.map(card => {
      const light = card.querySelector(':scope > .cursor-spotlight');
      if (!light) return () => {};
      let frame = 0;
      let point;
      function update() {
        frame = 0;
        if (!point || reduced.matches || !fine.matches) return;
        const rect = card.getBoundingClientRect();
        const x = point.clientX - rect.left;
        const y = point.clientY - rect.top;
        light.style.transform = 'translate3d(' + x + 'px,' + y + 'px,0) translate(-50%,-50%)';
        light.classList.add('is-lit');
      }
      function move(event) {
        if (event.pointerType === 'touch' || !fine.matches || reduced.matches) return;
        point = event;
        if (!frame) frame = requestAnimationFrame(update);
      }
      function leave() {
        cancelAnimationFrame(frame);
        frame = 0;
        point = null;
        light.classList.remove('is-lit');
      }
      card.addEventListener('pointermove', move, { passive: true });
      card.addEventListener('pointerleave', leave);
      reduced.addEventListener('change', leave);
      fine.addEventListener('change', leave);
      return () => {
        leave();

        card.removeEventListener('pointermove', move);
        card.removeEventListener('pointerleave', leave);
        reduced.removeEventListener('change', leave);
        fine.removeEventListener('change', leave);
      };
    });
    return () => cleanups.forEach(clean => clean());
  }, []);
}

// Measure only after selection or resize; the indicator travels via a transform.
export function useSlidingIndicator(indicatorRef, tabsRef, active, vertical = false) {
  useLayoutEffect(() => {
    const indicator = indicatorRef.current;
    const tab = tabsRef.current[active];
    if (!indicator || !tab) return;
    function update() {
      if (!tab.getClientRects().length) return;
      const x = vertical ? tab.offsetLeft + 7 : tab.offsetLeft;
      const y = vertical ? tab.offsetTop + 18 : tab.offsetTop;
      indicator.style.width = vertical ? '3px' : tab.offsetWidth + 'px';
      indicator.style.height = vertical ? '24px' : tab.offsetHeight + 'px';
      indicator.style.transform = 'translate3d(' + x + 'px,' + y + 'px,0)';
      indicator.style.opacity = '1';
    }
    update();
    const observer = typeof ResizeObserver === 'function' ? new ResizeObserver(update) : null;
    observer?.observe(indicator.parentElement);
    observer?.observe(tab);
    return () => observer?.disconnect();
  }, [indicatorRef, tabsRef, active, vertical]);
}
