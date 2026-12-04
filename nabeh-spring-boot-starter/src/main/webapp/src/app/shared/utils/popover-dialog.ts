/**
 * Progressive enhancement helpers for native HTML Popover API (`popover="auto"`),
 * CSS Anchor Positioning (`@supports (position-area: block-end)`), and `<dialog closedby="any">`.
 */

export function supportsNativePopover(): boolean {
  return typeof HTMLElement !== 'undefined' && Object.hasOwn(HTMLElement.prototype, 'popover');
}

export function supportsAnchorPositioning(): boolean {
  return (
    typeof CSS !== 'undefined' &&
    typeof CSS.supports === 'function' &&
    CSS.supports('position-area: block-end')
  );
}

/**
 * Fallback viewport positioning for `[popover]` panels when CSS Anchor Positioning
 * (`position-area: block-end`) is unavailable (e.g. Firefox). Skips inline placement
 * on mobile viewports (<= 520px) where CSS presents quick popovers as docked bottom sheets.
 */
export function positionPopoverToTrigger(
  popoverEl: HTMLElement | null | undefined,
  triggerEl: HTMLElement | null | undefined
): void {
  if (!popoverEl || !triggerEl || typeof window === 'undefined') {
    return;
  }
  if (supportsAnchorPositioning() || window.innerWidth <= 520) {
    popoverEl.style.removeProperty('top');
    popoverEl.style.removeProperty('left');
    popoverEl.style.removeProperty('position');
    popoverEl.style.removeProperty('inset');
    popoverEl.style.removeProperty('margin');
    return;
  }
  const apply = (): void => {
    const rect = triggerEl.getBoundingClientRect();
    const popWidth = popoverEl.offsetWidth || Math.min(340, window.innerWidth - 24);
    const popHeight = popoverEl.offsetHeight || 280;
    const isRtl = document.documentElement.dir === 'rtl';

    const preferredLeft = isRtl ? rect.left : rect.right - popWidth;
    const left = Math.max(12, Math.min(window.innerWidth - popWidth - 12, preferredLeft));
    const fitsBelow = rect.bottom + 8 + popHeight <= window.innerHeight - 12;
    const top = fitsBelow ? rect.bottom + 8 : Math.max(12, rect.top - popHeight - 8);

    popoverEl.style.position = 'fixed';
    popoverEl.style.zIndex = '1000';
    popoverEl.style.inset = 'auto';
    popoverEl.style.margin = '0';
    popoverEl.style.top = `${top}px`;
    popoverEl.style.left = `${left}px`;
  };

  apply();
  // Re-measure after top-layer promotion so tall popovers (where offsetHeight was 0 in beforetoggle) flip cleanly.
  if (typeof requestAnimationFrame === 'function') {
    requestAnimationFrame(() => {
      const isOpen =
        popoverEl.classList.contains(':popover-open') ||
        (supportsNativePopover() && popoverEl.matches(':popover-open'));
      if (isOpen) {
        apply();
      }
    });
  }
}

/** Programmatically opens a `[popover]` panel in both native and fallback class modes. */
export function openPopoverElement(
  popoverEl: HTMLElement | null | undefined,
  triggerEl?: HTMLElement | null | undefined
): void {
  if (!popoverEl) return;
  if (supportsNativePopover()) {
    try {
      if (!popoverEl.matches(':popover-open')) {
        (popoverEl as HTMLElement & { showPopover: () => void }).showPopover();
      }
      return;
    } catch {
      // Fall through to class toggle.
    }
  }
  document.querySelectorAll('[popover]').forEach(el => el.classList.remove(':popover-open'));
  popoverEl.classList.add(':popover-open');
  if (triggerEl) {
    positionPopoverToTrigger(popoverEl, triggerEl);
    triggerEl.setAttribute('aria-expanded', 'true');
  }
}

/** Handles closing a `[popover]` panel in both native and fallback class modes, optionally returning focus. */
export function closePopoverElement(
  popoverEl: HTMLElement | null | undefined,
  returnFocusTo?: HTMLElement | null | undefined
): void {
  if (!popoverEl) return;
  if (supportsNativePopover()) {
    try {
      if (popoverEl.matches(':popover-open')) {
        (popoverEl as HTMLElement & { hidePopover: () => void }).hidePopover();
      }
    } catch {
      popoverEl.classList.remove(':popover-open');
    }
  } else {
    popoverEl.classList.remove(':popover-open');
  }
  if (returnFocusTo) {
    returnFocusTo.setAttribute('aria-expanded', 'false');
    returnFocusTo.focus();
  }
}

/** Opens/toggles a `[popover]` panel when native `popovertarget` support is missing. */
export function handleFallbackPopoverToggle(
  popoverEl: HTMLElement | null | undefined,
  triggerEl: HTMLElement | null | undefined,
  container?: ParentNode
): void {
  if (!popoverEl || supportsNativePopover()) return;
  const opening = !popoverEl.classList.contains(':popover-open');
  (container ?? document).querySelectorAll('[popover]').forEach(el => {
    el.classList.remove(':popover-open');
    const id = el.id;
    if (id) {
      document.querySelector(`[popovertarget="${id}"]`)?.setAttribute('aria-expanded', 'false');
    }
  });
  if (opening) {
    popoverEl.classList.add(':popover-open');
    positionPopoverToTrigger(popoverEl, triggerEl);
    triggerEl?.setAttribute('aria-expanded', 'true');
  } else {
    triggerEl?.setAttribute('aria-expanded', 'false');
  }
}

/**
 * Light-dismiss fallback for `<dialog closedby="any">` on browsers lacking `closedBy`
 * (e.g. Safari): closes the dialog only when a click lands outside its bounding box.
 */
export function installDialogLightDismissFallback(dialog: HTMLDialogElement | null | undefined): () => void {
  if (!dialog || typeof HTMLDialogElement === 'undefined' || 'closedBy' in HTMLDialogElement.prototype) {
    return () => undefined;
  }
  const onClick = (event: MouseEvent): void => {
    if (event.target !== dialog) return;
    const rect = dialog.getBoundingClientRect();
    const isInside =
      rect.top <= event.clientY &&
      event.clientY <= rect.top + rect.height &&
      rect.left <= event.clientX &&
      event.clientX <= rect.left + rect.width;
    if (!isInside) {
      dialog.close();
    }
  };
  dialog.addEventListener('click', onClick);
  return () => dialog.removeEventListener('click', onClick);
}
