import {mcpNames} from './codex-extensions.mjs';
import fs from 'node:fs';
import path from 'node:path';
import {CFG,PREFIX} from './config.mjs';
import {SETTINGS} from './settings-store.mjs';
import {NEXT,readJsonObj,sendJson} from './http.mjs';
import {identity} from './runs.mjs';
import {modInstalled,modulesInfo,moduleBusy} from './modules.mjs';
import {devkitIdentity,compIndex,componentBusy} from './components.mjs';
import {envFactsStatus,envFactsRerun,devkitVersion} from './envfacts.mjs';
import {hostRequest,book} from './native-actions.mjs';
import {energyReport} from './energy.mjs';
export {hostReply} from './native-actions.mjs';
let release=null;
async function checkCli(){
  try{
    const res=await fetch('https://api.github.com/repos/openai/codex/releases/latest',{redirect:'error',signal:AbortSignal.timeout(12000),headers:{Accept:'application/vnd.github+json','User-Agent':'Pocket-CLI'}});
    if(!res.ok)throw Error();const json=await res.json();
    const version=/^rust-v(\d+\.\d+\.\d+)$/.exec(json.tag_name)?.[1];
    if(!version||json.prerelease||json.draft)throw Error();
    const all=['codex','codex-code-mode-host','bwrap'].every(n=>json.assets.some(a=>a.name===n+'-aarch64-unknown-linux-musl.tar.gz'&&/^sha256:[a-f0-9]{64}$/.test(a.digest)));
    const cur=(process.env.POCKET_CLI_VERSION||'0.179.0').split('.').map(Number),vs=version.split('.').map(Number),diff=vs.findIndex((n,i)=>cur[i]!==n);
    const newer=diff>=0&&vs[diff]>cur[diff];
    release={latest:version,state:newer?'available':'uptodate',message:newer?(all?'上游已发布 ARM64 组件，需通过同签名 APK 升级':'上游组件不完整，保留当前版本'):'当前已安装官方稳定版'};
  }catch{release={state:'error',message:'未能从 GitHub 核实官方版本，当前安装不受影响'}}
}
let verify=null,verifying=false,refresh=null,lastCheck=0,error='';
export const checking=()=>verifying||envFactsStatus().running;
function status(){
  const dk=devkitIdentity(),m=modulesInfo(),damaged=verify&&(verify.missing||verify.changed);
  const n=m?m.modules.filter(x=>x.kind!=='shared'&&modInstalled(m,x.id)).length:0;
  return {ok:true,auto:false,checkedOnce:true,lastCheck,checking:!!refresh,ghProxy:!!SETTINGS.ghProxy,error,verify,items:[
    {id:'app',name:'Pocket CLI',current:process.env.CCAPP_APP_VERSION||'',state:'unknown',message:'本地构建 · 通过 APK 更新'},
    {id:'devkit',name:'开发工具包',current:devkitVersion(dk),message:m?`已安装 ${n} / ${m.modules.filter(x=>x.kind!=='shared').length} 个模块`:'本地整包',state:verifying?'verifying':damaged?'damaged':dk?'uptodate':'missing'},
    {id:'codex',name:'Codex CLI',current:(process.env.POCKET_CLI_VERSION||'0.179.0'),state:'unknown',message:'官方原版 · 随签名 APK 更新',...release},
  ]};
}
const reads=['dev_status','notify_status','island_status'];
const writes=['dev_set','notify_set','notify_settings','open_app_settings','island_set','island_preview','island_promo_settings'];
export async function routeWorkbench(req,res,u,p){
  const get=req.method==='GET',post=req.method==='POST',ok=data=>sendJson(res,200,data);
  const k=p.startsWith('/api/app/')?p.slice(9):'';
  if(get&&reads.includes(k))return ok(await hostRequest(k));
  if(post&&writes.includes(k)){
    const args=await readJsonObj(req,res,4096);if(!args)return;
    return ok(await hostRequest(k,args));
  }
  if(post&&p==='/api/app/share_logs'){
    if(!await readJsonObj(req,res,4096))return;
    const st=envFactsStatus();return ok(await hostRequest('share_logs',{tested:!!st.at,pass:st.pass,fail:st.fail.length}));
  }
  if(get&&p==='/api/issue-draft'){
    const dev=await hostRequest('support_info');if(!dev.ok)return sendJson(res,503,{error:'无法获取设备版本'});
    const st=envFactsStatus();const title=`[${dev.model} · Android ${dev.android}] `;
    const body=['### 遇到了什么','','','### 怎么复现','','1. ','','### Device','',`Pocket CLI ${dev.version} · Codex ${dev.cli}`,`${dev.model} · Android ${dev.android} (API ${dev.sdk}) · ${dev.abi}`,'','### Self-test','',st.at?`通过 ${st.pass} 项，失败 ${st.fail.length} 项${st.stale?'（上次版本）':''}`:'未运行'].join('\n');
    return ok({title,body,url:'https://github.com/dafeiyu-ya/codex-android/issues/new?'+new URLSearchParams({title,body})});
  }
  if(get&&k==='upd_status')return ok(status());
  if(post&&['upd_verify','upd_check'].includes(k)){
    if(!await readJsonObj(req,res))return;
    if(k==='upd_check'){
      if(!refresh)refresh=Promise.all([compIndex(true).catch(e=>({error:e.message})),checkCli()]).then(([r])=>{lastCheck=Date.now();error=r.error||'';}).catch(e=>{error=e.message;}).finally(()=>{refresh=null;});
      return ok(status());
    }
    if(verifying||moduleBusy()||componentBusy())return ok({ok:false,message:'请等待安装或校验结束'});
    verifying=true;
    hostRequest('upd_verify').then(r=>{if(r.verify)verify={...r.verify,full:true,at:Date.now()};error=r.ok?'':r.message;}).finally(()=>{verifying=false;});
    return ok({ok:true,message:'开始校验工具包'});
  }
  if(get&&p==='/api/energy')return ok(await energyReport(u.searchParams.get('view')));
  if(post&&p==='/api/energy/system'){if(!await readJsonObj(req,res))return;return ok({ok:false,message:'系统级耗电明细需要额外设备权限'});}
  if(get&&p==='/api/exec-mode')return ok({ok:true,pref:'loader',active:'loader',must:true,targetSdk:36,pid:process.pid,supported:true,modes:['loader']});
  if(get&&p==='/api/priv/status')return ok(await hostRequest('priv_status'));
  if(get&&p==='/api/priv/audit')return ok(await hostRequest('priv_audit'));
  if(get&&p==='/api/mem/status')return ok(await hostRequest('mem_status'));
  if(get&&p==='/api/env-facts')return ok(envFactsStatus());
  if(post&&p==='/api/env-facts/rerun'){if(!await readJsonObj(req,res))return;return ok({ok:true,...envFactsRerun()});}
  if(get&&p==='/api/ledger'){
    const items=[];try{for(const line of fs.readFileSync(book,'utf8').trim().split('\n').reverse().slice(0,100))try{items.push(JSON.parse(line));}catch{}}catch{}
    return ok({ok:true,items});
  }
  if(get&&p==='/api/cli'){
    const cmd=u.searchParams.get('cmd');
    if(cmd==='doctor'){
      const programs=['bash','git','tar','curl','node','python3','clang','go','rustc','java'];
      const out=[`Codex CLI ${process.env.POCKET_CLI_VERSION||'0.179.0'} · ${identity.ready?'已就绪':'等待中'}`,`Devkit ${devkitVersion(devkitIdentity())}`,
        ...programs.map(n=>(fs.existsSync(path.join(PREFIX,'bin',n))?'✓ ':'– ')+n)].join('\n');
      return ok({ok:true,code:0,out,stdout:out,err:''});
    }
    if(cmd==='mcp list')return ok({ok:true,code:0,out:mcpNames().join('\n'),err:''});
  }
  return NEXT;
}
