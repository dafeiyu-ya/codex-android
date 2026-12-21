// Synthetic UI events only. Exercise the real queue and history projection in a throwaway workspace.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {Readable} from 'node:stream';
const temp=fs.mkdtempSync(path.join(os.tmpdir(),'pocket-replay-'));
const ws=path.join(temp,'workspace');fs.mkdirSync(ws);
Object.assign(process.env,{HOME:temp,CCAPP_HOME:temp,CCAPP_PREFIX:'/usr',CCAPP_WORKSPACE:ws,CCAPP_RUNTIME:temp,CCAPP_TEST:'1',POCKET_FIXTURE:'1'});
delete process.env.POCKET_NATIVE;
try{
  const {onHost,flushPend}=await import('../gateway/gw/queue.mjs');
  const {RUNS,persist}=await import('../gateway/gw/runs.mjs');
  const {routeNative}=await import('../gateway/gw/native.mjs');
  const {getBusReplay,onPublish}=await import('../gateway/gw/bus.mjs');
  const sid='e479ad10-0702-4137-bfe0-3a09cd0901cd';
  const activate=letter=>onHost({op:'identity',provider:'codex',models:[],scope:letter.repeat(64),ready:true,loggedIn:true});
  activate('a');
  assert.ok(persist({id:sid,title:'replay',turns:[],cwd:ws,model:'test',docMode:'fullAccess'}));
  async function snapshot(){
    let reply;const uri='/api/native/session/'+sid,req=Readable.from([]);req.method='GET';req.headers={};
    await routeNative(req,{writeHead(code){assert.equal(code,200)},end(chunk){reply=JSON.parse(chunk)}},new URL(uri,'http://localhost'),uri);
    return reply.blocks;
  }
  function setup(id){
    const run={id,sessionId:sid,perms:[],permMode:'fullAccess',timeline:[],text:'test',answer:'',startedAt:Date.now(),log:[{type:'run_start',text:'test'},{type:'session_created',cwd:ws}]};
    RUNS.set(id,run);
    const send=(op,m={})=>onHost({id,op,...m});
    return {run,send,notes:n=>{for(let i=0;i<n;i++)send('note',{text:'note-'+i});},
      start:(key,name='Bash')=>send('tool',{key,name,input:{command:'pwd'},done:false}),
      preview:(key,text)=>send('output',{key,text}),finish:key=>send('tool',{key,name:'Bash',done:true,text:'complete'})};
  }
  for(const total of [1200,1201]){
    const {run,notes,start,preview,finish}=setup('threshold');
    notes(total-5);start('one');preview('one','first');start('two');preview('one','second');
    const starts=run.log.filter(e=>e.type==='tool_use').map(e=>e.id);
    const previews=run.log.filter(e=>e.type==='tool_update'&&e.id==='threshold:one');
    console.log('events:',total,'retained:',run.log.length,'tool starts:',starts.length,'previews:',previews.length);
    assert.deepEqual(starts,['threshold:one','threshold:two']);assert.equal(previews.length,1);assert.equal(previews[0].output,'second');
    finish('one');preview('one','ignored');assert.ok(!JSON.stringify(run.log).includes('ignored'));RUNS.clear();
  }
  {
    const {run,send,start,finish,notes}=setup('cut');
    send('delta',{text:'left'});start('barrier');finish('barrier');
    send('delta',{text:'riX'});send('correct',{text:'ght',length:1});notes(1300);
    assert.ok(!run.log.some(e=>e.type==='tool_use'));
    // After losing a completed tool, the next segment must still begin a new block.
    const blocks=await snapshot();
    assert.ok(blocks.some(b=>b.text==='left'));assert.ok(blocks.some(b=>b.text==='right'));
    const old=run.answer;send('correct',{text:'wrong',length:5});assert.equal(run.answer,old);
    send('delta',{text:'temp'});send('correct',{text:'',length:4});assert.equal(run.answer,old);
    assert.ok(!run.log.some(e=>e.type==='delta'&&e.text.includes('temp')));
    RUNS.clear();
  }
  {
    const {run,send,start,preview,notes}=setup('first-preview');
    notes(1197);start('one');assert.equal(run.log.length,1200);
    preview('one','first');assert.equal(run.log.length,1200);
    send('question',{token:'open',questions:[{question:'test'}]});
    const text='x'.repeat(32767)+'🙂'+('长文🙂'.repeat(900000))+'tail';
    send('delta',{text});flushPend(run);
    assert.equal(run.answer,text);assert.ok(run.log.length<=1200);
    assert.ok(JSON.stringify(run.log).length*2<=6<<20);
    assert.ok(run.log.some(e=>e.type==='perm_request'&&e.id==='open'));
    assert.ok(run.log.some(e=>e.type==='tool_use'&&e.id==='first-preview:one'));
    const pieces=run.log.filter(e=>e.type==='delta').map(e=>e.text),tail=pieces.join('');
    assert.ok(tail.length>0&&tail.length<text.length&&text.endsWith(tail));
    assert.ok(pieces.every(piece=>piece.isWellFormed()));
    send('correct',{text:'fixed',length:40000});
    assert.ok(run.answer.endsWith('fixed'));
    assert.ok(run.answer.endsWith(run.log.filter(e=>e.type==='delta').map(e=>e.text).join('')));
    preview('one','after');assert.equal(run.log.filter(e=>e.type==='tool_update').length,1);
    RUNS.clear();
  }
  console.log('PASS: first preview at cap, preserved segment boundaries, UTF-16 chunks, byte budget and cross-chunk correction');
  const {run,send,notes,start,preview,finish}=setup('long');
  const dispatched=[];const unsubscribe=onPublish(e=>{if(e.runId==='long'&&e.type==='delta')dispatched.push(e)});
  send('delta',{text:'before'});send('delta',{text:' trim'});flushPend(run);
  assert.equal(dispatched.map(e=>e.text).join(''),'before trim','do not mutate a previously published event');
  assert.equal(run.log.filter(e=>e.type==='delta').length,1);unsubscribe();
  start('one');preview('one','original');start('two');start('edit','Edit');
  send('progress',{key:'edit',count:1,kind:'files',input:{path:'src/A.java'}});
  send('question',{token:'q',questions:[{question:'test'}]});send('activity',{stage:'image'});
  const held=run.log.slice();const original=JSON.stringify(held);
  notes(2600);preview('one','latest one');preview('two','latest two');send('progress',{key:'edit',count:2,kind:'files'});
  assert.ok(run.log.length<=1200);assert.equal(JSON.stringify(held),original);
  assert.ok(run.log.some(e=>e.type==='perm_request'&&e.id==='q'));
  assert.ok(run.log.some(e=>e.type==='turn_activity'&&e.activity==='image'));
  assert.equal(run.log.filter(e=>e.type==='tool_update'&&e.id==='long:one').length,1);
  const visible=await snapshot();const steps=visible.flatMap(b=>b.type==='tool_group'?b.items:[]);
  assert.ok(visible.some(b=>b.text==='before trim'));assert.ok(visible.some(b=>b.type==='perm_card'&&!b.resolved));
  assert.deepEqual(steps.map(e=>e.id),['long:one','long:two','long:edit']);
  assert.equal(steps[0].outputPreview,'latest one');assert.equal(steps[1].outputPreview,'latest two');assert.match(steps[2].summary,/src\/A.java/);
  send('resolved',{token:'q',accepted:true});send('activity',{stage:''});finish('one');finish('two');
  for(let i=0;i<650;i++){start('t'+i);preview('t'+i,'step');finish('t'+i);assert.ok(run.log.length<=1200);}
  const seen=new Set();for(const e of run.log){if(e.type==='tool_use')seen.add(e.id);if(['tool_update','tool_result'].includes(e.type))assert.ok(seen.has(e.id),'orphan tool event');}
  assert.ok(seen.has('long:edit'));assert.ok(seen.has('long:t649'));
  assert.ok(!(await snapshot()).some(b=>b.type==='perm_card'&&!b.resolved));
  assert.equal(getBusReplay('').runs[0],run);
  send('end',{aborted:true});activate('b');assert.equal(getBusReplay('').runs.length,0);
  console.log('PASS: rolling logs, independent previews, immutable live deltas, active approvals and tools, native replay and account reset');
}finally{fs.rmSync(temp,{recursive:true,force:true});}
