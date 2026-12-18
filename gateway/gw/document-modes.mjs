// Full access is a session preference, not an authorization. Android owns consent.
import {SETTINGS,configFile} from './settings-store.mjs';
import {saveState} from './statefile.mjs';
import {getSession,persist,identity} from './runs.mjs';
import {projectById,projectOfDir} from './projects.mjs';
import {publish} from './bus.mjs';
export const modes=['fullAccess','insane'];
export function currentMode(s,projectId){
  const project=s?projectOfDir(s.cwd):projectId?projectById(projectId):null;
  const saved=[s?.docMode,project?.perm,SETTINGS.permissionMode].find(v=>v&&v!=='follow');
  // Old choices never inherit an elevated preference. Preference is not a grant.
  return saved==='insane'?'insane':'fullAccess';
}
let allEpoch=0;
const epochs=new Map();
export function permissionKey(s){return [allEpoch,epochs.get(s?.id)||0,s?.cwd,currentMode(s),!!SETTINGS.safeMode].join('\0')}
export function revoke(sid=''){
  if(sid)epochs.set(sid,(epochs.get(sid)||0)+1);else{allEpoch++;epochs.clear()}
  if(process.env.POCKET_NATIVE)process.stdout.write('@pocket '+JSON.stringify({op:'revokeReads',sid})+'\n');
  publish({type:'perm_mode',mode:currentMode(sid?getSession(sid):null),sessionId:sid});
}
export function changeMode(input,scope){
  const sid=input.sessionId||'',mode=input.mode;
  if(scope!==identity.scope||typeof sid!=='string'||!modes.includes(mode)&&!(sid&&mode==='follow'))return {ok:false,message:'权限模式无效'};
  const s=sid?getSession(sid):null;
  if(sid&&(!s||s.deleted))return {ok:false,message:'会话不存在'};
  if(mode==='insane'&&SETTINGS.safeMode)return {ok:false,message:'安全模式下不能启用疯狂模式'};
  if((s?s.docMode===mode||mode==='follow'&&!s.docMode:SETTINGS.permissionMode===mode))return {ok:true,wanted:mode,mode:currentMode(s),saved:true,live:true};
  if(s){
    const old=s.docMode;s.docMode=mode==='follow'?'':mode;
    if(!persist(s)){s.docMode=old;return {ok:false,message:'会话保存失败'};}
  }else{
    if(!saveState(configFile,{...SETTINGS,permissionMode:mode}))return {ok:false,message:'设置保存失败'};
    SETTINGS.permissionMode=mode;
  }
  revoke(sid);
  return {ok:true,wanted:mode,mode:currentMode(s),saved:true,live:false};
}
