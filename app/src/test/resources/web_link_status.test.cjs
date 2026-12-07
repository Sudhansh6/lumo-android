// Run with node --test app/src/test/resources/web_link_status.test.cjs; invented DOM only.
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const script = readFileSync(join(__dirname, '../../main/assets/connectors/link-status.js'), 'utf8');

function stage({ heading, qr, list, outside, readyState = 'complete' }) {
  function element(values) {
    return { offsetWidth: 160, offsetHeight: 160, getClientRects: () => [1], closest: () => null,
      getAttribute: () => '', querySelector: () => null, ...values };
  }
  return vm.runInNewContext(script, { LUMO_HINTS: { listLabel: 'Chat list' }, window: { innerWidth: 400, innerHeight: 650 }, document: {
    body: { querySelector: () => qr || null }, readyState,
    querySelectorAll(selector) {
      if (selector === '[aria-label]') return list ? [element({ getAttribute: () => 'Chat list', querySelector: () => ({}) })] : [];
      if (selector.startsWith('h1')) return heading ? [element({ innerText: heading })] : [];
      if (selector.startsWith('canvas')) return qr ? [element({ tagName: 'CANVAS', getBoundingClientRect: () =>
        outside ? { left: 800, right: 960, top: 10, bottom: 170 } : { left: 10, right: 170, top: 10, bottom: 170 } })] : [];
      return [];
    },
  } });
}

test('only fixed statuses describe public link-screen fixtures', () => {
  assert.equal(stage({ readyState: 'loading' }), 'LOADING');
  assert.equal(stage({}), 'EMPTY');
  assert.equal(stage({ heading: 'Scan the QR code' }), 'PAIRING_PAGE');
  assert.equal(stage({ heading: 'Scan the QR code', qr: true }), 'QR_IN_VIEWPORT');
  assert.equal(stage({ heading: 'Scan the QR code', qr: true, outside: true }), 'QR_OUTSIDE_VIEWPORT');
  assert.equal(stage({ list: true }), 'LINKED_LIST');
  assert.equal(stage({ heading: 'Update your browser' }), 'UNSUPPORTED_BROWSER');
  assert.equal(stage({ heading: 'Unable to link this device' }), 'PAIRING_FAILED');
});
