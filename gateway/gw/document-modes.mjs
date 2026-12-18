// These are Android document interaction policies, never CLI sandbox settings.
import {SETTINGS,configFile} from './settings-store.mjs';
import {saveState} from './statefile.mjs';
import {getSession,persist,identity} from './runs.mjs';
import {projectById,projectOfDir} from './projects.mjs';
import {publish} from './bus.mjs';
export const modes=['default','turnRead','sessionRead','linux','workcopy','plan','dontAsk'];
export function currentMode(s,projectId){
  const project=s?projectOfDir(s.cwd):projectId?projectById(projectId):null;
  const selected=[s?.docMode,project?.perm,SETTINGS.permissionMode].find(v=>modes.includes(v))||'default';
  return SETTINGS.safeMode&&['turnRead','sessionRead','linux','workcopy'].includes(selected)?'default':selected;
}
export function revoke(sid=''){
  if(process.env.POCKET_NATIVE)process.stdout.write('@pocket '+JSON.stringify({op:'revokeReads',sid})+'\n');
  publish({type:'perm_mode',mode:currentMode(sid?getSession(sid):null),sessionId:sid});
}
export function changeMode(input,scope){
  const sid=input.sessionId||'',mode=input.mode;
  if(scope!==identity.scope||typeof sid!=='string'||!modes.includes(mode)&&!(sid&&mode==='follow'))return {ok:false,message:'权限模式无效'};
  const s=sid?getSession(sid):null;
  if(sid&&(!s||s.deleted))return {ok:false,message:'会话不存在'};
  if(!sid&&mode==='workcopy')return {ok:false,message:'隔离开发请在项目新对话中选择'};
  if(s){
    if(s.threadId&&(mode==='workcopy'&&!s.devThread||s.devThread&&!['linux','workcopy'].includes(mode)))return {ok:false,message:'隔离开发需独立会话，请新建对话'};
    const old=s.docMode;s.docMode=mode==='follow'?'':mode;
    if(!persist(s)){s.docMode=old;return {ok:false,message:'会话保存失败'};}
  }else{
    if(!saveState(configFile,{...SETTINGS,permissionMode:mode}))return {ok:false,message:'设置保存失败'};
    SETTINGS.permissionMode=mode;
  }
  revoke(sid);
  return {ok:true,wanted:mode,mode:currentMode(s),saved:true,live:false};
}
