// Run with node --test docs/test/focus-viewport.cjs. Exercises the real ShellNav Home patch with layout fixtures.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/genui/shell.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function surface(initial) {
  const listeners = new Map();
  const window = {scrollY: initial.y, innerHeight: 700, addEventListener() {}, scrollTo(_, top) { this.scrollY = top; }};
  function layout({x = 0, sectionY = 700, cards = ['kiln', 'glaze', 'loom'], step = 170, unpinnedOpen = false}) {
    const page = (id, hidden) => ({hidden, getAttribute: key => key === 'data-page-id' ? id : null});
    const home = page('home', false);
    const thread = page('thread-fixture', true);
    const details = {open: unpinnedOpen};
    const section = {getBoundingClientRect: () => home.hidden
      ? {top: 0, bottom: 0} : {top: sectionY - window.scrollY, bottom: sectionY + 250 - window.scrollY}};
    const row = {
      get scrollLeft() { return x; }, set scrollLeft(value) { x = Math.max(0, value); },
      get clientWidth() { return home.hidden ? 0 : 300; }, dataset: {focusRow: 'pinned'}, getBoundingClientRect: () => ({left: 0}),
      querySelectorAll: () => cards.map((id, i) => ({dataset: {focus: id}, getBoundingClientRect: () => ({left: i * step - row.scrollLeft})}))
    };
    return {home, thread, details, section, row};
  }
  let current = layout(initial);
  const root = {getElementsByTagName: () => [], set innerHTML(next) { current = layout(JSON.parse(next)); }};
  const document = {
    documentElement: {classList: {toggle() {}}},
    addEventListener: (name, callback) => listeners.set(name, [...(listeners.get(name) || []), callback]),
    getElementById: () => root,
    querySelector: selector => ({'[data-focus-unpinned]': current.details, '[data-focus-section]': current.section,
      '[data-page-id="home"]:not([hidden])': current.home.hidden ? null : current.home})[selector] || null,
    querySelectorAll: selector => ({'.page': [current.home, current.thread], '[data-focus-row]': [current.row]})[selector] || []
  };
  vm.runInNewContext(script, {document, window, MutationObserver: class { observe() {} }, requestAnimationFrame: f => f(), setInterval() {}});
  return {
    window, state: () => current,
    update(next) { assert.equal(window.lumoPatch(JSON.stringify(next)), 1); },
    openThread() {
      const button = {dataset: {open: 'thread-fixture'}};
      for (const callback of listeners.get('click')) callback({target: {closest: selector => selector === 'button' ? button : null}});
    }
  };
}

test('editing while a Focus is open keeps its Home card and viewport offset', () => {
  const home = surface({y: 620, x: 170, unpinnedOpen: true});
  home.update({sectionY: 750, step: 180});
  assert.equal(home.window.scrollY, 670); // Section is still 80px below viewport top.
  assert.equal(home.state().row.scrollLeft, 180); // The second card is still at the same edge.
  assert.equal(home.state().details.open, true);
});

test('deleting while on Home keeps the viewport at the next visible pin', () => {
  const home = surface({y: 620, x: 0});
  home.update({cards: ['glaze', 'loom']});
  assert.equal(home.window.scrollY, 620);
  assert.equal(home.state().row.scrollLeft, 0);
});

test('a refresh does not dismiss an open thread or overwrite its Home back position', () => {
  const home = surface({y: 250, x: 170});
  home.openThread();
  home.window.scrollY = 55;
  home.update({});
  assert.equal(home.state().home.hidden, true);
  assert.equal(home.state().thread.hidden, false);
  assert.equal(home.window.scrollY, 55);
  home.window.lumoBack();
  assert.equal(home.state().home.hidden, false);
  assert.equal(home.window.scrollY, 250);
});
