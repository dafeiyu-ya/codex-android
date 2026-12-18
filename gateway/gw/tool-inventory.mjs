import fs from 'node:fs';
import path from 'node:path';
import {execFile} from 'node:child_process';
import {CFG,PREFIX} from './config.mjs';
import {termEnv,ensureLoaderBin} from './terminal.mjs';
import {NEXT,sendJson,readJsonObj} from './http.mjs';
// Fixed names only. A project or a custom PATH cannot supply the version command.
const names=['gh','git','bash','rg','node','npm','python3','pip','java','javac','gradle','go','rustc','cargo','clang','cmake','make','curl','jq','qpdf','pdftoppm','gs','7zz'];
function installed(name){
  try{const s=fs.statSync(path.join(PREFIX,'bin',name));return s.isFile()&&!!(s.mode&0o111)}catch{return false}
}
export function toolInventory(){return names.filter(installed)}
export async function routeToolInventory(req,res,u,p){
  if(p!=='/api/cli/tools'||req.method!=='POST')return NEXT;
  const b=await readJsonObj(req,res,2048);if(!b)return;
  const wanted=String(b.name||'').trim(),list=toolInventory();
  const reply=text=>sendJson(res,200,{ok:true,text});
  if(!wanted)return reply(`Codex CLI ${process.env.POCKET_CLI_VERSION}\n\n已安装 · 常用命令\n${list.join('   ')||'无'}\n\n未检测到\n${names.filter(x=>!list.includes(x)).join('   ')||'无'}\n\n仅检查工具包目录。输入 /tools gh 可在本机读取版本，不发送给模型。`);
  if(!names.includes(wanted))return reply('支持查询：'+names.join('、'));
  if(!list.includes(wanted))return reply(`${wanted} 尚未在开发工具目录中找到。请在扩展中安装。`);
  const loader=ensureLoaderBin(),env=termEnv();
  const bin=path.join(loader||path.join(PREFIX,'bin'),wanted);
  if(loader&&fs.realpathSync(bin)!==fs.realpathSync(env.CCAPP_LOADER_RUN))return reply('工具入口异常，请重新安装组件');
  env.PATH=[loader,path.join(PREFIX,'bin'),'/system/bin'].filter(Boolean).join(':');
  env.GH_NO_UPDATE_NOTIFIER='1';env.GH_NO_EXTENSION_UPDATE_NOTIFIER='1';env.GH_PROMPT_DISABLED='1';
  const args=wanted==='java'?['-version']:wanted==='go'?['version']:wanted==='gradle'?['--offline','--version']:['--version'];
  const result=await new Promise(resolve=>execFile(bin,args,{cwd:PREFIX,env,timeout:9000,maxBuffer:32768},(err,stdout,stderr)=>{
    const line=(stdout||stderr||'').split(/\r?\n/).map(x=>x.trim()).find(x=>x&&/[0-9]/.test(x));
    resolve(err?`已安装，无法读取版本（${err.killed?'超时':String(err.code||'失败')}）`:`${line?.slice(0,180)||'版本命令成功'}\n退出码 0`);
  }));
  return reply(`${wanted} ${args.join(' ')}\n\n${result}\n\n仅核对本机命令，不代表账号已登录。`);
}
