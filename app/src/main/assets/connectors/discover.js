(() => {
  // Runs only as a bounded, on-device capability in a verified browser scope. This draft
  // is not called by normal readers yet. It returns selectors and counts, never page values.
  const config = typeof LUMO_DISCOVERY === 'object' && LUMO_DISCOVERY;
  if (!config || typeof config.url !== 'string' || !['discover', 'verify'].includes(config.mode)) return null;
  let url;
  try { url = new URL(config.url); } catch (_) { return null; }
  if (url.protocol !== 'https:' || url.username || url.password || url.href !== location.href ||
      document.readyState === 'loading') return null;
  if ([...document.querySelectorAll('input[type=password]')].some(el => el.getClientRects().length > 0)) return null;
  const tagPattern = /^[a-z][a-z0-9-]{0,23}$/;
  const classPattern = /^[a-zA-Z_][a-zA-Z0-9_-]{0,23}$/;
  const oneSelector = /^(?:[a-z][a-z0-9-]{0,23}|\.[a-zA-Z_][a-zA-Z0-9_-]{0,23})$/;
  const rowSelector = /^(?:main |article |section )?(?:[a-z][a-z0-9-]{0,23}|\.[a-zA-Z_][a-zA-Z0-9_-]{0,23})$/;
  const blocked = 'header,footer,nav,aside,form,[role=navigation],[aria-hidden=true],[inert],[hidden]';
  const presented = el => !!el && el.getClientRects().length > 0 && !el.closest(blocked);
  const selectors = el => {
    const tag = el.tagName.toLowerCase();
    // No dynamic IDs, attributes, text, URLs, wildcard or nested selectors. Bounded semantic tokens only.
    return [...Array.from(el.classList).filter(x => classPattern.test(x) && !/\d{3}|[a-f\d]{10}/i.test(x)).slice(0, 3).map(x => '.' + x),
      ...(tagPattern.test(tag) ? [tag] : [])];
  };
  const strictLink = link => {
    if (!link || !presented(link) || link.tagName !== 'A' || link.hasAttribute('download')) return null;
    const raw = link.getAttribute('href');
    if (!raw || raw[0] === '#') return null;
    try {
      const dest = new URL(raw, location.href);
      if (dest.origin !== url.origin || dest.username || dest.password || dest.hash || dest.href === url.href) return null;
      if (/\/(?:log-?in|sign-?in|signin|logout|auth|account)(\/|$)/i.test(dest.pathname)) return null;
      return dest.href;
    } catch (_) { return null; }
  };
  function verify(mapping) {
    if (!mapping || !rowSelector.test(mapping.row || '') || !oneSelector.test(mapping.title || '') ||
        !oneSelector.test(mapping.link || '') || mapping.preview || mapping.time) return null;
    const rows = [...document.querySelectorAll(mapping.row)];
    if (rows.length < 3 || rows.length > 50 || rows.some(el => !presented(el))) return null;
    let parent;
    const ids = new Set();
    for (const row of rows) {
      if (parent && parent !== row.parentElement) return null; // Don't merge multiple feeds.
      parent = row.parentElement;
      const title = [...row.querySelectorAll(mapping.title)].filter(presented);
      const links = [...row.querySelectorAll(mapping.link)].filter(presented);
      // A recipe rejects incomplete or multi-link rows instead of silently dropping them.
      if (title.length !== 1 || !title[0].textContent.slice(0, 300).trim() || links.length !== 1) return null;
      const id = strictLink(links[0]);
      if (!id || ids.has(id)) return null;
      ids.add(id);
    }
    return rows.length;
  }
  if (config.mode === 'verify') {
    const verified = verify(config.recipe);
    return verified ? {version: 1, verified} : null;
  }

  const root = document.querySelector('main') || document.body;
  if (!root || !presented(root)) return null;
  const groups = [root, ...Array.from(root.querySelectorAll('ul,ol,section,article,div')).slice(0, 140)];
  const proposals = [];
  const tested = new Set();
  for (const group of groups) {
    if (!presented(group) || group.children.length < 3 || group.children.length > 50) continue;
    const entries = [...group.children];
    if (entries.some(el => !presented(el))) continue;
    const first = entries[0];
    const title = [...first.querySelectorAll('h2,h3,h4')].filter(presented);
    const links = [...first.querySelectorAll('a')].filter(presented);
    if (title.length !== 1 || links.length !== 1 || !strictLink(links[0])) continue;
    for (const rowSel of selectors(first)) for (const titleSel of selectors(title[0])) {
      const row = root.tagName === 'MAIN' ? 'main ' + rowSel : rowSel;
      const primary = {row, title: titleSel, link: 'a', preview: '', time: ''};
      const key = JSON.stringify(primary);
      if (tested.has(key)) continue;
      tested.add(key);
      if (tested.size > 48) return null;
      const size = verify(primary);
      if (size !== entries.length) continue;
      const set = [...document.querySelectorAll(row)];
      if (set.every(el => el.parentElement === group)) proposals.push({primary, group, count: size});
    }
  }
  // Multiple equally eligible lists need scope, not a guess from incidental DOM ordering.
  if (!proposals.length || proposals.some(x => x.group !== proposals[0].group)) return null;
  const best = proposals[0];
  return {version: 1, recipe:{primary:best.primary}, verified:best.count};
})()
