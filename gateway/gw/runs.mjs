// The disk projection is only the UI's view. Codex owns the authoritative thread.
import fs from 'node:fs';
import path from 'node:path';
import {CFG} from './config.mjs';
import {saveState} from './statefile.mjs';
export const RUNS = new Map();
export const runOfSession = id => [...RUNS.values()].find(r=>r.sessionId===id);
export const identity = {ready:false,loggedIn:false,model:'',scope:'',models:[]};
let root='';
const records=new Map();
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
      if(!st.isFile() || st.size>16<<20)continue;
      const r=JSON.parse(fs.readFileSync(file,'utf8'));
      if(r.id+'.json'===n && Array.isArray(r.turns)) records.set(r.id,r);
    } catch { /* Unreadable projections must not overwrite CLI history. */ }
  }
  identity.scope=scope;
}
export const getSession = sid=>records.get(sid);
export function persist(s) {
  if(!root || !/^[a-f0-9-]{36}$/.test(s.id))return false;
  if(!saveState(path.join(root,s.id+'.json'),s,{pretty:false,mode:0o600}))return false;
  records.set(s.id,s);return true;
}
export function purgeRecord(id){
  if(!root||!records.get(id)?.deleted||!/^[0-9a-f-]{36}$/.test(id))throw Error('只能清除回收站中的记录');
  fs.unlinkSync(path.join(root,id+'.json'));records.delete(id);
}
export function listSessions(limit=5000,deleted=false) {
  return [...records.values()].filter(s=>!!s.deleted===deleted)
    .sort((a,b)=>b.pinned-a.pinned||b.mtime-a.mtime).slice(0,limit)
    .map(({turns,threadId,lastDiff,tasks,previousThread,toolBinding,lastToolNotice,...s})=>({...s,sizeKb:Math.ceil(turns.reduce((n,t)=>n+t.user.length+t.answer.length,0)/1024)}));
}
