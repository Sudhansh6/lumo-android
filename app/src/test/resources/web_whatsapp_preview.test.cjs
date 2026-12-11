// Run with node --test app/src/test/resources/web_whatsapp_preview.test.cjs. Invented DOM, no network.
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');

const dir = join(__dirname, '../../main/assets/connectors');
const generic = readFileSync(join(dir, 'generic.js'), 'utf8');
const watch = readFileSync(join(dir, 'watch.js'), 'utf8');
const bridge = readFileSync(join(__dirname, '../../main/java/com/sudhansh6/lumo/VisibleWebWatch.kt'), 'utf8');
// Run the watch's actual payload mapping against an invented page to detect fields lost in transit.
const visiblePayload = bridge.match(/if \(!page\.ready[\s\S]*?\}\)\) \};/)[0];
const whatsapp = 'https://web.whatsapp.com';

// Minimal selector model for the bundled reader's roles, ids and exact attributes. No browser or account.
function element(innerText = '', attributes = {}, classes = [], shown = true, tag = 'div') {
  return { innerText, children: [], tagName: tag.toUpperCase(), offsetWidth: shown ? 1 : 0, getClientRects: () => [],
    getAttribute: (key) => attributes[key] ?? null, classList: { contains: (cls) => classes.includes(cls) },
    append(...els) { for (const el of els) { el.parentElement = this; this.children.push(el); } return this; },
    contains(el) { return el === this || this.children.some((c) => c.contains(el)); },
    matches(selector) { return selector.split(',').some((part) => {
      const s = part.trim();
      const descendant = s.match(/^(.*\]) (header|\[role="heading"\])$/);
      if (descendant) return this.matches(descendant[2]) && !!this.parentElement?.closest(descendant[1]);
      if (s.startsWith('.')) return classes.includes(s.slice(1));
      if (s.startsWith('#')) return attributes.id === s.slice(1);
      const tagName = s.split('[')[0];
      if (tagName && tagName !== tag) return false;
      return Array.from(s.matchAll(/\[([\w-]+)(?:="([^"]*)"( i)?)?\]/g)).every(([, key, value, i]) =>
        attributes[key] != null && (value == null || (i ? attributes[key].toLowerCase() === value.toLowerCase() : attributes[key] === value)));
    }); },
    closest(s) { return this.matches(s) ? this : this.parentElement?.closest(s) || null; },
    querySelectorAll(s) { return this.children.flatMap((c) => [...(c.matches(s) ? [c] : []), ...c.querySelectorAll(s)]); },
    querySelector(s) { return this.querySelectorAll(s)[0] || null; },
  };
}
function fixture(preview, opts = {}) {
  const { direction, markers = [], icons = [], senders = [], badge = 2, origin = whatsapp, label = 'Chat list',
    heading = 'Chats', title = '[Test] Bench', time = '10:12', rowAttrs = {}, route = '/', overlay = false, paneAttrs = {} } = opts;
  const row = element([title, time, preview].filter(Boolean).join('\n'), { role: 'row', ...rowAttrs,
    ...(direction == null ? {} : { 'data-message-direction': direction }) });
  row.append(element(title, { title }), ...markers, ...icons.map((icon) => element('', { 'data-icon': icon })),
    ...senders.map((name) => element(name, { 'data-testid': 'last-msg-sender' })));
  if (badge) row.append(element('', { 'aria-label': `${badge} unread messages` }));
  const list = element('', { role: 'grid', 'aria-label': label }).append(row);
  const pane = element('', { id: 'side', ...paneAttrs }).append(element(heading, { role: 'heading' }), list);
  const body = element('[Test] fixture', {}, [], true, 'body').append(pane);
  if (overlay) body.append(element('', { role: 'region', 'aria-label': 'Archived chats' }));
  const context = vm.createContext({
    window: {}, location: { origin, href: `${origin}${route}` },
    LUMO_HINTS: { mode: 'list', listLabel: 'Chat list', maxRows: 30 },
    document: { body, readyState: 'complete', title: '[Test] chats', querySelectorAll: (s) => body.querySelectorAll(s), querySelector: (s) => body.querySelector(s) },
  });
  return { context, row, page: () => vm.runInContext(generic, context), visible: () =>
    vm.runInContext(`(() => { const page = (${generic}); ${visiblePayload} })()`, context) };
}
const read = (preview, opts) => fixture(preview, opts).page().rows[0];

