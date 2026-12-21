import {rememberEvent} from './run-replay.mjs';
import {textClock,stepInput,stepOutcome} from './stream-delivery.mjs';
import {apiId} from './model-providers.mjs';
import {effectiveSession} from './session-defaults.mjs';
import {beginMcp,noteMcp,resetMcp} from './mcp-state.mjs';
import {bindTools} from './thread-tools.mjs';
import {captureAttachments,attachmentRefs} from './attachment-input.mjs';
import {ensureLoaderBin} from './terminal.mjs';
import {toolInventory} from './tool-inventory.mjs';
import {hostRequest} from './native-actions.mjs';
import {activeServers} from './codex-extensions.mjs';
import {currentMode,modes,permissionKey} from './document-modes.mjs';
import { SETTINGS } from './settings-store.mjs';
import { expandCustomCommand } from './commands.mjs';
import { parseSkill,skillPlan,clearSkillDiscovery,noteSkillDiscovery } from './extensions.mjs';
// The Java owner multiplexes workspace threads over one official stdio connection.
import {checkpoint,restoreQueue,interrupted,markDisconnected,rememberReceipt,recoveryView} from './checkpoint.mjs';
export const parallelLimit=()=>Number.isInteger(SETTINGS.maxParallel)?Math.max(1,Math.min(4,SETTINGS.maxParallel)):1;
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import {accumulate,record} from './usage.mjs';
import { CFG } from './config.mjs';
import { NEXT, readJsonObj, sendJson } from './http.mjs';
import { RUNS, identity, getSession, listSessions, persist, setScope } from './runs.mjs';
import { publish,dropAccountReplay } from './bus.mjs';
import { projectById } from './projects.mjs';
import { pathBlocked } from './files.mjs';
const redact=v=>v.replace(/(Bearer\s+|(?:token|password|api[_-]?key|secret)\s*[:=]\s*)[^\s,;]+/gi,'$1[隐藏]').replace(/sk-[A-Za-z0-9_-]{16,}/g,'[隐藏]');
const exclusive=m=>m==='fullAccess'||m==='insane';
const queuedMode=q=>q.reviewOnly?'review':q.planOnly||SETTINGS.safeMode?'plan':currentMode(getSession(q.sessionId));
let providerLock='';
const pending=[], idem=new Map(), follows=new Map(), steering=new Map();
function steer(r,text,key){
  const ticket=crypto.randomUUID();
  if([...steering.values()].some(f=>f.run===r))return Promise.resolve(false);
  return new Promise(resolve=>{
    const timer=setTimeout(()=>finish(false),13000);
    const finish=accepted=>{
      if(!steering.delete(ticket))return;
      clearTimeout(timer);
      if(accepted&&RUNS.get(r.id)===r){
        flushPend(r);timeline(r,{kind:'inject',key:ticket,text});emit(r,{type:'inject',text});
        if(key){
          idem.set(key,{id:r.id,sessionId:r.sessionId,started:true,injected:true});
          rememberReceipt(key,r.id,r.sessionId);if(idem.size>400)idem.delete(idem.keys().next().value);
        }
        checkpoint(pending);
      }
      resolve(accepted);
    };
    steering.set(ticket,{run:r,finish});
    command({op:'steer',id:r.id,sid:r.sessionId,scope:identity.scope,text,ticket});
  });
}
const command = msg => process.stdout.write('@pocket '+JSON.stringify(msg)+'\n');
const textFlow=textClock((r,text)=>{if(RUNS.get(r.id)===r)emit(r,{type:'delta',text});});
export function flushPend(r){textFlow.flush(r);}
function activity(r,value){
  if(value===(r.activity||''))return;
  flushPend(r);r.activity=value;emit(r,{type:'turn_activity',activity:value});
}
export const replayableRuns=()=>[...RUNS.values()];
export function snapshot() {
  const runs=replayableRuns().map(({id,cid,sessionId,startedAt,cwd,text,perms,permMode,bgList})=>({id,cid,sessionId,startedAt,cwd,text,perms:perms||[],permMode,bgList:bgList||[]}));
  return {run:runs[0]||null,runs,maxParallel:parallelLimit(),queue:pending.map(({id,cid,sessionId,text,at,held})=>({id,cid,sessionId,text,at,held})),
    interrupted:recoveryView(),provider:identity.provider||'codex',model:identity.model,permMode:currentMode(),lastSessionId:listSessions(1)[0]?.id||null};
}
function state(){publish({type:'state',...snapshot()});}
function emit(r,event){
  const msg={runId:r.id,sessionId:r.sessionId,at:Date.now(),...event};
  if(['tool_use','note','inject','perm_request'].includes(msg.type))r.segmentAt=r.answer.length;
  rememberEvent(r,msg);publish(msg);
}
export function flushRecovery(){
  if(RUNS.size||pending.length)return checkpoint(pending);
  return true;
}
export function pump(){state();begin();}
function usableDirectory(dir){
  try{return !!dir&&fs.realpathSync(dir)===dir&&fs.statSync(dir).isDirectory()&&!pathBlocked(dir);}
  catch{return false;}
}
function begin(){
  if(!identity.ready||!identity.loggedIn)return;
  while(RUNS.size<parallelLimit()){
    const active=[...RUNS.values()];
    if(active.some(r=>exclusive(r.permMode)))return;
    const idx=pending.findIndex(q=>!q.held&&(!active.length||(!exclusive(queuedMode(q))))&&!active.some(r=>r.sessionId===q.sessionId));
    if(idx===-1)return;
    const [r]=pending.splice(idx,1),s=getSession(r.sessionId);
    if(!s||s.deleted){checkpoint(pending);state();continue;}
    if(r.permissionKey!==permissionKey(s)||!usableDirectory(s.cwd)){
      r.held=true;pending.splice(idx,0,r);checkpoint(pending);state();continue;
    }
    Object.assign(r,{permMode:queuedMode(r),log:[],answer:'',timeline:[],perms:[],startedAt:Date.now(),cwd:s.cwd});
    RUNS.set(r.id,r);
    if(!checkpoint(pending)){
      RUNS.delete(r.id);r.held=true;r.startedAt=null;pending.unshift(r);state();return;
    }
    publish({type:"tasks",sessionId:s.id,tasks:[]});
    emit(r,{type:'run_start',text:r.text,attachments:attachmentRefs(r.attachmentRecords),cid:r.cid,startedAt:r.startedAt,cwd:s.cwd,follow:r.follow});
    emit(r,{type:'session_created',cwd:s.cwd});state();
    let mcp={};const mcpIssues=[];
    if(exclusive(r.permMode)&&!SETTINGS.safeMode){
      try{ensureLoaderBin();mcp=activeServers(mcpIssues)}catch{end(r,{error:'MCP 或工具配置不可用，请在扩展中检查'});return}
    }
    if(exclusive(r.permMode)&&r.text!=='/compact'){
      beginMcp(r,Object.keys(mcp));
      if(mcpIssues.length)note(r,'已跳过配置不完整的 MCP：'+mcpIssues.join('、')+'。请在扩展中检查。');
    }
    if(s.imported&&!s.threadId)note(r,'导入记录仅供查看，本次新建 Codex 线程，不自动发送旧聊天。');
    if(s.devThread)note(r,'旧对话记录已保留，本次从新的本机线程开始。');
    let skill=null;
    if(exclusive(r.permMode)&&!SETTINGS.safeMode&&r.text!=='/compact'){
      try{skill=skillPlan(r.text,r.skill);if(skill.skipped)note(r,'有技能文件不满足安全检查，已跳过 '+skill.skipped+' 个。');}
      catch(e){end(r,{error:e.message});return;}
    }else if(r.skill){end(r,{error:'当前工作方式不加载所选技能，请重新发送'});return;}
    r.skillRoots=skill?.roots||[];
    const delivery={op:'turn',skill,reviewOnly:!!r.reviewOnly,planOnly:!!r.planOnly,mcp,installedTools:exclusive(r.permMode)?toolInventory():[],dirs:exclusive(r.permMode)?(SETTINGS.addDirs||[]):[],id:r.id,mode:r.permMode,scope:identity.scope,autoCompactWindow:SETTINGS.autoCompactWindow||0,sid:s.id,
      cwd:s.cwd,previousCwd:s.threadCwd||'',knownExec:!s.devThread&&s.registeredExec===true,thread:s.devThread?'':s.threadId||'',message:r.text,attachments:r.attachments||[],attachmentHashes:r.attachmentRecords?.map(a=>a.sha),model:r.model,effort:r.effort};
    if(JSON.stringify(delivery).length>175000){end(r,{error:'任务配置过大，请减少技能、MCP 或附件后重试'});return;}
    command(delivery);
  }
}
function timeline(r,entry){
  // A late user interruption must not disappear behind a full history of notices.
  if(r.timeline.length>=180&&entry.kind==='inject'){
    let i=r.timeline.findIndex(t=>t.kind==='note'&&!t.plan);
    if(i<0)i=r.timeline.findIndex(t=>t.kind==='tool'&&typeof t.ok==='boolean');
    if(i<0)i=r.timeline.findIndex(t=>t.kind!=='inject');
    r.timeline.splice(Math.max(0,i),1);
  }
  if(r.timeline.length<180)r.timeline.push({at:r.answer.length,...entry});
}
function note(r,text){flushPend(r);timeline(r,{kind:'note',text});emit(r,{type:'note',text,kind:'info'});}
function resolve(r,token,ok){
  const index=r.perms.findIndex(q=>q.id===token);if(index<0)return;
  r.perms.splice(index,1);
  timeline(r,{kind:'note',text:ok?'已提交回答':'问题未回答'});
  emit(r,{type:'perm_resolved',id:token,behavior:ok?'allow':'deny'});state();
}
function end(r,m){
  if(m.disconnected)identity.ready=false;
  if(r.finishTimer)clearTimeout(r.finishTimer);
  flushPend(r);
  for(const [key,row] of r.cards||[]){
    if(row.finished)continue;
    const outcome=m.aborted?'interrupted':m.error?'error':'unknown';
    delete row.lastOutput;delete row.progress;
    Object.assign(row,{outcome,ok:false,text:''});
    emit(r,{type:'tool_result',id:key,tool_use_id:key,text:'',ok:false,outcome});
  }
  for(const request of steering.values())if(request.run===r)request.finish(false);
  const s=getSession(r.sessionId),durationMs=Date.now()-r.startedAt;
  for(const q of [...r.perms])resolve(r,q.id,false);
  const extra=String(m.error||m.note||'');
  if(extra){emit(r,{type:'note',text:extra,kind:m.error?'error':'info'});}
  if(s){
    record(r,s);
    s.tasks=r.tasks||[];
    if(r.window>0&&r.model)s.lastWindow={model:r.model,tokens:r.window};
    if(exclusive(r.permMode)){
      const fallback=r.timeline.filter(x=>x.name==='Edit'&&x.ok).map(x=>x.text).join('\n');
      s.lastDiff={turn:r.id,text:(r.diff||fallback).slice(0,48000),limited:!!r.limited||fallback.length>48000,at:Date.now(),partial:!!m.aborted||!!m.error};
    }
    s.turns.push({...(r.agents?{agents:r.agents}:{}),...(r.timeline.length?{timeline:r.timeline}:{}),...(r.usageAt?{usageAt:r.usageAt,usage:r.usage,toolCount:r.toolCount||0}:{}),model:r.model||s.model,outputTokens:r.usage?.outputTokens,contextTokens:r.context,contextWindow:r.window,id:r.id,user:r.text,...(r.attachmentRecords?{attachments:r.attachmentRecords}:{}),answer:r.answer+(extra?'\n\n'+extra:''),durationMs,interrupted:!!m.aborted});
    s.mtime=Date.now();
    if(!persist(s))emit(r,{type:'error',message:'会话视图保存失败'});
  }
  RUNS.delete(r.id);
  if(r.mcpRefresh)clearTimeout(r.mcpRefresh);
  emit(r,{type:'run_end',...(r.attachments?.length?{attachmentCid:r.cid,attachmentRejected:m.attachmentRejected===true}:{}),outputTokens:r.usage?.outputTokens,contextTokens:r.context,contextWindow:r.window,aborted:!!m.aborted,failed:!!m.error,durationMs});
  if(process.env.POCKET_NATIVE&&!m.aborted)command({op:'taskEnded'});
  if(m.aborted||m.error)for(const q of pending)if(q.sessionId===r.sessionId)q.held=true;
  rememberReceipt(r.idem,r.id,r.sessionId);
  if(m.disconnected){
    if(!m.cancelled)markDisconnected(r,s);
    // No automatic restart of work queued against a dead engine, even when the
    // same account reconnects before a sign-out event can reach the gateway.
    for(const q of pending.splice(0)){rememberReceipt(q.idem,q.id,q.sessionId);markDisconnected(q,getSession(q.sessionId));}
  }
  checkpoint(pending);
  state();publish({type:'sessions_changed',op:'update',ids:[r.sessionId]});begin();
}
export function onHost(m){
  if(m.op==='background'){flushRecovery();return;}
  if(m.op==='providerLock'){
    const granted=!!m.ticket&&!providerLock&&!queueBusy();
    if(granted)providerLock=m.ticket;
    command({op:'providerLock',ticket:m.ticket,ok:granted});return;
  }
  if(m.op==='providerUnlock'){if(m.ticket===providerLock)providerLock='';return;}
  if(m.op==='steered'){
    const request=steering.get(m.ticket);
    if(request)request.finish(m.ok===true&&m.id===request.run.id);
    return;
  }
  if(m.op==='identity'){
    if(m.scope!==identity.scope){
      resetMcp();clearSkillDiscovery();
      identity.ready=false;
      if(RUNS.size){ for(const r of RUNS.values())end(r,{aborted:true,disconnected:true}); }
      identity.limits=null;pending.length=0;idem.clear();follows.clear();dropAccountReplay();setScope(m.scope||'');restoreQueue(pending,idem);
    }
    identity.provider=apiId(m.provider)?m.provider:'codex';
    identity.providers=Array.isArray(m.providers)?m.providers:[];
    identity.documents=!!m.documents;identity.shell=!!m.shell;identity.ready=!!m.ready;identity.loggedIn=!!m.loggedIn&&!!identity.scope;
    identity.model=m.model||'';identity.models=Array.isArray(m.models)?m.models:[];
    state();publish({type:'sessions_changed',op:'refresh'});publish({type:'quota'});begin();return;
  }
  if(m.op==='limits'&&identity.loggedIn){identity.limits=m.limits;publish({type:'quota'});return;}
  const r=RUNS.get(m.id);if(!r)return;
  const s=getSession(r.sessionId);
  if(m.op==='accepted'){
    if(!r.accepted&&s?.threadId&&s.threadId===m.thread){r.accepted=true;checkpoint(pending);}
    return;
  }
  if(m.op==='skillDiscovery'){noteSkillDiscovery(r.skillRoots,m.found);return;}
  if(m.op==='mcpStatus'){
    if(m.state&&noteMcp(r,{...m.state,name:m.name})){
      // Never persist raw RPC messages or server-provided error strings in session history.
      if(!r.mcpRefresh)r.mcpRefresh=setTimeout(()=>{r.mcpRefresh=null;if(RUNS.get(r.id)===r)publish({type:'caps_updated'});},300);
    }
    return;
  }
  if(m.op==='thread') {
    const renew=s?.threadId&&s.threadId===m.replaces&&m.thread!==s.threadId&&r.permMode==='insane'&&m.registeredExec===true;
    if(!s || !m.thread || (!renew&&!s.devThread && s.threadId && s.threadId!==m.thread))return;
    if(renew){s.previousThread=s.threadId;note(r,'已切换到新线程，原有本地记录已保留。')}
    const toolNotice=bindTools(s,m,r.permMode);
    if(toolNotice)note(r,toolNotice);
    if(s.devThread){s.previousThread=s.threadId;delete s.devThread;}
    r.deviceSource=String(m.deviceSource||'');s.lastDeviceSource=r.deviceSource;
    r.execution=m.execution;s.lastExecution=m.execution;s.threadId=m.thread;delete s.threadCwd;
    r.model=m.model||r.model||identity.model;
    if(['agents','override','unlisted'].includes(m.instructions))s.instructions={source:m.instructions,at:Date.now()};
    else delete s.instructions;
    const prior=s.turns.at(-1);
    if(s.lastWindow?.model===r.model&&s.lastWindow?.tokens>0)r.window=s.lastWindow.tokens;
    else if(prior?.model===r.model&&prior?.contextWindow>0)r.window=prior.contextWindow;
    if(!persist(s)){command({op:'stop',id:r.id});note(r,'线程标识无法保存，已请求停止');}
    checkpoint(pending);return;
  }
  if(m.op==='activity'){
    if(m.stage==='finishing'){
      if(!r.finishTimer)r.finishTimer=setTimeout(()=>{if(RUNS.get(r.id)===r)activity(r,'finishing');},250);
    }else if(['image','imageRead','retrying',''].includes(m.stage))activity(r,m.stage);
    return;
  }
  if(m.op==='generatedImage'){
    const path=String(m.path||'');
    if(!/^\/\.pocket-images\/[a-f0-9]{32}\.(png|jpg|webp|gif)$/.test(path)||r.answer.includes(path))return;
    flushPend(r);
    const text=`\n\n![生成的图片](${path})\n\n`;
    r.answer+=text;emit(r,{type:'delta',text});checkpoint(pending,true);return;
  }
  if(m.op==='delta'){
    const text=String(m.text||'');if(!text)return;
    const first=!r.answer;r.answer+=text;textFlow.push(r,text);checkpoint(pending,!first);return;
  }
  if(m.op==='correct') {
    flushPend(r);
    const part=String(m.text||''); const length=Number(m.length)||0;
    if(!Number.isSafeInteger(length)||length<0||length>r.answer.length)return;
    const start=r.answer.length-length;
    if(start<(r.segmentAt||0)||r.timeline.some(t=>t.at>start))return; // never replace text across a closed tool segment
    r.answer=r.answer.slice(0,start)+part;
    emit(r,{type:'assistant_text',text:part,replaceChars:length});checkpoint(pending,true);return;
  }
  if(m.op==='tokens'){
    accumulate(r,s,m);
    if(r.usage){emit(r,{type:'usage',contextTokens:r.context,contextWindow:r.window});emit(r,{type:'run_tokens',out:r.usage.outputTokens});}return;
  }
  if(m.op==='question'&&Array.isArray(m.questions)&&m.questions.length){
    if(r.perms.some(q=>q.id===m.token))return;
    const q={id:m.token,tool:'AskUserQuestion',input:{questions:m.questions},reason:'Codex 等待回答',at:Date.now()};
    r.perms.push(q);flushPend(r);emit(r,{type:'perm_request',...q});state();
    if(process.env.POCKET_NATIVE)command({op:'questionNotice'});
    return;
  }
  if(m.op==='resolved'){resolve(r,m.token,!!m.accepted);return;}
  if(m.op==='note'){note(r,String(m.text||'').slice(0,400));return;}
  if(m.op==='diff'&&exclusive(r.permMode)){
    r.diff=redact(String(m.text||'').slice(0,48000));r.limited=!!m.limited;return;
  }
  if(m.op==='plan'){
    r.tasks=Array.isArray(m.tasks)?m.tasks.slice(0,24):[];
    publish({type:'tasks',sessionId:r.sessionId,tasks:r.tasks});
    const prev=r.timeline.find(t=>t.plan);const text='计划\n'+String(m.text||'').slice(0,3600);
    if(prev)prev.text=text;else timeline(r,{kind:'note',plan:true,text});return;
  }
  if(m.op==='terminals'){r.bgList=m.rows||[];state();return;}
  if((m.op==='output'||m.op==='progress')&&exclusive(r.permMode)){
    const key=r.id+':'+String(m.key||'').slice(0,160),row=r.cards?.get(key);
    if(!row||row.finished)return;
    const patch={};
    if(m.op==='output'&&row.name==='Bash'){
      patch.output=redact(String(m.text||'')).slice(-3000);
      if(!patch.output||patch.output===row.lastOutput)return;
      row.lastOutput=patch.output;
    }else if(m.op==='progress'&&['Edit','MCP'].includes(row.name)){
      const input=stepInput(row.name,m.input,redact,row.input);
      if(JSON.stringify(input)!==JSON.stringify(row.input)){row.input=input;patch.input=input;}
      const n=Number(m.count);
      if(Number.isInteger(n)&&n>=(m.kind==='percent'?0:1)&&n<=99999){
        const label=row.name==='Edit'&&m.kind==='files'?`${n} 个文件`:m.kind==='percent'&&n<=100?`${n}%`:`进度更新 ${n}`;
        if(label!==row.progress){patch.progress=label;row.progress=label;}
      }
      if(!Object.keys(patch).length)return;
    }else return;
    // Only the latest preview is retained for reconnect. Never reorder state after a terminal event.
    emit(r,{type:'tool_update',id:key,status:'running',...patch});return;
  }
  if(m.op==='agent'){
    const a=r.agents??=[];if(a.length>70)return;
    const id=String(m.agent).slice(0,128),at=Date.now();
    let spawn=a.find(x=>x.id===id&&x.k==='spawn');
    if(!spawn){spawn={id,k:'spawn',name:'Codex · '+id.slice(0,8),tool:r.id+':'+m.key,at,text:m.prompt};a.push(spawn)}
    if(m.status==='running'||m.status==='pendingInit'){
      if(m.action==='resumeAgent')a.push({id,tool:spawn.tool,k:'resume',at});
    }else a.push({id,tool:spawn.tool,k:'done',at,status:m.status==='completed'?'done':m.status,why:String(m.summary||'').slice(0,200),text:m.summary});
    return;
  }
  if(m.op==='tool'){
    const key=r.id+':'+String(m.key||'').slice(0,160);
    const name=String(m.name||'Tool').slice(0,100),summary=String(m.text||'').slice(0,300);
    const keep=exclusive(r.permMode)&&['Bash','Edit','android_exec'].includes(name)&&m.done&&m.display;
    const preview=keep?summary+'\n'+String(m.display).slice(0,12000):summary;

    const clean=redact(preview);
    const text=(r.savedChars||0)+clean.length<48000?clean:redact(summary);
    if(m.done)r.savedChars=(r.savedChars||0)+text.length;
    const cards=r.cards??=new Map();
    let row=cards.get(key);
    if(row?.finished||row&&!m.done)return;
    const input=stepInput(name,m.input,redact,row?.input);
    flushPend(r);
    if(!row){
      r.toolCount=(r.toolCount||0)+1;
      row={kind:'tool',key,name,input,at:r.answer.length};
      cards.set(key,row);
      if(r.timeline.length<180)r.timeline.push(row);
      emit(r,{type:'tool_use',id:key,name,input,...(m.done?{outcome:stepOutcome(m)}:{})});
    }
    if(m.done){
      if(JSON.stringify(input)!==JSON.stringify(row.input)){
        row.input=input;emit(r,{type:'tool_update',id:key,name,input});
      }
      const outcome=stepOutcome(m);
      delete row.lastOutput;delete row.progress;
      Object.assign(row,{ok:!m.failed,text,outcome,...(Number.isInteger(m.exitCode)?{exit:m.exitCode,serverStatus:String(m.rawStatus||'').slice(0,30)}:{})});
      cards.set(key,{finished:true});
      emit(r,{type:'tool_result',id:key,tool_use_id:key,text:clean,ok:!m.failed,outcome,cancelled:outcome==='cancelled'});
    }
    return;
  }
  if(m.op==='end')end(r,m);
}
export function busy(sid){return [...pending,...RUNS.values()].some(r=>r.sessionId===sid);}
export async function routeQueue(req,res,u,p){
  if(req.method!=='POST'||!['/api/task/stop','/api/perm/answer','/api/interrupted/dismiss','/api/chat','/api/abort','/api/queue/remove','/api/queue/clear','/api/queue/promote'].includes(p))return NEXT;
  const scope=identity.scope;
  const b=await readJsonObj(req,res,1<<20); if(!b)return;
  if(providerLock)return sendJson(res,409,{error:'正在切换模型提供商'});
  if(scope!==identity.scope)return sendJson(res,409,{error:'账号已变化'});
  if(p==='/api/interrupted/dismiss'){
    const i=interrupted.findIndex(e=>e.id===b.id);
    if(i>=0){
      const [entry]=interrupted.splice(i,1);
      if(!checkpoint(pending)){interrupted.splice(i,0,entry);return sendJson(res,507,{error:'中断记录未能保存'});}
    }
    state();return sendJson(res,200,{ok:true});
  }
  if(p==='/api/perm/answer'){
    const r=RUNS.get(b.runId),q=r?.perms.find(v=>v.id===b.id);
    if(!q||q.sending||!identity.loggedIn)return sendJson(res,409,{error:'问题已处理或已失效'});
    if(b.always||b.mode||!['allow','deny'].includes(b.behavior))return sendJson(res,400,{error:'不支持永久授权'});
    const answers=Object.create(null);
    if(b.behavior==='allow'){
      for(const item of q.input.questions){
        const a=b.answers?.[item.question];
        if(typeof a==='string'&&a.trim()&&a.length<=2000)answers[item.question]=a;
      }
      if(!Object.keys(answers).length)return sendJson(res,400,{error:'请先提交有效回答'});
    }
    q.sending=true;
    command({op:'answer',id:r.id,token:q.id,...(b.behavior==='allow'?{answers}:{})});
    return sendJson(res,200,{ok:true});
  }
  if(p==='/api/task/stop'){
    const r=RUNS.get(b.runId);
    if(!r||!exclusive(r.permMode)||r.sessionId!==b.sessionId||!r.bgList?.some(x=>x.id===b.taskId))return sendJson(res,409,{message:'任务已结束或不属于这个会话'});
    const result=await hostRequest('stopTerminal',{scope,runId:r.id,sessionId:r.sessionId,taskId:b.taskId});
    return sendJson(res,result.ok?200:409,result);
  }
  if(p==='/api/abort'){
    const r=RUNS.get(b.id); if(!r)return sendJson(res,404,{error:'本轮已结束'});
    for(const q of pending)if(q.sessionId===r.sessionId)q.held=true;
    command({op:'stop',id:r.id});state();return sendJson(res,200,{ok:true});
  }
  if(p.startsWith('/api/queue/')){
    const before=pending.slice();
    const i=pending.findIndex(q=>q.id===b.id);
    if(p.endsWith('/clear')){for(let k=pending.length-1;k>=0;k--)if(Array.isArray(b.ids)&&b.ids.includes(pending[k].id))pending.splice(k,1);}
    else if(i>=0){
      if(p.endsWith('/promote')&&pending[i].permissionKey!==permissionKey(getSession(pending[i].sessionId)))return sendJson(res,409,{error:'权限已变更，请移除旧消息后重新发送'});
      const [q]=pending.splice(i,1);if(p.endsWith('/promote'))pending.unshift({...q,held:false});}
    if(!checkpoint(pending)){
      pending.splice(0,pending.length,...before);
      return sendJson(res,507,{error:'队列变更未能保存'});
    }
    state();begin();return sendJson(res,200,{ok:true});
  }
  let text=String(b.message||'').trim();
  const originalText=text;
  if((!text&&!b.attachments?.length)||text.length>12000)return sendJson(res,400,{error:'消息不能为空，且不超过 12000 个字符'});
  if(!identity.loggedIn){command({op:'account'});return sendJson(res,409,{error:apiId(identity.provider)?'接口未就绪，请检查提供商配置':'请先登录 ChatGPT 或配置接口'});}
  if(!identity.ready && !RUNS.size)return sendJson(res,409,{error:'Codex 尚未就绪'});
  if(b.idem!=null&&(typeof b.idem!=='string'||b.idem.length>200))return sendJson(res,400,{error:'消息标识无效'});
  if(b.idem && idem.has(b.idem))return sendJson(res,200,{...idem.get(b.idem),duplicate:true});
  if(pending.length>=30)return sendJson(res,429,{error:'队列已满'});
  let sid=b.sessionId || (b.follow && follows.get(b.follow));
  if(b.follow&&!sid)return sendJson(res,409,{error:'无法确认跟随会话，请重试'});
  let s=sid&&getSession(sid);
  if(sid&&(!s||s.deleted))return sendJson(res,404,{error:'会话不存在'});
  if(b.idem?.startsWith('intr_cont_')){
    const source=recoveryView().find(it=>it.id===b.idem.slice(10));
    if(!source?.canContinue||source.sessionId!==sid||busy(sid))return sendJson(res,409,{error:'中断记录已变化，请刷新会话'});
  }
  if(text==='/compact'&&(!s?.threadId||s.devThread||b.attachments?.length||b.mode==='inject'||b.mode==='interrupt'))return sendJson(res,409,{error:'请在已有会话中单独发送 /compact'});
  const planOnly=/^\/plan\s+\S/.test(text);
  const reviewOnly=/^\/review(?:\s|$)/.test(text);
  if(/^\/full\s/.test(text))return sendJson(res,409,{error:'单轮提权已取消。请在权限菜单选择完全访问，再发送任务。'});
  if((planOnly||reviewOnly)&&['inject','interrupt'].includes(b.mode))return sendJson(res,409,{error:'权限指令请作为新一轮发送'});
  const project=b.projectId&&projectById(b.projectId);
  if(b.projectId&&!project)return sendJson(res,404,{error:'项目不存在'});
  const cwd=s?.cwd||project?.path||CFG.workspace;

  if(!usableDirectory(cwd))return sendJson(res,403,{error:'工作目录不可用'});
  const pin=(!s&&b.pin)||{};
  const {model,effort}=effectiveSession(s||{cwd,model:pin.model,effort:pin.effort});
  const item=identity.models.find(m=>m.id===model);
  const intake=captureAttachments(b.attachments,item);
  if(intake.error)return sendJson(res,400,{error:intake.error});
  const attachments=intake.files;
  if(!text&&!attachments.length)return sendJson(res,400,{error:'消息不能为空'});
  let skill=null;
  if(/^\/skill(?:\s|$)/.test(text)||text.startsWith('$')){
    try{skill=parseSkill(text);}catch(e){return sendJson(res,400,{error:e.message});}
    if(skill&&(SETTINGS.safeMode||['inject','interrupt'].includes(b.mode)))return sendJson(res,409,{error:'请在开发模式下作为独立任务调用技能'});
  }
  if(!skill&&text.startsWith('/')&&!planOnly&&!reviewOnly&&!SETTINGS.safeMode){
    try{text=expandCustomCommand(text,cwd).text;}
    catch(e){return sendJson(res,400,{error:e.message});}
    if(!text||text.length>12000)return sendJson(res,400,{error:'指令展开后超出单条消息长度'});
  }
  if(['inject','interrupt'].includes(b.mode)){
    const active=[...RUNS.values()].find(r=>r.sessionId===sid);
    if(!active||active.reviewOnly||active.planOnly||active.permissionKey!==permissionKey(s)||attachments.length||active.perms.length)return sendJson(res,409,{error:'当前轮不支持这条插话，请使用普通发送'});
    const accepted=await steer(active,text,b.idem);
    if(!accepted)return sendJson(res,409,{error:'未获 Codex 插话确认，未自动重发'});
    return sendJson(res,200,{id:active.id,sessionId:sid,started:true,injected:true});
  }
  if(b.pin?.provider&&b.pin.provider!==(identity.provider||'codex'))return sendJson(res,409,{error:'接口已变化，请重新选择模型'});
  // Resolve once at admission, including effort and the actual containing project.
  // Remember only explicit choices on the session, never the thread's last model.
  if(pin.model&&!identity.models.some(m=>m.id===pin.model))return sendJson(res,409,{error:'指定型号不可用，请重新选择'});
  if(model&&!item&&(apiId(identity.provider)||identity.models.length&&model!==identity.model))
    return sendJson(res,409,{error:'会话或项目型号不在当前接口中，请重新选择'});
  if(pin.effort&&!item?.efforts?.includes(pin.effort))return sendJson(res,400,{error:'型号不支持此思考强度'});
  if(!s){
    sid=crypto.randomUUID();
    if(pin.perm&&!modes.includes(pin.perm))return sendJson(res,400,{error:'权限模式无效'});
    s={id:sid,docMode:pin.perm||'',title:(text||path.basename(attachments[0])).replace(/\s+/g,' ').slice(0,65),mtime:Date.now(),pinned:0,cwd,turns:[],model:pin.model||'',effort:pin.effort||''};
    if(!persist(s))return sendJson(res,500,{error:'无法保存会话'});
  }
  const id=crypto.randomUUID();
  pending.push({id,sessionId:sid,originalText,model,effort,skill,attachments,attachmentRecords:intake.records||[],planOnly,reviewOnly,permissionKey:permissionKey(s),idem:typeof b.idem==='string'?b.idem.slice(0,200):'',projectId:project?.id||'',cid:String(b.cid||'').slice(0,100),text,follow:b.follow,at:Date.now(),held:false});
  if(!checkpoint(pending)){pending.pop();return sendJson(res,507,{error:'存储空间不足，未发送'});}
  follows.set(id,sid);if(follows.size>400)follows.delete(follows.keys().next().value);
  const result={id,sessionId:sid,started:identity.ready&&RUNS.size<parallelLimit()&&(!RUNS.size||(planOnly||reviewOnly||SETTINGS.safeMode))&&![...RUNS.values()].some(r=>r.sessionId===sid||exclusive(r.permMode)),injected:false};
  if(b.idem){idem.set(b.idem,result);if(idem.size>400)idem.delete(idem.keys().next().value);}
  sendJson(res,200,result);state();begin();
}

export const QUEUE=pending;export const sidForItem=it=>it.sessionId;export const queueBusy=()=>pending.length>0||RUNS.size>0;
