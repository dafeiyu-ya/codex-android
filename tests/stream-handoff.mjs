import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';
import {Readable} from 'node:stream';
import {createRequire} from 'node:module';
import {textClock} from '../gateway/gw/stream-delivery.mjs';
const [frames,patches]=process.argv.slice(2);
let now=0,timers=new Set(),sent=[];
const clock=textClock((r,text)=>sent.push([now,text]),()=>now,(task,ms)=>{const t={task,at:now+ms};timers.add(t);return t;},t=>timers.delete(t));
function tick(n){now=n;for(const t of timers)if(t.at<=now){timers.delete(t);t.task()}}
const a={},b={};clock.push(a,'A');tick(4);clock.push(a,'B');clock.push(b,'other');tick(8);clock.flush(a);
assert.equal(timers.size,0);tick(15);clock.push(a,'C');tick(20);assert.equal(sent.length,3);tick(24);tick(70);clock.push(a,'D');
assert.deepEqual(sent,[[0,'A'],[4,'other'],[8,'B'],[24,'C'],[70,'D']]);
const tmp=fs.mkdtempSync(path.join(os.tmpdir(),'handoff-')),ws=path.join(tmp,'workspace');fs.mkdirSync(ws);
Object.assign(process.env,{HOME:tmp,CCAPP_HOME:tmp,CCAPP_PREFIX:'/usr',CCAPP_RUNTIME:tmp,CCAPP_WORKSPACE:ws,CCAPP_TEST:'1',POCKET_FIXTURE:'1'});
const out=process.stdout.write;
try{
 const {onHost}=await import('../gateway/gw/queue.mjs');
 const {persist,RUNS}=await import('../gateway/gw/runs.mjs');
 const {routeNative}=await import('../gateway/gw/native.mjs');
 const ui=createRequire(import.meta.url)('../gateway/gw/ui-blocks.js');
 const sid='12345678-1234-1234-1234-123456789abc',ref='/.pocket-images/'+'c'.repeat(32)+'.png';
 onHost({op:'identity',ready:true,loggedIn:true,scope:'a'.repeat(64),provider:'codex',model:'one',models:[{id:'one'}]});
 const record={id:sid,model:'one',turns:[],cwd:ws,threadId:'thread-abc-321',docMode:'fullAccess'};assert.ok(persist(record));
 function start(id){const r={id,perms:[],sessionId:sid,permMode:'fullAccess',text:'fixture',answer:'',log:[{type:'run_start',runId:id,sessionId:sid,text:'fixture',startedAt:Date.now()-31700}],timeline:[],startedAt:Date.now()-31700};RUNS.set(id,r);return r;}
 function live(r){const st=ui.createLiveTurnState(r.id,sid,1,{mergeProse:true,compactToolPatches:true,cwd:ws});let doc={schemaEpoch:1,blocks:[]},events=[];
   for(const e of r.log)for(const p of ui.reduceLiveEvent(st,e)){events.push(p);doc=ui.applyNativePatch(doc,p)}return {blocks:doc.blocks,events};}
 async function history(){let reply;const uri='/api/native/session/'+sid,req=Readable.from([]);req.method='GET';req.headers={};
   await routeNative(req,{writeHead(code){assert.equal(code,200)},end(data){reply=JSON.parse(data)}},new URL(uri,'http://localhost'),uri);return reply.blocks;}
 function oneReply(rows){for(const type of ['msg_header','msg_footer','image'])assert.equal(rows.filter(x=>x.role==='assistant'&&x.type===type).length,1,type);
   assert.equal(rows.filter(x=>x.badge?.includes('用时')).length,1);assert(!rows.some(b=>b.text==='正在生成图片…'||b.activity));
   const copy=rows.find(b=>b.role==='assistant'&&b.type==='msg_footer').copyText;assert(copy.includes('开始')&&copy.includes('结束'));}
 const r=start('pic'),post=m=>onHost({id:'pic',...m});
 post({op:'delta',text:'开始'});post({op:'activity',stage:'image'});assert(live(r).blocks.some(b=>b.activity==='image'));
 post({op:'activity',stage:''});post({op:'delta',text:'\n\n结束'});post({op:'generatedImage',path:ref});post({op:'end'});
 assert(!record.turns[0].timeline);oneReply(live(r).blocks);oneReply(await history());
 record.turns[0].timeline=[{at:2,kind:'note',text:'正在生成图片…'}];oneReply(await history());
 record.turns[0].timeline.push({at:2,kind:'note',text:'保留这条真实提示'});const replay=await history();oneReply(replay);assert(replay.some(b=>b.text==='保留这条真实提示'));
 record.turns[0].timeline.push({at:2,kind:'inject',text:'插话'});assert.equal((await history()).filter(b=>b.type==='msg_header'&&b.role==='user').length,2);
 console.log('PASS leading delta, cancellation of stale timer, isolated runs, one image reply/header/footer/duration in live and old/new history; preserve notes and inserted user turns');
 const task=start('demo');onHost({op:'activity',id:'demo',stage:'image'});onHost({op:'activity',id:'demo',stage:''});
 for(const line of fs.readFileSync(frames,'utf8').trim().split('\n'))onHost(JSON.parse(line));onHost({id:'demo',op:'end'});
 const projection=live(task);assert(!JSON.stringify(projection).includes('PRIVATE'));assert(projection.events.some(p=>JSON.stringify(p).includes('进度更新')));
 assert.equal(task.log.find(e=>e.type==='tool_use'&&e.id==='demo:d').outcome,'done');
 assert.equal(task.log.filter(x=>x.type==='tool_use').length,7);assert.equal(task.log.filter(x=>x.type==='tool_result').length,7);
 const items=projection.blocks.find(b=>b.type==='tool_group').items;assert.equal(items[0].status,'no_match');assert.equal(items[1].summary,'src/Model.java');assert.equal(items[5].status,'declined');
 assert.equal(task.log.filter(x=>x.type==='delta'&&x.text==='公开计划').length,1);
 const hist=(await history()).find(b=>b.type==='tool_group');assert.deepEqual(hist.items.map(e=>[e.name,e.action,e.summary,e.status]),items.map(e=>[e.name,e.action,e.summary,e.status]));
 fs.writeFileSync(patches,projection.events.map(e=>JSON.stringify(e)).join('\n')+'\n');
 const aborted=start('stop');onHost({op:'tool',name:'Bash',id:'stop',key:'z',input:{command:'pwd'}});
 onHost({op:'end',id:'stop',aborted:true});
 assert.equal(live(aborted).blocks.find(b=>b.type==='tool_group').items[0].status,'interrupted');
 assert.equal((await history()).filter(b=>b.type==='tool_group').at(-1).items[0].status,'interrupted');
 const failed=start('failed');onHost({op:'activity',id:'failed',stage:'image'});
 onHost({op:'note',id:'failed',text:'图片生成失败'});onHost({op:'end',id:'failed',error:'已结束'});
 assert.ok(live(failed).blocks.some(b=>b.text==='图片生成失败'));
 assert.ok(!live(failed).blocks.some(b=>b.activity));
 console.log('PASS live/history parity of 7 steps, public plan, completion-only synthesis, no raw MCP progress text');
}finally{process.stdout.write=out;fs.rmSync(tmp,{force:true,recursive:true});}
