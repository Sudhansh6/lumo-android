import { BACKGROUND_CONTEXT as ctx } from '@earendil-works/chord/context';
import { createModels } from '@earendil-works/pi-ai/models';
import { fauxAssistantMessage, fauxProvider } from '@earendil-works/pi-ai/providers/faux';
import { AssistantEntry, Harness, createRegistry, defineDoc } from '@earendil-works/pi-durable';
import { IndexedDbStorage } from '@earendil-works/pi-durable/storage/indexeddb';
import { parseWake } from './wire.mjs';

// No network providers, model keys or phone tools. Only deterministic test input.
const faux = fauxProvider(), models = createModels();
const step = () => { faux.appendResponses([step]); return fauxAssistantMessage('EVALUATED'); };
faux.setResponses([step]);
models.setProvider(faux.provider);
const responseCodes = new Set(['EVALUATED','NEEDS_REVIEW','NO_CHANGE']);
const read = r => new Promise((resolve,reject) => {
  r.onsuccess = () => resolve(r.result); r.onerror = () => reject(r.error);
});
function openReceipts() {
  const request = indexedDB.open('lumo-pi-receipts-v1',1);
  request.onupgradeneeded = () => request.result.createObjectStore('receipt');
  return read(request);
}
async function receipts(db, write) {
  const tx = db.transaction('receipt','readwrite', { durability: 'strict' });
  const done = new Promise((resolve,reject) => {
    tx.oncomplete = resolve;
    tx.onabort = () => reject(tx.error ?? new Error('receipt aborted'));
    tx.onerror = () => reject(tx.error);
  });
  const store = tx.objectStore('receipt');
  try {
    const [keys,values] = await Promise.all([read(store.getAllKeys()), read(store.getAll())]);
    const result = write(store,keys,values);
    await done;
    return result;
  } catch (error) {
    try { tx.abort(); } catch {}
    await done.catch(()=>{});
    throw error;
  }
}
const SourceJobs = defineDoc({
  kind:'lumo.source-jobs',version:1,scope:'conversation',history:'latest',fork:'initial',
  initial:()=>({jobs:{}}),checkpointWhen:()=>true,
});
const JOB_AGE=86_400_000, JOB_LIMIT=128;
async function sourceStep(mind,frame,job) {
  const code = await mind.commit(async tx => {
    const now=Date.now();
    if (!parseWake(frame,now)) return null;
    const doc=await tx.doc(SourceJobs,mind.id);
    const jobs=doc.jobs;
    for (const [id,row] of Object.entries(jobs)) if (now-row.created >= JOB_AGE) delete jobs[id];
    const row=jobs[job.occurrence];
    if (row && row.created !== job.revision) return null;
    if (job.kind === 'SOURCE_BEGIN') {
      if (row) return row.phase;
      if (Object.keys(jobs).length >= JOB_LIMIT) return null;
      jobs[job.occurrence]={created:job.revision,phase:'RUN_LOCAL'};
      return 'RUN_LOCAL';
    }
    if (!row || (row.phase !== 'RUN_LOCAL' && row.phase !== job.kind)) return null;
    row.phase=job.kind;
    return row.phase;
  },ctx);
  return code ? ['NEW','LM1','R',job.occurrence,job.generation,job.revision,job.expiry,code].join('|') : null;
}
async function init() {
  const db = await openReceipts();
  const storage = await IndexedDbStorage.open('lumo-pi-harness-v1');
  const harness = await Harness.open(storage,{models,registry:createRegistry()},ctx);
  const model = faux.getModel();
  const mind = await harness.root(ctx,{agent:{model:{provider:model.provider,modelId:model.id}}});
  return {db,mind};
}
let ready, queue = Promise.resolve(), queued = 0;
export async function lumoPiWake(frame,generation,revision) {
  const first = parseWake(frame,Date.now());
  if (!first || first.generation !== generation || first.revision !== revision || queued >= 8) return null;
  queued++;
  const job = queue.then(async () => {
    const {db,mind} = await (ready ??= init());
    if (!parseWake(frame,Date.now())) return null;
    const {occurrence,expiry,purpose} = first;
    if (purpose === 'SOURCE_JOB') return sourceStep(mind,frame,first);
    const prior = await receipts(db,(store,keys,values) => {
      let previous, count = 0;
      for (let i=0; i<keys.length; i++) {
        if (values[i].expiry <= Date.now()) store.delete(keys[i]);
        else { count++; if (keys[i] === occurrence) previous=values[i]; }
      }
      if (previous) return previous.frame === frame ? previous : null;
      if (count >= 256) return null;
      const staged = {frame,expiry,receipt:null};
      store.put(staged,occurrence);
      return staged;
    });
    if (!prior || !parseWake(frame,Date.now())) return null;
    if (prior.receipt) return 'REPLAY|' + prior.receipt;
    let code;
    if (purpose === 'APP_WORK') {
      // Production work is a typed passive entry in Pi's persistent root, not a model turn.
      // Pi request IDs stop a restart between this write and receipt acknowledgment from duplicating it.
      const admitted = await mind.submit({type:'write',requestId:'mind:bridge:'+occurrence,
        entry:{kind:'lumo.work',data:{event:first.kind,revision}}},ctx);
      const done = await admitted.wait(ctx);
      if (done.status !== 'done' || done.type !== 'write' || !parseWake(frame,Date.now())) return null;
      code = 'EVALUATED';
    } else {
      const submission = await mind.submit({type:'input',requestId:'mind:bridge:'+occurrence,
        content:'Review this metadata-only event: '+purpose+'. Reply with exactly one code: EVALUATED, NEEDS_REVIEW, or NO_CHANGE.'},ctx);
      const done = await submission.wait(ctx);
      if (done.status !== 'done' || done.type !== 'input' || !parseWake(frame,Date.now())) return null;
      const entry = await mind.commit(tx => tx.entry(AssistantEntry,done.answer),ctx);
      const parts = entry.model?.[0]?.content?.filter(x => x.type==='text') ?? [];
      code = parts.length===1 ? parts[0].text : null;
      if (!responseCodes.has(code) || !parseWake(frame,Date.now())) return null;
    }
    const receipt = ['LM1','R',occurrence,generation,revision,expiry,code].join('|');
    await receipts(db,store => store.put({...prior,receipt},occurrence));
    return 'NEW|' + receipt;
  }).finally(() => queued--);
  queue = job.catch(()=>{});
  return job;
}
globalThis.lumoPiWake = lumoPiWake;
globalThis.lumoPiReady = (ready = init());
void globalThis.lumoPiReady.catch(()=>{});
