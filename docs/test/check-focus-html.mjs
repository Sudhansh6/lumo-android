// Node 22+ and Chrome. Input must be synthetic rendered HTML from LauncherHtmlTest.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {mkdtemp, readFile, rm, writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join, resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';
import {once} from 'node:events';

const [chrome, file, output] = process.argv.slice(2);
assert(chrome && file && output, 'usage: node check-focus-html.mjs <chrome> <fixture.html> <output.png>');
const profile = await mkdtemp(join(tmpdir(), 'lumo-shell-chrome-'));
const child = spawn(chrome, ['--headless', '--no-first-run', '--disable-background-networking', '--disable-extensions',
  '--remote-debugging-port=0', `--user-data-dir=${profile}`, pathToFileURL(resolve(file)).href], {stdio: 'ignore'});
const exited = once(child, 'exit');
let socket;
try {
  let port;
  for (let i = 0; i < 100 && !port; i++) {
    try { port = (await readFile(join(profile, 'DevToolsActivePort'), 'utf8')).split('\n')[0]; }
    catch { await delay(100); }
  }
  assert(port, 'Chrome did not start');
  const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  const page = targets.find(t => t.type === 'page' && t.url.startsWith('file:'));
  assert(page, 'synthetic fixture not found');
  socket = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((yes, no) => { socket.addEventListener('open', yes, {once: true}); socket.addEventListener('error', no, {once: true}); });
  let id = 0;
  const pending = new Map();
  socket.addEventListener('message', e => {
    const msg = JSON.parse(e.data);
    if (!pending.has(msg.id)) return;
    const {yes, no} = pending.get(msg.id); pending.delete(msg.id);
    msg.error ? no(new Error(msg.error.message)) : yes(msg.result);
  });
  const call = (method, params = {}) => new Promise((yes, no) => {
    const serial = ++id; pending.set(serial, {yes, no}); socket.send(JSON.stringify({id: serial, method, params}));
  });
  const evaluate = async expression => (await call('Runtime.evaluate', {expression, returnByValue: true})).result.value;
  await call('Emulation.setDeviceMetricsOverride', {width: 360, height: 740, deviceScaleFactor: 3, mobile: true});
  for (let i = 0; i < 100 && !(await evaluate('!!document.querySelector("details summary")')); i++) await delay(50);
  const point = await evaluate(`(() => { const d=document.querySelector('details'); const r=d.querySelector('summary').getBoundingClientRect(); return {x:r.x+r.width/2,y:r.y+r.height/2,open:d.open,hidden:d.querySelector('[data-shell-button]').getClientRects().length===0}; })()`);
  assert.equal(point.open, false); assert.equal(point.hidden, true);
  await call('Input.dispatchMouseEvent', {type: 'mousePressed', x: point.x, y: point.y, button:'left', clickCount:1});
  await call('Input.dispatchMouseEvent', {type: 'mouseReleased', x: point.x, y: point.y, button:'left', clickCount:1});
  const state = await evaluate(`(() => { const d=document.querySelector('details');return {open:d.open,labels:[...d.querySelectorAll('[data-shell-button]')].filter(e=>e.getClientRects().length).map(e=>e.textContent),links:document.querySelectorAll('a').length,overflow:document.documentElement.scrollWidth>innerWidth};})()`);
  assert.equal(state.open, true); assert.deepEqual(state.labels, ['Rename','Edit what it includes','Unpin','Merge with…','Delete']);
  assert.equal(state.links, 0); assert.equal(state.overflow, false);
  const shot = await call('Page.captureScreenshot', {format:'png',captureBeyondViewport:false});
  await writeFile(output, Buffer.from(shot.data, 'base64'));
  console.log('Focus menu opens on click, exposes five inert preview controls, no horizontal overflow.');
} finally {
  socket?.close(); child.kill(); await Promise.race([exited, delay(1000)]); await rm(profile, {recursive:true,force:true});
}
