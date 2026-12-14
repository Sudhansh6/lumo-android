(() => {
  // Runs only as a bounded, on-device capability in a verified browser scope. This draft
  // returns selectors and counts, never page values. Snapshots use a reserved offline origin.
  const config = typeof LUMO_DISCOVERY === 'object' && LUMO_DISCOVERY;
  if (!config || typeof config.url !== 'string' || !['discover', 'verify', 'read'].includes(config.mode)) return null;
  let url, source;
  try { url = new URL(config.url); source = new URL(config.source || config.url); } catch (_) { return null; }
  // HTML is parsed into inert template contents. No foreign node is ever attached to the document.
  const markup = typeof LUMO_PUBLIC_HTML === 'string' ? LUMO_PUBLIC_HTML : null;
  let evidence = document;
  if (markup !== null) {
    if (url.href !== 'https://lumo-reader.invalid/snapshot' || !document.getElementById('lumo-reader-proof') ||
        markup.length < 1 || markup.length > 163840) return null;
    const template = document.createElement('template');
    template.innerHTML = markup;
    evidence = template.content;
    // Static mode cannot confirm CSS-hidden membership when an inline sheet hides rows.
    if ([...evidence.querySelectorAll('style')].some(el =>
      /(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse)|opacity\s*:\s*0\b)/i.test(el.textContent))) return null;
  } else if (url.href !== location.href) return null;
  if (url.protocol !== 'https:' || url.username || url.password || document.readyState === 'loading' ||
      source.protocol !== 'https:' || source.username || source.password ||
      (source.href !== url.href && url.href !== 'https://lumo-reader.invalid/snapshot')) return null;
  if ([...evidence.querySelectorAll('input[type=password]')]
      .some(el => markup !== null || el.getClientRects().length > 0)) return null;
  const tagPattern = /^[a-z][a-z0-9-]{0,23}$/;
  const classPattern = /^[a-zA-Z_][a-zA-Z0-9_-]{0,23}$/;
  const oneSelector = /^(?:[a-z][a-z0-9-]{0,23}|\.[a-zA-Z_][a-zA-Z0-9_-]{0,23})$/;
  const rowSelector = /^(?:main |article |section )?(?:[a-z][a-z0-9-]{0,23}|\.[a-zA-Z_][a-zA-Z0-9_-]{0,23})$/;
  const blocked = 'header,footer,nav,aside,form,[role=navigation],[aria-hidden=true],[inert],[hidden]';
  const presented = el => {
    if (!el || el.closest(blocked)) return false;
    if (markup === null) return Array.from(el.getClientRects()).some(r => r.width > 0 && r.height > 0) &&
      getComputedStyle(el).visibility === 'visible';
    for (let current = el; current; current = current.parentElement) {
      const text = current.getAttribute('style') || '';
      const style = text.replace(/\/\*[\s\S]*?\*\//g, '').toLowerCase();
      if (style.includes('\\') ||
          /(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse)|opacity\s*:\s*0(?:\.0+)?)(?:\s*!important)?\s*(?:;|$)/.test(style)) return false;
    }
    return true;
  };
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
      const dest = new URL(raw, source.href);
      if (dest.origin !== source.origin || dest.username || dest.password || dest.hash || dest.search || dest.href.length > 512 || dest.href === source.href) return null;
      if (/\/(?:log-?in|sign-?in|signin|logout|auth|account)(\/|$)/i.test(dest.pathname)) return null;
      return dest.href;
    } catch (_) { return null; }
  };
  // A row timestamp is evidence only when a single visible machine-readable time is present.
  const recordTime = row => {
    const shown = [...row.querySelectorAll('time')].filter(presented);
    if (shown.length !== 1) return '';
    const t = shown[0].getAttribute('datetime') || '';
    return /^20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2}(?:\.[0-9]{1,9})?)?(?:Z|[+-][0-9]{2}:[0-9]{2})$/.test(t) &&
      Number.isFinite(Date.parse(t)) ? t : '';
  };
  function verify(mapping, records = false) {
    if (!mapping || !rowSelector.test(mapping.row || '') || !oneSelector.test(mapping.title || '') ||
        !oneSelector.test(mapping.link || '') || mapping.preview || (mapping.time && mapping.time !== 'time')) return null;
    const rows = [...evidence.querySelectorAll(mapping.row)];
    if (rows.length < 3 || rows.length > 50 || rows.some(el => !presented(el))) return null;
    let parent;
    const extracted = [];
    const ids = new Set();
    for (const row of rows) {
      if (parent && parent !== row.parentElement) return null; // Don't merge multiple feeds.
      parent = row.parentElement;
      const title = [...row.querySelectorAll(mapping.title)].filter(presented);
      const links = [...row.querySelectorAll(mapping.link)].filter(presented);
      // Two affordances (e.g. image and title) can denote one record, but never pick
      // among distinct targets or silently drop ambiguous rows.
      if (title.length !== 1 || !title[0].textContent.slice(0, 300).trim() || links.length < 1 || links.length > 3) return null;
      const id = strictLink(links[0]);
      if (!id || ids.has(id) || links.some(link => strictLink(link) !== id)) return null;
      ids.add(id);
      if (records) {
        const item = {title:title[0].textContent.trim().slice(0, 180),href:id.slice(0, 512)};
        const time = mapping.time === 'time' ? recordTime(row) : '';
        if (time) item.time = time;
        extracted.push(item);
      }
    }
    return records ? extracted : rows.length;
  }
  if (config.mode === 'read') {
    const rows = verify(config.recipe, true);
    return rows ? {version: 1, rows} : null;
  }
  if (config.mode === 'verify') {
    const verified = verify(config.recipe);
    return verified ? {version: 1, verified} : null;
  }

  const root = evidence.querySelector('main') || (markup === null ? document.body : evidence);
  if (!root || (root.nodeType === 1 && !presented(root))) return null;
  const groups = [root, ...Array.from(root.querySelectorAll('ul,ol,section,article,div')).slice(0, 140)];
  const proposals = [];
  const tested = new Set();
  for (const group of groups) {
    if ((group.nodeType === 1 && !presented(group)) || group.children.length < 3 || group.children.length > 50) continue;
    const entries = [...group.children];
    if (entries.some(el => !presented(el))) continue;
    const first = entries[0];
    const title = [...first.querySelectorAll('h2,h3,h4')].filter(presented);
    const links = [...first.querySelectorAll('a')].filter(presented);
    if (title.length !== 1 || !links.length || links.length > 3 || !strictLink(links[0])) continue;
    for (const rowSel of selectors(first)) for (const titleSel of selectors(title[0])) {
      const row = root.tagName === 'MAIN' ? 'main ' + rowSel : rowSel;
      const time = entries.filter(recordTime).length >= 3 ? 'time' : '';
      const primary = {row, title: titleSel, link: 'a', preview: '', time};
      const key = JSON.stringify(primary);
      if (tested.has(key)) continue;
      tested.add(key);
      if (tested.size > 48) return null;
      const size = verify(primary);
      if (size !== entries.length) continue;
      const set = [...evidence.querySelectorAll(row)];
      if (set.every(el => el.parentElement === group)) proposals.push({primary, group, count: size});
    }
  }
  // Multiple equally eligible lists need scope, not a guess from incidental DOM ordering.
  if (!proposals.length || proposals.some(x => x.group !== proposals[0].group)) return null;
  const best = proposals[0];
  return {version: 1, recipe:{primary:best.primary}, verified:best.count};
})()
