// Explicitly isolated HOME, disposable local repositories, no signed-in accounts or external remotes.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import netHttp from 'node:http';
import path from 'node:path';
import {Readable,Writable} from 'node:stream';
import {execFileSync,spawnSync} from 'node:child_process';
const tmp=fs.mkdtempSync(path.join(os.tmpdir(),'pocket-wb-')),home=path.join(tmp,'home'),ws=path.join(home,'workspace');
fs.mkdirSync(ws,{recursive:true});
process.env.NO_PROXY=process.env.no_proxy='127.0.0.1,localhost';
const runenv={HOME:home,LANG:'C.UTF-8',PATH:'/usr/bin:/bin',GIT_CONFIG_NOSYSTEM:'1'};
for(const k of Object.keys(process.env))if(/^(?:GIT_|GH_|GITHUB_|CCAPP_|POCKET_|XDG_|SSH_)/.test(k))delete process.env[k];
Object.assign(process.env,runenv,{CCAPP_TEST:'1',POCKET_FIXTURE:'1',CCAPP_PREFIX:'/usr',CCAPP_HOME:home,CCAPP_RUNTIME:tmp,CCAPP_WORKSPACE:ws});
const call=async(fn,url,body,method=body===undefined?'GET':'POST',expected=200)=>{
  const u=new URL(url,'http://localhost');let result,status;
  const req=Readable.from([Buffer.isBuffer(body)?body:Buffer.from(JSON.stringify(body||{}))]);req.method=method;req.headers={};
  const res={writeHead(n){status=n;},end(b){result=JSON.parse(b)}};
  await fn(req,res,u,u.pathname);assert.equal(status,expected,`${u.pathname}: ${JSON.stringify(result).slice(0,120)}`);return result;
};
try{
 const {routeProjects}=await import('../gateway/gw/projects.mjs');
 const {routeFiles}=await import('../gateway/gw/files.mjs');
 const {routeGit}=await import('../gateway/gw/git.mjs');
 const {parseGhAccounts,parseGhDeviceOutput}=await import('../gateway/gw/components.mjs');
 const {parseCloneTarget,gitIncludeEnv,projectGitFile,cloneOptions,syncGitProjects}=await import('../gateway/gw/git-projects.mjs');
 const {routeTerminal,TERMS}=await import('../gateway/gw/terminal.mjs');
 const cases=JSON.parse(fs.readFileSync(new URL('./workbench-urls.json',import.meta.url)));
 for(const [key,values] of Object.entries(cases))for(const url of values)assert.equal(!!parseCloneTarget(url),key==='valid',url);
 const ssh=cloneOptions(parseCloneTarget('git@demo:org/repo'),ws,runenv);assert.match(ssh.env.GIT_SSH_COMMAND,/StrictHostKeyChecking=yes/);
 const http=cloneOptions(parseCloneTarget('http://localhost/repo'),ws,runenv);assert.equal(http.env.GIT_CONFIG_GLOBAL,'/dev/null');assert.ok(http.args.includes('credential.helper='));
 assert.equal(parseGhAccounts('bad'),null);assert.deepEqual(parseGhAccounts('{"hosts":{}}'),[]);
 const accounts=parseGhAccounts(JSON.stringify({hosts:{'github.com':[{login:'example',active:true,state:'success',token:'not-for-ui'}]}}));
 assert.deepEqual(accounts,[{login:'example',active:true,ok:true}]);assert.equal(parseGhDeviceOutput('One-time code (AAAA-0000) copied to clipboard').code,'AAAA-0000');
 const root=await call(routeFiles,'/api/files');assert.equal(root.path,ws);assert.equal(root.parent,ws);
 const repo=path.join(ws,'repo #1; project');fs.mkdirSync(repo);
 const cfg=path.join(home,'.gitconfig');fs.writeFileSync(cfg,'[test]\n\tkeep = yes\n');
 const proj=(await call(routeProjects,'/api/projects',{mode:'dir',path:repo,name:'demo'})).project;
 assert.equal(fs.readFileSync(cfg,'utf8'),'[test]\n\tkeep = yes\n');
 const git=(args,dir=repo,extra={})=>execFileSync('git',args,{cwd:dir,env:{...runenv,...extra},encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
 const gitView=(act,query='')=>call(routeGit,`/api/git/${act}?dir=${encodeURIComponent(repo)}${query}`);
 const gitOp=(act,body={},code=200)=>call(routeGit,'/api/git/'+act,{dir:repo,...body},'POST',code);
 assert.ok((await gitOp('init')).ok);
 const trusted={...gitIncludeEnv(),GIT_TEST_ASSUME_DIFFERENT_OWNER:'1'};
 assert.equal(git(['rev-parse','--show-toplevel'],repo,trusted),repo);
 assert.equal(git(['config','--get-all','safe.directory'],repo,trusted),repo);
 const unrelated=path.join(ws,'unrelated');fs.mkdirSync(unrelated);git(['init','-q'],unrelated);
 assert.notEqual(spawnSync('git',['status'],{cwd:unrelated,env:{...runenv,...trusted}}).status,0);
 assert.equal(fs.readFileSync(projectGitFile,'utf8').includes('directory = "*"'),false);
 const target=path.join(repo,'a [1].txt'),url='/api/file/';const enc=encodeURIComponent;
 const r=await call(routeFiles,url+'new?path='+enc(target),{});
 await call(routeFiles,url+'save?path='+enc(target)+'&mtime='+r.mtime,Buffer.from('one\n'));
 await call(routeFiles,url+'save?path='+enc(target)+'&mtime=1',Buffer.from('wrong'),'POST',409);assert.equal(fs.readFileSync(target,'utf8'),'one\n');
 const out=path.join(ws,'dest');await call(routeFiles,url+'mkdir?path='+enc(out),{});
 const transfer=(files,dir,move,status=200)=>call(routeFiles,url+'transfer',{files,dir,move},'POST',status);
 const big=path.join(repo,'larger.bin'),buf=Buffer.alloc((2<<20)+119,65);fs.writeFileSync(big,buf);
 assert.equal((await transfer([target,big],out,false)).completed,2);assert.deepEqual(fs.readFileSync(path.join(out,'larger.bin')),buf);
 await transfer([target],out,true,409);assert.ok(fs.existsSync(target));
 await transfer([target],home,false,409);fs.symlinkSync(target,path.join(repo,'alias'));await transfer([path.join(repo,'alias')],out,true,409);
 assert.equal((await transfer([big],unrelated,true)).completed,1);assert.ok(!fs.existsSync(big));
 await call(routeFiles,url+'rename?from='+enc(path.join(out,'a [1].txt'))+'&name=renamed',{});
 await call(routeFiles,url+'delete?path='+enc(path.join(out,'renamed')),{});
 assert.equal(fs.existsSync(path.join(out,'renamed')),false);
 const many=path.join(ws,'many');fs.mkdirSync(many);for(let i=0;i<1005;i++)fs.writeFileSync(path.join(many,`entry${i}`),'');
 fs.writeFileSync(path.join(many,'zzz needle'),'');const listing='/api/files?path='+enc(many);
 assert.ok((await call(routeFiles,listing)).truncated);assert.equal((await call(routeFiles,listing+'&q=needle')).entries[0].name,'zzz needle');
 console.log('PASS: four clone formats, GitHub status, exact registered trust, root, filtering beyond 1,000, conflicts and safe file transfers');
 const selected={message:'fixture',files:['a [1].txt']};assert.equal((await gitOp('commit',selected,409)).error,'no_identity');
 assert.ok((await gitOp('identity',{name:'Fixture',email:'fixture@example.invalid'})).ok);
 assert.equal((await gitView('identity')).name,'Fixture');
 fs.writeFileSync(path.join(repo,'a 1.txt'),'must not be selected');
 assert.ok((await gitOp('commit',selected)).ok);assert.equal(git(['ls-files']),'a [1].txt');
 assert.equal((await gitView('log')).commits.length,1);
 const disposable=path.join(repo,'scratch'),file=path.join(disposable,'discard me.txt');
 fs.mkdirSync(disposable);fs.writeFileSync(file,'only this file');
 await gitOp('discard',{file:disposable},400);assert.ok(fs.existsSync(file));
 assert.ok((await gitOp('discard',{file})).ok);assert.ok(!fs.existsSync(file)&&fs.statSync(disposable).isDirectory());
 console.log('PASS Git discard refuses a folder and removes just the selected untracked file');
 const branch=(await gitView('status')).branch;assert.ok(branch);
 assert.ok((await gitOp('switch',{branch:'feature',create:true})).ok);
 assert.ok((await gitView('branches')).local.some(x=>x.name==='feature'&&x.current));
 assert.ok((await gitOp('switch',{branch})).ok);
 fs.appendFileSync(target,'change\n');assert.match((await gitView('diff','&file='+enc(target))).diff,/change/);
 const remote=path.join(tmp,'remote.git');git(['init','--bare','-q',remote]);git(['remote','add','origin',remote]);
 // Seed the receiver with the starting object on another branch. The first push must create its own ref and upstream.
 git(['fetch','--no-tags',repo,'HEAD:refs/heads/seed'],remote);
 assert.equal((await gitView('status')).hasRemote,true);
 assert.ok((await gitOp('push')).ok);
 assert.equal((await gitView('status')).upstream,'origin/'+branch);
 git(['symbolic-ref','HEAD','refs/heads/'+branch],remote);
 const follow=git(['commit-tree','HEAD^{tree}','-p','HEAD','-m','local fixture commit'],remote,{GIT_AUTHOR_NAME:'Fixture',GIT_COMMITTER_NAME:'Fixture',GIT_AUTHOR_EMAIL:'author@example.invalid',GIT_COMMITTER_EMAIL:'author@example.invalid'});
 git(['update-ref','refs/heads/'+branch,follow],remote);
 assert.ok((await gitOp('fetch')).ok);assert.equal((await gitView('status')).behind,1);
 assert.ok((await gitOp('pull')).ok);assert.equal(git(['rev-parse','HEAD']),follow);
 assert.equal(git(['rev-parse','refs/heads/'+branch],remote),git(['rev-parse','HEAD']));
 await call(routeProjects,'/api/projects/'+proj.id,undefined,'DELETE');
 assert.notEqual(spawnSync('git',['status'],{cwd:repo,env:{...runenv,...trusted}}).status,0);
 assert.ok(fs.existsSync(target));syncGitProjects([]);
 console.log('PASS: Git identity, literal selection, history, branches, diff, local bare remote push/fetch/pull and removal revocation');
 // Loopback only: serve a disposable bare repo to the production clone route using Git's HTTP backend.
 const service=netHttp.createServer(async(req,res)=>{
   const u=new URL(req.url,'http://localhost');
   if(!['/remote.git/info/refs','/remote.git/git-upload-pack'].includes(u.pathname)||req.headers.authorization){res.writeHead(403);res.end();return;}
   const chunks=[];for await(const c of req)chunks.push(c);const input=Buffer.concat(chunks);
   const env={...runenv,GIT_PROJECT_ROOT:tmp,GIT_HTTP_EXPORT_ALL:'1',REMOTE_ADDR:'127.0.0.1',REQUEST_METHOD:req.method,
     PATH_INFO:u.pathname,QUERY_STRING:u.search.slice(1),CONTENT_LENGTH:String(input.length),CONTENT_TYPE:req.headers['content-type']||'',HTTP_GIT_PROTOCOL:req.headers['git-protocol']||''};
   const data=execFileSync('git',['http-backend'],{cwd:tmp,input,env});const at=data.indexOf('\r\n\r\n');
   for(const line of data.subarray(0,at).toString().split('\r\n')){const sep=line.indexOf(':');if(sep>0)res.setHeader(line.slice(0,sep),line.slice(sep+1).trim());}
   res.end(data.subarray(at+4));
 });
 await new Promise(resolve=>service.listen(0,'127.0.0.1',resolve));
 try{
   process.env.POCKET_NATIVE='fixture';
   const url=`http://127.0.0.1:${service.address().port}/remote.git`;
   const cloned=(await call(routeProjects,'/api/projects',{mode:'git',name:'clone',url})).project;
   assert.equal(git(['rev-parse','HEAD'],cloned.path),follow);assert.equal(fs.readFileSync(path.join(cloned.path,'a [1].txt'),'utf8'),'one\n');
   assert.equal((await call(routeGit,'/api/git/status?dir='+enc(cloned.path))).branch,branch);
   console.log('PASS: loopback smart HTTP clone, actual checked-out content and fast-forward over a new commit');
 }finally{delete process.env.POCKET_NATIVE;service.close();}
 const ids=['t1','t2'];let received='';
 for(const id of ids)TERMS.set(id,{id,alive:true,cols:80,rows:20,child:{stdin:new Writable({write(data,_,cb){received+=data;cb()}}),stdio:[null,null,null,new Writable({write(data,_,cb){received+=data;cb()}})]}});
 await call(routeTerminal,'/api/term/t1/in',Buffer.from('中😀'));
 await call(routeTerminal,'/api/term/t2/resize',{cols:95,rows:40});assert.equal(received,'中😀40 95\n');
 assert.equal(TERMS.get('t1').cols,80);assert.equal(TERMS.get('t2').cols,95);
 TERMS.get('t1').child.stdin.destroy();await call(routeTerminal,'/api/term/t1/in',Buffer.from('none'),'POST',409);
 TERMS.get('t2').alive=false;await call(routeTerminal,'/api/term/t2/resize',{cols:99},'POST',409);
 assert.equal(received,'中😀40 95\n');TERMS.clear();console.log('PASS: independent terminal pipes, UTF-8, resize ack and closed input rejection');
}finally{fs.rmSync(tmp,{recursive:true,force:true})}
