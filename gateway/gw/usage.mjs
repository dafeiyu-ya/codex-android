// Only numeric usage reported by Codex; no prompt logging or inferred subscription pricing.
import fs from 'node:fs';
import path from 'node:path';
import {CFG} from './config.mjs';
import {identity,getSession,listSessions} from './runs.mjs';
import {loadState,saveState} from './statefile.mjs';
import {NEXT,readJsonObj,sendJson} from './http.mjs';
const part=900000;
const empty=()=>({off:false,since:Date.now(),quarters:{}});
let db, file;
function current(){
  if(!identity.scope)return empty();
  const next=path.join(CFG.home,'usage',identity.scope+'.json');
  if(file!==next){file=next;db=loadState(file,{shape:j=>j?.quarters?j:undefined,fallback:empty}).data;}
  return db;
}
const count=n=>Number.isSafeInteger(n)&&n>=0?n:0;
export function accumulate(r,s,m){
  const total=m.total,last=m.last;
  if(!r||!s||!last)return;
  r.usage={};
  for(const key of ['inputTokens','outputTokens','cachedInputTokens']) {
    const cur=count(total?.[key]),prev=s.tokenBase?.[key];
    r.usage[key]=Number.isSafeInteger(prev)&&prev<=cur ? cur-prev : (!s.turns.length&&cur>0)?cur:count(last[key]);
  }
  r.nextBase=total;
  if(Number.isSafeInteger(last.totalTokens)&&last.totalTokens>=0)r.context=last.totalTokens;
  if(count(m.window)>0)r.window=m.window;
}
export function record(r,s){
  if(!s||!r.usage||!identity.scope)return;
  s.tokenBase=r.nextBase;
  const d=current();if(d.off)return;
  r.usageAt=Date.now();
  put(d,s,r.usage,r.usageAt,r.toolCount,s.model||identity.model);
  saveState(file,d,{pretty:false});
}
function put(d,s,usage,at,toolCount,modelId){
  const now=Math.floor(at/part);const b=d.quarters[now]??={m:0,t:0,tl:0,i:0,o:0,c:0,s:[],md:{},mt:{},st:{}};
  const {inputTokens:i,outputTokens:o,cachedInputTokens:c}=usage;
  const model=String(modelId||'Codex');
  b.m++;b.t++;b.tl+=toolCount||0;b.i+=i;b.o+=o;b.c+=c;
  if(!b.s.includes(s.id))b.s.push(s.id);
  if(!['__proto__','constructor','prototype'].includes(model)){
    b.md[model]=(b.md[model]||0)+1;b.mt[model]=(b.mt[model]||0)+i+o;
  }
  b.st[s.id]=(b.st[s.id]||0)+i+o;
  const keys=Object.keys(d.quarters);for(let i=0;i<keys.length-12000;i++)delete d.quarters[keys[i]];
}
export async function routeUsage(req,res,u,p){
  if(p==='/api/usage' && req.method==='GET')return sendJson(res,200,{...current(),now:Date.now()});
  if(req.method==='POST' && p==='/api/usage/card'){
    const b=await readJsonObj(req,res,20<<20);if(!b)return;
    const data=Buffer.from(String(b.data||''),'base64');
    if(!/^[\w.-]+\.png$/.test(b.name)||data.length<100||data.readUInt32BE(0)!==0x89504e47)return sendJson(res,400,{error:'图片无效'});
    const file=path.join(CFG.workspace,`${Date.now()}-${b.name}`);
    fs.writeFileSync(file,data,{flag:'wx',mode:0o600});return sendJson(res,200,{ok:true,file});
  }
  if(req.method!=='POST'||!['/api/usage/set','/api/usage/clear','/api/usage/import'].includes(p))return NEXT;
  const scope=identity.scope;const b=await readJsonObj(req,res);if(!b)return;
  if(!scope||scope!==identity.scope)return sendJson(res,403,{error:'账号已变化'});
  const d=current();
  if(p.endsWith('/import')){
    const restored=empty();let files=0,prompts=0;
    for(const meta of [...listSessions(),...listSessions(5000,true)]){
      const s=getSession(meta.id);let hit=false;
      for(const t of s.turns){
        if(!t.usage||!t.usageAt)continue;
        put(restored,s,t.usage,t.usageAt,t.toolCount||0,t.model);prompts++;hit=true;
      }
      if(hit)files++;
    }
    // Old clients did not store per-turn times. Never replace a populated interval with an estimate.
    for(const [key,row] of Object.entries(restored.quarters))if(!d.quarters[key])d.quarters[key]=row;
    if(!saveState(file,d,{pretty:false}))return sendJson(res,507,{error:'保存失败'});
    return sendJson(res,200,{ok:true,files,prompts});
  }
  if(p.endsWith('/set'))d.off=!!b.off;
  else if(b.all===true){d.quarters={};d.since=Date.now();}
  else if(Number.isFinite(b.from)&&Number.isFinite(b.to)){
    for(const k in d.quarters)if(+k*part>=b.from&&+k*part<b.to)delete d.quarters[k];
  }else return sendJson(res,400,{error:'日期范围无效'});
  if(!saveState(file,d,{pretty:false}))return sendJson(res,507,{error:'保存失败'});
  return sendJson(res,200,{ok:true,off:d.off});
}
