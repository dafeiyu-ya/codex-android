// Input is *only* the verified temporary Termux tree. Android native library
// files (including the unmodified Codex binaries) never enter this tree.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {relocateTree} from './comp-relocate.mjs';
const source='ai.geminia',target='ai.codexia';
const oldPath = /data\/(data|user\/0)\/ai\.geminia\//g;
const pkgPath = p=>p.replace(oldPath,`data/$1/${target}/`);
export function manifestDirs(root){
 const base='libexec/devkit',modules=path.join(root,base,'modules');
 const dirs=[base];
 if(fs.existsSync(modules))for(const ent of fs.readdirSync(modules,{withFileTypes:true}))
   if(ent.isDirectory())dirs.push(`${base}/modules/${ent.name}`);
 return dirs.filter(d=>fs.existsSync(path.join(root,d,'MANIFEST')));
}
async function digest(file){
 const hash=crypto.createHash('sha256');
 for await (const chunk of fs.createReadStream(file,{highWaterMark:262144}))hash.update(chunk);
 return hash.digest('hex');
}
export async function relocateDevkit(root,{yieldFn,cancelled}={}){
 if(Buffer.byteLength(source)!==Buffer.byteLength(target)||!fs.lstatSync(root).isDirectory())throw Error('Devkit staging path');
 const dirs=manifestDirs(root);
 if(!dirs.length)throw Error('Missing Devkit manifest');
 const stats=await relocateTree(root,source,target,{yieldFn,cancelled});
 // Recompute the *local* baseline only after release hashes have passed.
 // Keep published modules.json and all archive hashes byte-for-byte original.
 for(const dir of dirs){
   const mf=path.join(root,dir,'MANIFEST'), lines=[];
   let i=0;
   for(const line of fs.readFileSync(mf,'utf8').split('\n')){
     if(!line)continue;
     if(cancelled?.())throw Error('cancelled');
     const m=/^[a-f0-9]{64} \d+ (.+)$/.exec(line);
     if(!m||m[1].split('/').some(x=>!x||x==='..'||x==='.'))throw Error('Bad manifest');
     const rel=pkgPath(m[1]),file=path.join(root,rel);
     const st=fs.lstatSync(file);
     if(!st.isFile())throw Error('Manifest not regular: '+rel);
     const h=st.size>262144?await digest(file):crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
     lines.push(`${h} ${st.size} ${rel}`);
     if((++i&63)===0 && yieldFn)await yieldFn();
   }
   if(!lines.length)throw Error('Empty manifest');
   fs.writeFileSync(mf,lines.join('\n')+'\n');
 }
 return stats;
}
if(process.argv[1]?.endsWith('/devkit-stage.mjs') && fs.realpathSync(process.argv[1])===fs.realpathSync(fileURLToPath(import.meta.url))){
 const root=path.resolve(process.argv[2]);
 if(path.basename(root)!=='usr.new'||fs.realpathSync(path.dirname(root))!==fs.realpathSync(process.cwd()))throw Error('Not a new Devkit');
 const stats=await relocateDevkit(root);
 if(!stats.hits||!fs.readFileSync(path.join(root,'libexec/devkit/first-run.sh'),'utf8').includes('/data/data/ai.codexia/'))throw Error('Wrong package');
 console.log('✓ 工具包路径适配 · '+stats.files+' 个文件 / '+stats.links+' 个链接');
}