test('only an explicit unread badge or a direction marker establishes incoming', () => {
  assert.equal(read('Can we meet at 4 pm?').badge, 2);
  assert.equal(read('Can we meet at 4 pm?').whatsAppDirection, 'incoming-badge-v2');
  assert.equal(read('Can we meet at 4 pm?').preview, 'Can we meet at 4 pm?');
  assert.equal(read('Can we meet at 4 pm?', { badge: 0 }).whatsAppDirection, 'unknown');
  assert.equal(read('Rae: Thanks', { badge: 0 }).whatsAppDirection, 'unknown');
  assert.equal(read('Rae: Thanks', { senders: ['Rae:'], badge: 0 }).whatsAppDirection, 'unknown');
  assert.equal(read('Thanks', { direction: 'incoming', origin: 'https://web.whatsapp.com.invalid.test' }).whatsAppDirection, undefined);
  assert.equal(read('Thanks', { direction: 'incoming', label: 'Other chat list' }), undefined);
  assert.equal(read('', { direction: 'incoming' }).whatsAppDirection, 'unknown');
});

test('numbers and hidden or partial labels do not invent unread', () => {
  for (const opts of [
    { badge: 0 },
    { badge: 0, markers: [element('', { 'aria-label': '4 unread messages' }, [], false)] },
    { badge: 0, markers: [element('', { 'aria-label': 'preview: 4 unread messages' })] },
  ]) {
    const f = fixture('Gate\n42', opts);
    for (const page of [f.page(), f.visible()]) {
      assert.equal(page.rows[0].badge, 0);
      assert.equal(page.rows[0].whatsAppDirection, 'unknown');
    }
  }

});

test('self labels and exact send-state markers veto incoming even when unread', () => {
  for (const preview of ['You: Thanks', '\u200eyou\u00a0：Thanks', 'You\nThanks']) {
    assert.equal(read(preview, { direction: 'incoming' }).whatsAppDirection, 'outgoing');
  }
  for (const icon of ['status-check', 'status-dblcheck', 'status-dblcheck-ack', 'status-time', 'msg-error']) {
    const result = read('Still coming?', { icons: [icon], direction: 'incoming' });
    assert.equal(result.whatsAppDirection, 'outgoing');
    assert.equal(result.badge, 2);
    assert.equal(result.preview, 'Still coming?');
  }
  assert.equal(read('Still coming?', { direction: 'outgoing' }).whatsAppDirection, 'outgoing');
  assert.equal(read('Thanks', { senders: ['You:'], direction: 'incoming' }).whatsAppDirection, 'outgoing');
  assert.equal(read('Thanks', { direction: 'incoming', markers: [element('Thanks', {}, ['message-out'])] }).whatsAppDirection, 'outgoing');
});

test('only incoming markers on the row or on the actual preview are accepted', () => {
  const body = 'Reminder: bring the spare key';
  assert.equal(read(body, { badge: 0, markers: [element(body, {}, ['message-in'])] }).whatsAppDirection, 'incoming-badge-v2');
  assert.equal(read(body, { badge: 0, markers: [element('Another preview', {}, ['message-in'])] }).whatsAppDirection, 'unknown');
  assert.equal(read(body, { badge: 0, markers: [element(body, {}, ['message-in'], false)] }).whatsAppDirection, 'unknown');
  assert.equal(read(body, { direction: 'garbled', markers: [element(body, {}, ['message-in'])] }).whatsAppDirection, 'unknown');
  assert.equal(read(body, { direction: 'incoming' }).whatsAppSender, '');
});

