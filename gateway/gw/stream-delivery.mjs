// Leading edge for isolated text; one trailing timer per run. Structural events are barriers.
export function textClock(deliver,now=()=>performance.now(),arm=setTimeout,disarm=clearTimeout){
  const flush=r=>{
    if(r.flush!=null){disarm(r.flush);r.flush=null;}
    if(!r.pending)return;
    const text=r.pending;r.pending='';r.lastText=now();deliver(r,text);
  };
  const push=(r,text)=>{
    if(!text)return;
    const elapsed=now()-(r.lastText??-Infinity);
    r.pending=(r.pending||'')+text;
    if(elapsed>=16||elapsed<0||r.pending.length>=16384){flush(r);return;}
    if(r.flush==null){r.flush=arm(()=>flush(r),Math.max(1,Math.ceil(16-elapsed)));r.flush?.unref?.();}
  };
  return {push,flush};
}

export function stepInput(name,input,redact,prev={}){
  const next={...prev};
  const clean=(value,n)=>typeof value==='string'?redact(value.replace(/[\x00-\x1f]+/g,' ').trim()).slice(0,n):'';
  if(name==='Bash'){
    const cmd=typeof input?.command==='string'?redact(input.command.slice(0,600)):'';
    if(cmd.trim())next.command=cmd;
    if(['search','read','listFiles'].includes(input?.action)){
      next.action=input.action;
      const hint=clean(input.toolSummary,160);if(hint)next.toolSummary=hint;
    }
  }else{
    const path=clean(input?.path,600),desc=clean(input?.description,300);
    if(path)next.path=path;
    if(desc)next.description=desc;
  }
  return next;
}
export const stepOutcome=m=>m.outcome==='no_match'&&!m.failed?'no_match':
  m.outcome==='declined'||m.rawStatus==='declined'?'declined':m.cancelled?'cancelled':m.failed?'error':'done';

// Only the old application notice is ephemeral, never user/assistant prose or actual errors.
export function temporaryNote(e){
  return e.kind==='note'&&(e.text==='完全访问 · 本机执行，直接修改真实文件'||e.text==='Codex 正在重试连接…'||/^正在生成图片(?:…|\.\.\.)?$/.test(e.text));
}
