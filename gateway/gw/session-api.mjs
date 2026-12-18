import {CFG} from './config.mjs';
import {NEXT,readJsonObj,sendJson} from './http.mjs';
import {getSession,identity,listSessions,persist} from './runs.mjs';
import {busy} from './queue.mjs';
import {publish} from './bus.mjs';
import {loadState, saveState} from './statefile.mjs';
import path from 'node:path';
const configFile=path.join(CFG.home,'appearance.json');
const settings=loadState(configFile,{shape:j=>j && typeof j==='object' ? j:undefined, fallback:()=>({})}).data;
const touched = s=>{if(!persist(s))throw Object.assign(new Error('会话未能保存'),{status:507});publish({type:'sessions_changed',ids:[s.id],op:'update'});};
export async function routeSessionApi(req,res,u,p){
  const get=req.method==='GET';const ok=v=>sendJson(res,200,v);
  const model=identity.model;
  const provider={id:'codex',label:'Codex CLI',group:'codex',login:true,nativeModels:true,defaultModel:model,hasKey:identity.loggedIn,protocol:'codex'};
  if(get && p==='/api/sessions'){
    const sessions=listSessions();return ok({sessions:sessions.slice(0,Number(u.searchParams.get('limit'))||5000),total:sessions.length,workspace:CFG.workspace});
  }
  if(get && p==='/api/sessions/search') {
    const q=String(u.searchParams.get('q')||'').toLowerCase();
    const results=listSessions().filter(s=>s.title.toLowerCase().includes(q)||getSession(s.id).turns.some(t=>(t.user+t.answer).toLowerCase().includes(q)));
    for(const hit of results){
      const msgs=getSession(hit.id).turns.flatMap(t=>[t.user,t.answer]).filter(t=>t.toLowerCase().includes(q));
      hit.count=msgs.length;hit.inTitle=hit.title.toLowerCase().includes(q);
      const text=msgs[0]||hit.title;hit.snippet=text.slice(Math.max(0,text.toLowerCase().indexOf(q)-48)).slice(0,160);
    }
    return ok({q,results,total:results.length});
  }
  if(get && p==='/api/trash')return ok({items:listSessions(5000,true),keepDays:0});
  if(get && p==='/api/status')return ok({keyMode:'login',auth:{loggedIn:identity.loggedIn},workspace:CFG.workspace,provider:'codex',model});
  if(get && p==='/api/notices')return ok({items:[]});
  if(get && p==='/api/app/upd_status')return ok({items:[],updates:0});
  if(get && p==='/api/providers')return ok({active:'codex',configFound:true,providers:[provider]});
  if(get && p==='/api/login/status')return ok({loggedIn:identity.loggedIn,authMethod:identity.loggedIn?'chatgpt':'none',loginMode:true,limits:identity.limits||undefined});
  if(get && p==='/api/models') {
    const currentSession=getSession(u.searchParams.get('sid'));
    const current=currentSession?.model||u.searchParams.get('model')||model;
    const choices=identity.models.length?identity.models:model?[{id:model,name:model}]:[];
    const effort=currentSession?.effort||u.searchParams.get('effort')||'';
    return ok({provider:'codex',listProvider:'codex',current,defaultModel:model,effort,nativeModels:true,
      providers:[{...provider,usable:identity.loggedIn,keyMode:'login'}],models:choices,
      effortLevels:choices.find(v=>v.id===current)?.efforts||[]});
  }
  if(get && p==='/api/capabilities')return ok({workspace:CFG.workspace,provider:'codex',model,loggedIn:identity.loggedIn,slashCommands:['/login','/new','/rename','/undo'].map(name=>({name:name.slice(1)}))});
  if(get && p==='/api/app/status')return ok({items:[]});
  if(get && p==='/api/settings')return ok({...settings,provider:'codex',model,permissionMode:'default',maxParallel:1,workspace:CFG.workspace});
  if(get && p==='/api/safe-mode')return ok({on:false});
  if(get && p==='/api/session-model'){
    const s=getSession(u.searchParams.get('sessionId')||u.searchParams.get('id'));
    return ok({provider:'codex',model:s?.model||u.searchParams.get('model')||model,defaultModel:model,own:!!s?.model,effort:s?.effort||u.searchParams.get('effort')||'',cwd:s?.cwd||CFG.workspace,permissionMode:'default'});
  }
  if(get)return NEXT;
  const match=p.match(/^\/api\/session\/([0-9a-f-]{36})(?:\/(rename|pin|misc))?$/);
  if(!match&&!['/api/settings','/api/session-model','/api/sessions/trash','/api/trash/restore'].includes(p))return NEXT;
  const b=await readJsonObj(req,res,1<<20);if(!b)return;
  if(p==='/api/settings'){
    const changes={};for(const k of ['lang','skin','theme','fontScale','font','fontFamily','userName','profile','showThinking','hideTools','showStep','showTime','wrapCode','avatar','accent','bgm','chatBg','sendOnEnter','showUsage','composerStyle']) if(Object.hasOwn(b,k))changes[k]=b[k];
    Object.assign(settings,changes);if(!saveState(configFile,settings))return sendJson(res,500,{error:'设置保存失败'});
    return ok({...settings,provider:'codex',model,permissionMode:'default',maxParallel:1,workspace:CFG.workspace,ok:true});
  }
  if(p==='/api/session-model'){
    const s=getSession(b.sessionId||b.id);if(!s)return sendJson(res,404,{error:'会话不存在'});
    if(b.reset){s.model='';s.effort='';}
    if(b.model && !identity.models.some(m=>m.id===b.model))return sendJson(res,400,{error:'该模型不在 Codex 列表内'});
    if(typeof b.model==='string')s.model=b.model;
    if(typeof b.effort==='string')s.effort=b.effort;
    touched(s);return ok({ok:true,provider:'codex',model:s.model||model,effort:s.effort});
  }
  const ids=match?[match[1]]:b.ids,done=[],failed=[],locked=[];
  if(!Array.isArray(ids))return sendJson(res,400,{error:'invalid ids'});
  for(const id of ids){
    const s=getSession(id);if(!s){failed.push(id);continue;}
    if(match?.[2]==='rename')s.title=String(b.title||s.title).slice(0,150);
    else if(match?.[2]==='pin')s.pinned=b.pin?Date.now():0;
    else if(match?.[2]==='misc')s.misc=!!b.misc;
    else if(req.method==='DELETE'||!match){
      if(busy(id)){locked.push(id);continue;}
      s.deleted=p!=='/api/trash/restore';if(s.deleted)publish({type:'session_gone',id});
    } else return NEXT;
    touched(s);done.push(id);
    if(match?.[2])publish({type:'session_meta',sessionId:id,op:match[2],title:s.title,pinned:s.pinned,misc:!!s.misc});
  }
  return ok({ok:!locked.length&&!failed.length,done,failed,busy:locked});
}
