import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {randomBytes,randomUUID} from 'node:crypto';
import {mkdtemp,readFile,rm} from 'node:fs/promises';
import https from 'node:https';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {openHost} from './host.mjs';

const dir=await mkdtemp(join(tmpdir(),'lumo-pi-host-'));
let host;
try {
  const c=join(dir,'cert.pem'),k=join(dir,'key.pem');
  execFileSync('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
    '-addext','subjectAltName=IP:127.0.0.1','-keyout',k,'-out',c],{stdio:'ignore'});
  const cert=await readFile(c),key=await readFile(k),token=randomBytes(32).toString('hex');
  const config={dir:join(dir,'state'),cert,key,token,generation:3,revision:7};
  async function call(body, {auth=token,method='POST',path='/v1/wake',ca=cert}={}) {
    return new Promise((done, reject)=>{
      const req=https.request({host:'127.0.0.1',port:host.port,method,path,ca,headers:{Authorization:'Bearer '+auth}},res=>{
        let body='';res.setEncoding('ascii');res.on('data',s=>body+=s);res.on('end',()=>done([res.statusCode,body]));
      });
      req.on('error',reject);req.end(body);
    });
  }
  const expiry=Date.now()+120000,id=randomUUID();
  const frame=`LM1|W|${id}|3|7|${expiry}|NATIVE_NOTICE_REVIEW|NOTICE|FRESH`;
  const receipt=`LM1|R|${id}|3|7|${expiry}|EVALUATED`;
  host=await openHost(config);
  await assert.rejects(call(frame,{ca:null}));
  for(const [body,options,code] of [[frame,{auth:'wrong'},401],[frame,{method:'GET'},405],[frame,{path:'/v1/wake?x=1'},404],
    [frame+'\n',{},400],['x'.repeat(129),{},413],[frame.replace('|3|7|','|2|7|'),{},409]]) {
    assert.deepEqual(await call(body,options),[code,'']);
  }
  assert.deepEqual(await call(frame),[200,receipt]);
  await host.close();host=await openHost(config);
  assert.deepEqual(await call(frame),[200,receipt]);
  assert.deepEqual(await call(frame.replace('NATIVE_NOTICE_REVIEW|NOTICE|FRESH','RECIPE_HEALTH_REVIEW|NONE|UNKNOWN')),[409,'']);
  for(let i=0;i<2;i++){const other=randomUUID();assert.deepEqual(await call(frame.replace(id,other)),[200,receipt.replace(id,other)]);}
  console.log('PASS: TLS, pairing auth, strict frames, companion state and replay across host restart.');
} finally { await host?.close();await rm(dir,{recursive:true,force:true}); }
