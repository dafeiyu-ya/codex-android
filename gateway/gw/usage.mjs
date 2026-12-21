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
const isPlain = (v) => v && typeof v === 'object' && !Array.isArray(v);
function current(){
  if(!identity.scope)return empty();
  const next=path.join(CFG.home,'usage',identity.scope+'.json');
  if(file!==next){file=next;db=loadState(file,{shape:j=>isPlain(j)&&isPlain(j.quarters)?j:undefined,fallback:empty}).data;}
  return db;
}
const count=n=>Number.isSafeInteger(n)&&n>=0?n:0;
const num=n=>typeof n==='number'&&Number.isFinite(n)&&n>=0?n:0;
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
  try{
    const d=current();if(d.off)return;
    r.usageAt=Date.now();
    // Publish to readers only if the matching snapshot was committed. Copy only
    // the current bucket; a failed write must not mutate the previous snapshot.
    const next={...d,quarters:{...d.quarters}},key=Math.floor(r.usageAt/part);
    if(isPlain(next.quarters[key]))next.quarters[key]=structuredClone(next.quarters[key]);
    put(next,s,r.usage,r.usageAt,r.toolCount,r.model||s.model||identity.model);
    if(saveState(file,next,{pretty:false}))db=next;
  }catch{}
}
function ensureBucket(d,now){
  if(!isPlain(d.quarters))d.quarters={};
  const raw=d.quarters[now];
  const b=isPlain(raw)?raw:{};
  b.m=num(b.m);b.t=num(b.t);b.tl=num(b.tl);b.i=num(b.i);b.o=num(b.o);b.c=num(b.c);
  if(!Array.isArray(b.s))b.s=[];
  if(!isPlain(b.md))b.md={};
  if(!isPlain(b.mt))b.mt={};
  if(!isPlain(b.st))b.st={};
  d.quarters[now]=b;
  return b;
}
function put(d,s,usage,at,toolCount,modelId){
  if(!Number.isFinite(at)||at<=0)return;
  const now=Math.floor(at/part);const b=ensureBucket(d,now);
  const i=count(usage?.inputTokens),o=count(usage?.outputTokens),c=count(usage?.cachedInputTokens);
  const model=String(modelId||'Codex');
  b.m++;b.t++;b.tl+=count(toolCount);b.i+=i;b.o+=o;b.c+=c;
  if(s?.id&&!b.s.includes(s.id))b.s.push(s.id);
  if(!['__proto__','constructor','prototype'].includes(model)){
    b.md[model]=num(b.md[model])+1;b.mt[model]=num(b.mt[model])+i+o;
  }
  if(s?.id&&!['__proto__','constructor','prototype'].includes(s.id)){
    b.st[s.id]=num(b.st[s.id])+i+o;
  }
  const keys=Object.keys(d.quarters);for(let k=0;k<keys.length-12000;k++)delete d.quarters[keys[k]];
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
  const next={off:!!d.off,since:num(d.since)||Date.now(),quarters:{...(isPlain(d.quarters)?d.quarters:{})}};
  if(p.endsWith('/import')){
    const restored=empty();let files=0,prompts=0;
    for(const meta of [...listSessions(),...listSessions(5000,true)]){
      const s=getSession(meta.id);let hit=false;
      for(const t of (Array.isArray(s?.turns)?s.turns:[])){
        if(!t?.usage||!t?.usageAt)continue;
        put(restored,s,t.usage,t.usageAt,t.toolCount||0,t.model);prompts++;hit=true;
      }
      if(hit)files++;
    }
    // Old clients did not store per-turn times. Never replace a populated interval with an estimate.
    for(const [key,row] of Object.entries(restored.quarters))if(!next.quarters[key])next.quarters[key]=row;
    if(!saveState(file,next,{pretty:false}))return sendJson(res,507,{error:'保存失败'});
    db=next;
    return sendJson(res,200,{ok:true,files,prompts});
  }
  if(p.endsWith('/set'))next.off=!!b.off;
  else if(b.all===true){next.quarters={};next.since=Date.now();}
  else if(Number.isFinite(b.from)&&Number.isFinite(b.to)){
    for(const k in next.quarters)if(+k*part>=b.from&&+k*part<b.to)delete next.quarters[k];
  }else return sendJson(res,400,{error:'日期范围无效'});
  if(!saveState(file,next,{pretty:false}))return sendJson(res,507,{error:'保存失败'});
  db=next;
  return sendJson(res,200,{ok:true,off:db.off});
}
