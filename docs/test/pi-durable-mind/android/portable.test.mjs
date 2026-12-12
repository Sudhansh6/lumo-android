import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createHash,randomUUID} from 'node:crypto';
import {once} from 'node:events';
import {mkdtemp,readFile,rm} from 'node:fs/promises';
import {createServer} from 'node:http';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {setTimeout as sleep} from 'node:timers/promises';

const [chrome,assetPath] = process.argv.slice(2);
const bundle = await readFile(assetPath, 'utf8');
assert.equal(/<\/script/i.test(bundle),false);
const digest = createHash('sha256').update(bundle,'utf8').digest('base64');
const csp = "default-src 'none'; script-src 'sha256-" + digest + "'; connect-src 'none'; " +
  "frame-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'";
const html = `<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="${csp}"><script>${bundle}</script>`;
const profile = await mkdtemp(join(tmpdir(),'lumo-pi-chrome-'));
const blocked = [];
const server = createServer((req,res) => {
  if (req.url === '/mind.html') return res.writeHead(200,{'Content-Type':'text/html'}).end(html);
  blocked.push(req.url);
  res.writeHead(403).end();
});
await new Promise(resolve => server.listen(0,'127.0.0.1',resolve));
const url = 'http://127.0.0.1:' + server.address().port + '/mind.html';
async function until(check) {
  for(let i=0;i<100;i++) { try { const value=await check(); if(value) return value; } catch{} await sleep(100); }
  throw Error('Browser not ready');
}
async function browser(fn, signal = 'SIGTERM') {
  await rm(join(profile,'DevToolsActivePort'),{force:true});
  const child = spawn(chrome,['--headless','--no-sandbox','--disable-gpu','--no-first-run','--remote-debugging-port=0',`--user-data-dir=${profile}`,'about:blank'],{stdio:'ignore'});
  const exited = once(child,'exit');
  let ws;
  try {
    const dev = await until(async () => {
      const [p] = (await readFile(join(profile,'DevToolsActivePort'),'utf8')).split('\n');
      const pages = await (await fetch('http://127.0.0.1:' + p + '/json/list')).json();
      return pages.find(x => x.type === 'page')?.webSocketDebuggerUrl;
    });
    ws = new WebSocket(dev);
    await once(ws,'open');
    let seq=0;
    const waiting = new Map();
    ws.addEventListener('message',({data}) => {const reply=JSON.parse(data); const call=waiting.get(reply.id); if(call){waiting.delete(reply.id); call(reply);} });
    const rpc = (method,params={}) => new Promise((resolve,reject) => {
      const id=++seq, timeout=setTimeout(() => {waiting.delete(id); reject(Error('CDP timeout'));},10000);
      waiting.set(id,reply => {clearTimeout(timeout); if(reply.error) reject(Error(reply.error.message)); else resolve(reply.result);});
      ws.send(JSON.stringify({id,method,params}));
    });
    const run = async expression => {
      const r=await rpc('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});
      if(r.exceptionDetails) throw Error(r.exceptionDetails.exception?.description ?? r.exceptionDetails.text);
      return r.result.value;
    };
    await rpc('Page.navigate',{url});
    await until(() => run("typeof globalThis.lumoPiWake==='function'"));
    await run('globalThis.lumoPiReady.then(()=>true)');
    await fn(run);
  } finally {ws?.close(); child.kill(signal); await exited;}
}
const id = randomUUID(), expiry = Date.now() + 120_000;
const frame = `LM1|W|${id}|3|7|${expiry}|NATIVE_NOTICE_REVIEW|NOTICE|FRESH`;
const receipt = `LM1|R|${id}|3|7|${expiry}|EVALUATED`;
const liveId = randomUUID();
const liveFrame = `LM1|W|${liveId}|2|7|${expiry}|APP_WORK|HOME_REVIEW|FRESH`;
const liveReceipt = `LM1|R|${liveId}|2|7|${expiry}|EVALUATED`;
const jobId = randomUUID(), homeId=randomUUID(), memoryId=randomUUID(), chatPlan=randomUUID(), homePlan=randomUUID(), laterHome=randomUUID(), quietFirst=randomUUID(), quietSecond=randomUUID(), voicePlan=randomUUID(), created = Date.now();
const jobFrame = (kind, job=jobId, time=created) => `LM1|W|${job}|3|${time}|${Date.now()+110_000}|${kind.startsWith('REASON')?'REASON_JOB':kind.startsWith('HOME')?'HOME_JOB':kind.startsWith('MEMORY')?'MEMORY_JOB':'SOURCE_JOB'}|${kind}|FRESH`;
const sourceStep = async (run, kind, job=jobId, time=created) => {
  const frame = jobFrame(kind,job,time);
  const reply = await wake(run,frame,3,time);
  return reply === null ? null : reply.split('|').at(-1);
};
const wake = (run,s,g=3,r=7) => run(`globalThis.lumoPiWake(${JSON.stringify(s)},${g},${r})`);
const count = run => run(`new Promise((ok,fail)=>{const s=indexedDB.open('lumo-pi-harness-v1');
  s.onerror=()=>fail(s.error); s.onsuccess=()=>{const db=s.result; const r=db.transaction('submissions').objectStore('submissions').count();
  r.onsuccess=()=>{db.close();ok(r.result)};r.onerror=()=>{db.close();fail(r.error)}}})`);
try {
  await browser(async run => {
    assert.equal(await run("fetch('/should-never-reach-server').then(()=>false,()=>true)"),true);
    assert.equal(await wake(run,frame,2),null);
    assert.equal(await wake(run,frame+'\n'),null);
    assert.equal(await wake(run,frame),'NEW|' + receipt);
    assert.equal(await wake(run,liveFrame,2,7),'NEW|' + liveReceipt);
    assert.equal(await wake(run,liveFrame.replace('|2|7|','|3|7|')),null);
    assert.equal(await sourceStep(run,'SOURCE_SYNCED'),null); // terminal state cannot admit a job
    assert.equal(await sourceStep(run,'SOURCE_BEGIN'),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'SOURCE_BEGIN'),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_APPLIED',homeId),null);
    assert.equal(await sourceStep(run,'HOME_BEGIN',homeId),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_BEGIN',jobId),null);
    assert.equal(await sourceStep(run,'MEMORY_REVIEWED',memoryId),null);
    assert.equal(await sourceStep(run,'MEMORY_BEGIN',memoryId),'RUN_LOCAL'); // an occurrence cannot change capability
    assert.equal(await sourceStep(run,'HOME_BEGIN',quietFirst),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_QUIET',quietFirst),'HOME_QUIET');
    assert.equal(await sourceStep(run,'REASON_RETURNED',chatPlan),null);
    assert.equal(await sourceStep(run,'REASON_CHAT',chatPlan),'REASON_PERMIT');
    assert.equal(await sourceStep(run,'REASON_VOICE',voicePlan),'REASON_PERMIT');
    assert.equal(await sourceStep(run,'REASON_CHAT',chatPlan),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',homePlan),'REASON_PERMIT');
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',laterHome),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'SOURCE_BEGIN',chatPlan),null);
    assert.equal(await count(run),2); // plan transitions do not call a model
  }, 'SIGKILL');
  await browser(async run => {
    assert.equal(await wake(run,frame),'REPLAY|' + receipt);
    assert.equal(await wake(run,liveFrame,2,7),'REPLAY|' + liveReceipt);
    assert.equal(await count(run),2);
    assert.equal(await sourceStep(run,'SOURCE_BEGIN'),'RUN_LOCAL'); // process killed while work was in flight
    assert.equal(await sourceStep(run,'SOURCE_BEGIN',jobId,created-1),null);
    assert.equal(await sourceStep(run,'SOURCE_SYNCED'),'SOURCE_SYNCED');
    assert.equal(await sourceStep(run,'SOURCE_FAILED'),null);
    assert.equal(await sourceStep(run,'HOME_BEGIN',homeId),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_APPLIED',homeId),'HOME_APPLIED');
    assert.equal(await sourceStep(run,'MEMORY_BEGIN',memoryId),'RUN_LOCAL');
    const quiet1=randomUUID();
    assert.equal(await sourceStep(run,'HOME_BEGIN',quiet1),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_QUIET',quiet1),'HOME_QUIET');
    assert.equal(await sourceStep(run,'HOME_BEGIN',quietSecond),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_QUIET',quietSecond),'HOME_QUIET');
    assert.equal(await sourceStep(run,'HOME_QUIET',quietSecond),'HOME_QUIET'); // Replay is not another sample.
    assert.equal(await sourceStep(run,'MEMORY_REVIEWED',memoryId),'MEMORY_REVIEWED');
    assert.equal(await wake(run,frame.replace('NATIVE_NOTICE_REVIEW|NOTICE|FRESH','RECIPE_HEALTH_REVIEW|NONE|UNKNOWN')),null);
    const id2 = randomUUID();
    assert.equal(await wake(run,frame.replace(id,id2)),'NEW|' + receipt.replace(id,id2));
    assert.equal(await sourceStep(run,'REASON_CHAT',chatPlan),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_VOICE',voicePlan),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',homePlan),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',laterHome),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_RETURNED',chatPlan),'REASON_RETURNED');
    assert.equal(await sourceStep(run,'REASON_INTERRUPTED',homePlan),'REASON_INTERRUPTED');
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',laterHome),'REASON_WITHHELD');
    assert.equal(await count(run),3);
  }, 'SIGKILL');
  await browser(async run => {
    assert.equal(await sourceStep(run,'SOURCE_BEGIN'),'SOURCE_SYNCED'); // do not repeat a completed read
    assert.equal(await sourceStep(run,'SOURCE_SYNCED'),'SOURCE_SYNCED');
    assert.equal(await sourceStep(run,'SOURCE_BLOCKED'),null);
    assert.equal(await sourceStep(run,'HOME_BEGIN',quietSecond),'HOME_QUIET');
    const third=randomUUID();
    assert.equal(await sourceStep(run,'HOME_BEGIN',third),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_QUIET',third),'HOME_BACKOFF');
    assert.equal(await sourceStep(run,'HOME_BEGIN',third),'HOME_BACKOFF');
    assert.equal(await sourceStep(run,'HOME_SUPERSEDED',third),null);
    const useful=randomUUID();
    assert.equal(await sourceStep(run,'HOME_BEGIN',useful),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_APPLIED',useful),'HOME_APPLIED');
    const afterUseful=randomUUID();
    assert.equal(await sourceStep(run,'HOME_BEGIN',afterUseful),'RUN_LOCAL');
    assert.equal(await sourceStep(run,'HOME_QUIET',afterUseful),'HOME_QUIET');
    assert.equal(await sourceStep(run,'MEMORY_BEGIN',memoryId),'MEMORY_REVIEWED');
    assert.equal(await sourceStep(run,'MEMORY_SKIPPED',memoryId),null);
    assert.equal(await sourceStep(run,'SOURCE_BEGIN',randomUUID(),created-86_400_000),null);
    assert.equal(await sourceStep(run,'REASON_HOME_AUTO',laterHome),'REASON_WITHHELD');
    assert.equal(await sourceStep(run,'REASON_INTERRUPTED',chatPlan),null);
    assert.equal(await sourceStep(run,'REASON_CHAT',randomUUID(),created-600_000),null);
    assert.equal(await sourceStep(run,'REASON_HOME_MANUAL',randomUUID()),'REASON_PERMIT');
    assert.equal(await count(run),3);
  });
  assert.deepEqual(blocked.filter(path => path !== '/favicon.ico'), []);
  console.log('Pi Durable resumed running source, Home, and memory jobs and replayed their terminal results across three browser processes without a model submission.');
} finally {
  server.close();
  await rm(profile,{recursive:true,force:true});
}
