// Project instructions are edited in place. Codex, not the gateway, selects and
// injects sources. A successful save is not proof that a running thread reloaded.
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {pathBlocked,writeNoFollow} from './files.mjs';
const MAX=4<<20;
const fail=(message,status=409)=>{throw Object.assign(Error(message),{status})};
function inspect(dir){
  if(pathBlocked(dir)||fs.realpathSync(dir)!==dir)fail('项目目录已变化');
  const root=fs.lstatSync(dir,{bigint:true});if(!root.isDirectory())fail('项目目录不可用');
  const digest=createHash('sha256').update(`${root.dev}:${root.ino}:`);
  const file=path.join(dir,'AGENTS.md');
  let st;
  try{st=fs.lstatSync(file,{bigint:true});}catch(e){if(e.code!=='ENOENT')throw e;}
  if(!st)return {exists:false,revision:digest.update('missing').digest('hex'),text:'',size:0};
  if(!st.isFile()||st.nlink!==1n)fail('AGENTS.md 必须是没有其他链接的普通文件');
  if(st.size>MAX)fail('AGENTS.md 太大了（超过 4 MB）',413);
  const fd=fs.openSync(file,fs.constants.O_RDONLY|fs.constants.O_NOFOLLOW|fs.constants.O_NONBLOCK);
  try{
    const verify=()=>{
      const check=fs.fstatSync(fd,{bigint:true});
      if(!check.isFile()||check.nlink!==1n||check.dev!==st.dev||check.ino!==st.ino||check.ctimeNs!==st.ctimeNs||check.size!==st.size||fs.realpathSync(file)!==file)fail('指令文件已变化，请重新读取');
    };
    verify();const buf=Buffer.alloc(Number(st.size));
    for(let off=0;off<buf.length;){const n=fs.readSync(fd,buf,off,buf.length-off,off);if(!n)fail('读取指令失败');off+=n;}
    verify();let text;
    try{text=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(buf);}catch{fail('AGENTS.md 不是有效的 UTF-8 文本');}
    if(text.includes('\0'))fail('AGENTS.md 不是有效的 UTF-8 文本');
    return {exists:true,text,size:buf.length,revision:digest.update(`${st.dev}:${st.ino}:${st.ctimeNs}:`).update(buf).digest('hex')};
  }finally{fs.closeSync(fd);}
}
export function projectInstructions(dir,patch){
  try{
    let doc=inspect(dir);
    if(patch){
      if(!patch.revision||patch.revision!==doc.revision)fail('AGENTS.md 已在其他位置修改。草稿已保留，点「还原」读取磁盘版本。');
      if(typeof patch.text!=='string'||patch.text.includes('\0'))fail('指令必须是文本',400);
      if(!patch.text.trim()){
        if(doc.exists&&patch.confirmClear!==true)fail('清空指令需要确认');
        if(doc.exists)fs.unlinkSync(path.join(dir,'AGENTS.md'));
      }else{
        const content=patch.text.endsWith('\n')?patch.text:patch.text+'\n';
        if(Buffer.byteLength(content)>MAX)fail('AGENTS.md 太大了（超过 4 MB）',413);
        writeNoFollow(path.join(dir,'AGENTS.md'),content);
      }
      doc=inspect(dir);
    }
    let override=false;
    try{const f=fs.lstatSync(path.join(dir,'AGENTS.override.md'));override=f.isFile()&&f.nlink===1&&f.size>0;}catch{}
    return {ok:true,...doc,override};
  }catch(e){if(e.status)throw e;fail('项目指令读写失败，请检查目录和文件状态',500);}
}
