import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {mkdtempSync, readFileSync, writeFileSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {DatabaseSync} from 'node:sqlite';
import {BACKGROUND_CONTEXT as ctx} from '@earendil-works/chord/context';
import {createModels} from '@earendil-works/pi-ai/models';
import {fauxAssistantMessage, fauxProvider} from '@earendil-works/pi-ai/providers/faux';
import {AssistantEntry, createRegistry, Harness} from '@earendil-works/pi-durable';
import {openNodeSqliteStorage} from '@earendil-works/pi-durable/storage/sqlite/node';

const event = 'fixture:direct:revision-1';
const requestId = 'lumo:event:fixture-direct-revision-1';
const answer = 'surface:direct-actionable';
const safeEvent = 'Synthetic event fields: actionable=true, direct=true, unread=true.';
const stages = ['crash-during-generation', 'crash-after-commit', 'reopen-and-replay'];
function runParent() {
  const dir = mkdtempSync(join(tmpdir(), 'lumo-pi-durable-'));
  try {
    for (const [i, stage] of stages.entries()) {
      const child = spawnSync(process.execPath, [fileURLToPath(import.meta.url), stage, dir], {
        encoding:'utf8', timeout:20000, env:{PATH:process.env.PATH, HOME:dir},
      });
      if (child.error) throw child.error;
      assert.equal(child.status, [73,74,0][i], child.stdout+child.stderr);
      if (child.stdout) process.stdout.write(child.stdout);
    }
    console.log('PASS: Pi Durable recovery; independent Mind and Chat IDs; one replay-safe local receipt. No network provider.');
  } finally { rmSync(dir,{recursive:true,force:true}); }
}
async function runChild(stage,dir) {
  const faux = fauxProvider();
  const models = createModels(); models.setProvider(faux.provider);
  const model = faux.getModel();
  const agent = {model:{provider:model.provider,modelId:model.id}};
  const h = await Harness.open(await openNodeSqliteStorage(join(dir,'harness.sqlite')), {models,registry:createRegistry()}, ctx);
  const mind = await h.root(ctx,{agent});
  const idsFile = join(dir,'identity.json');
  const rules = new DatabaseSync(join(dir,'lumo.sqlite'));
  rules.exec('PRAGMA synchronous=FULL; CREATE TABLE IF NOT EXISTS receipts(event TEXT PRIMARY KEY, decision TEXT NOT NULL);');
  const appendReceipt = d => rules.prepare('INSERT OR IGNORE INTO receipts(event,decision) VALUES (?,?)').run(event,d);
  const ask = (convo, content, key) => convo.submit({type:'input',content,requestId:key},ctx);
  const settledText = async (convo, job) => {
    const settled = await job.wait(ctx);
    assert.equal(settled.status,'done',JSON.stringify(settled));
    assert.equal(settled.type,'input');
    const entry = await convo.commit(tx=>tx.entry(AssistantEntry,settled.answer),ctx);
    return entry.model[0].content.filter(x=>x.type==='text').map(x=>x.text).join('');
  };
  if(stage==='crash-during-generation') {
    faux.setResponses([fauxAssistantMessage('isolated-chat-ok')]);
    const chat = await h.createConversation({ownership:{kind:'ownerless'},agent},ctx);
    assert.notEqual(chat.id,mind.id);
    assert.equal(await settledText(chat,await ask(chat,'Synthetic USER_CHAT_ONLY token.','fixture-chat')),'isolated-chat-ok');
    writeFileSync(idsFile,JSON.stringify({mind:mind.id,chat:chat.id}),{mode:0o600});
    faux.setResponses([()=>process.exit(73)]);
    await (await ask(mind,safeEvent,requestId)).wait(ctx);
    throw Error('generation did not reach crash fixture');
  }
  const ids = JSON.parse(readFileSync(idsFile,'utf8'));
  assert.equal(mind.id,ids.mind);
  const chat = await h.conversation(ids.chat,ctx);
  assert.equal(chat.id,ids.chat);
  assert.notEqual(mind.id,chat.id);
  if(stage==='crash-after-commit') {
    faux.setResponses([(transcript)=>{
      const t=JSON.stringify(transcript);
      assert.ok(t.includes(safeEvent));
      assert.ok(!t.includes('USER_CHAT_ONLY'));
      return fauxAssistantMessage(answer);
    }]);
    h.resume();
    const job = await ask(mind,safeEvent,requestId);
    assert.equal(await settledText(mind,job),answer);
    assert.equal(faux.state.callCount,1);
    assert.equal(appendReceipt(answer).changes,1);
    writeFileSync(join(dir,'submission.json'),JSON.stringify(job.id),{mode:0o600});
    process.exit(74);
  }
  const job = await ask(mind,safeEvent,requestId);
  assert.equal(job.id,JSON.parse(readFileSync(join(dir,'submission.json'),'utf8')));
  assert.equal(await settledText(mind,job),answer);
  assert.equal(appendReceipt(answer).changes,0);
  const receipt = rules.prepare('SELECT event,decision FROM receipts').all();
  assert.deepEqual(receipt.map(r=>({...r})),[{event,decision:answer}]);
  assert.equal(faux.state.callCount,0);
  console.log('Restart reads one committed receipt; duplicate wake makes zero model calls.');
  rules.close(); await h.close(ctx);
}
const [stage,dir]=process.argv.slice(2);
if(!stage) runParent(); else { assert.ok(stages.includes(stage)); await runChild(stage,dir); }
