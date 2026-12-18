import { SETTINGS } from './settings-store.mjs';
import { expandCustomCommand } from './commands.mjs';
import { expandSkill } from './extensions.mjs';
// Original native event contract, single Codex lane. The Java owner speaks stdio to Codex.
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import {accumulate,record} from './usage.mjs';
import { CFG } from './config.mjs';
import { NEXT, readJsonObj, sendJson } from './http.mjs';
import { RUNS, identity, getSession, listSessions, persist, setScope } from './runs.mjs';
import { publish,dropAccountReplay } from './bus.mjs';
import { projectById } from './projects.mjs';
import { pathBlocked, safeFilePath } from './files.mjs';
const pending=[], idem=new Map(), follows=new Map();
const command = msg => process.stdout.write('@pocket '+JSON.stringify(msg)+'\n');
export function flushPend(r) {
  if(!r.pending)return;
  const text=r.pending;r.pending='';emit(r,{type:'delta',text});
}
export const replayableRuns=()=>[...RUNS.values()];
export function snapshot() {
  const runs=replayableRuns().map(({id,cid,sessionId,startedAt,cwd,text})=>({id,cid,sessionId,startedAt,cwd,text,perms:[],permMode:'default'}));
  return {run:runs[0]||null,runs,maxParallel:1,queue:pending.map(({id,cid,sessionId,text,at,held})=>({id,cid,sessionId,text,at,held})),
    interrupted:[],provider:'codex',model:identity.model,permMode:'default',lastSessionId:listSessions(1)[0]?.id||null};
}
function state(){publish({type:'state',...snapshot()});}
function emit(r,event){
  const msg={runId:r.id,sessionId:r.sessionId,at:Date.now(),...event};
  r.log.push(msg);publish(msg);
}
function begin(){
  if(RUNS.size||!identity.ready||!identity.loggedIn)return;
  const i=pending.findIndex(q=>!q.held);if(i<0)return;
  const [r]=pending.splice(i,1), s=getSession(r.sessionId);
  if(!s||s.deleted){state();return;}
  Object.assign(r,{log:[],answer:'',startedAt:Date.now(),cwd:s.cwd});
  RUNS.set(r.id,r);
  emit(r,{type:'run_start',text:r.text,cid:r.cid,startedAt:r.startedAt,cwd:s.cwd,follow:r.follow});
  emit(r,{type:'session_created',cwd:s.cwd});state();
  command({op:'turn',id:r.id,autoCompactWindow:SETTINGS.autoCompactWindow||0,scheduled:!!r.taskId,sid:s.id,cwd:s.cwd,thread:s.threadId||'',message:r.text,attachments:r.attachments||[],model:s.model||'',effort:s.effort||''});
}
function end(r,m){
  flushPend(r);
  const s=getSession(r.sessionId),durationMs=Date.now()-r.startedAt;
  const extra=String(m.error||m.note||'');
  if(extra){emit(r,{type:'note',text:extra,kind:m.error?'error':'info'});}
  if(s){
    record(r,s);
    s.turns.push({...(r.usageAt?{usageAt:r.usageAt,usage:r.usage,model:s.model,toolCount:r.toolCount||0}:{}),outputTokens:r.usage?.outputTokens,contextTokens:r.context,contextWindow:r.window,id:r.id,user:r.text,answer:r.answer+(extra?'\n\n'+extra:''),durationMs,interrupted:!!m.aborted});
    s.mtime=Date.now();
    if(!persist(s))emit(r,{type:'error',message:'会话视图保存失败'});
  }
  RUNS.delete(r.id);
  emit(r,{type:'run_end',outputTokens:r.usage?.outputTokens,contextTokens:r.context,contextWindow:r.window,aborted:!!m.aborted,failed:!!m.error,durationMs});
  if(process.env.POCKET_NATIVE&&!m.aborted)command({op:'taskEnded'});
  if(m.aborted||m.error) for(const q of pending)q.held=true;
  state();publish({type:'sessions_changed',op:'update',ids:[r.sessionId]});begin();
}
export function onHost(m){
  if(m.op==='identity'){
    if(m.scope!==identity.scope){
      identity.ready=false;
      if(RUNS.size){ for(const r of RUNS.values())end(r,{aborted:true}); }
      identity.limits=null;pending.length=0;idem.clear();follows.clear();dropAccountReplay();setScope(m.scope||'');
    }
    identity.ready=!!m.ready;identity.loggedIn=!!m.loggedIn&&!!identity.scope;
    identity.model=m.model||'';identity.models=Array.isArray(m.models)?m.models:[];
    state();publish({type:'sessions_changed',op:'refresh'});publish({type:'quota'});begin();return;
  }
  if(m.op==='limits'&&identity.loggedIn){identity.limits=m.limits;publish({type:'quota'});return;}
  const r=RUNS.get(m.id);if(!r)return;
  const s=getSession(r.sessionId);
  if(m.op==='thread') {
    if(!s || !m.thread || (s.threadId && s.threadId!==m.thread))return;
    s.threadId=m.thread;s.model=m.model||s.model;persist(s);return;
  }
  if(m.op==='delta'){
    const text=String(m.text||'');if(!text)return;
    r.answer+=text;r.pending=(r.pending||'')+text;
    if(!r.flush)r.flush=setTimeout(()=>{r.flush=null;if(RUNS.has(r.id))flushPend(r);},20);return;
  }
  if(m.op==='correct') {
    flushPend(r);
    const part=String(m.text||''); const length=Number(m.length)||0;
    if(length>0&&length<=r.answer.length)r.answer=r.answer.slice(0,-length)+part;
    emit(r,{type:'assistant_text',text:part});return;
  }
  if(m.op==='tokens'){
    accumulate(r,s,m);
    if(r.usage){emit(r,{type:'usage',contextTokens:r.context,contextWindow:r.window});emit(r,{type:'run_tokens',out:r.usage.outputTokens});}return;
  }
  if(m.op==='tool'){
    if(!m.done)r.toolCount=(r.toolCount||0)+1;
    flushPend(r); emit(r,m.done?{type:'tool_result',id:m.key,tool_use_id:m.key,text:m.text||'',ok:!m.failed}
        :{type:'tool_use',id:m.key,name:m.name,input:m.input||{}});return;
  }
  if(m.op==='end')end(r,m);
}
export function busy(sid){return [...pending,...RUNS.values()].some(r=>r.sessionId===sid);}
export async function routeQueue(req,res,u,p){
  if(req.method!=='POST'||!['/api/chat','/api/abort','/api/queue/remove','/api/queue/clear','/api/queue/promote'].includes(p))return NEXT;
  const b=await readJsonObj(req,res,1<<20); if(!b)return;
  if(p==='/api/abort'){
    const r=RUNS.get(b.id); if(!r)return sendJson(res,404,{error:'本轮已结束'});
    for(const q of pending)q.held=true;
    command({op:'stop',id:r.id});state();return sendJson(res,200,{ok:true});
  }
  if(p.startsWith('/api/queue/')){
    const i=pending.findIndex(q=>q.id===b.id);
    if(p.endsWith('/clear')){for(let k=pending.length-1;k>=0;k--)if(Array.isArray(b.ids)&&b.ids.includes(pending[k].id))pending.splice(k,1);}
    else if(i>=0){const [q]=pending.splice(i,1);if(p.endsWith('/promote')){q.held=false;pending.unshift(q);}}
    state();begin();return sendJson(res,200,{ok:true});
  }
  let text=String(b.message||'').trim();
  if(!text||text.length>12000)return sendJson(res,400,{error:'消息不能为空，且不超过 12000 个字符'});
  if(!identity.loggedIn){command({op:'account'});return sendJson(res,409,{error:'请先登录 ChatGPT'});}
  if(!identity.ready && !RUNS.size)return sendJson(res,409,{error:'Codex 尚未就绪'});
  if(b.idem && idem.has(b.idem))return sendJson(res,200,{...idem.get(b.idem),duplicate:true});
  if(pending.length>=30)return sendJson(res,429,{error:'队列已满'});
  let sid=b.sessionId || (b.follow && follows.get(b.follow));
  if(b.follow&&!sid)return sendJson(res,409,{error:'无法确认跟随会话，请重试'});
  let s=sid&&getSession(sid);
  if(sid&&(!s||s.deleted))return sendJson(res,404,{error:'会话不存在'});
  const attachments=[];
  if(b.attachments!==undefined) {
    if(!Array.isArray(b.attachments)||b.attachments.length>8)return sendJson(res,400,{error:'最多选择 8 个附件'});
    for(const src of b.attachments){
      if(typeof src!=='string'||src.length>1200)return sendJson(res,400,{error:'附件路径无效'});
      const f=safeFilePath(src);
      if(f.error||f.file!==src||f.size>8*1024*1024)return sendJson(res,400,{error:'附件必须是工作区内的普通文件，且不超过 8 MiB'});
      attachments.push(f.file);
    }
  }
  const project=b.projectId&&projectById(b.projectId);
  if(b.projectId&&!project)return sendJson(res,404,{error:'项目不存在'});
  const cwd=s?.cwd||project?.path||CFG.workspace;
  if(pathBlocked(cwd)||!fs.statSync(cwd).isDirectory())return sendJson(res,403,{error:'工作目录不可用'});
  if(text.startsWith('/')&&!SETTINGS.safeMode){
    try{text=expandSkill(text)??expandCustomCommand(text,cwd).text;}
    catch(e){return sendJson(res,400,{error:e.message});}
    if(!text||text.length>12000)return sendJson(res,400,{error:'指令展开后超出单条消息长度'});
  }
  if(!s){
    sid=crypto.randomUUID();
    const chosen=b.pin?.model||project?.model||SETTINGS.model||'';
    const entry=identity.models.find(v=>v.id===(chosen||identity.model));
    const effort=b.pin?.effort||project?.effort||SETTINGS.effort||'';
    s={id:sid,title:text.replace(/\s+/g,' ').slice(0,65),mtime:Date.now(),pinned:0,cwd,turns:[],model:entry?chosen:'',effort:entry?.efforts?.includes(effort)?effort:''};
    if(!persist(s))return sendJson(res,500,{error:'无法保存会话'});
  }
  const id=crypto.randomUUID();
  pending.push({id,sessionId:sid,attachments,cid:String(b.cid||'').slice(0,100),text,follow:b.follow,at:Date.now(),held:false});
  follows.set(id,sid);if(follows.size>400)follows.delete(follows.keys().next().value);
  const result={id,started:!RUNS.size,injected:false};
  if(b.idem){idem.set(b.idem,result);if(idem.size>400)idem.delete(idem.keys().next().value);}
  sendJson(res,200,result);state();begin();
}

