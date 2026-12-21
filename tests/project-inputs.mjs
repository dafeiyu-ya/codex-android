// Use actual queue, project endpoints, stored projections and native block reducer. No model traffic.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import {Readable} from 'node:stream';
const home=fs.mkdtempSync(path.join(os.tmpdir(),'pocket-input-')),ws=path.join(home,'workspace');fs.mkdirSync(ws);
for(const k of Object.keys(process.env))if(/^(CCAPP_|POCKET_)/.test(k))delete process.env[k];
Object.assign(process.env,{HOME:home,CCAPP_HOME:home,CCAPP_PREFIX:'/usr',CCAPP_WORKSPACE:ws,CCAPP_RUNTIME:home,CCAPP_TEST:'1',POCKET_FIXTURE:'1'});
const output=process.stdout.write,host=[];
try{
  const {onHost,routeQueue}=await import('../gateway/gw/queue.mjs');
  const {routeProjects}=await import('../gateway/gw/projects.mjs');
  const {routeNative}=await import('../gateway/gw/native.mjs');
  const {captureAttachments}=await import('../gateway/gw/attachment-input.mjs');
  const {getSession,listSessions}=await import('../gateway/gw/runs.mjs');
  const {onPublish}=await import('../gateway/gw/bus.mjs');
  const bus=[];onPublish(e=>bus.push(e));
  process.stdout.write=function(s,...a){if(typeof s==='string'&&s.startsWith('@pocket ')){host.push(JSON.parse(s.slice(8)));return true;}return output.call(this,s,...a)};
  const request=async (p,body,method=body===undefined?'GET':'POST',status=200)=>{
    let code,reply;const req=Readable.from([Buffer.from(JSON.stringify(body||{}))]);req.method=method;req.headers={};
    const res={writeHead(n){code=n},end(raw){reply=JSON.parse(raw)}};
    const u=new URL(p,'http://localhost');
    try{await (p==='/api/chat'?routeQueue:p.startsWith('/api/native')?routeNative:routeProjects)(req,res,u,u.pathname);}
    catch(e){if(!e.status)throw e;code=e.status;reply={error:e.message};}
    assert.equal(code,status,p+': '+reply?.error);return reply;
  };
  const model={id:'fixture',inputModalities:['text','image','audio']};
  const account=(ch,m=model)=>onHost({op:'identity',scope:ch.repeat(64),provider:'codex',model:m.id,models:[m],ready:true,loggedIn:true});
  account('a');const project=(await request('/api/projects',{name:'project',mode:'new'})).project;
  const base='/api/projects/'+project.id,doc=base+'/instr',folder=project.path,md=path.join(folder,'AGENTS.md');
  const first=await request(doc);assert.ok(!first.exists&&first.revision);
  const a=await request(doc,{text:'original',revision:first.revision},'PUT');assert.equal(a.text,'original\n');
  fs.writeFileSync(md,'external\n');await request(doc,{text:'draft',revision:a.revision},'PUT',409);assert.equal(fs.readFileSync(md,'utf8'),'external\n');
  const b=await request(doc);await request(doc,{text:'',revision:b.revision},'PUT',409);
  await request(doc,{text:'',revision:b.revision,confirmClear:true},'PUT');assert.ok(!fs.existsSync(md));
  const secret=path.join(home,'outside');fs.writeFileSync(secret,'untouched');
  for(const link of [fs.symlinkSync,fs.linkSync]){
    link(secret,md);await request(doc,undefined,'GET',409);await request(doc,{text:'x',revision:b.revision},'PUT',409);fs.unlinkSync(md);
  }
  assert.equal(fs.readFileSync(secret,'utf8'),'untouched');
  fs.writeFileSync(md,Buffer.from([0xff]));await request(doc,undefined,'GET',409);
  fs.writeFileSync(md,'ordinary');fs.writeFileSync(path.join(folder,'AGENTS.override.md'),'override');assert.ok((await request(doc)).override);
  const notes=path.join(folder,'memory');fs.mkdirSync(notes);fs.writeFileSync(path.join(notes,'local.md'),'NOTE_NOT_IN_INPUT');fs.symlinkSync(secret,path.join(notes,'link.md'));
  assert.equal((await request(base+'/memory')).files.length,1);assert.equal((await request(base+'/memory?file=local.md')).text,'NOTE_NOT_IN_INPUT');
  const put=(file,data)=>{const f=path.join(folder,file);fs.writeFileSync(f,data);return f};
  const pic=put('图 片.png',Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64'));
  const text=put('文档.txt','DO_NOT_PUBLISH_FILE_CONTENT'),audio=put('voice.wav','RIFF....WAVE....'),pdf=put('doc.pdf','%PDF-1.7\n');
  for(const f of [put('bad.png','text'),put('movie.mp4','not text'),put('bad.txt',Buffer.from([0xff])),put('secret.key','key'),put('empty.txt',''),secret])assert.ok(captureAttachments([f],model).error);
  const large=['a','b','c'].map(k=>put(k+'.txt','a'.repeat(200000)));assert.ok(captureAttachments(large,model).error);
  assert.ok(captureAttachments([pdf],{inputModalities:['text']}).error);
  assert.ok(captureAttachments([audio],{}).error);assert.ok(captureAttachments([audio],{inputModalities:['text','image']}).error);
  const body={message:'',attachments:[pic,audio,pdf,text],projectId:project.id,cid:'test-cid'};
  account('a',{id:'fixture',inputModalities:['text','image']});await request('/api/chat',body,'POST',400);
  assert.equal(listSessions().length,0);assert.equal(host.length,0);account('a');
  const {id,sessionId:sid}=await request('/api/chat',body),cmd=host.shift();
  assert.equal(cmd.message,'');assert.deepEqual(cmd.attachments,body.attachments);assert.ok(!JSON.stringify(cmd).includes('NOTE_NOT_IN_INPUT'));
  const digest=crypto.createHash('sha256').update(fs.readFileSync(pic)).digest('base64');assert.equal(cmd.attachmentHashes[0],digest);
  const page=async()=> (await request('/api/native/session/'+sid)).blocks;
  const count=blocks=>{assert.equal(blocks.filter(x=>x.type==='image'&&x.path===pic).length,1);assert.equal(blocks.filter(x=>x.role==='user'&&x.type==='note').length,3);};
  count(await page());onHost({op:'thread',id,thread:'fixture-thread',instructions:'override',model:'fixture'});onHost({op:'end',id});
  count(await page());assert.equal((await request(doc)).source,'override');
  assert.ok(!JSON.stringify(bus).includes(digest));assert.ok(!JSON.stringify(bus).includes('DO_NOT_PUBLISH_FILE_CONTENT'));
  assert.ok(!JSON.stringify(getSession(sid)).includes('DO_NOT_PUBLISH_FILE_CONTENT'));
  account('b');assert.equal((await request(doc)).source,'');account('a');count(await page());
  const changed=fs.readFileSync(pic);changed[12]^=1;fs.writeFileSync(pic,changed);fs.unlinkSync(text);
  const stale=await page();assert.ok(!stale.some(x=>x.path===pic));assert.ok(stale.some(x=>x.text?.includes('文件已变更')));
  const rejected=await request('/api/chat',{message:'check',sessionId:sid,attachments:[audio],cid:'recover'});
  onHost({op:'end',id:rejected.id,error:'not sent',attachmentRejected:true});
  assert.ok(bus.some(e=>e.type==='run_end'&&e.attachmentCid==='recover'&&e.attachmentRejected));
  console.log('PASS: AGENTS revision, clear confirmation, hard/soft links, UTF-8 and scoped source evidence; local notes are not prompts');
  console.log('PASS: audio modality gate, typed files, total text budget, attachment-only live/history, tamper rejection, recovery event and no raw data on SSE');
}finally{process.stdout.write=output;fs.rmSync(home,{recursive:true,force:true});}
