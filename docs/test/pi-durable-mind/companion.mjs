import { DatabaseSync } from 'node:sqlite';
import { join } from 'node:path';
import { BACKGROUND_CONTEXT as ctx } from '@earendil-works/chord/context';
import { AssistantEntry, Harness, createRegistry } from '@earendil-works/pi-durable';
import { openNodeSqliteStorage } from '@earendil-works/pi-durable/storage/sqlite/node';

const purposeCodes = new Set(['NATIVE_NOTICE_REVIEW', 'RECIPE_HEALTH_REVIEW']);
const outcomes = new Set(['EVALUATED', 'NEEDS_REVIEW', 'NO_CHANGE']);
const occurrenceId = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const canonicalNumber = s => /^[1-9][0-9]{0,17}$/.test(s) && Number.isSafeInteger(Number(s)) ? Number(s) : null;

export function parseWake(frame, now) {
  if (typeof frame !== 'string' || !/^[!-~]{1,128}$/.test(frame) || !Number.isSafeInteger(now) || now < 1) return null;
  const bits = frame.split('|');
  if (bits.length !== 9 || bits[0] !== 'LM1' || bits[1] !== 'W' || !occurrenceId.test(bits[2]) || !purposeCodes.has(bits[6])) return null;
  const validKind = bits[6] === 'NATIVE_NOTICE_REVIEW' ? bits[7] === 'NOTICE' && bits[8] === 'FRESH' : bits[7] === 'NONE' && bits[8] === 'UNKNOWN';
  if (!validKind) return null;
  const generation = canonicalNumber(bits[3]);
  const revision = canonicalNumber(bits[4]);
  const expiry = canonicalNumber(bits[5]);
  if (!generation || !revision || !expiry || expiry <= now || expiry - now > 600_000) return null;
  return { occurrence: bits[2], generation, revision, expiry, purpose: bits[6] };
}

function assistantCode(entry) {
  const parts = entry.model?.[0]?.content?.filter(x => x.type === 'text') ?? [];
  const value = parts.length === 1 ? parts[0].text : '';
  return outcomes.has(value) ? value : null;
}

// One trusted process per state directory. No HTTP listener or provider client in this proof.
// In production the Android validator and pairing checks must precede any call into this function.
export async function openCompanion({ dir, models, model, getPolicy, now = Date.now }) {
  const h = await Harness.open(await openNodeSqliteStorage(join(dir, 'harness.sqlite')), {
    models, registry: createRegistry(),
  }, ctx);
  const mind = await h.root(ctx, { agent: { model: { provider: model.provider, modelId: model.id } } });
  const db = new DatabaseSync(join(dir, 'companion.sqlite'));
  db.exec('PRAGMA synchronous=FULL; CREATE TABLE IF NOT EXISTS mind_receipt (token TEXT PRIMARY KEY, frame TEXT NOT NULL, receipt TEXT, expiry INTEGER NOT NULL);');
  const load = db.prepare('SELECT frame,receipt FROM mind_receipt WHERE token=?');
  const stage = db.prepare('INSERT OR IGNORE INTO mind_receipt(token,frame,expiry) VALUES (?,?,?)');
  const save = db.prepare('UPDATE mind_receipt SET receipt=? WHERE token=? AND frame=? AND receipt IS NULL');
  const prune = db.prepare('DELETE FROM mind_receipt WHERE expiry<=?');
  const count = db.prepare('SELECT count(*) AS size FROM mind_receipt');
  const valid = e => {
    const p = getPolicy();
    return p?.generation === e.generation && p?.revision === e.revision && e.expiry > now();
  };
  let queue = Promise.resolve();
  let queued = 0;
  async function run(frame) {
    const e = parseWake(frame, now());
    if (!e || !valid(e)) return null;
    prune.run(now());
    const previous = load.get(e.occurrence);
    if (previous && previous.frame !== frame) return null;
    if (previous?.receipt) return previous.receipt;
    if (!previous && count.get().size >= 256) return null;
    stage.run(e.occurrence, frame, e.expiry);
    const job = await mind.submit({ type: 'input', requestId: 'mind:bridge:' + e.occurrence,
      content: 'Review this metadata-only event: ' + e.purpose +
        '. Reply with exactly one code: EVALUATED, NEEDS_REVIEW, or NO_CHANGE.' }, ctx);
    const done = await job.wait(ctx);
    if (done.status !== 'done' || done.type !== 'input' || !valid(e)) return null;
    const entry = await mind.commit(tx => tx.entry(AssistantEntry, done.answer), ctx);
    const code = assistantCode(entry);
    if (!code || !valid(e)) return null;
    const receipt = ['LM1','R',e.occurrence,e.generation,e.revision,e.expiry,code].join('|');
    save.run(receipt, e.occurrence, frame);
    return load.get(e.occurrence)?.receipt ?? null;
  }
  return {
    mindId: mind.id,
    receive(frame) {
      if (queued >= 8 || !parseWake(frame, now())) return Promise.resolve(null);
      queued++;
      const result = queue.then(() => run(frame)).finally(() => { queued--; });
      queue = result.catch(() => {});
      return result;
    },
    async close() { await queue; db.close(); await h.close(ctx); },
  };
}