test('the visible watch forwards direction and structured sender, not a name inferred from body punctuation', () => {
  const group = fixture('Rae:\nYou: spelled correctly?', { direction: 'incoming', senders: ['Rae:'] });
  const live = group.visible().rows[0];
  assert.equal(live.preview, 'Rae: You: spelled correctly?');
  assert.equal(live.whatsAppDirection, 'incoming-badge-v2');
  assert.equal(live.whatsAppSender, 'Rae');
  assert.equal(read('Rae: Hi', { senders: ['Rae:', 'Dev:'], direction: 'incoming' }).whatsAppDirection, 'unknown');
  assert.equal(read('Rae: Hi', { senders: ['Dev:'], direction: 'incoming' }).whatsAppDirection, 'unknown');
  assert.equal(fixture('Thanks', { icons: ['status-check'] }).visible().rows[0].whatsAppDirection, 'outgoing');
});

test('foreground snapshots keep explicit read/outgoing transitions and empty revocations', () => {
  const read = JSON.parse(JSON.stringify(fixture('Rae: Can you review?', { badge: 0, direction: 'incoming', senders: ['Rae'] }).visible()));
  assert.equal(read.whatsAppListScope, 'active');
  assert.equal(read.rows[0].whatsAppListScope, 'active');
  assert.equal(read.rows[0].badge, 0);
  assert.equal(read.rows[0].whatsAppDirection, 'incoming-badge-v2');
  const outgoing = JSON.parse(JSON.stringify(fixture('You: Reviewed', { badge: 0 }).visible()));
  assert.equal(outgoing.rows[0].whatsAppDirection, 'outgoing');
  const empty = JSON.parse(JSON.stringify(fixture('Rae: Old', { overlay: true }).visible()));
  assert.equal(empty.whatsAppListScope, 'archived');
  assert.deepEqual(empty.rows, []);
});

test('both readers require active-list chrome; archive panes, overlays, routes and ambiguous lists withdraw evidence', () => {
  for (const [opts, scope] of [[{ heading: 'Archived' }, 'archived'], [{ paneAttrs: { 'aria-label': 'Archived chats' } }, 'archived'],
    [{ overlay: true }, 'archived'], [{ heading: '' }, 'unknown'], [{ route: '/#archived' }, 'unknown'],
    [{ label: 'Archived chats' }, 'archived'], [{ route: '/send?phone=0' }, 'unknown']]) {
    const f = fixture('Thanks', { direction: 'incoming', ...opts });
    for (const page of [f.page(), f.visible()]) {
      assert.equal(page.whatsAppListScope, scope);
      assert.equal(page.ready, true); // an empty observation can revoke previously cached membership
      assert.equal(page.rows.length, 0);
    }
  }
  const ambiguous = fixture('Thanks', { direction: 'incoming' });
  ambiguous.context.document.body.append(element('', { role: 'grid', 'aria-label': 'Chat list' }));
  assert.equal(ambiguous.page().whatsAppListScope, 'unknown');
});

