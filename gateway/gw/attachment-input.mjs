// Local files only. The capture is private to the queue and the session record;
// no file bytes or fingerprints belong on the UI event stream.
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {CFG} from './config.mjs';
import {safeFilePath} from './files.mjs';
import {checkedAttachments,attachmentKind} from './turn-input.mjs';

const fail=message=>{throw new Error(message)};
function allowed(file){
  if(!file.startsWith(CFG.workspace+'/')||file.length>1200)return false;
  const rel=file.slice(CFG.workspace.length+1),parts=rel.split('/');
  return rel.length<=600&&parts.length<=32&&parts.every(part=>part&&part===part.trim()&&part.length<=240&&
    !/^[.]|[\x00-\x1f\x7f\\\u202a-\u202e\u2066-\u2069]|^(?:node_modules|__pycache__)$|\.(?:pem|key|jks|keystore|pfx|p12|kdbx|der|p8)$|^(?:id_rsa|id_ed25519|id_ecdsa|credentials|auth|secret|secrets|oauth|token|tokens|private_key|google-services|service-account|service_account|key|gradle\.properties|local\.properties)(?:\.|$)/i.test(part));
}
function readFile(item){
  const fd=fs.openSync(item.file,fs.constants.O_RDONLY|fs.constants.O_NONBLOCK|fs.constants.O_NOFOLLOW);
  try{
    const st=fs.fstatSync(fd);
    if(!st.isFile()||st.nlink!==1||st.dev!==item.dev||st.ino!==item.ino||st.size!==item.size||st.size>8<<20)fail('附件已变化');
    const buf=Buffer.alloc(st.size);
    for(let offset=0;offset<buf.length;){
      const n=fs.readSync(fd,buf,offset,buf.length-offset,offset);if(!n)fail('附件读取失败');offset+=n;
    }
    const end=fs.fstatSync(fd);
    if(end.size!==st.size||end.ctimeMs!==st.ctimeMs||end.mtimeMs!==st.mtimeMs)fail('附件已变化');
    return buf;
  }finally{fs.closeSync(fd);}
}
const verified=new WeakMap();
function stamp(file){
  const st=fs.lstatSync(file,{bigint:true});
  if(!st.isFile()||st.nlink!==1n)fail('附件不可用');
  return [st.dev,st.ino,st.size,st.ctimeNs,st.mtimeNs].join(':');
}
const fingerprint=data=>createHash('sha256').update(data).digest('base64');
function header(b,ext){
  const at=(s,i=0)=>b.toString('latin1',i,i+s.length)===s;
  switch(ext){
    case '.jpg':case '.jpeg':return at('\xff\xd8\xff');
    case '.png':return at('\x89PNG\r\n\x1a\n');
    case '.gif':return at('GIF87a')||at('GIF89a');
    case '.webp':return at('RIFF')&&at('WEBP',8);
    case '.pdf':return b.subarray(0,1024).includes('%PDF-');
    case '.mp3':return at('ID3')||b[0]===255&&(b[1]&0xe0)===0xe0;
    case '.wav':return at('RIFF')&&at('WAVE',8);
    case '.m4a':return at('ftyp',4)&&b.includes('soun')&&!b.includes('vide');
    case '.ogg':return at('OggS')&&(b.includes('OpusHead')||b.includes('vorbis'))&&!b.includes('theora');
    case '.webm':return at('\x1a\x45\xdf\xa3')&&(b.includes('A_OPUS')||b.includes('A_VORBIS'))&&!b.includes('V_');
    default:return false;
  }
}
export function captureAttachments(paths,model){
  const intake=checkedAttachments(paths,safeFilePath);
  if(intake.error||!intake.files.length)return intake;
  const records=[];let chars=0,total=0;
  try{
    for(const file of intake.files){
      const kind=attachmentKind(file),item=safeFilePath(file);
      if(!allowed(file)||item.file!==file||item.size<1||item.size>8<<20||(total+=item.size)>12<<20)fail('附件为空、超限或路径不可用');
      const modes=model?.inputModalities;
      if(kind==='audio'&&!modes?.includes('audio'))fail('当前型号未声明支持音频，请切换型号或移除附件');
      if((kind==='image'||kind==='pdf')&&Array.isArray(modes)&&!modes.includes('image'))fail('当前型号不支持图片或 PDF 页图');
      const before=stamp(file),bytes=readFile(item);
      if(stamp(file)!==before)fail('附件已变化，请重新选择');
      if(kind==='text'){
        if(item.size>256<<10||bytes.includes(0))fail('仅支持 UTF-8 文本，单件不超过 256 KiB');
        let text;try{text=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(bytes);}catch{fail('附件不是有效的 UTF-8 文本');}
        if((chars+=text.length)>512<<10)fail('附件正文合计超过 512 Ki 字符');
      }else if(!header(bytes,path.extname(file).toLowerCase()))fail('附件格式与文件内容不符或不受支持');
      const record={path:file,kind,size:bytes.length,sha:fingerprint(bytes)};
      verified.set(record,before);records.push(record);
    }
  }catch(e){return {error:e.code?'附件读取失败，请重新选择':e.message};}
  return {...intake,records};
}
export function attachmentRefs(records,verify=false){
  if(!Array.isArray(records))return undefined;
  return records.slice(0,8).flatMap(r=>{
    if(typeof r?.path!=='string'||!allowed(r.path))return [];
    if(verify){
      try{
        const f=safeFilePath(r.path);
        if(f.file!==r.path||f.size!==r.size)throw Error();
        const before=stamp(r.path);
        if(verified.get(r)!==before){
          if(fingerprint(readFile(f))!==r.sha||stamp(r.path)!==before)throw Error();
          verified.set(r,before);
        }
      }catch{return [{missing:true,name:path.basename(r.path)}];}
    }
    return [{p:r.path,kind:attachmentKind(r.path)}];
  });
}
