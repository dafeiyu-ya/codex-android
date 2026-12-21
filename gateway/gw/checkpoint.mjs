// Durable UI recovery only. Do not requeue a task, an attachment, a command or consent.
import path from 'node:path';
import {CFG} from './config.mjs';
import {identity,RUNS,getSession,persist} from './runs.mjs';
import {loadState,saveState} from './statefile.mjs';
export const interrupted=[];
let timer,dir='';
const receipts=new Map();
const MAX_PARTIAL=128*1024;
function partial(text){
  let n=Math.min(text.length,MAX_PARTIAL);
  if(n<text.length&&/[\uD800-\uDBFF]/.test(text[n-1]))n--;
  return text.slice(0,n);
}
export function rememberReceipt(key,id,sid){
  if(!dir||typeof key!=='string'||!key||key.length>200)return;
  receipts.set(key,{key,id,sid});
  if(receipts.size>400)receipts.delete(receipts.keys().next().value);
}
function exposed(r){
  const s=getSession(r.sessionId);
  const answer=r.answer||'';
  return {id:r.id,sessionId:r.sessionId,text:r.originalText??r.text,at:r.startedAt||r.at,
    attached:!!r.attachments?.length,partial:partial(answer),partialCut:answer.length>MAX_PARTIAL,
    started:!!r.startedAt,accepted:r.accepted===true,bound:!!s?.threadId,thread:s?.threadId||'',cwd:s?.cwd||'',
    canResume:!r.planOnly&&!r.reviewOnly&&r.permMode!=='plan'&&r.text!=='/compact',
    projectId:r.projectId||'',idem:r.idem||''};
}
function marker(it,s,reason){
  const accepted=it.accepted===true;
  const bound=!!it.thread&&it.thread===s.threadId&&it.cwd===s.cwd&&!s.devThread;
  return {id:it.id,sessionId:s.id,at:it.at||Date.now(),text:it.text,started:!!it.started,
    accepted,bound,thread:it.thread||'',cwd:it.cwd||'',canResume:it.canResume===true,attached:!!it.attached,unstarted:!accepted,
    canContinue:accepted&&bound&&!it.attached&&it.canResume===true,
    cause:reason,req:{projectId:it.projectId||''},idem:it.idem||''};
}
export function markDisconnected(r,s){
  if(!s||s.deleted||interrupted.some(it=>it.id===r.id))return;
  interrupted.push(marker(exposed(r),s,'engine'));
}
export function recoveryView(){
  return interrupted.filter(it=>{const s=getSession(it.sessionId);return s&&!s.deleted;})
    .map(({idem,thread,cwd,canResume,partial,partialCut,...view})=>{
      const s=getSession(view.sessionId);
      return {...view,canContinue:view.canContinue&&s.threadId===thread&&s.cwd===cwd&&s.turns.at(-1)?.id===view.id};
    });
}
export function checkpoint(pending,soon=false){
  if(!dir||!identity.scope)return true;
  if(soon){timer??=setTimeout(()=>checkpoint(pending),900).unref();return true;}
  clearTimeout(timer);timer=null;
  if(interrupted.length>50)interrupted.splice(0,interrupted.length-50);
  const current=[...RUNS.values(),...pending].filter(r=>!r.taskId).map(exposed);
  const saved=interrupted.filter(it=>getSession(it.sessionId));
  return saveState(dir,{current,interrupted:saved,receipts:[...receipts.values()]},{pretty:false,mode:0o600});
}
export function restoreQueue(pending,idem){
  clearTimeout(timer);timer=null;interrupted.length=0;receipts.clear();
  dir=identity.scope?path.join(CFG.home,'sessions',identity.scope,'recovery.json'):'';
  if(!dir)return;
  const old=loadState(dir,{shape:o=>Array.isArray(o.current)&&Array.isArray(o.interrupted)?o:undefined,fallback:()=>({current:[],interrupted:[]})}).data;
  const restoreKey=(key,id,sid)=>{
    if(typeof key!=='string'||!key||key.length>200||typeof id!=='string'||!getSession(sid))return;
    rememberReceipt(key,id,sid);idem.set(key,{id,sessionId:sid,started:false,injected:false});
  };
  if(Array.isArray(old.receipts))for(const v of old.receipts.slice(-400))if(v)restoreKey(v.key,v.id,v.sid);
  const seen=new Set();
  for(const it of [...old.interrupted.slice(-50),...old.current.slice(-34)]){
    const s=getSession(it?.sessionId);
    if(!s||typeof it.text!=='string'||it.text.length>12000||typeof it.id!=='string'||!it.id||seen.has(it.id))continue;
    seen.add(it.id);restoreKey(it.idem,it.id,s.id);
    const prior=s.turns.find(t=>t.id===it.id);
    if(s.deleted||prior&&!prior.recovered&&!prior.interrupted)continue;
    let unsaved=null;
    if(it.started&&!prior){
      const body=partial(typeof it.partial==='string'?it.partial:'');
      const message=it.partialCut?'[连接中断，仅保留部分回复，未自动重发]':'[连接中断，未自动重发]';
      const recovered={id:it.id,user:it.text,answer:body+'\n\n'+message,interrupted:true,recovered:true,attachments:[]};
      if(!persist({...s,turns:[...s.turns,recovered],mtime:Date.now()}))unsaved=body;
    }
    // Repeated restarts must not turn an unacknowledged request into a continuation.
    const entry=marker(it,s,it.cause==='engine'?'engine':'gateway');
    // Keep the private recovery body until the projection was actually saved.
    if(unsaved!=null){entry.partial=unsaved;entry.partialCut=!!it.partialCut;}
    entry.req.projectId=it.req?.projectId||it.projectId||'';
    interrupted.push(entry);
  }
  checkpoint(pending);
}
