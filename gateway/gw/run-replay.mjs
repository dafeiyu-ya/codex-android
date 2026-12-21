// Only the reconnect projection is compacted. Neither the published events, an in-flight
// snapshot nor the answer used to save history may be edited in place.
const LIMIT=1200, BUDGET=6<<20, CHUNK=32<<10;
const TOOL=new Set(['tool_use','tool_update','tool_result']);
const PERMISSION=new Set(['perm_request','perm_resolved']);
const TRANSIENT=new Set(['run_tokens','usage','turn_activity']);
const BARRIER=new Set(['tool_use','perm_request','note','inject','error']);
const states=new WeakMap();

// Match the native snapshot's JSON/UTF-16 accounting with extra headroom for the
// tool reducer. Never stringify a multi-megabyte accumulated answer on each delta.
const cost=e=>48+JSON.stringify(e).length*2+(TOOL.has(e.type)?512:0);
function remove(s,i){s.bytes-=cost(s.log[i]);s.log.splice(i,1);}
function put(s,i,e){
  if(i<s.log.length)s.bytes-=cost(s.log[i]);
  s.log[i]=e;s.bytes+=cost(e);
}
function removeGroup(s,types,id){
  for(let i=s.log.length-1;i>=0;i--){
    const e=s.log[i];if(e.id===id&&types.has(e.type))remove(s,i);
  }
}
function evict(s){
  const log=s.log;
  // Keep the latest counters, live questions, open tools and user interruptions ahead
  // of old notices and completed steps. Never strand just one end of a closed pair.
  const latest=new Set();let obsolete=-1;
  for(let i=log.length-1;i>=0;i--){
    const e=log[i];if(!TRANSIENT.has(e.type))continue;
    if(latest.has(e.type))obsolete=i;
    latest.add(e.type);
  }
  if(obsolete>=0)return remove(s,obsolete);
  const victim=log.find(e=>(e.type==='note'&&e.kind!=='error')||e.type==='tool_result'||e.type==='perm_resolved');
  if(victim?.type==='tool_result')return removeGroup(s,TOOL,victim.id);
  if(victim?.type==='perm_resolved')return removeGroup(s,PERMISSION,victim.id);
  if(victim)return remove(s,log.indexOf(victim));
  const index=log.findIndex(e=>e.type==='delta'||e.type==='usage'||e.type==='run_tokens');
  if(index>=0)return remove(s,index);
  const step=log.find(e=>e.type==='tool_use');
  if(step)return removeGroup(s,TOOL,step.id);
  // Pathological input consisting only of open requests or interruptions. The
  // authoritative list of pending decisions is also supplied in the hello state.
  const other=log.findIndex(e=>!['run_start','session_created','perm_request'].includes(e.type));
  if(other>=0)return remove(s,other);
  remove(s,log.length>2?2:log.length-1);
}
function trim(s){while(s.log.length>LIMIT||s.bytes>BUDGET)evict(s);}

function appendText(s,event){
  const {log}=s;
  const {replaceChars=0,...delta}=event;
  // A correction is relative to the current text segment, not to the beginning
  // of the turn. Materialize it now, before its base could be trimmed away.
  let left=replaceChars;
  for(let i=log.length-1;left>0&&i>=0;i--){
    const e=log[i];if(BARRIER.has(e.type))break;
    if(e.type!=='delta')continue;
    if(left<e.text.length){put(s,i,{...e,text:e.text.slice(0,-left)});break;}
    remove(s,i);left-=e.text.length;
    if(e.segmentStart){s.boundary=true;break;}
  }
  const text=event.text;
  for(let start=0;start<text.length;){
    let end=Math.min(start+CHUNK,text.length);
    if(end<text.length&&/[\uD800-\uDBFF]/.test(text[end-1]))end--;
    let part=text.slice(start,end);
    if(text.length>CHUNK)part=Buffer.from(part,'utf16le').toString('utf16le');
    const last=log.at(-1);
    if(!s.boundary&&last?.type==='delta'&&last.text.length+part.length<=CHUNK){
      put(s,log.length-1,{...last,text:last.text+part,at:event.at});
    }else{
      put(s,log.length,{...delta,type:'delta',text:part,...(s.boundary?{segmentStart:true}:{})});
    }
    s.boundary=false;trim(s);start=end;
  }
}

export function rememberEvent(run,event){
  const log=run.log;
  let s=states.get(log);
  if(!s){s={log,bytes:log.reduce((n,e)=>n+cost(e),0),boundary:false};states.set(log,s);}
  if(event.type==='delta'||event.type==='assistant_text')return appendText(s,event);
  if(BARRIER.has(event.type))s.boundary=true;
  if(event.type==='tool_update'||event.type==='tool_result'){
    // Bounded lookup by protocol identity; array positions are invalid after any trim.
    let found=false;
    for(let i=log.length-1;i>=0;i--){
      const prev=log[i];if(prev.id!==event.id)continue;
      if(prev.type==='tool_result')return;
      if(prev.type==='tool_use'){found=true;break;}
      if(prev.type==='tool_update'&&event.type==='tool_update'){
        put(s,i,{...prev,...event});trim(s);return;
      }
    }
    if(!found)return;
  }
  put(s,log.length,event);trim(s);
}
