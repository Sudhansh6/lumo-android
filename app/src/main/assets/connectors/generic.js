(() => {
  // Generic read with no clicks, typing, or bridge. Site needs arrive as data in
  // LUMO_HINTS (sites.json → WebSites.hintsScript). Articles: Lumo extracts readable content from the rendered HTML
  // in Kotlin (WebReadable). Lists (conversations, feeds): rows are read here from ARIA roles or repeated structure.
  const hints = (typeof LUMO_HINTS === 'object' && LUMO_HINTS) || {};
  const visible = (el) => !!el && !!(el.offsetWidth || el.offsetHeight || el.getClientRects().length);
  const text = (el) => ((el && el.innerText) || '').trim();
  const bodyText = text(document.body).replace(/\s+/g, ' ');

  // Account access is an observed affordance, not proof the public page is unreadable.
  // A dedicated sign-in URL, visible credential form, or explicit gate can block reading.
  const presented = (el) => visible(el) && !el.closest('[aria-hidden="true"], [inert], [hidden]');
  const authPath = (path) => /\/(log-?in|sign-?in|signin)(\/|$)|\/auth\/?$/i.test(path);
  const labels = (el) => [el.getAttribute('aria-label'), text(el)].filter(Boolean)
    .map((value) => value.replace(/\s+/g, ' ').replace(/\s*[›»›→>]+\s*$/, '').trim());
  const hasLabel = (el, pattern) => labels(el).some((value) => pattern.test(value));
  const authLabel = /^(?:(?:hello|welcome)(?:[,!]|\s)*\s*)?(?:log ?in|sign ?in)(?:\s+(?:(?:to|for)\b.{1,80}|account|my account|account (?:menu|& lists)))?$/i;
  const gateLabel = /^(?:please\s+)?(?:sign ?in|log ?in)\s+(?:to (?:continue|access|view|see)|required\b)|^(?:sign ?in|log ?in) required[.!]?$/i;
  const controls = Array.from(document.querySelectorAll('a[href], button, [role="button"]')).slice(0, 500)
    .filter((el) => presented(el) && hasLabel(el, authLabel));
  function pointsToAuth(el) {
    const href = el.getAttribute('href');
    if (!href) return false;
    try {
      const address = new URL(href, location.href);
      return address.protocol === 'https:' && !address.username && !address.password && authPath(address.pathname);
    } catch (_) { return false; }
  }
  const loginForm = Array.from(document.querySelectorAll('form')).slice(0, 100).find((form) => presented(form) &&
    Array.from(form.querySelectorAll('input[type="password"]')).some(presented) &&
    (controls.some((el) => form.contains(el) && el.tagName !== 'A') ||
      Array.from(form.querySelectorAll('input[type="submit"]')).some((el) => presented(el) && authLabel.test(el.value.trim()))));
  const primary = document.querySelector('main,[role="main"]') || document.body;
  const gateHeading = primary && Array.from(primary.querySelectorAll('h1,h2,[role="heading"]')).slice(0, 50)
    .some((el) => presented(el) && hasLabel(el, gateLabel) && !el.closest('article'));
  const gateControl = controls.some((el) => primary && primary.contains(el) && !el.closest('article'));
  const qr = Array.from(document.querySelectorAll('canvas[aria-label], img[alt], [role="img"][aria-label]')).slice(0, 100)
    .some((el) => presented(el) && /\bqr\b/i.test(el.getAttribute('aria-label') || el.getAttribute('alt') || '') &&
      // Only a QR-linked site's profile treats a QR on the page as a sign-in challenge.
      hints.signIn === 'qr');
  const loggedOut = authPath(location.pathname) || qr ||
    (!!loginForm && primary && text(primary).length < 1500) ||
    (gateHeading && gateControl && text(primary).length < 1500);
  const accountChrome = 'header, nav, [role="navigation"], [role="banner"]';
  const signInAvailable = !loggedOut && controls.some((el) =>
    !el.closest('article, footer, [role="contentinfo"]') &&
    (el.closest(accountChrome) || pointsToAuth(el) && gateControl && hasLabel(el, gateLabel)));

  const page = {
    ready: document.readyState === 'complete' && bodyText.length > 0,
    loggedOut: !!loggedOut,
    signInAvailable,
    title: (document.title || location.host).slice(0, 300),
    url: location.href,
    textLength: bodyText.length,
  };
  if (hints.reader) {
    const read = (fields) => {
      if (!fields || !page.ready || loggedOut) return [];
      const nodes = document.querySelectorAll(fields.row);
      const records = [];
      for (let i = 0; i < nodes.length && i < 500 && records.length < 50; i++) {
        const node = nodes[i];
        if (!visible(node)) continue;
        const link = node.querySelector(fields.link);
        const time = fields.time && node.querySelector(fields.time);
        records.push({
          title: text(node.querySelector(fields.title)).slice(0, 180),
          href: (link && link.tagName === 'A' && link.getAttribute('href') && link.href || '').slice(0, 2000),
          preview: text(fields.preview && node.querySelector(fields.preview)).slice(0, 800),
          time: ((time && time.getAttribute('datetime')) || text(time)).slice(0, 40),
        });
      }
      return records;
    };
    page.rows = read(hints.reader.primary);
    page.alternateRows = read(hints.reader.fallback);
    return page;
  }
  if (hints.mode === 'text') {
    // A followed page (a conversation): its main text, bounded.
    page.text = text(document.querySelector('main') || document.body).slice(0, 60000);
    page.ready = page.ready && page.text.length > 100;
    return page;
  }
  if (hints.mode !== 'list') {
    const html = document.documentElement ? document.documentElement.outerHTML : '';
    page.html = html.length > 1500000 ? html.slice(0, 1500000) : html;
    return page;
  }

  // ---- lists: ARIA first, then repeated sibling structure ----
  const LIST = '[role="grid"],[role="list"],[role="listbox"],[role="feed"],[role="treegrid"],[role="table"],ul,ol';
  const ROW = '[role="row"],[role="listitem"],[role="option"],[role="article"],[role="treeitem"]';
  const clock = /^(\d{1,2}[:.]\d{2}(\s?[ap]\.?m\.?)?|today|yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d{1,4}[\/.\-]\d{1,2}[\/.\-]\d{1,4})$/i;
  const max = Math.min(Math.max(hints.maxRows || 100, 1), 200);

  const rowsOfList = (list) => {
    let rows = Array.from(list.querySelectorAll(ROW)).filter((r) => r.parentElement && r.parentElement.closest(LIST) === list);
    if (!rows.length && (list.tagName === 'UL' || list.tagName === 'OL')) rows = Array.from(list.children).filter((c) => c.tagName === 'LI');
    return rows.filter(visible);
  };
  const signature = (el) => el.tagName + '.' + (typeof el.className === 'string' ? el.className.split(/\s+/).sort().join('.') : '');
  const repeated = () => {
    // Fallback without ARIA: the element with the most visible children sharing one tag+class signature.
    let best = null;
    const all = document.querySelectorAll('body *');
    for (let i = 0; i < all.length && i < 5000; i++) {
      const el = all[i];
      if (el.children.length < 5 || el.children.length > 400) continue;
      const groups = new Map();
      for (const c of el.children) if (visible(c) && text(c).includes('\n')) groups.set(signature(c), (groups.get(signature(c)) || []).concat(c));
      for (const rows of groups.values()) if (rows.length >= 5 && (!best || rows.length > best.rows.length)) best = { label: '', rows };
    }
    return best;
  };
  // WhatsApp list preview only. The supported layout can omit incoming markup; keep the narrowly
  // recognized unread badge as a fallback, with explicit outgoing evidence taking precedence.
  const directionNodes = '[data-message-direction], .message-in, .message-out';
  const deliveryIcons = new Set(['status-check', 'status-dblcheck', 'status-dblcheck-ack', 'status-time', 'status-error',
    'msg-check', 'msg-dblcheck', 'msg-dblcheck-ack', 'msg-time', 'msg-error']);
  // A row's preview: its text lines minus screen-reader counts ("3 unread messages"), with a lone ":" attached to
  // the sender before it, so it reads "Asha: See you at 7".
  const unreadLabel = /^\d+\s+unread\s+messages?$/i;
  const previewOf = (lines) => {
    const out = [];
    for (const line of lines) {
      if (unreadLabel.test(line)) continue;
      const last = out.length - 1;
      if (/^[:：]$/.test(line) && last >= 0) out[last] += ':';
      else if (last >= 0 && /[:：]$/.test(out[last])) out[last] += ' ' + line;
      else out.push(line);
    }
    return out.join(' · ').slice(0, 800);
  };
  const cleanLabel = (s) => s.replace(/[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]/g, '').trim();
  const self = /^you\s*(?:[:：·]|$)/i;
  const whatsappPreview = (row, preview, badge) => {
    const clean = cleanLabel(preview);
    const direction = [row, ...row.querySelectorAll(directionNodes)].filter(visible);
    const hasDirection = (value, cls) => direction.some((el) =>
      el.getAttribute('data-message-direction') === value || el.classList.contains(cls));
    const names = new Set(Array.from(row.querySelectorAll('[data-testid="last-msg-sender"], [data-testid="last-message-sender"]'))
      .filter(visible).map((el) => cleanLabel(text(el) || el.getAttribute('aria-label') || '').replace(/\s*[:：]$/, '').trim()));
    const hasDeliveryIcon = Array.from(row.querySelectorAll('[data-icon]')).some((el) =>
      visible(el) && deliveryIcons.has(el.getAttribute('data-icon')));
    if (self.test(clean) || Array.from(names).some((name) => self.test(name)) || hasDeliveryIcon || hasDirection('outgoing', 'message-out')) {
      return { whatsAppDirection: 'outgoing' };
    }
    // A descendant's incoming marker must wrap this preview, not merely occur elsewhere in the row.
    const previewNodes = direction.filter((el) => el === row ||
      cleanLabel(previewOf(text(el).split('\n').map((line) => line.trim()).filter(Boolean))) === clean);
    const invalidDirection = previewNodes.some((el) => {
      const value = el.getAttribute('data-message-direction');
      return value !== null && value !== 'incoming';
    });
    const incoming = badge > 0 || previewNodes.some((el) =>
      el.getAttribute('data-message-direction') === 'incoming' || el.classList.contains('message-in'));
    if (!clean || !incoming || invalidDirection || names.size > 1 || names.has('')) return { whatsAppDirection: 'unknown' };
    const sender = names.size ? names.values().next().value : '';
    if (sender && (!clean.startsWith(sender) || !/^[:：·]\s*\S/.test(clean.slice(sender.length).trimStart()))) {
      return { whatsAppDirection: 'unknown' };
    }
    if (hints.messageReader) {
      const scoped = (selector) => selector
        ? [row, ...row.querySelectorAll(selector)].filter((el) => el.matches(selector) && presented(el)) : [];
      const rule = hints.messageReader;
      if (scoped(rule.outgoingMarker).length) return { whatsAppDirection: 'outgoing' };
      const content = (el) => cleanLabel(previewOf(text(el).split('\n').map((line) => line.trim()).filter(Boolean)));
      // A marker elsewhere in the chat row cannot attest to this preview; ambiguity fails closed.
      if (scoped(rule.incomingMarker).filter((el) => el !== row && content(el) === clean).length !== 1) {
        return { whatsAppDirection: 'unknown' };
      }
    }
    return { whatsAppDirection: 'incoming-badge-v2', whatsAppSender: sender };
  };
  const archiveTitle = /^(?:archived(?: chats)?|archive)$/i;
  const archivePane = '[aria-label="Archived" i], [aria-label="Archived chats" i], [data-testid="archived-chats"], [data-testid="archived-chat-list"], [data-testid="archived-drawer"]';
  const archiveNav = '[data-testid="archived-chats"], [data-testid="archived-entry"], [data-testid="archived-chat-list"], [data-icon="archived"], [data-icon="archived-outline"], [data-icon="archive-box"], [data-icon="archive"], [data-icon="ic-archived"]';
  const archiveBadge = '[data-testid="archived-badge"], [data-testid="archived-label"], [data-testid="archived-chat"], [data-testid="archived"], [role="img"][aria-label="Archived" i], [aria-label="Archived chat" i], [aria-label="Unarchive chat" i], [title="Unarchive chat" i], [data-icon="unarchive"], [data-icon="status-archived"]';
  const archiveState = '[data-archived], [data-is-archived], ' + archiveBadge;
  const shownMarker = (el, selector) => el.matches(selector) || Array.from(el.querySelectorAll(selector)).some(visible);
  const archivedRow = (row) => [row, ...row.querySelectorAll(archiveState)].filter(visible).some((el) => {
    const flags = ['data-archived', 'data-is-archived'].map((key) => el.getAttribute(key)).filter((v) => v !== null);
    return flags.some((v) => !['false', '0'].includes(v.trim().toLowerCase())) || el.matches(archiveBadge);
  });
  const parseRow = (row, chatList) => {
    const lines = text(row).split('\n').map((s) => s.trim()).filter(Boolean);
    if (!lines.length) return null;
    const titled = Array.from(row.querySelectorAll('[title]')).map((e) => e.getAttribute('title').trim()).find((t) => t && t.length <= 120 && lines.includes(t));
    const title = titled || lines[0];
    const timeEl = row.querySelector('time[datetime]');
    const time = timeEl ? timeEl.getAttribute('datetime') : (lines.find((l) => clock.test(l)) || '');
    let badge = 0;
    if (chatList) {
      const counts = new Set();
      for (const el of row.querySelectorAll('[aria-label]')) {
        if (!presented(el)) continue;
        const match = (el.getAttribute('aria-label') || '').trim().match(/^(\d{1,6})\s+unread\s+messages?$/i);
        if (match) counts.add(Number(match[1]));
      }
      if (counts.size === 1) badge = counts.values().next().value;
    } else {
      for (const el of row.querySelectorAll('[aria-label]')) {
        const m = (el.getAttribute('aria-label') || '').match(/(\d+)\s+unread/i);
        if (m) { badge = Number(m[1]); break; }
      }
      if (!badge) { const n = lines.slice(1).find((l) => /^\d{1,4}$/.test(l)); if (n) badge = Number(n); }
    }
    const preview = previewOf(lines.filter((l) => l !== title && l !== time && !/^\d{1,4}$/.test(l)));
    const link = row.matches('a[href]') ? row : row.querySelector('a[href]');
    const evidence = chatList ? whatsappPreview(row, preview, badge) : {};
    if (chatList) {
      // A hover command to archive this chat is not an archived-state badge.
      const archiveCommand = '[aria-label="Archive chat" i], [title="Archive chat" i], [data-testid="archive-chat"]';
      const nav = [row, ...row.querySelectorAll(archiveNav)].some((el) => el.matches(archiveNav) && visible(el) && !el.closest(archiveCommand));
      // An archive shortcut may contain snippets, an unread count, even nested preview markup. A real chat
      // named Archived is not a shortcut: require an independent chat identity or a titled, timed chat cell.
      if (archiveTitle.test(title)) {
        const chatId = [row, ...row.querySelectorAll('[data-chat-id]')].some((el) => visible(el) && (el.getAttribute('data-chat-id') || '').trim());
        const chatCell = chatId || (titled && time && preview &&
          shownMarker(row, '[data-testid="cell-frame-container"], [data-testid="cell-frame-title"], [role="gridcell"]'));
        const shortcut = shownMarker(row, 'button[aria-label="Archived" i], [role="button"][aria-label="Archived" i]');
        if (nav || !chatCell || (shortcut && !chatId)) return null;
      }
      const archiveGroup = row.parentElement && row.parentElement.closest(archivePane + ',[data-archived="true" i],[data-is-archived="true" i]');
      const stateLabel = '[aria-label="Archived" i], [aria-label="Archived chats" i], [title="Archived" i]';
      const labelled = !archiveTitle.test(title) && [row, ...row.querySelectorAll(stateLabel)].some((el) =>
        visible(el) && el.matches(stateLabel) && (el === row || !text(el) || cleanLabel(text(el)) !== cleanLabel(preview)));
      let nestedList = false;
      for (let p = row.parentElement; p && p !== chatList; p = p.parentElement) {
        if (p.matches(LIST + ',[role="region"]') && p.getAttribute('aria-label') &&
            p.getAttribute('aria-label').trim().toLowerCase() !== 'chat list') nestedList = true;
      }
      evidence.whatsAppListScope = nav || labelled || archiveGroup || archivedRow(row) ? 'archived' : nestedList ? 'unknown' : 'active';
    }
    return { title: title.slice(0, 180), preview, time: time.slice(0, 40), badge, href: link ? link.href : '', ...evidence };
  };

  const whatsapp = location.origin === 'https://web.whatsapp.com';
  let best = null;
  if (!whatsapp) {
    const label = (hints.listLabel || '').toLowerCase();
    const candidates = Array.from(document.querySelectorAll(LIST)).filter(visible)
      .map((list) => ({ label: list.getAttribute('aria-label') || '', rows: rowsOfList(list) }))
      .filter((c) => c.rows.length > 0);
    const hinted = label ? candidates.filter((c) => c.label.toLowerCase().includes(label)) : [];
    // The labelled region (e.g. a sidebar holding several grouped lists): every outermost row inside it.
    const region = label ? Array.from(document.querySelectorAll('[aria-label]')).find((el) =>
      visible(el) && (el.getAttribute('aria-label') || '').toLowerCase().includes(label) && el.querySelector(ROW + ',li')) : null;
    const regionRows = region ? Array.from(region.querySelectorAll(ROW + ',li')).filter(visible) : [];
    const outer = regionRows.filter((r) => !regionRows.some((o) => o !== r && o.contains(r)));
    best = (outer.length ? { label: region.getAttribute('aria-label') || '', rows: outer } : null) ||
      (hinted.length ? hinted : candidates).sort((a, b) => b.rows.length - a.rows.length)[0] || repeated();
  } else {
    // Both panes can reuse a grid labelled "Chat list". Require one exact region PLUS main-list chrome;
    // scope headings/controls to its sidebar, never the open conversation, message text, or a row title.
    const presented = (el) => visible(el) && !el.closest('[aria-hidden="true"], [inert], [hidden]');
    const regions = Array.from(document.querySelectorAll('[aria-label]')).filter((el) =>
      (el.getAttribute('aria-label') || '').trim().toLowerCase() === 'chat list' && presented(el) && !el.closest(ROW) &&
      (el.matches(LIST + ',[role="region"]') || el.querySelector(ROW + ',li')));
    const lists = regions.filter((el) => !regions.some((parent) => parent !== el && parent.contains(el)));
    const list = lists.length === 1 ? lists[0] : null;
    const pane = list && (list.closest('#side, aside, [role="complementary"], [data-testid="chat-list-pane"], [data-testid="drawer-left"]') || list.parentElement);
    const chrome = pane ? Array.from(pane.querySelectorAll('header, h1, h2, [role="heading"], [role="tab"][aria-selected="true"], [aria-pressed="true"]'))
      .filter((el) => presented(el) && !el.closest(ROW + ',li,#main'))
      .flatMap((el) => [el.getAttribute('aria-label') || '', ...text(el).split('\n')].map((s) => cleanLabel(s).toLowerCase())) : [];
    // A drawer may overlay a still-mounted active grid rather than wrapping it. Only structural archive
    // views outside rows/buttons count here; the normal Archived shortcut must not invalidate the pane.
    const archiveLists = ['grid', 'list', 'region'].flatMap((role) => ['Archived', 'Archived chats'].map((name) =>
      `[role="${role}"][aria-label="${name}" i]`));
    const drawer = Array.from(document.querySelectorAll([...archiveLists, '[data-testid="archived-drawer"]', '[data-testid="archived-chat-list"]',
      '[data-testid="drawer-left"] header', '[data-testid="drawer-left"] [role="heading"]'].join(',')))
      .some((el) => presented(el) && !el.closest(ROW + ',li,button,[role="button"],#main') &&
        (!el.matches('header, [role="heading"]') || archiveTitle.test(cleanLabel(text(el)))));
    const archiveHeading = drawer || chrome.some((s) => archiveTitle.test(s));
    const canonical = /^https:\/\/web\.whatsapp\.com(?::443)?\/?$/i.test(location.href);
    const archive = archiveHeading || (list && !!list.closest(archivePane));
    const active = canonical && list && pane && !archive && (chrome.some((s) => ['chats', 'all', 'unread', 'favorites', 'groups'].includes(s)) ||
      Array.from(pane.querySelectorAll('[data-testid="archived-entry"], button[aria-label="Archived" i], [role="button"][aria-label="Archived" i]'))
        .some((el) => presented(el) && !list.contains(el) && !el.closest('#main')));
    page.whatsAppListScope = archive ? 'archived' : active ? 'active' : 'unknown';
    const rows = active ? Array.from(list.querySelectorAll(ROW + ',li')).filter(presented) : [];
    best = active ? { label: 'Chat list', list, rows: rows.filter((r) => !rows.some((o) => o !== r && o.contains(r))) } : null;
  }
  page.listLabel = best ? best.label.slice(0, 80) : '';
  page.rows = best ? best.rows.slice(0, max).map((row) => parseRow(row, best.list)).filter((r) => r && r.title) : [];
  // Scroll-and-read (virtualized lists): after reading, move the list's own scroll container one page down.
  // Only scrollTop on Lumo's off-screen copy; nothing is clicked or typed.
  page.more = false;
  if ((hints.scroll || hints.scrollHome) && best && best.rows.length) {
    let el = best.rows[0].parentElement;
    while (el && el !== document.body) {
      const oy = getComputedStyle(el).overflowY;
      if ((oy === 'auto' || oy === 'scroll') && el.scrollHeight > el.clientHeight + 4) break;
      el = el.parentElement;
    }
    const scroller = el && el !== document.body ? el : (document.scrollingElement || document.documentElement);
    const before = scroller.scrollTop;
    scroller.scrollTop = hints.scrollHome ? 0 : before + Math.max(scroller.clientHeight * 0.8, 100);
    page.more = scroller.scrollTop > before;
  }
  // A list page is ready once rows exist (or it shows its sign-in).
  // An empty/unsupported WhatsApp snapshot can withdraw old membership, but can never grant it.
  page.ready = page.ready && (whatsapp || page.rows.length > 0 || loggedOut);
  return page;
})()
