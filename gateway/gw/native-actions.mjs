import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {CFG} from './config.mjs';
const waiters=new Map();
export const book=path.join(CFG.runtime,'ledger.jsonl');
export function ledger(kind,ok,msg,detail){
  try{fs.appendFileSync(book,JSON.stringify({at:Date.now(),kind,ok,msg,detail})+'\n',{mode:0o600});}catch{}
}
export function hostRequest(action,args={}){
  if(!process.env.POCKET_NATIVE||waiters.size>=24)return Promise.resolve({ok:false,message:'宿主暂不可用'});
  return new Promise(resolve=>{
    const id=crypto.randomUUID();
    const timer=setTimeout(()=>{waiters.delete(id);resolve({ok:false,message:'宿主响应超时'});},action==='upd_verify'?280000:['codexPlugins','codexCatalog'].includes(action)?14000:7000);
    waiters.set(id,r=>{clearTimeout(timer);waiters.delete(id);resolve(r);});
    process.stdout.write('@pocket '+JSON.stringify({op:'native',id,action,args})+'\n');
  });
}
export function hostReply(msg){waiters.get(msg.id)?.(msg.result);}
