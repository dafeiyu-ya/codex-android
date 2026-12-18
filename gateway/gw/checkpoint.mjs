// The CLI keeps its own session. Save just enough UI state to ask the owner what to do after a process death.
// Never re-submit a model request or a consent after a restart.
import path from 'node:path';
import { CFG } from './config.mjs';
import { identity, RUNS, getSession, persist } from './runs.mjs';
import { loadState, saveState } from './statefile.mjs';
export const interrupted=[];
let timer,dir='';
function exposed(r){
  const s=getSession(r.sessionId);
  return {id:r.id,sessionId:r.sessionId,text:r.text,at:r.startedAt||r.at,
    attached:!!r.attachments?.length,partial:(r.answer||'').slice(0,128*1024),
    started:!!r.startedAt,projectId:r.projectId||'',bound:!!s?.threadId,idem:r.idem||''};
}
export function checkpoint(pending,soon=false){
  if(!dir||!identity.scope)return true;
  if(soon){timer??=setTimeout(()=>checkpoint(pending),900).unref();return true;}
  clearTimeout(timer);timer=null;
  if(interrupted.length>50)interrupted.splice(0,interrupted.length-50);
  const saved=[...RUNS.values(),...pending].filter(r=>!r.taskId).map(exposed);
  return saveState(dir,{current:saved,interrupted:interrupted.slice(-50)},{pretty:false,mode:0o600});
}
export function restoreQueue(pending,idem){
  clearTimeout(timer);timer=null;interrupted.length=0;
  dir=identity.scope?path.join(CFG.home,'sessions',identity.scope,'recovery.json'):'';
  if(!dir)return;
  const old=loadState(dir,{shape:o=>Array.isArray(o.current)&&Array.isArray(o.interrupted)?o:undefined,fallback:()=>({current:[],interrupted:[]})}).data;
  for(const it of [...old.interrupted,...old.current]){
    const s=getSession(it?.sessionId);
    if(!s||s.deleted||typeof it.text!=='string'||typeof it.id!=='string'||s.turns.some(t=>t.id===it.id&&!t.recovered&&!t.interrupted))continue;
    if(it.started&&!s.turns.some(t=>t.id===it.id)){
      s.turns.push({id:it.id,user:it.text,answer:(it.partial||'')+'\n\n[连接中断，未自动重发]',interrupted:true,recovered:true});
      s.mtime=Date.now();persist(s);
    }
    if(it.idem)idem.set(it.idem,{id:it.id,started:false,injected:false});
    interrupted.push({id:it.id,sessionId:s.id,at:it.at||Date.now(),text:it.text,cause:it.attached?'请重新选择附件，未自动发送':'工作台意外中断',
      unstarted:it.unstarted??(!it.started||!it.bound),started:!!it.started,bound:!!s.threadId,req:{projectId:it.req?.projectId||it.projectId||''},attached:!!it.attached,idem:it.idem||''});
  }
  checkpoint(pending);
}
