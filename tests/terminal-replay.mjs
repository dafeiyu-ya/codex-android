import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';
import {Readable} from 'node:stream';
import {EventEmitter} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';
for(const k of Object.keys(process.env))if(/^(?:CCAPP_|POCKET_|GIT_|GH_)/.test(k))delete process.env[k];
const tmp=fs.mkdtempSync(path.join(os.tmpdir(),'pty-replay-'));
const ws=path.join(tmp,'workspace');fs.mkdirSync(ws);
Object.assign(process.env,{CCAPP_TEST:'1',POCKET_FIXTURE:'1',CCAPP_RUNTIME:tmp,CCAPP_WORKSPACE:ws,CCAPP_HOME:tmp,HOME:tmp});
const {routeTerminal,TERMS}=await import('../gateway/gw/terminal.mjs');
const post=async(p,b)=>{const req=Readable.from([Buffer.from(typeof b==='string'?b:JSON.stringify(b))]);req.method='POST';let body,status;await routeTerminal(req,{writeHead(n){status=n},end(b){body=JSON.parse(b)}},null,'/api/term/'+p);assert.equal(status,200);return body};
const wait=async fn=>{for(let i=0;i<120;i++){if(fn())return;await delay(40)}throw Error('terminal event timeout')};
async function listen(id){const r=new EventEmitter();r.frames=[];r.writeHead=n=>assert.equal(n,200);r.write=b=>{r.frames.push(String(b));return true};r.end=()=>r.emit('finish');await routeTerminal({method:'GET'},r,null,`/api/term/${id}/stream`);return r;}
try{
 const open=async()=>{const r=await post('new',{cwd:ws});return TERMS.get(r.term.id)};
 const a=await open(),b=await open();
 const one=await listen(a.id);assert.equal(a.subs.size,1);one.emit('close');assert.equal(a.subs.size,0);
 await post(`${a.id}/resize`,{cols:96,rows:28});await delay(100);
 await post(`${a.id}/in`,"printf '行号:%s\\n' 123; stty size; exit 7\n");
 await wait(()=>!a.alive);assert.equal(a.code,7);assert.match(a.buf,/行号:123/);assert.match(a.buf,/28 96/);assert.ok(b.alive);
 const c=await open();assert.ok(TERMS.has(a.id));const replay=await listen(a.id);assert.match(replay.frames[0],/行号:123/);assert.match(replay.frames[1],/"code":7/);
 await post(`${b.id}/in`,'exit 0\n');await post(`${c.id}/in`,'exit 0\n');await wait(()=>!b.alive&&!c.alive);
 console.log('PASS: isolated local PTYs, detach/reconnect, ring replay after new tab, UTF-8, size and rc=7');
}finally{for(const t of TERMS.values())if(t.alive)t.child.stdin.end();fs.rmSync(tmp,{recursive:true,force:true});}
