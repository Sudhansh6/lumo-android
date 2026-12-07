// Reports a dirty bit for the rendered document. No network hooks, actions, or Android bridge.
(() => {
  if (document.readyState !== 'complete' || !document.body || typeof MutationObserver !== 'function') return false;
  let watch = window.__lumoRenderedListWatch;
  if (!watch || watch.body !== document.body) {
    if (watch) watch.observer.disconnect();
    watch = { body: document.body, dirty: true };
    watch.observer = new MutationObserver(() => { watch.dirty = true; });
    watch.observer.observe(document.body, {
      childList: true, characterData: true, subtree: true, attributes: true,
      attributeFilter: ['aria-label', 'aria-hidden', 'title', 'datetime', 'hidden', 'class', 'id', 'role', 'aria-selected', 'aria-pressed', 'style', 'data-icon', 'data-message-direction', 'data-testid', 'data-archived', 'data-is-archived', 'data-chat-id']
    });
    window.__lumoRenderedListWatch = watch;
  }
  const changed = watch.dirty;
  watch.dirty = false;
  return changed;
})()
