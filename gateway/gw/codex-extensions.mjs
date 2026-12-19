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
  all[name]={owner:component,version:String(version||''),transport:'stdio',target:bin,enabled:false,env:{}};
  if(Object.keys(all).length>24||Buffer.byteLength(JSON.stringify(all))>=32000||!saveState(file(),all,{mode:0o600,pretty:false}))return {ok:false,message:'保存组件配置失败'};
  if(old?.enabled)revoke();return {ok:true};
}
export function unregisterComponent(name,component){
  if(!identity.scope)return {ok:false,message:'未连接账号'};
  const all=servers(),old=all[name];if(!old||old.owner!==component)return {ok:true};
  delete all[name];if(!saveState(file(),all,{mode:0o600,pretty:false}))return {ok:false,message:'移除组件配置失败'};
  if(old.enabled)revoke();return {ok:true};
}
function flags(v,headers){
  const out=Object.create(null);
  for(const [k,val] of Object.entries(v||{})){
    checked((headers?/^[A-Za-z0-9_-]+$/:/^[A-Za-z_][A-Za-z0-9_]*$/).test(k)&&!Object.hasOwn(Object.prototype,k)&&typeof val==='string'&&!/[\r\n\0]/.test(val),'参数名或值无效');
    if(!val)continue;out[k]=val;
  }
  return out;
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
  const u=new URL(x.target);checked(!u.username&&!u.password&&!u.hash&&!u.search&&(u.protocol==='https:'||u.protocol==='http:'&&['localhost','127.0.0.1','[::1]'].includes(u.hostname)),'请用 HTTPS 或本机 HTTP，密钥请填到请求头');
}
export function mcpNames(){return Object.entries(servers()).filter(([name,x])=>valid(name)&&x?.enabled===true).map(([name])=>name)}
export function activeServers(){
  const out=Object.create(null);if(SETTINGS.safeMode)return out;
  for(const [name,x] of Object.entries(servers())){
    if(!valid(name)||x?.enabled!==true)continue;
    validate(x);
    if(x.transport==='stdio'){
      const [command,...rest]=args(x.target);out[name]={command,args:rest,env:flags(x.env,false)};
    }else out[name]={url:x.target,http_headers:flags(x.headers,true)};
  }
  return out;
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
  if(get&&!op)return {ok:true,items:Object.entries(all).map(([name,x])=>({name,target:x.target,user:true,disabled:!x.enabled,hdr:Object.keys(x.headers||{}).join(', '),ok:!!x.enabled,status:x.enabled?'已配置 · 本机执行时由 Codex 连接':x.owner?'组件已登记，等待启用':'已停用'}))};
  const name=get?u.searchParams.get('name'):b.name;checked(valid(name),'名称不合法');
  const old=all[name];if(op!=='add')checked(old,'未找到此服务');
  if(get&&op==='get')return {ok:true,name,target:old.target,transport:old.transport,envNames:Object.keys(old.env||{}),headerNames:Object.keys(old.headers||{})};
  checked(!get&&!RUNS.size,'请等任务结束再修改服务');
  if(op==='remove'||op==='forget')delete all[name];
  else if(op==='enable'||op==='disable'){if(op==='enable')validate(old);old.enabled=op==='enable'}
  else if(op==='edit'||op==='add'){
    const next=op==='edit'?b.newName:name;
    checked(valid(next)&&(!all[next]||op==='edit'&&next===name),'名称无效或重复');
    const x={target:String(b.target||'').trim(),transport:b.transport,enabled:false};validate(x);
    const key=x.transport==='stdio'?'env':'headers',previous=old?.transport===x.transport?old[key]:{};
    const dict={...previous};for(const k of (key==='env'?b.dropEnv:b.dropHeaders)||[])delete dict[k];
    const updates=flags(b[key],key==='headers');
    if(old&&old.target!==x.target&&Object.keys(dict).some(k=>!Object.hasOwn(updates,k)))badTarget();
    x[key]={...dict,...updates};delete all[name];all[next]=x;
  }else throw Error('操作无效');
  checked(Object.keys(all).length<=24&&Buffer.byteLength(JSON.stringify(all))<32000,'服务配置超过上限');
  checked(saveState(file(),all,{mode:0o600,pretty:false}),'配置未保存');revoke();return {ok:true};
}
function badTarget(){throw Error('目标已更改，请移除或重新输入原有密钥')}
