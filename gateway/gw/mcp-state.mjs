// Runtime evidence is ephemeral. Never store headers, launch args, endpoint URLs or raw server errors here.
const memory=new Map();
const types={starting:'正在连接',connected:'已连接',auth_needed:'需要认证',failed:'连接失败',cancelled:'连接已取消',
  disabled:'引擎未启用',unknown:'未取得连接状态',notStarted:'尚未启动',missing:'线程未加载此服务',
  tools_error:'工具发现失败',unavailable:'缺少本机启动程序',invalid:'配置无效',timeout:'查询超时',
  inactive:'本轮未加载',configured:'已启用，等待开发任务',stale:'上次已连接',pending:'等待授权或连接',
  dns:'域名解析失败',tls:'证书或 TLS 校验失败',refused:'连接被拒绝',protocol:'服务协议或响应不匹配',
  launch:'程序启动失败',startup_timeout:'服务启动超时',tool_failed:'工具调用失败'};
const summary=(row,current)=>{
  const {phase,call,tools,total}=row;
  const state=current?phase:phase==='connected'?'stale':phase==='starting'||phase==='pending'?'unknown':phase;
  let status=(current||state==='stale'?'':'上次：')+(types[state]||types.unknown);
  if(total!=null&&['connected','stale','tools_error','unknown'].includes(state)){
    status+=` · ${total} 个工具`;
    if(tools?.length)status+='：'+tools.join('、')+(tools.length<total?'…':'');
  }
  if(call)status+=call==='completed'?' · 最近调用成功':' · 最近调用失败';
  return {state,status,ok:current&&state==='connected'};
};
export function resetMcp(name){
  if(name==null){memory.clear();return;}
  for(const view of memory.values())view.rows.delete(name);
}
export function beginMcp(run,names){
  const rows=new Map(names.map(n=>[n,{phase:'pending'}]));
  memory.delete(run.sessionId);memory.set(run.sessionId,{id:run.id,rows});
  if(memory.size>64)memory.delete(memory.keys().next().value);
}
export function noteMcp(run,event){
  const view=memory.get(run.sessionId);if(!view||view.id!==run.id)return false;
  const row=view.rows.get(event.name);if(!row)return false;
  if(event.call==='failed'||event.call==='completed'){
    row.call=event.call;
    if(event.call==='completed')row.phase='connected';
  }else{
    if(!Object.hasOwn(types,event.phase))return false;
    if(row.phase==='connected'&&['starting','notStarted','unknown','timeout'].includes(event.phase))return false;
    if(['auth_needed','dns','tls','refused','protocol','launch','startup_timeout'].includes(row.phase)&&['failed','unknown','tools_error','timeout'].includes(event.phase))return false;
    row.phase=event.phase;
    if(Number.isSafeInteger(event.total)&&event.total>=0){
      row.total=event.total;
      row.tools=Array.isArray(event.tools)?event.tools.filter(n=>typeof n==='string'&&/^[\w.-]{1,80}$/.test(n)).slice(0,8):[];
    }else if(row.phase!=='connected'){delete row.total;delete row.tools;}
  }
  return true;
}
export function mcpView(sid,name,run,safeMode){
  if(safeMode||run&&!['fullAccess','insane'].includes(run.permMode))return {state:'inactive',ok:false,status:'计划、审查和安全分析不加载 MCP'};
  const view=memory.get(sid),row=view?.rows.get(name);
  if(!row||run&&view.id!==run.id)return {state:'configured',ok:false,status:'已启用，等待完全访问或疯狂模式的开发任务'};
  return summary(row,!!run&&view.id===run.id);
}
