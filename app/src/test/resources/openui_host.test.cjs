// Binding test for the OpenUI host on the vendored lang-core bundle: editing a `$value` re-runs its Query with the new
// arguments and redraws. Run: node --test app/src/test/resources/openui_host.test.cjs
const test = require('node:test'), assert = require('node:assert'), fs = require('fs');
const { load, prompt, kotlin, out } = require('../../../openui/prompt.cjs');

const FLIGHTS = `$from = "SFO"
$to = "JFK"
$date = "2026-12-12"
flights = Query("flights", {from: $from, to: $to, date: $date}, {rows: [], url: ""})
root = Stack([Title(["Flights"]), Title([Field("airport", $from), "→", Field("airport", $to), "·", Field("date", $date)]), Group(@Each(flights.rows, "f", Row(f.airline, f.times + " · " + f.stops, f.price))), Button("Open in Google Flights", @OpenUrl(flights.url))])`;

const tick = () => new Promise(r => setTimeout(r, 20));

test('streamed text draws progressively; a changed binding re-runs its query', async () => {
  const s = load(), calls = [], opened = [], el = { innerHTML: '', addEventListener() {} };
  let card;
  const native = {
    query: (id, tool, args) => { calls.push([tool, args.from]); setTimeout(() => card.answer(id, { rows: [{ airline: `[Test] Air ${args.from}`, times: '07:05 – 15:40', stops: 'Nonstop', price: '$268' }], url: 'https://www.google.com/travel/flights' }), 0); },
    open: url => opened.push(url), ask() {},
  };
  card = s.LumoOpenUI.mount(s.OpenUILang, el, {}, native);
  card.update(FLIGHTS.slice(0, 120), false);
  assert.strictEqual(calls.length, 0);
  card.update(FLIGHTS, true);
  await tick();
  assert.deepStrictEqual(calls, [['flights', 'SFO']]);
  assert.match(el.innerHTML, /\[Test\] Air SFO/);
  assert.match(el.innerHTML, /class="ai-dot"/);
  card.set('$from', 'OAK');
  await Promise.resolve();
  assert.doesNotMatch(el.innerHTML, /\[Test\] Air SFO/, 'no stale rows while the edited query reloads');
  await tick();
  assert.deepStrictEqual(calls[calls.length - 1], ['flights', 'OAK']);
  assert.match(el.innerHTML, /data-ui-field="\$from" data-type="airport" data-value="OAK"/);
  assert.match(el.innerHTML, /\[Test\] Air OAK/);
  assert.match(el.innerHTML, /<button class="ou-primary" data-ou-act="0">Open in Google Flights<\/button>/);
});

test('a count shows its value between − and +, and its minimum when the model never declared it', () => {
  const s = load(), draw = program => { const el = { innerHTML: '', addEventListener() {} }; s.LumoOpenUI.mount(s.OpenUILang, el, {}, { query() {}, open() {}, ask() {} }).update(program, true); return el.innerHTML; };
  assert.match(draw('root = Stack([Title(["Guests", Field("count", $guests, [1, 100])])])\n$guests = 50'), /aria-label="Fewer">−<\/button><span>50<\/span>/);
  assert.match(draw('root = Stack([Title(["Guests", Field("count", $guests, [2, 100])])])'), /data-value="2" data-min="2"[^>]*><button data-ui-step="-1" aria-label="Fewer">−<\/button><span>2<\/span>/);
});

test('model text is escaped', () => {
  const s = load(), el = { innerHTML: '', addEventListener() {} };
  s.LumoOpenUI.mount(s.OpenUILang, el, {}, { query() {}, open() {}, ask() {} }).update('root = Stack([Text("<img src=x onerror=alert(1)>")])', true);
  assert.ok(!el.innerHTML.includes('<img'));
  assert.match(el.innerHTML, /&lt;img/);
});

test('OpenUiPrompt.kt is generated from the current library', () => {
  assert.strictEqual(fs.readFileSync(out, 'utf8'), kotlin(prompt()));
});

test('a bound count shows its declared value and range', () => {
  const s = load(), el = { innerHTML: '', addEventListener() {} };
  s.LumoOpenUI.mount(s.OpenUILang, el, {}, { query() {}, open() {}, ask() {} })
    .update('$amount = 50\nroot = Stack([Title([Field("count", $amount, [0, 10000]), " EUR"])])', true);
  assert.match(el.innerHTML, /data-value="50" data-min="0" data-max="10000"><button[^>]*>−<\/button><span>50<\/span>/);
});
