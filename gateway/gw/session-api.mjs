import {effectiveSession} from './session-defaults.mjs';
import {selection,defaults,scopedPatch} from './model-providers.mjs';
import {projectById} from './projects.mjs';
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
import {getSession,identity,listSessions,persist,searchSessions} from './runs.mjs';
import {busy} from './queue.mjs';
import {publish} from './bus.mjs';
import {loadState, saveState} from './statefile.mjs';
import path from 'node:path';
import {SETTINGS as settings,configFile} from './settings-store.mjs';
const touched = s=>{if(!persist(s))throw Object.assign(new Error('会话未能保存'),{status:507});publish({type:'sessions_changed',ids:[s.id],op:'update'});};
export async function routeSessionApi(req,res,u,p){
  const get=req.method==='GET';const ok=v=>sendJson(res,200,v);
  const {model}=defaults(identity,settings);
  const projectId=u.searchParams.get('projectId')||u.searchParams.get('project')||'';
  const draft={model:u.searchParams.get('model'),effort:u.searchParams.get('effort')};
  const {id:pid,chat,active:provider,providers}=selection(identity);
  const publicSettings=()=>{
    const {providerDefaults,...safe}=settings;
    return {...safe,...defaults(identity,settings),provider:pid,permissionMode:currentMode(),maxParallel:parallelLimit(),maxParallelCap:4,workspace:CFG.workspace};
  };
  if(get && p==='/api/sessions'){
    const all=listSessions(Infinity),limit=Math.min(5000,Math.max(1,Number(u.searchParams.get('limit'))||150));
    const sessions=all.slice(0,limit);
    return ok({sessions,count:sessions.length,total:all.length,workspace:CFG.workspace});
  }
  if(get && p==='/api/sessions/search')return ok(await searchSessions(u.searchParams.get('q')||''));
  if(get && p==='/api/trash')return ok({items:listSessions(Infinity,true),keepDays:0});
  if(get && p==='/api/status')return ok({ok:true,product:'pocket',appVersion:process.env.CCAPP_APP_VERSION||'',version:(process.env.POCKET_CLI_VERSION||'0.179.0'),ready:identity.ready,hasLedger:true,safeMode:!!settings.safeMode,busy:!!RUNS.size,running:RUNS.size,queued:QUEUE.length,held:QUEUE.filter(q=>q.held).length,pid:process.pid,uptimeMs:process.uptime()*1000,providerLabel:provider.label,keyMode:chat||identity.loggedIn?provider.keyMode:'none',auth:{loggedIn:chat&&identity.loggedIn},workspace:CFG.workspace,provider:pid,model});
  if(get && p==='/api/notices')return ok({items:[]});

  if(get && p==='/api/providers')return ok({active:pid,configFound:true,providers});
  if(get && p==='/api/login/status')return ok({loggedIn:chat&&identity.loggedIn,authMethod:chat?(identity.loggedIn?'chatgpt':'none'):'apiKey',loginMode:chat,limits:chat?identity.limits||undefined:undefined});
  if(get && p==='/api/models') {
    const currentSession=getSession(u.searchParams.get('sid'));
    const {model:current,effort}=effectiveSession(currentSession,projectId,draft);
    const choices=identity.models.length?identity.models:model?[{id:model,name:model}]:[];
    const prior=currentSession?.turns.at(-1);
    const contextWindow=(current&&currentSession?.lastWindow?.model===current?currentSession.lastWindow.tokens:0)
      ||(current&&prior?.model===current?prior.contextWindow:0)||choices.find(v=>v.id===current)?.context_window||0;
    return ok({contextWindow,compactLine:settings.autoCompactWindow>=100000&&settings.autoCompactWindow<=1000000?settings.autoCompactWindow:0,provider:pid,globalProvider:pid,listProvider:pid,current,defaultModel:identity.model,effort,nativeModels:true,
      providers,models:choices,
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
    const packages=settings.safeMode?[]:listSkills().filter(x=>!x.orphan&&x.mode!=='off'&&!/["\\\x00-\x1f]/.test(x.dir));
    const skills=packages.map(x=>x.dir);
    const shortcuts=packages.map(x=>({name:'skill '+(/\s/.test(x.dir)?'"'+x.dir+'"':x.dir),cat:'技能',desc:x.name,hint:x.description.slice(0,100)}));
    const custom=settings.safeMode?[]:Object.entries(cmdDescs(session?.cwd||projectById(projectId)?.path||CFG.workspace)).map(([name,c])=>({name,desc:c.desc,hint:c.hint,custom:true,cat:'常用指令'}));
    return ok({workspace:CFG.workspace,settings:{permissionMode:mode},provider:pid,model:effectiveSession(session,projectId).model,loggedIn:identity.loggedIn,tools,skills,mcpServers:mcpSummary(sid),
      rules:{allow:[],ask:tools,deny},
       slashCommands:[...['login','new','clear','rename','undo','skill','compact','tools','permissions','diff','plan','review','device','full','insane'].map(name=>({name,cat:'内置命令'})),...custom,...shortcuts]});
  }
  if(p==='/api/perm/mode'&&req.method==='POST'){
    const scope=identity.scope,input=await readJsonObj(req,res,4096);if(!input)return;
    const result=changeMode(input,scope);if(!result.ok)return sendJson(res,400,result);pump();return ok(result);
  }
  if(get && p==='/api/app/status')return ok({items:[]});
  if(get && p==='/api/settings')return ok(publicSettings());
  if(req.method==='POST' && p==='/api/safe-mode'){
    const input=await readJsonObj(req,res);if(!input)return;
    const on=input.on===true;
    if(!saveState(configFile,{...settings,safeMode:on}))return sendJson(res,507,{error:'设置保存失败'});
    settings.safeMode=on;revoke();pump();return ok({ok:true,safeMode:on});
  }
  if(get && p==='/api/safe-mode')return ok({on:!!settings.safeMode});
  if(get && p==='/api/session-model'){
    const s=getSession(u.searchParams.get('sessionId')||u.searchParams.get('id'));
    if((u.searchParams.get('sessionId')||u.searchParams.get('id'))&&(!s||s.deleted))return sendJson(res,404,{error:'会话不存在'});
    return ok(effectiveSession(s,projectId,draft));
  }
  if(get)return NEXT;
  const match=p.match(/^\/api\/session\/([0-9a-f-]{36})(?:\/(rename|pin|misc))?$/);
  if(!match&&!['/api/settings','/api/session-model','/api/sessions/trash','/api/trash/restore'].includes(p))return NEXT;
  const scope=identity.scope;
  const b=await readJsonObj(req,res,1<<20);if(!b)return;
  if(scope!==identity.scope||pid!==(identity.provider||'codex'))return sendJson(res,409,{error:'账号或接口已变化'});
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
    const stored=scopedPatch(identity,settings,changes);
    if(!saveState(configFile,{...settings,...stored}))return sendJson(res,500,{error:'设置保存失败'});
    Object.assign(settings,stored);if('safeMode' in changes||'addDirs' in changes){revoke();pump();}
    if('maxParallel' in changes)pump();
    if('builtinWorkIsland'in changes)applyWorkIslandSetting();
    return ok({...publicSettings(),ok:true});
  }
  if(p==='/api/session-model'){
    const s=getSession(b.sessionId||b.id);if(!s||s.deleted)return sendJson(res,404,{error:'会话不存在'});
    if(b.provider&&b.provider!==pid||busy(s.id))return sendJson(res,409,{error:'当前会话忙或接口已变化'});
    const chosen=b.reset?'':b.model??s.model??'';
    const effort=b.reset?'':b.effort??(chosen===s.model?s.effort||'':'');
    const item=identity.models.find(m=>m.id===(chosen||effectiveSession(s).inherited.model));
    if(typeof chosen!=='string'||chosen&&!item||typeof effort!=='string'||effort&&!item?.efforts?.includes(effort))return sendJson(res,400,{error:'型号或思考强度不可用'});
    const next={...s,model:chosen,effort};
    touched(next);const view=effectiveSession(next);
    publish({type:'session_model',sessionId:s.id,provider:pid,model:view.model,effort:view.effort});
    return ok({ok:true,...view});
  }
  if(match?.[2]){
    if(req.method!=='POST')return NEXT;
    const s=getSession(match[1]);if(!s||s.deleted)return sendJson(res,404,{error:'会话不存在'});
    const op=match[2],next={...s};
    if(op==='rename'){
      if(typeof b.title!=='string'||!b.title.trim())return sendJson(res,400,{error:'会话标题不能为空'});
      next.title=[...b.title.trim()].slice(0,150).join('');
    }else if(typeof b[op]!=='boolean')return sendJson(res,400,{error:'参数无效'});
    else if(op==='pin')next.pinned=b.pin?Date.now():0;
    else next.misc=b.misc;
    touched(next);
    const meta={title:next.title,pinned:next.pinned||0,misc:!!next.misc};
    publish({type:'session_meta',sessionId:next.id,op,...meta});return ok({ok:true,...meta});
  }
  if(req.method!==(match?'DELETE':'POST'))return NEXT;
  const restore=p==='/api/trash/restore',ids=match?[match[1]]:b.ids,done=[],failed=[],locked=[];
  if(!Array.isArray(ids)||!ids.length||ids.some(id=>typeof id!=='string'))return sendJson(res,400,{error:'未选择会话'});
  for(const id of new Set(ids)){
    const s=getSession(id);let error='';
    if(!s||!!s.deleted!==restore)error=restore&&s?'exists':'not_found';
    else if(busy(id)){error='busy';locked.push(id);}
    else{
      const next={...s,deleted:!restore};
      if(restore)delete next.deletedAt;else next.deletedAt=Date.now();
      if(!persist(next))error='write_failed';
    }
    if(error){
      if(match)return sendJson(res,error==='busy'?409:error==='write_failed'?507:404,
        {ok:false,error,message:error==='busy'?'会话正在运行或排队':error==='write_failed'?'会话未能保存':'会话不存在'});
      failed.push(restore?{id,error}:id);continue;
    }
    done.push(id);
    if(!restore){revoke(id);publish({type:'session_gone',id});}
  }
  if(done.length)publish({type:'sessions_changed',op:restore?'restore':'trash',ids:done});
  // Batch transport succeeded. Android reads the three sets separately; busy is a subset of failed.
  return ok({ok:true,done,failed,busy:locked});
}
