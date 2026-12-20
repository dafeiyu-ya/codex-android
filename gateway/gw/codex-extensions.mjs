import {namedFields,mergeFields} from './mcp-fields.mjs';
import {extOff} from './extoff.mjs';
import {mcpView,resetMcp} from './mcp-state.mjs';
// Account-scoped, user-managed servers only. Repository files never start processes.
import path from 'node:path';
import {CFG,PREFIX} from './config.mjs';
import fs from 'node:fs';
import {identity,RUNS} from './runs.mjs';
import {loadState,saveState} from './statefile.mjs';
import {SETTINGS} from './settings-store.mjs';
import {hostRequest} from './native-actions.mjs';
import {revoke} from './document-modes.mjs';
const file=()=>path.join(CFG.home,'pocket-mcp-'+identity.scope+'.json');
const checked=(ok,message)=>{if(!ok)throw Error(message)};
const valid=s=>typeof s==='string'&&/^[a-zA-Z0-9_][\w.-]{0,63}$/.test(s)&&!Object.hasOwn(Object.prototype,s);
function servers(){
  if(!identity.scope)return {};
  return loadState(file(),{shape:x=>x&&typeof x==='object'&&!Array.isArray(x)?x:undefined,fallback:()=>({}),max:65536}).data;
}
// Installation creates a disabled definition only. Never replace a user's own entry.
export function registerComponent({name,bin,component,version}){
  if(!identity.scope||!valid(name)||!valid(bin)||!valid(component)||!PREFIX)return {ok:false,message:'尚未登录或组件元数据无效'};
  const all=servers(),old=all[name];
  if(old&&old.owner!==component)return {ok:false,message:'存在同名自定义服务，已保留'};
  if(!fs.existsSync(path.join(PREFIX,'bin',bin)))return {ok:false,message:'找不到组件程序'};
  // Preserve user fields only for the same executable. An upgrade still needs explicit re-enabling.
  if(old?.target&&old.target!==bin&&Object.keys(old.env||{}).length)return {ok:false,message:'程序已改变，保留旧定义并要求手动修改'};
  all[name]={owner:component,version:String(version||''),transport:'stdio',target:bin,enabled:false,env:old?.target===bin?old.env||{}:{}};
  if(Object.keys(all).length>24||Buffer.byteLength(JSON.stringify(all))>=32000||!saveState(file(),all,{mode:0o600,pretty:false}))return {ok:false,message:'保存组件配置失败'};
  resetMcp(name);if(old?.enabled)revoke();return {ok:true};
}
export function unregisterComponent(name,component){
  if(!identity.scope)return {ok:false,message:'未连接账号'};
  const all=servers(),old=all[name];if(!old||old.owner!==component)return {ok:true};
  delete all[name];if(!saveState(file(),all,{mode:0o600,pretty:false}))return {ok:false,message:'移除组件配置失败'};
  resetMcp(name);if(old.enabled)revoke();return {ok:true};
}
function args(text){
  const result=[];let cur='',q='',escape=false,active=false;
  for(const c of text){
    if(escape){cur+=c;escape=false;continue}
    if(c==='\\'&&q!=="'"){escape=true;active=true;continue}
    if(q){if(c===q)q='';else cur+=c;continue}
    if(c==='"'||c==="'"){q=c;active=true;continue}
    if(/\s/.test(c)){if(active)result.push(cur);active=false;cur='';continue}
    active=true;cur+=c;
  }
  if(active)result.push(cur);
  checked(!q&&!escape&&result.length&&/^[a-zA-Z0-9_][\w.+-]*$/.test(result[0]),'请填写已安装的工具名及参数，例如 node server.js');return result;
}
function validate(x){
  checked(typeof x.target==='string'&&x.target.length<=2048&&!/[\r\n\0]/.test(x.target),'地址或命令不合法');
  if(x.transport==='stdio'){args(x.target);return}
  checked(x.transport==='http','仅支持 stdio 和 Streamable HTTP');
  let u;try{u=new URL(x.target)}catch{throw Error('MCP 地址无效')}checked(!u.username&&!u.password&&!u.hash&&!u.search&&(u.protocol==='https:'||u.protocol==='http:'&&['localhost','127.0.0.1','[::1]'].includes(u.hostname)),'请用 HTTPS 或本机 HTTP，密钥请填到请求头');
}
export function mcpNames(){return Object.keys(activeServers())}
export function ownerChanged(id){
  for(const [name,x] of Object.entries(servers()))if(x?.owner===id)resetMcp(name);
}
function entry(x){
  validate(x);
  const timeouts={startup_readiness:'connection',startup_timeout_sec:20};
  if(x.transport==='stdio'){
    const [command,...rest]=args(x.target);
    return {command,args:rest,env:namedFields(x.env,false),...timeouts};
  }
  return {url:x.target,http_headers:namedFields(x.headers,true),...timeouts};
}
export function activeServers(issues=[]){
  const out=Object.create(null);if(SETTINGS.safeMode)return out;
  const off=new Set(extOff().comp);
  for(const [name,x] of Object.entries(servers())){
    if(!valid(name)||x?.enabled!==true||off.has(x.owner))continue;
    try{out[name]=entry(x)}catch{issues.push(name)}
  }
  return out;
}
export function mcpItems(sid=''){
  const run=[...RUNS.values()].find(r=>r.sessionId===sid),off=new Set(extOff().comp);
  return Object.entries(servers()).filter(([name,x])=>valid(name)&&x&&typeof x==='object').map(([name,x])=>{
    const disabled=x.enabled!==true;
    let state=disabled?{state:'disabled',ok:false,status:x.owner?'组件已登记，等待启用':'已停用'}:mcpView(sid,name,run,SETTINGS.safeMode);
    let hdr='';
    try{entry(x);hdr=Object.keys(namedFields(x.headers,true)).join(', ')}
    catch{state={ok:false,state:'invalid',status:'配置无效，需编辑后重新启用'}}
    if(off.has(x.owner))state={state:'inactive',ok:false,status:'所属组件已停用，MCP 不会随新任务启动'};
    const type=x.transport==='http'?'http':'stdio';
    return {name,target:x.target,type,user:true,disabled,hdr,...state};
  });
}
export function mcpSummary(sid){
  return mcpItems(sid).map(({name,state,status,type})=>({name,status:state,type,detail:status}));
}
export async function extensionAction(req,u,p,b){
  checked(identity.scope,'请先登录 Codex');
  const [,kind,op]=p.match(/^\/api\/ext\/(plugins|mcp)(?:\/(\w+))?$/)||[];
  const get=req.method==='GET';checked(get||req.method==='POST','不支持此操作');
  if(kind==='plugins'){
    checked((get&&!op)||(!get&&['enable','disable','uninstall'].includes(op)&&!SETTINGS.safeMode),'请检查安全模式和插件操作');
    return hostRequest('codexPlugins',{operation:op||'list',pluginId:String(b.id||''),scope:identity.scope});
  }
  checked(kind==='mcp','操作无效');const all=servers();
  if(get&&!op)return {ok:true,items:mcpItems(u.searchParams.get('sessionId')||'')};
  const name=get?u.searchParams.get('name'):b.name;checked(valid(name),'名称不合法');
  const old=all[name];if(op!=='add')checked(old,'未找到此服务');
  if(get&&op==='get'){
    const keys=(v,http)=>{try{return Object.keys(namedFields(v,http))}catch{return Object.keys(v||{})}};
    return {ok:true,name,target:old.target,transport:old.transport,envNames:keys(old.env,false),headerNames:keys(old.headers,true)};
  }
  checked(!get&&!RUNS.size,'请等任务结束再修改服务');
  if(op==='remove'||op==='forget')delete all[name];
  else if(op==='enable'||op==='disable'){if(op==='enable'){entry(old);const http=old.transport==='http',key=http?'headers':'env';old[key]=namedFields(old[key],http)}old.enabled=op==='enable'}
  else if(op==='edit'||op==='add'){
    const next=op==='edit'?b.newName:name;
    checked(valid(next)&&(!all[next]||op==='edit'&&next===name),'名称无效或重复');
    const x={target:String(b.target||'').trim(),transport:b.transport,enabled:b.enable===true};validate(x);
    const http=x.transport==='http',key=http?'headers':'env';
    checked(!Object.keys(b[http?'env':'headers']||{}).length,http?'远程 MCP 仅接受请求头':'stdio 仅接受环境变量');
    const previous=old?.transport===x.transport?old[key]:{};
    const drop=(http?b.dropHeaders:b.dropEnv)||[];
    const removeAll=Array.isArray(drop)&&Object.keys(previous||{}).every(k=>drop.includes(k));
    x[key]=mergeFields(removeAll?{}:previous,b[key],drop,http,old&&old.target!==x.target);
    if(old?.owner&&x.transport===old.transport&&x.target===old.target){x.owner=old.owner;x.version=old.version;}
    delete all[name];all[next]=x;
  }else throw Error('操作无效');
  checked(Object.keys(all).length<=24&&Buffer.byteLength(JSON.stringify(all))<32000,'服务配置超过上限');
  checked(saveState(file(),all,{mode:0o600,pretty:false}),'配置未保存');resetMcp(name);if(op==='edit')resetMcp(b.newName);revoke();return {ok:true};
}