test('archive hints apply to the chat or shortcut, not arbitrary body text or a command to archive', () => {
  const normal = fixture('I archived yesterday’s notes', { direction: 'incoming' });
  const archiveAction = element('', { 'aria-label': 'Archive chat' }, [], true, 'button').append(element('', { 'data-icon': 'archive' }));
  normal.row.append(archiveAction);
  normal.context.document.body.append(element('', { id: 'main' }).append(element('Archived', { role: 'heading' })));
  for (const page of [normal.page(), normal.visible()]) {
    assert.equal(page.whatsAppListScope, 'active');
    assert.equal(page.rows[0].whatsAppListScope, 'active');
    assert.equal(page.rows[0].whatsAppDirection, 'incoming-badge-v2');
  }
  for (const opts of [{ rowAttrs: { 'data-archived': 'true' } }, { icons: ['status-archived'] },
    { markers: [element('', { 'aria-label': 'Unarchive chat' })] }, { markers: [element('', { 'data-testid': 'archived-badge' })] }, { markers: [element('', { 'aria-label': 'Archived' })] }]) {
    const f = fixture('Thanks', { direction: 'incoming', ...opts });
    assert.equal(f.visible().rows[0].whatsAppListScope, 'archived');
    assert.equal(f.page().rows[0].whatsAppListScope, 'archived');
  }
  assert.equal(read('Thanks', { direction: 'incoming', rowAttrs: { 'data-archived': 'false' } }).whatsAppListScope, 'active');
  for (const opts of [{}, { time: '' }, { icons: ['archive'] }, { markers: [element('', { role: 'button', 'aria-label': 'Archived' })] }]) {
    const summary = fixture('A, B, C', { title: 'Archived', direction: 'incoming', ...opts });
    assert.equal(summary.page().rows.length, 0);
    assert.equal(summary.visible().rows.length, 0);
  }
  const real = fixture('Thanks', { title: 'Archived', direction: 'incoming', markers: [element('Archived', { role: 'gridcell' })] });
  assert.equal(real.page().rows[0].whatsAppListScope, 'active');
  assert.equal(real.visible().rows[0].whatsAppDirection, 'incoming-badge-v2');
});

test('the same incoming row loses and regains membership as its rendered archive state changes', () => {
  const f = fixture('Which gate?', { direction: 'incoming' });
  const scopes = () => [f.page(), f.visible()].map((page) => page.rows[0].whatsAppListScope);
  assert.deepEqual(scopes(), ['active', 'active']);
  f.row.append(element('', { 'data-testid': 'archived-badge' }));
  assert.deepEqual(scopes(), ['archived', 'archived']);
  f.row.children.pop();
  assert.deepEqual(scopes(), ['active', 'active']);
});

test('the visible observer includes attribute-only changes to preview direction metadata', () => {
  const { context } = fixture('Thanks');
  let changed, config;
  context.MutationObserver = class {
    constructor(fn) { changed = fn; }
    observe(target, options) { config = options; }
  };
  assert.equal(vm.runInContext(watch, context), true);
  assert.equal(vm.runInContext(watch, context), false);
  for (const attr of ['data-icon', 'data-message-direction', 'data-testid', 'class', 'data-archived', 'data-is-archived', 'aria-selected']) assert.ok(config.attributeFilter.includes(attr));
  changed();
  assert.equal(vm.runInContext(watch, context), true);
});

test('a saved reader rule narrows both reader lanes without replacing bundled safety checks', () => {
  for (const [preview, markers, expected] of [
    ['Confirmed incoming', [element('Confirmed incoming', { 'data-testid': 'incoming-surface' })], 'incoming-badge-v2'],
    ['Unclear', [], 'unknown'],
    ['Unclear', [element('Something else', { 'data-testid': 'incoming-surface' })], 'unknown'],
    ['Unclear', [element('Unclear', { 'data-testid': 'incoming-surface' }, [], false)], 'unknown'],
    ['Unclear', [element('Unclear', { 'data-testid': 'incoming-surface' }), element('Unclear', { 'data-testid': 'incoming-surface' })], 'unknown'],
    ['Mislabelled', [element('Mislabelled', { 'data-testid': 'incoming-surface' }), element('', { 'data-icon': 'my-own-message' })], 'outgoing'],
    ['You: Actually outgoing', [element('You: Actually outgoing', { 'data-testid': 'incoming-surface' })], 'outgoing'],
  ]) {
    const f = fixture(preview, { markers });
    f.context.LUMO_HINTS.messageReader = { incomingMarker: '[data-testid="incoming-surface"]', outgoingMarker: '[data-icon="my-own-message"]' };
    for (const p of [f.page(), f.visible()]) assert.equal(p.rows[0].whatsAppDirection, expected);
  }
});
