// The disk projection is only the UI's view. Codex owns the authoritative thread.
import fs from 'node:fs';
import path from 'node:path';
import {CFG} from './config.mjs';
import {writeAtomic} from './statefile.mjs';
export const RUNS = new Map();
export const runOfSession = id => [...RUNS.values()].find(r=>r.sessionId===id);
export const identity = {ready:false,loggedIn:false,model:'',scope:'',models:[]};
let root='';
const records=new Map(),sizes=new WeakMap();
const MAX_RECORD=16<<20;
export function setScope(scope) {
  if(scope === identity.scope) return;
  records.clear(); identity.scope=''; root='';
  if(!/^[a-f0-9]{64}$/.test(scope))return;
  root=path.join(CFG.home,'sessions',scope);
  fs.mkdirSync(root,{recursive:true,mode:0o700});
  for(const n of fs.readdirSync(root)) {
    if(!/^[a-f0-9-]{36}\.json$/.test(n))continue;
    try {
      const file=path.join(root,n), st=fs.lstatSync(file);
      if(!st.isFile()||st.nlink!==1||st.size>MAX_RECORD)continue;
      const r=JSON.parse(fs.readFileSync(file,'utf8'));
      if(r.id+'.json'!==n||!Array.isArray(r.turns)||typeof r.cwd!=='string'||
         !r.turns.every(t=>typeof t?.user==='string'&&typeof t.answer==='string'))continue;
      if(r.deleted&&!r.deletedAt)r.deletedAt=Math.trunc(st.mtimeMs);
      records.set(r.id,r);sizes.set(r,st.size);
    } catch { /* Unreadable projections must not overwrite CLI history. */ }
  }
  identity.scope=scope;
}
export const getSession = sid=>records.get(sid);
export function persist(s) {
  if(!root || !/^[a-f0-9-]{36}$/.test(s.id))return false;
  const data=JSON.stringify(s),bytes=Buffer.byteLength(data);
  if(bytes>MAX_RECORD||!writeAtomic(path.join(root,s.id+'.json'),data,{mode:0o600}))return false;
  sizes.set(s,bytes);
  records.set(s.id,s);return true;
}
export function purgeRecord(id){
  if(!root||!records.get(id)?.deleted||!/^[0-9a-f-]{36}$/.test(id))throw Error('只能清除回收站中的记录');
  fs.unlinkSync(path.join(root,id+'.json'));records.delete(id);
}
// Do not include private thread metadata or scan every message for each queue snapshot.
export function listSessions(limit=5000,deleted=false) {
  return [...records.values()].filter(s=>!!s.deleted===deleted)
    .sort((a,b)=>deleted?b.deletedAt-a.deletedAt:(b.pinned||0)-(a.pinned||0)||b.mtime-a.mtime)
    .slice(0,limit).map(s=>{
      const size=sizes.get(s)||0;
      return {id:s.id,title:String(s.title||''),cwd:s.cwd,mtime:s.mtime||0,pinned:s.pinned||0,
        misc:!!s.misc,sizeKb:Math.ceil(size/1024),...(deleted?{deletedAt:s.deletedAt,size}: {})};
    });
}

const normalized=s=>s.normalize('NFKC').replace(/\s+/gu,' ').trim();
function snippet(text,at,length){
  let start=Math.max(0,at-30),end=Math.min(text.length,at+length+60);
  if(start>0&&/[\uDC00-\uDFFF]/.test(text[start]))start--;
  if(end<text.length&&/[\uDC00-\uDFFF]/.test(text[end]))end++;
  return (start?'…':'')+text.slice(start,end)+(end<text.length?'…':'');
}
function* visibleMessages(t){
  if(!t.hideUser){
    yield t.user;
    if(Array.isArray(t.attachments))for(const file of t.attachments)if(typeof file?.path==='string')yield path.basename(file.path);
  }
  if(t.hideAnswer)return;
  let pos=0;
  for(const item of Array.isArray(t.timeline)?t.timeline:[]){
    if(item?.kind!=='inject')continue;
    const at=Math.max(pos,Math.min(t.answer.length,Number(item.at)||0));
    if(pos<at)yield t.answer.slice(pos,at);
    if(typeof item.text==='string')yield item.text;
    pos=at;
  }
  if(pos<t.answer.length)yield t.answer.slice(pos);
}
export async function searchSessions(raw){
  const q=[...normalized(raw)].slice(0,200).join(''),needle=q.toLowerCase(),scope=identity.scope;
  const results=[];let total=0,work=0;
  if(!needle)return {q,results,total};
  for(const item of listSessions(Infinity).sort((a,b)=>b.mtime-a.mtime)){
    const s=getSession(item.id);if(!s||s.deleted)continue;
    const inTitle=normalized(item.title).toLowerCase().includes(needle);
    let count=0,excerpt='';
    scan:for(let i=s.turns.length-1;i>=0;i--){
      for(const source of visibleMessages(s.turns[i])){
        work+=source.length+64;
        if(work>=262144){
          await new Promise(resolve=>setImmediate(resolve));work=0;
          if(scope!==identity.scope)throw Object.assign(Error('账号已切换'),{status:409});
        }
        const text=normalized(source),lower=text.toLowerCase();
        let j=lower.indexOf(needle);if(j<0)continue;
        if(!excerpt)excerpt=snippet(lower.length===text.length?text:lower,j,needle.length);
        for(;j>=0;j=lower.indexOf(needle,j+needle.length))if(++count>=99)break scan;
      }
    }
    if(s!==getSession(s.id)||s.deleted||(!inTitle&&!count))continue;
    total++;
    if(results.length<100)results.push({...item,count,inTitle,snippet:excerpt});
  }
  return {q,results,total};
}
