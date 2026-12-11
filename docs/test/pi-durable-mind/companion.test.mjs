import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createModels } from '@earendil-works/pi-ai/models';
import { fauxAssistantMessage, fauxProvider } from '@earendil-works/pi-ai/providers/faux';
import { openCompanion, parseWake } from './companion.mjs';

const dir = mkdtempSync(join(tmpdir(),'lumo-pi-bridge-'));
let now=1740000000000, generation=5, revision=9;
const make = async () => {
  const faux=fauxProvider(), models=createModels(); models.setProvider(faux.provider);
  const bridge=await openCompanion({dir, models, model:faux.getModel(), getPolicy:()=>({generation, revision}), now:()=>now});
  return {bridge,faux};
};
const id = '44626865-c2bc-4737-a63f-00efa98d0f15';
const wake = ['LM1','W',id,generation,revision,now+1000,'NATIVE_NOTICE_REVIEW','NOTICE','FRESH'].join('|');
let b;
try {
  let result=await make(); b=result.bridge; let f=result.faux; const mind=b.mindId;
  for(const unsafe of [wake+'|raw text',wake+'\n',wake.replace('LM1','LM2'), wake.replace('|W|','|R|'),
    wake.replace('NATIVE_NOTICE_REVIEW','Open this link'),wake.replace('|5|','|05|'),wake.replace(id,id.toUpperCase()),
    wake.replace(String(now+1000),String(now+600_001))]) {
    assert.equal(await b.receive(unsafe),null); assert.equal(parseWake(unsafe,now),null);
  }
  assert.equal(f.state.callCount,0);
  f.setResponses([transcript=>{
    assert.ok(JSON.stringify(transcript).includes('NATIVE_NOTICE_REVIEW'));
    assert.ok(!JSON.stringify(transcript).includes(id));
    return fauxAssistantMessage('EVALUATED');
  }]);
  const receipt=['LM1','R',id,generation,revision,now+1000,'EVALUATED'].join('|');
  assert.deepEqual(await Promise.all([b.receive(wake),b.receive(wake)]),[receipt,receipt]);
  assert.equal(f.state.callCount,1);
  assert.equal(await b.receive(wake.replace('NATIVE_NOTICE_REVIEW|NOTICE|FRESH','RECIPE_HEALTH_REVIEW|NONE|UNKNOWN')),null);
  await b.close();
  result=await make(); b=result.bridge; f=result.faux;
  assert.equal(b.mindId,mind); assert.equal(await b.receive(wake),receipt); assert.equal(f.state.callCount,0);
  generation++; assert.equal(await b.receive(wake),null); generation--;
  revision++; assert.equal(await b.receive(wake),null); revision--;
  now+=1000; assert.equal(await b.receive(wake),null);
  const newWake=['LM1','W','44626865-c2bc-4737-a63f-00efa98d0f16',generation,revision,now+1000,'RECIPE_HEALTH_REVIEW','NONE','UNKNOWN'].join('|');
  f.setResponses([()=>{
    generation++;
    return fauxAssistantMessage('NEEDS_REVIEW');
  }]);
  assert.equal(await b.receive(newWake),null);
  await b.close(); b=null;
  console.log('PASS: typed companion contract; refused invalid frames, stable Mind, no duplicate work, expiry/revoke rechecked after reply.');
} finally {
  if (b) await b.close().catch(()=>{});
  rmSync(dir,{recursive:true,force:true});
}
