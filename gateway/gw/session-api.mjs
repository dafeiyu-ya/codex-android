import {pathBlocked} from './files.mjs';
import {changeMode,currentMode,revoke} from './document-modes.mjs';
import fs from 'node:fs';
import {applyWorkIslandSetting} from './work-island.mjs';
import {cmdDescs} from './commands.mjs';
import {listSkills} from './extensions.mjs';
import {RUNS} from './runs.mjs';
import {QUEUE,pump,parallelLimit} from './queue.mjs';
import {CFG} from './config.mjs';
import {NEXT,readJsonObj,sendJson} from './http.mjs';
import {getSession,identity,listSessions,persist} from './runs.mjs';
import {busy} from './queue.mjs';
import {publish} from './bus.mjs';
import {loadState, saveState} from './statefile.mjs';
import path from 'node:path';
import {SETTINGS as settings,configFile} from './settings-store.mjs';
const touched = s=>{if(!persist(s))throw Object.assign(new Error('会话未能保存'),{status:507});publish({type:'sessions_changed',ids:[s.id],op:'update'});};
export async function routeSessionApi(req,res,u,p){
  const get=req.method==='GET';const ok=v=>sendJson(res,200,v);
  const model=identity.models.some(m=>m.id===settings.model)?settings.model:identity.model;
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
  if(get && p==='/api/status')return ok({ok:true,product:'pocket',appVersion:process.env.CCAPP_APP_VERSION||'',version:(process.env.POCKET_CLI_VERSION||'0.179.0'),ready:identity.ready,hasLedger:true,safeMode:!!settings.safeMode,busy:!!RUNS.size,running:RUNS.size,queued:QUEUE.length,held:QUEUE.filter(q=>q.held).length,pid:process.pid,uptimeMs:process.uptime()*1000,providerLabel:'Codex CLI',keyMode:'login',auth:{loggedIn:identity.loggedIn},workspace:CFG.workspace,provider:'codex',model});
  if(get && p==='/api/notices')return ok({items:[]});

  if(get && p==='/api/providers')return ok({active:'codex',configFound:true,providers:[provider]});
  if(get && p==='/api/login/status')return ok({loggedIn:identity.loggedIn,authMethod:identity.loggedIn?'chatgpt':'none',loginMode:true,limits:identity.limits||undefined});
  if(get && p==='/api/models') {
    const currentSession=getSession(u.searchParams.get('sid'));
    const current=currentSession?.model||u.searchParams.get('model')||model;
    const choices=identity.models.length?identity.models:model?[{id:model,name:model}]:[];
    const effort=currentSession?.effort||u.searchParams.get('effort')||(current===model?settings.effort:'')||'';
    return ok({provider:'codex',listProvider:'codex',current,defaultModel:identity.model,effort,nativeModels:true,
      providers:[{...provider,usable:identity.loggedIn,keyMode:'login'}],models:choices,
      effortLevels:choices.find(v=>v.id===current)?.efforts||[]});
  }
  if(get&&p==='/api/cli/permissions'){
    const sid=u.searchParams.get('id')||'',s=getSession(sid),project=u.searchParams.get('projectId')||'';
    const draft=u.searchParams.get('draft');
    const selected=!sid&&['plan','default','fullAccess'].includes(draft)?draft:currentMode(s,project);
    const active=[...RUNS.values()].find(x=>x.sessionId===sid);
    const labels={plan:'只读 · 项目文件工具',planOnce:'单轮计划 · 不执行命令',default:'默认 · Android 项目文件工具，无终端',strict:'安全模式 · 逐次确认',workspace:'默认 · 官方工作区执行，额外权限单独询问',fullAccess:'完全访问 · 本机执行，不限项目',once:'单轮完全访问 · 不更改后续模式',dontAsk:'仅对话'};
    const preference={plan:'只读',default:'默认',fullAccess:'完全访问',dontAsk:'仅对话'};
    const actual=active?(labels[active.execution]||'正在准备或等待授权'):(labels[s?.lastExecution]||'暂无记录');
    const text=`会话设置：${preference[selected]||'默认'}${settings.safeMode?'（安全模式）':''}\n${active?'当前执行':'上次实际线程'}：${actual}\n\n/full 加任务：仅该轮申请完全访问\n/plan 加任务：仅该轮制定计划\n/full、/default、/plan 单独发送：切换会话设置\n\n完全访问可联网和修改其他项目；单轮结束后不会将该授权用于后续任务。`;
    return ok({ok:true,text});
  }
  if(get && p==='/api/capabilities'){
    const tools=identity.documents?['pocket_list','pocket_tree','pocket_search','pocket_read','pocket_read_lines','pocket_propose_create','pocket_propose_edit','pocket_review','pocket_ask']:[];
    const mode=currentMode(getSession(u.searchParams.get('sessionId')||u.searchParams.get('id')),u.searchParams.get('projectId'));
    if(mode==='fullAccess')tools.splice(0,tools.length,'Edit');
    if((identity.shell||mode==='fullAccess')&&!['plan','dontAsk'].includes(mode))tools.push('Bash');
    const deny=mode==='dontAsk'?tools:mode==='plan'?tools.filter(n=>n.startsWith('pocket_propose')||n==='pocket_review'):[];
    const skills=settings.safeMode?[]:listSkills().filter(x=>!x.orphan&&x.mode!=='off').map(x=>x.dir);
    const custom=settings.safeMode?[]:Object.entries(cmdDescs()).map(([name,c])=>({name,description:c.desc,hint:c.hint}));
    return ok({workspace:CFG.workspace,settings:{permissionMode:mode},provider:'codex',model,loggedIn:identity.loggedIn,tools,skills,rules:{allow:mode==='fullAccess'?tools:[],ask:mode==='fullAccess'?[]:tools.filter(n=>!deny.includes(n)),deny},
       slashCommands:[...['login','new','clear','rename','undo','skill','compact','tools','permissions','plan','default','full'].map(name=>({name})),...custom]});
  }
  if(p==='/api/perm/mode'&&req.method==='POST'){
    const scope=identity.scope,input=await readJsonObj(req,res,4096);if(!input)return;
    const result=changeMode(input,scope);if(!result.ok)return sendJson(res,400,result);pump();return ok(result);
  }
  if(get && p==='/api/app/status')return ok({items:[]});
  if(get && p==='/api/settings')return ok({...settings,provider:'codex',model,permissionMode:currentMode(),maxParallel:parallelLimit(),maxParallelCap:4,workspace:CFG.workspace});
  if(req.method==='POST' && p==='/api/safe-mode'){
    const input=await readJsonObj(req,res);if(!input)return;
    const on=input.on===true;
    if(!saveState(configFile,{...settings,safeMode:on}))return sendJson(res,507,{error:'设置保存失败'});
    settings.safeMode=on;revoke();pump();return ok({ok:true,safeMode:on});
  }
  if(get && p==='/api/safe-mode')return ok({on:!!settings.safeMode});
  if(get && p==='/api/session-model'){
    const s=getSession(u.searchParams.get('sessionId')||u.searchParams.get('id'));
    return ok({provider:'codex',model:s?.model||u.searchParams.get('model')||model,defaultModel:model,own:!!s?.model,effort:s?.effort||u.searchParams.get('effort')||'',cwd:s?.cwd||CFG.workspace,permissionMode:currentMode(s,u.searchParams.get('projectId'))});
  }
  if(get)return NEXT;
  const match=p.match(/^\/api\/session\/([0-9a-f-]{36})(?:\/(rename|pin|misc))?$/);
  if(!match&&!['/api/settings','/api/session-model','/api/sessions/trash','/api/trash/restore'].includes(p))return NEXT;
  const b=await readJsonObj(req,res,1<<20);if(!b)return;
  if(p==='/api/settings'){
    const changes={};
    if('addDirs' in b){
      if(!Array.isArray(b.addDirs)||b.addDirs.length>12)return sendJson(res,400,{error:'最多 12 个附加目录'});
      try{changes.addDirs=[...new Set(b.addDirs.map(x=>{
        if(typeof x!=='string'||!x.trim()||x.length>600||/[\x00-\x1f]/.test(x))throw Error();
        const dir=fs.realpathSync(path.resolve(CFG.workspace,x));
        if(!dir.startsWith(fs.realpathSync(CFG.workspace)+'/')||pathBlocked(dir)||!fs.statSync(dir).isDirectory())throw Error();return dir;
      }))]}catch{return sendJson(res,400,{error:'目录必须位于工作区内且已存在'})}
    }
    if('maxParallel' in b){
      if(!Number.isInteger(b.maxParallel)||b.maxParallel<1||b.maxParallel>4)return sendJson(res,400,{error:'并行数应为 1–4'});
      changes.maxParallel=b.maxParallel;
    }
    for(const k of ['builtinWorkIsland','autoCompactWindow','safeMode','autoClean','ghProxy','lang','skin','theme','fontScale','font','fontFamily','userName','profile','showThinking','hideTools','showStep','showTime','wrapCode','avatar','accent','bgm','chatBg','sendOnEnter','showUsage','composerStyle']) if(Object.hasOwn(b,k))changes[k]=b[k];
    if('model' in b){
      if(typeof b.model!=='string'||b.model&&!identity.models.some(m=>m.id===b.model))return sendJson(res,400,{error:'该型号不在 Codex 列表中'});
      changes.model=b.model;changes.effort='';
    }
    if('effort' in b){
      const chosen=identity.models.find(m=>m.id===((changes.model??model)||identity.model));
      if(typeof b.effort!=='string'||b.effort&&!chosen?.efforts?.includes(b.effort))return sendJson(res,400,{error:'不支持这个思考档位'});
      changes.effort=b.effort;
    }
    if(Object.hasOwn(changes,'autoCompactWindow')){
      const n=Number(changes.autoCompactWindow);if(!Number.isSafeInteger(n)||n!==0&&(n<100000||n>1000000))return sendJson(res,400,{error:'窗口大小无效'});
      changes.autoCompactWindow=n;
    }
    for(const k of ['builtinWorkIsland','safeMode','ghProxy'])if(k in changes&&typeof changes[k]!=='boolean')return sendJson(res,400,{error:'设置值无效'});
    if('ghProxy' in changes){const dest=path.join(CFG.runtime,'.gh-proxy');if(changes.ghProxy)fs.writeFileSync(dest,'1',{mode:0o600});else fs.rmSync(dest,{force:true});}
    if(!saveState(configFile,{...settings,...changes}))return sendJson(res,500,{error:'设置保存失败'});
    Object.assign(settings,changes);if('safeMode' in changes||'addDirs' in changes){revoke();pump();}
    if('maxParallel' in changes)pump();
    if('builtinWorkIsland'in changes)applyWorkIslandSetting();
    return ok({...settings,provider:'codex',model:settings.model||identity.model,permissionMode:currentMode(),maxParallel:parallelLimit(),maxParallelCap:4,workspace:CFG.workspace,ok:true});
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
