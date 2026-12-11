import {createHash, timingSafeEqual} from 'node:crypto';
import {once} from 'node:events';
import {mkdir, readFile} from 'node:fs/promises';
import {createServer} from 'node:https';
import {resolve} from 'node:path';
import {createModels} from '@earendil-works/pi-ai/models';
import {fauxAssistantMessage, fauxProvider} from '@earendil-works/pi-ai/providers/faux';
import {openCompanion, parseWake} from './companion.mjs';
const limit = 128, deadline = 5000;
const hash = s => createHash('sha256').update(s, 'utf8').digest();
const natural = n => Number.isSafeInteger(n) && n > 0;
export async function openHost({dir, cert, key, token, generation, revision, port = 0}) {
  if (!dir || !cert || !key || typeof token !== 'string' || token.length !== 64 || !/^[0-9a-f]{64}$/.test(token)
    || !natural(generation) || !natural(revision) || !Number.isInteger(port) || port < 0 || port > 65535) {
    throw Error('Invalid companion configuration');
  }
  const expected = hash('Bearer ' + token);
  const policy = Object.freeze({generation, revision});
  const faux = fauxProvider(), models = createModels();
  const synthetic = () => { faux.appendResponses([synthetic]); return fauxAssistantMessage('EVALUATED'); };
  faux.setResponses([synthetic]);
  models.setProvider(faux.provider);
  const sockets = new Set();
  let active = 0, bridge;
  function reply(res, status, body = '') {
    if (res.destroyed || res.writableEnded) return;
    res.writeHead(status, {'Connection':'close','Cache-Control':'no-store','Content-Type':'text/plain; charset=us-ascii',
      'Content-Length':Buffer.byteLength(body)});
    res.end(body);
  }
  const server = createServer({cert,key,minVersion:'TLSv1.2',maxHeaderSize:2048, handshakeTimeout:deadline,
    headersTimeout:deadline, requestTimeout:deadline}, (req, res) => {
    const auth = req.headersDistinct.authorization ?? [];
    if (!timingSafeEqual(hash(auth[0] ?? ''), expected) || auth.length !== 1) return reply(res, 401);
    if (req.url !== '/v1/wake') return reply(res, 404);
    if (req.method !== 'POST') return reply(res, 405);
    if (req.headers['content-encoding'] !== undefined) return reply(res, 400);
    if (Number(req.headers['content-length']) > limit) return reply(res, 413);
    if (active >= 8) return reply(res, 503);
    active++;
    let length = 0;
    const chunks = [];
    const stop = setTimeout(() => reply(res, 503),deadline); stop.unref();
    res.once('close', () => { clearTimeout(stop); active--; });
    req.on('error', () => reply(res, 400));
    req.on('data', chunk => {
      if (res.writableEnded || res.destroyed) return;
      length += chunk.length;
      if (length > limit) return reply(res, 413);
      chunks.push(chunk);
    });
    req.once('end', async () => {
      if (res.writableEnded || res.destroyed) return;
      const bytes = Buffer.concat(chunks);
      if (bytes.some(b => b < 33 || b > 126)) return reply(res, 400);
      const frame = bytes.toString('ascii');
      const parsed = parseWake(frame, Date.now());
      if (!parsed) return reply(res, 400);
      if (parsed.generation !== generation || parsed.revision !== revision) return reply(res, 409);
      try {
        const receipt = await bridge.receive(frame);
        if (!receipt || !/^[!-~]{1,128}$/.test(receipt)) return reply(res, 409);
        return reply(res, 200, receipt);
      } catch { return reply(res, 503); }
    });
  });
  server.maxConnections = 16;
  server.on('checkContinue', (_req, res)=>reply(res, 417));
  server.on('connection', socket=>{
    sockets.add(socket);
    const cap = setTimeout(()=>socket.destroy(),deadline+1000); cap.unref();
    socket.once('close',()=>{clearTimeout(cap); sockets.delete(socket);});
  });
  await mkdir(dir,{recursive:true,mode:0o700});
  bridge = await openCompanion({dir, models, model:faux.getModel(), getPolicy:()=>policy});
  try {
    const listening=once(server,'listening'); server.listen({host:'127.0.0.1',port,exclusive:true}); await listening;
  } catch (e) { await bridge.close(); throw e; }
  let closing;
  return {port:server.address().port, close() {
    return closing ??= (async()=>{
      const close=new Promise(done=>server.close(done));
      for (const socket of sockets) socket.destroy();
      await close; await bridge.close();
    })();
  }};
}
if (process.argv[1] && import.meta.filename === resolve(process.argv[1])) {
  try {
    const e=process.env;
    const required=['LUMO_PI_STATE_DIR','LUMO_PI_CERT','LUMO_PI_KEY','LUMO_PI_TOKEN_FILE','LUMO_PI_PORT','LUMO_PI_GENERATION','LUMO_PI_REVISION'];
    if (required.some(k=>!e[k]) || ![e.LUMO_PI_PORT,e.LUMO_PI_GENERATION,e.LUMO_PI_REVISION].every(x=>/^[1-9][0-9]*$/.test(x))) throw Error();
    const host=await openHost({dir:e.LUMO_PI_STATE_DIR,cert:await readFile(e.LUMO_PI_CERT),key:await readFile(e.LUMO_PI_KEY),
      token:(await readFile(e.LUMO_PI_TOKEN_FILE,'utf8')).replace(/\r?\n$/,''),port:Number(e.LUMO_PI_PORT),
      generation:Number(e.LUMO_PI_GENERATION),revision:Number(e.LUMO_PI_REVISION)});
    const stop=async()=>{try{await host.close()}catch{process.exitCode=1}};
    process.once('SIGTERM',stop); process.once('SIGINT',stop);
    console.log('Synthetic Pi Durable host listening on loopback.');
  } catch { console.error('Could not start companion. Check config and loopback port.'); process.exitCode=1; }
}
