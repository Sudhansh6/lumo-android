// Run with node --test app/src/test/resources/web_watch.test.cjs. Invented DOM, no network.
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');

const dir = join(__dirname, '../../main/assets/connectors');
const watch = readFileSync(join(dir, 'watch.js'), 'utf8');
const generic = readFileSync(join(dir, 'generic.js'), 'utf8');
const sample = `if (${watch}) { ${generic} }`;

test('an open named list produces a changed snapshot and idle ticks do not re-read', () => {
  const observers = [];
  let extractionCount = 0;
  const body = { innerText: '[Test] chats', querySelectorAll: () => [] };
  const list = {
    offsetWidth: 1,
    tagName: 'DIV',
    getAttribute: () => 'Chat list',
    querySelector: () => row,
    querySelectorAll: () => [row],
  };
  const row = {
    innerText: '[Test] Asha\n10:12\n[Test] Hello', offsetWidth: 1, parentElement: { closest: () => list },
    querySelector: () => null, querySelectorAll: () => [], matches: () => false, contains: () => false,
  };
  const box = vm.createContext({
    window: {}, location: { href: 'https://chat.example.test/inbox' },
    LUMO_HINTS: { mode: 'list', listLabel: 'Chat list', maxRows: 30 },
    document: { body, readyState: 'interactive', title: '[Test] chats', querySelector: () => null, querySelectorAll(selector) {
      if (selector.includes('[role="grid"]')) { extractionCount++; return [list]; }
      return selector === '[aria-label]' ? [list] : [];
    } },
    MutationObserver: class {
      constructor(changed) { this.changed = changed; observers.push(this); }
      observe() { this.running = true; }
      disconnect() { this.running = false; }
    },
  });
  assert.equal(vm.runInContext(sample, box), undefined);
  assert.equal(observers.length, 0);
  box.document.readyState = 'complete';
  assert.equal(vm.runInContext(sample, box).rows[0].preview, '[Test] Hello');
  assert.equal(vm.runInContext(sample, box), undefined);
  assert.equal(extractionCount, 1);
  row.innerText = '[Test] Asha\n10:13\n[Test] New message\n1';
  observers[0].changed();
  observers[0].changed();
  const updated = vm.runInContext(sample, box);
  assert.equal(updated.rows[0].badge, 1);
  assert.equal(updated.rows[0].preview, '[Test] New message');
  assert.equal(vm.runInContext(sample, box), undefined);
  assert.equal(extractionCount, 2);
  box.document.body = { ...body };
  assert.equal(vm.runInContext(sample, box).rows[0].preview, '[Test] New message');
  assert.equal(observers[0].running, false);
  assert.equal(observers[1].running, true);
});
