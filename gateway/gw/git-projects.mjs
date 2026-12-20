import fs from 'node:fs';
import path from 'node:path';
import {CFG,log} from './config.mjs';
import {pathBlocked} from './files.mjs';
import {writeAtomic} from './statefile.mjs';

// Command-scope include shared by the panel, manual shells and native development tools.
// Do not parse or rewrite the user's .gitconfig, including unrelated safe.directory settings.
export const projectGitFile=path.join(CFG.runtime,'pocket-git-projects.conf');
export function gitIncludeEnv(){
  return {GIT_CONFIG_COUNT:'1',GIT_CONFIG_KEY_0:'include.path',GIT_CONFIG_VALUE_0:projectGitFile};
}
export function syncGitProjects(projects){
  if(!process.env.POCKET_NATIVE&&process.env.CCAPP_TEST!=='1')return true;
  const dirs=new Set();
  for(const {path:dir} of projects){
    if(typeof dir!=='string'||!path.isAbsolute(dir)||dir==='/'||/[\x00-\x1f\x7f*"\\]/.test(dir))continue;
    try{
      // Only an existing, registered, canonical directory. Never expand to descendants or aliases.
      if(fs.realpathSync.native(dir)!==dir||pathBlocked(dir)||!fs.statSync(dir).isDirectory())continue;
      dirs.add(dir);
    }catch{}
  }
  const content=['# Pocket CLI — managed project roots','[safe]',...[...dirs].sort().map(d=>`\tdirectory = "${d}"`),''].join('\n');
  if(writeAtomic(projectGitFile,content,{mode:0o600}))return true;
  // No stale grants on disk when a project was removed but the replacement file could not be written.
  try{fs.unlinkSync(projectGitFile)}catch(e){if(e.code!=='ENOENT')throw Error('无法撤销 Git 项目目录配置')}
  log('[git] 未能生成项目目录配置，按 Git 默认规则处理');
  return false;
}

// Only repository transports explicitly supported by the project dialog. Pass a single literal argv element.
export function parseCloneTarget(raw){
  if(typeof raw!=='string')return null;
  const url=raw.trim();
  if(!url||url.length>2048||/[\s\x00-\x1f\x7f\\?#]/.test(url)||/%(?:00|0a|0d|5c)/i.test(url))return null;
  const scp=/^git@([a-zA-Z0-9_][a-zA-Z0-9_.-]*):([^:]+)$/.exec(url);
  const parsed=/^(https?|ssh):\/\/(?:([A-Za-z0-9_][A-Za-z0-9_.-]*)@)?([A-Za-z0-9_][A-Za-z0-9_.-]*|\[[a-fA-F0-9:]+\])(?::([0-9]{1,5}))?\/(.+)$/i.exec(url);
  if(!scp&&!parsed)return null;
  const type=scp?'ssh':parsed[1].toLowerCase();
  if(!scp&&((parsed[2]&&type!=='ssh')||(parsed[4]&&(+parsed[4]<1||+parsed[4]>65535))))return null;
  const repo=(scp?scp[2]:parsed[5]).replace(/^\/+/, '');
  if(!repo||repo.startsWith('-')||/(?:^|\/)\.{1,2}(?:\/|$)/.test(repo))return null;
  if(type==='ssh'&&(!/^[\p{L}\p{N}_.+@%~/-]+$/u.test(repo)||/%(?![a-fA-F0-9]{2})/.test(repo)))return null;
  return {url:scp?url:type+url.slice(parsed[1].length),type};
}
export const SSH_BATCH='ssh -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=20';
export function cloneOptions(target,dir,env){
  const args=['-c','protocol.ext.allow=never','-c','core.fsmonitor=false','-c','core.hooksPath=/dev/null','clone','--depth','50'];
  const childEnv={...env,GIT_TERMINAL_PROMPT:'0',LC_ALL:'C.UTF-8',GIT_ALLOW_PROTOCOL:target.type};
  if(target.type==='ssh')childEnv.GIT_SSH_COMMAND=SSH_BATCH;
  if(target.type==='http'){
    // Public, unauthenticated HTTP only. Do not forward HTTPS helpers, headers or redirects.
    childEnv.GIT_CONFIG_GLOBAL='/dev/null';childEnv.GIT_CONFIG_NOSYSTEM='1';
    args.push('-c','credential.helper=','-c','http.extraHeader=','-c','http.followRedirects=false');
  }
  args.push('--',target.url,dir);
  return {args,env:childEnv};
}
export function gitProblem(stderr){
  const s=String(stderr||'');
  if(/REMOTE HOST IDENTIFICATION HAS CHANGED|host key .*changed/i.test(s))return 'SSH 主机密钥已变化，请先核对服务器指纹';
  if(/host key verification failed|No .*host key is known/i.test(s))return 'SSH 主机尚未验证，请先在终端核对主机指纹并建立连接';
  if(/publickey|no supported authentication methods/i.test(s))return 'SSH 公钥认证失败，请检查本机密钥和仓库访问权限';
  if(/cannot run ssh|cannot spawn ssh|ssh: (?:not found|inaccessible)/i.test(s))return 'SSH 程序不可用，请检查基础工具包';
  if(/Authentication failed|could not read (?:Username|Password)|terminal prompts disabled|invalid username|(?:401|403)\b/i.test(s))return '仓库认证失败，请核对账号及仓库权限。GitHub HTTPS 可在扩展中登录';
  if(/repository .*not found|repository not found|does not appear to be a git repository|\b404\b/i.test(s))return '仓库不存在或当前账号无权访问';
  if(/certificate|SSL certificate problem|TLS handshake/i.test(s))return 'TLS 校验失败，请核对服务器证书和设备时间';
  if(/Could not resolve (?:host|hostname)|Name or service not known/i.test(s))return '无法解析仓库主机名，请检查地址和网络';
  if(/timed out|connection refused|network is unreachable|connection reset/i.test(s))return '连接远端失败，请检查地址、端口和网络';
  if(/dubious ownership/i.test(s))return 'Git 无法核对目录所有权，请检查工作区中的项目登记路径';
  if(/No space left/i.test(s))return '存储空间不足';
  return '';
}
