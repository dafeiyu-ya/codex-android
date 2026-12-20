import {mcpSummary} from './codex-extensions.mjs';
import {toolsForMode,describeBinding} from './thread-tools.mjs';
import {hostRequest} from './native-actions.mjs';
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
    const prior=currentSession?.turns.at(-1);
    const contextWindow=(current&&currentSession?.lastWindow?.model===current?currentSession.lastWindow.tokens:0)
      ||(current&&prior?.model===current?prior.contextWindow:0)||choices.find(v=>v.id===current)?.context_window||0;
    return ok({contextWindow,compactLine:settings.autoCompactWindow>=100000&&settings.autoCompactWindow<=1000000?settings.autoCompactWindow:0,provider:'codex',listProvider:'codex',current,defaultModel:identity.model,effort,nativeModels:true,
      providers:[{...provider,usable:identity.loggedIn,keyMode:'login'}],models:choices,
      effortLevels:choices.find(v=>v.id===current)?.efforts||[]});
  }
  if(get&&p==='/api/cli/diff'){
    const sid=u.searchParams.get('id'),s=getSession(sid);
    if(!s||s.deleted)return ok({text:'请先打开已有会话。'});
    const current=[...RUNS.values()].find(x=>x.sessionId===sid);
    const data=current?{text:current.diff,limited:current.limited}:s.lastDiff;
    const text=data?.text?`${current?'当前执行轮':data.partial?'上次执行轮（未正常完成）':'上次执行轮'} · Codex 报告的差异${data.limited?'（已截断）':''}\n\n${data.text}`:'本轮没有可展示的差异。终端直接写入不一定产生补丁，完整变更请到 Git 面板查看。';
    return ok({ok:true,text});
  }
  if(get&&p==='/api/cli/permissions'){
    const sid=u.searchParams.get('id')||'',s=getSession(sid),project=u.searchParams.get('projectId')||'';
    const draft=u.searchParams.get('draft');
    const selected=!sid&&['fullAccess','insane'].includes(draft)?draft:currentMode(s,project);
    const active=[...RUNS.values()].find(x=>x.sessionId===sid);
    const labels={plan:'安全模式 · 项目分析',planOnce:'计划',review:'审查',fullAccess:'完全访问',insane:'疯狂模式',dontAsk:'历史对话'};
    const actual=active?(labels[active.execution]||'等待授权或准备中'):(labels[s?.lastExecution]||'暂无记录');
    const source=active?active.deviceSource:s?.lastDeviceSource;
    const dev=await hostRequest('priv_status');
    const text=`权限偏好：${labels[selected]}${settings.safeMode?'（安全模式，仅分析）':''}\n${active?'当前任务':'上次线程'}：${actual}${source?' · '+source:''}\n动态工具：${describeBinding(s,identity.documents)}\n特权命令通道：${dev.message||'不可用'}\n\n/full 完全访问 · /insane 疯狂模式\n/plan 任务 · /review 任务：仅本轮分析\n/device 选择执行身份或管理项目信任\n\n两种执行模式均可直接读写、执行和联网，不限项目目录。疯狂模式下，特权命令以选定的 Shizuku 或 Root 身份执行。基础查询无需重复确认，其他系统命令需逐条允许。普通开发命令仍使用应用身份。`;
    return ok({ok:true,text});
  }
  if(get && p==='/api/capabilities'){
    const sid=u.searchParams.get('sessionId')||u.searchParams.get('id')||'';
    const session=getSession(sid), running=[...RUNS.values()].find(r=>r.sessionId===sid);
    const mode=running?.permMode||(settings.safeMode?'plan':currentMode(session,u.searchParams.get('projectId')));
    const scope=identity.scope;
    const device=identity.documents&&['fullAccess','insane'].includes(mode)?await hostRequest('dev_status'):null;
    if(scope!==identity.scope)return sendJson(res,409,{error:'账号已变化，请刷新'});
    const tools=toolsForMode(session,mode,identity.documents,device);
    const deny=[];
    const skills=settings.safeMode?[]:listSkills().filter(x=>!x.orphan&&x.mode!=='off').map(x=>x.dir);
    const custom=settings.safeMode?[]:Object.entries(cmdDescs(session?.cwd||CFG.workspace)).map(([name,c])=>({name,description:c.desc,hint:c.hint}));
    return ok({workspace:CFG.workspace,settings:{permissionMode:mode},provider:'codex',model:session?.model||model,loggedIn:identity.loggedIn,tools,skills,mcpServers:mcpSummary(sid),
      rules:{allow:[],ask:tools,deny},
       slashCommands:[...['login','new','clear','rename','undo','skill','compact','tools','permissions','diff','plan','review','device','full','insane'].map(name=>({name})),...custom]});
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