// This lane can only be entered by the scheduler after its per-account opt-in and disk claim.
export function launchScheduled(task) {
  if(!identity.loggedIn || !identity.ready || RUNS.size || pending.length)return null;
  const proj=task.projectId && projectById(task.projectId);
  if(task.projectId&&!proj)return null;
  const cwd=proj?.path || CFG.workspace;
  if(pathBlocked(cwd)||!fs.statSync(cwd).isDirectory())return null;
  let s=task.session==='same'&&task.lastSid?getSession(task.lastSid):null;
  if(task.session==='same'&&task.lastSid && (!s||s.deleted||s.cwd!==cwd))return null;
  if(!s){
    s={id:crypto.randomUUID(),title:task.name,mtime:Date.now(),pinned:0,cwd,turns:[],model:task.model||'',effort:task.effort||''};
    if(!persist(s))return null;
  }
  const id=crypto.randomUUID();
  pending.push({id,sessionId:s.id,cid:'schedule',taskId:task.id,text:task.prompt,at:Date.now(),held:false});
  begin();return {id,sid:s.id};
}
export function interruptScheduled(id){if(RUNS.get(id)?.taskId)command({op:'stop',id});}

export const QUEUE=pending;export const sidForItem=it=>it.sessionId;export const queueBusy=()=>pending.length>0||RUNS.size>0;
