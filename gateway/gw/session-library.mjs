// Local conversation library. Imported files never carry authorizations or Codex thread identifiers.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import {CFG} from './config.mjs';
import {NEXT,sendJson,readJsonObj,readBodyBuf} from './http.mjs';
import {RUNS,identity,getSession,persist,listSessions,purgeRecord} from './runs.mjs';
import {busy} from './queue.mjs';
import {projectById} from './projects.mjs';
import {revoke} from './document-modes.mjs';
import {publish} from './bus.mjs';
import {pathBlocked,safeWritePath} from './files.mjs';
import {zipReadAsync} from './extensions.mjs';
const uuid=crypto.randomUUID, undos=new Map(), MAX=24*1024*1024;
const notify=id=>publish({type:'sessions_changed',op:'refresh',ids:[id]});
const bad=(msg,status=400)=>{throw Object.assign(new Error(msg),{status})};
function crc(data){let n=-1;for(const c of data){n^=c;for(let k=0;k<8;k++)n=(n>>>1)^((n&1)?0xedb88320:0)}return (~n)>>>0}
function archive(data){
  const name=Buffer.from('pocket-sessions.json'),packed=zlib.deflateRawSync(data,{level:2});
  const loc=Buffer.alloc(30),dir=Buffer.alloc(46),end=Buffer.alloc(22);
  loc.writeUInt32LE(0x04034b50);loc.writeUInt16LE(20,4);loc.writeUInt16LE(8,8);loc.writeUInt16LE(33,12);
  loc.writeUInt32LE(crc(data),14);loc.writeUInt32LE(packed.length,18);loc.writeUInt32LE(data.length,22);loc.writeUInt16LE(name.length,26);
  dir.writeUInt32LE(0x02014b50);dir.writeUInt16LE(20,4);loc.copy(dir,6,4);
  end.writeUInt32LE(0x06054b50);end.writeUInt16LE(1,8);end.writeUInt16LE(1,10);end.writeUInt32LE(dir.length+name.length,12);end.writeUInt32LE(loc.length+name.length+packed.length,16);
  return Buffer.concat([loc,name,packed,dir,name,end]);
}
function exportZip(ids){
  if(!Array.isArray(ids)||!ids.length||ids.length>500)bad('一次选择 1–500 个会话');
  const rows=[];let total=0;
  for(const id of new Set(ids)){
    const s=getSession(id);if(!s||s.deleted||busy(id))bad('会话不存在或正在运行',409);
    const row=JSON.stringify({title:s.title,mtime:s.mtime,turns:s.turns.map(({user,answer,hideUser,hideAnswer,durationMs})=>({user,answer,hideUser,hideAnswer,durationMs}))});
    if((total+=Buffer.byteLength(row)+1)>MAX-100)bad('请分批导出，正文上限 24 MiB',413);rows.push(row);
  }
  const file=path.join(CFG.workspace,`Pocket-${new Date().toISOString().slice(0,10)}-${uuid().slice(0,8)}.zip`);
  if(safeWritePath(file).error)bad('工作区不可写');
  const bytes=archive(Buffer.from('{"format":"pocket-1","sessions":['+rows.join(',')+']}'));
  fs.writeFileSync(file,bytes,{mode:0o600,flag:'wx'});return {ok:true,count:rows.length,file,shared:false};
}
let importing=false;
async function importZip(req,scope){
  if(importing)bad('已有导入任务',409);importing=true;
  try{
    const buf=await readBodyBuf(req,MAX+1048576);
    if(buf.length<22||buf.readUInt32LE(buf.length-22)!==0x06054b50||buf.readUInt16LE(buf.length-12)!==1)bad('请选择 Pocket CLI 导出的会话 ZIP');
    const files=await zipReadAsync(buf,MAX),dir=buf.readUInt32LE(buf.length-6);
    if(files.length!==1||files[0].name!=='pocket-sessions.json'||dir+46>buf.length||crc(files[0].data)!==buf.readUInt32LE(dir+16))bad('会话压缩包不匹配或已损坏');
    const obj=JSON.parse(files[0].data.toString('utf8'));
    if(obj?.format!=='pocket-1'||!Array.isArray(obj.sessions)||!obj.sessions.length||obj.sessions.length>500)bad('会话格式无效');
    if(identity.scope!==scope)bad('账号已切换',409);
    const imported=[],skipped=[];
    for(const x of obj.sessions){
      const title=String(x?.title||'导入的对话').slice(0,150);
      if(!Array.isArray(x?.turns)||x.turns.length>10000||x.turns.some(t=>typeof t?.user!=='string'||typeof t?.answer!=='string')){skipped.push(title);continue}
      const s={id:uuid(),title,model:'',effort:'',pinned:0,mtime:Date.now(),cwd:CFG.workspace,docMode:'fullAccess',imported:true,
        turns:x.turns.map(t=>({id:uuid(),user:t.user,answer:t.answer,hideUser:t.hideUser===true,hideAnswer:t.hideAnswer===true,durationMs:Number(t.durationMs)||0}))};
      if(Buffer.byteLength(JSON.stringify(s))>14*1024*1024||!persist(s))skipped.push(title);else imported.push(title);
    }
    if(imported.length)notify('');return {ok:!!imported.length,imported,skipped,message:imported.length?'':'没有可导入的记录'};
  }finally{importing=false}
}
function change(s,delta){const next={...s,...delta,mtime:Date.now()};if(!persist(next))bad('无法保存会话',507);notify(s.id);return next}
function editMsg(s,b,scope,undo){
  const now=Date.now();for(const [id,x] of undos)if(now>x.until)undos.delete(id);
  const turns=s.turns.slice();let index,row;
  if(undo){
    const x=undos.get(b.undo);if(!x||x.scope!==scope||s.id!==x.sid)bad('撤销已过期');
    index=x.index;if(turns[index]!==x.after)bad('消息已变更',409);
    turns[index]=x.before;change(s,{turns,...(x.diff&&!s.lastDiff?{lastDiff:x.diff}:{}),...(x.tasks&&index===turns.length-1?{tasks:x.tasks}:{})});undos.delete(b.undo);return {ok:true};
  }
  const bot=b.which==='bot';if(!bot&&b.which!=='user')bad('消息类型无效');
  const key=String((bot&&b.replyUuid)||b.uuid||'').replace(/^[ua]-/,'');
  index=turns.findIndex(t=>t.id===key);
  if(index<0){const n=turns.length-1-b.after;if(!Number.isInteger(n)||!b.userText||turns[n]?.user!==b.userText)bad('请刷新后重试',409);index=n}
  row=turns[index];const after=bot?{...row,answer:'',timeline:[],agents:[],hideAnswer:true}:{...row,user:'',hideUser:true};
  turns[index]=after;change(s,{turns,...(bot&&s.lastDiff?.turn===row.id?{lastDiff:null}:{}),...(bot&&index===turns.length-1?{tasks:[]}: {})});const token=uuid();
  if(undos.size>=8)undos.delete(undos.keys().next().value);
  undos.set(token,{scope,sid:s.id,index,before:row,after,diff:bot&&s.lastDiff?.turn===row.id?s.lastDiff:null,tasks:bot&&index===turns.length-1?s.tasks:null,until:now+30000});setTimeout(()=>undos.delete(token),30000).unref();return {ok:true,undo:token};
}
export async function routeLibrary(req,res,u,p){
  const match=p.match(/^\/api\/(session|sessions)\/([a-f0-9-]{36})\/(move|delmsg|undodel|agents|agent)$/);
  if(!match&&!['/api/sessions/export','/api/sessions/import','/api/trash/purge'].includes(p))return NEXT;
  const scope=identity.scope;if(!scope)bad('请先登录',401);const ok=data=>sendJson(res,200,data);
  if(req.method==='GET'&&match&&match[3].startsWith('agent')){
    const s=getSession(match[2]);if(!s||s.deleted)bad('会话不存在',404);
    const records=s.turns.flatMap(t=>t.agents||[]).concat([...RUNS.values()].find(r=>r.sessionId===s.id)?.agents||[]);
    if(match[3]==='agents')return ok({records});
    const key=u.searchParams.get('tool');return ok({items:records.filter(x=>x.tool===key||x.id===key).map(x=>({role:x.k==='spawn'?'user':'assistant',text:x.text||x.why||x.status||''}))});
  }
  if(req.method!=='POST')return NEXT;
  if(p.endsWith('/import'))return ok(await importZip(req,scope));
  const b=await readJsonObj(req,res,1<<20);if(!b)return;if(scope!==identity.scope)bad('账号已变化',409);
  if(p.endsWith('/export'))return ok(exportZip(b.ids));
  if(p==='/api/trash/purge'){
    const ids=b.all===true?listSessions(Infinity,true).map(s=>s.id):b.ids;
    if(!Array.isArray(ids))bad('未选择会话');const done=[];
    for(const id of new Set(ids))if(getSession(id)?.deleted&&!busy(id)){purgeRecord(id);revoke(id);done.push(id)}
    notify('');return ok({ok:true,done});
  }
  const s=getSession(match[2]);if(!s||s.deleted)bad('会话不存在',404);if(busy(s.id))bad('请等本轮结束再操作',409);
  if(match[3]==='move'){
    const cwd=b.projectId?projectById(b.projectId)?.path:CFG.workspace;
    if(!cwd||pathBlocked(cwd)||fs.realpathSync(cwd)!==cwd||!fs.statSync(cwd).isDirectory())bad('目标项目不可用');
    if(cwd!==s.cwd){change(s,{cwd,docMode:'fullAccess'});revoke(s.id)}return ok({ok:true,cwd});
  }
  if(['delmsg','undodel'].includes(match[3]))return ok(editMsg(s,b,scope,match[3]==='undodel'));
  return NEXT;
}
