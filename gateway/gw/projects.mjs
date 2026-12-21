import {busy} from './queue.mjs';
import {SETTINGS} from './settings-store.mjs';
import {defaults,projectView,apiId} from './model-providers.mjs';
import {mcpNames} from './codex-extensions.mjs';
import {spawn} from 'node:child_process';
import {termEnv,devkitProgram} from './terminal.mjs';
import {syncGitProjects,parseCloneTarget,cloneOptions,gitProblem} from './git-projects.mjs';
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, PATHS, log, tz } from "./config.mjs";
import { dec, fileKind, NEXT, readJsonObj, sendJson } from "./http.mjs";
import { pathBlocked, writeNoFollow } from "./files.mjs";
import { holdsPrivate, isProtectedRoot } from "./pathguard.mjs";
import { loadState, saveState } from "./statefile.mjs";
import {modes,revoke} from './document-modes.mjs';
import { listSessions,identity } from './runs.mjs';
const FILE = path.join(CFG.home, "ccapp-projects.json");
// 项目颜色：和界面强调色同一套饱和度，按顺序分配（用户可改）
export const PROJ_COLORS = ["#c96442", "#2f6aa8", "#3d7a2a", "#8a5cb8", "#b08a2e", "#2f8a8a", "#b0506e", "#6b7280"];
const SAME = ["", "follow"];   // 「跟随全局」存成空串

// 读坏了（语法错、不是数组）原文件留底成 .bad-*，别让下一次保存把整张表覆盖掉（gw/statefile.mjs）
export let PROJECTS = loadState(FILE, { shape: (j) => (Array.isArray(j) ? j.filter((p) => p && typeof p.id === "string" && typeof p.path === "string") : undefined), fallback: () => [] }).data;
/** 落盘成功 true；失败 false —— 调用方要如实回报，别说「已保存」（0.6.9 审计 195-N.1） */
function save() {
  const ok = saveState(FILE, PROJECTS, { mode: 0o600 });
  if(ok)syncGitProjects(PROJECTS);
  return ok;
}
const SAVE_FAIL = () => ({ ok: false, error: "save_failed", message: tz("项目清单没保存上（存储满了或不可写），重启后这次改动会丢") });

const real = (d) => { try { return fs.realpathSync(d); } catch { return path.resolve(String(d || "")); } };
const isDir = (d) => { try { return fs.statSync(d).isDirectory(); } catch { return false; } };
export const projectById = (id) => projectView(PROJECTS.find((p) => p.id === id),identity.provider);
/** 目录属于哪个项目：等于项目目录或在它下面（取最深的那个） */
export function projectOfDir(dir) {
  if (!dir) return null;
  // Stored paths were canonical when registered. Never follow a replacement link
  // to silently transfer a project's identity, defaults or permissions.
  const d = path.resolve(dir);
  let best = null;
  for (const p of PROJECTS) {
    if ((d === p.path || d.startsWith(p.path + "/")) && (!best || p.path.length > best.path.length)) best=p;
  }
  return projectView(best,identity.provider);
}
function slugName(name) {
  const s = String(name).trim().toLowerCase().replace(/[^a-z0-9一-龥._-]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40);
  return !s || /^\.+$/.test(s) ? "project" : s;
}
function newId() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }

/** 列表：带每个项目的对话数、最后活动时间、记忆条数 */
function members(id){return listSessions(Infinity).filter(s=>projectOfDir(s.cwd)?.id===id);}
function listProjects() {
  const counts=new Map();
  for(const s of listSessions(Infinity)){
    const id=projectOfDir(s.cwd)?.id;if(!id)continue;
    const entry=counts.get(id)||{sessions:0,lastAt:0};
    entry.sessions++;entry.lastAt=Math.max(entry.lastAt,s.mtime||0);counts.set(id,entry);
  }
  return PROJECTS.map(p=>{
    const exists=isDir(p.path)&&real(p.path)===p.path&&!pathBlocked(p.path);
    return {...projectView(p,identity.provider),exists,sessions:counts.get(p.id)?.sessions||0,
      lastAt:Math.max(p.created||0,counts.get(p.id)?.lastAt||0),memory:exists?memoryEntries(p).length:0};
  });
}
const MEM_MAX_FILES = 200;
const MEM_MAX_BYTES = 1 << 20;   // 单条记忆查看上限 1 MB
// Project-local Markdown notes; never read account-level Codex memories.
const MEM_NAME_RE = /^[^.\/\\\x00-\x1f\x7f][^\/\\\x00-\x1f\x7f]*\.md$/;
function safeMemoryDir(p){
  try {
    const root=fs.realpathSync(p.path),dir=path.join(root,'memory');
    if(pathBlocked(root)||pathBlocked(dir)||!fs.lstatSync(dir).isDirectory()||fs.realpathSync(dir)!==dir)return null;
    return dir;
  }catch{return null;}
}
function memoryEntries(p) {
  const dir = safeMemoryDir(p);
  if (!dir) return [];
  let names;
  try { names = fs.readdirSync(dir); } catch { return []; }
  const out = [];
  for (const file of names) {
    if (!MEM_NAME_RE.test(file) || file.length > 255 || file === ".md") continue;
    let st;
    try { st = fs.lstatSync(path.join(dir, file)); } catch { continue; }
    if (!st.isFile() || st.nlink!==1) continue;
    out.push({ file, name: file.slice(0, -3), isIndex: file === "MEMORY.md", size: st.size, mtime: st.mtimeMs });
  }
  out.sort((a, b) => (b.isIndex - a.isIndex) || (b.mtime - a.mtime) || a.file.localeCompare(b.file));
  return out.slice(0, MEM_MAX_FILES).map((x) => ({ ...x, mtime: Math.floor(x.mtime) }));
}

/** 纯只读读取单条记忆文件：单层 .md 文件名 + lstat + O_NOFOLLOW|O_NONBLOCK + fstat/fd 路径复核 + 限长读取 */
function readMemoryFile(p, fileParam) {
  const file = String(fileParam || "");
  if (!file || file.length > 255 || file === ".md" || file === "." || file === ".." || path.basename(file) !== file || !MEM_NAME_RE.test(file)) {
    return { status: 400, body: { error: "bad_name", message: tz("记忆文件名不合法") } };
  }
  const dir = safeMemoryDir(p);
  if (!dir) return { status: 404, body: { error: "not_found", message: tz("记忆不存在") } };
  const full = path.join(dir, file);
  if (path.dirname(full) !== dir) return { status: 400, body: { error: "bad_name", message: tz("记忆文件名不合法") } };
  let lst;
  try { lst = fs.lstatSync(full); }
  catch (e) {
    if (e.code === "ENOENT") return { status: 404, body: { error: "not_found", message: tz("记忆不存在") } };
    return { status: 500, body: { error: e.code || "io_error", message: e.code || e.message } };
  }
  if (lst.isSymbolicLink() || !lst.isFile()) {
    return { status: 403, body: { error: "forbidden", message: tz("只允许查看普通记忆文件") } };
  }
  if (lst.size > MEM_MAX_BYTES) {
    return { status: 413, body: { error: "too_large", message: tz("记忆文件太大了（超过 1 MB）") } };
  }
  const c = fs.constants;
  let fd = null;
  try {
    fd = fs.openSync(full, c.O_RDONLY | (c.O_NOFOLLOW || 0) | (c.O_NONBLOCK || 0));
    const fst = fs.fstatSync(fd);
    if (!fst.isFile() || fst.nlink!==1 || fst.dev !== lst.dev || fst.ino !== lst.ino) {
      return { status: 403, body: { error: "forbidden", message: tz("只允许查看普通记忆文件") } };
    }
    if (fst.size > MEM_MAX_BYTES) {
      return { status: 413, body: { error: "too_large", message: tz("记忆文件太大了（超过 1 MB）") } };
    }
    let openedReal = null;
    try { openedReal = fs.readlinkSync("/proc/self/fd/" + fd); } catch {}
    if (openedReal && openedReal !== full) {
      return { status: 403, body: { error: "forbidden", message: tz("只允许查看普通记忆文件") } };
    }
    const chunks = [];
    let total = 0;
    const buf = Buffer.allocUnsafe(Math.min(Math.max(fst.size, 4096), 65536));
    while (true) {
      const n = fs.readSync(fd, buf, 0, buf.length, null);
      if (n <= 0) break;
      total += n;
      if (total > MEM_MAX_BYTES) {
        return { status: 413, body: { error: "too_large", message: tz("记忆文件太大了（超过 1 MB）") } };
      }
      chunks.push(Buffer.from(buf.subarray(0, n)));
    }
    return {
      status: 200,
      body: {
        file,
        name: file.slice(0, -3),
        isIndex: file === "MEMORY.md",
        size: total,
        mtime: Math.floor(fst.mtimeMs),
        text: Buffer.concat(chunks, total).toString("utf8"),
      },
    };
  } catch (e) {
    if (e.code === "ENOENT") return { status: 404, body: { error: "not_found", message: tz("记忆不存在") } };
    if (e.code === "ELOOP") return { status: 403, body: { error: "forbidden", message: tz("只允许查看普通记忆文件") } };
    return { status: 500, body: { error: e.code || "io_error", message: e.code || e.message } };
  } finally {
    if (fd != null) try { fs.closeSync(fd); } catch {}
  }
}
/** 顶层文件（目录在前），给项目页「文件」一栏 */
function topFiles(p, max = 40) {
  let ents = [];
  try { ents = fs.readdirSync(p.path, { withFileTypes: true }); } catch { return []; }
  return ents.filter((e) => e.name !== ".git")
    .sort((a, b) => (b.isDirectory() - a.isDirectory()) || a.name.localeCompare(b.name))
    // 带上大小和类型：查看器按它们决定怎么打开、过不过 16 MB 的上限（以前不带，上限在项目页失效，11-04 报告 三）
    .slice(0, max).map((e) => {
      const dir = e.isDirectory();
      let size = 0; if (!dir) try { size = fs.statSync(path.join(p.path, e.name)).size; } catch {}
      return { name: e.name, dir, size, kind: fileKind(e.name, dir) };
    });
}
// ── 路由：/api/projects ──
const CLONING_DIRS = new Set();
const DELETING_PROJS = new Set();
function gitClone(target, dest) {
  return new Promise((resolve,reject)=>{
    const git=devkitProgram('git');
    if(!git)return reject(Error('Git 程序不可用，请检查基础工具包'));
    if(target.type==='ssh'&&!devkitProgram('ssh'))return reject(Error('SSH 程序不可用，请检查基础工具包'));
    const {args,env}=cloneOptions(target,dest,termEnv());
    let child;
    try{child=spawn(git,args,{cwd:CFG.workspace,env,detached:true,stdio:['ignore','ignore','pipe']});}
    catch{return reject(Error('Git 无法启动，请检查基础工具包'))}
    let err='',timeout=false,failed=false;
    child.stderr.setEncoding('utf8');
    child.stderr.on('data',chunk=>{err=(err+chunk).slice(-4096)});
    const timer=setTimeout(()=>{
      timeout=true;
      if(child.pid>0)try{process.kill(-child.pid,'SIGKILL')}catch{try{child.kill('SIGKILL')}catch{}}
    },300000);
    child.on('error',()=>{failed=true});
    child.on('close',code=>{
      clearTimeout(timer);
      if(!timeout&&!failed&&code===0)return resolve();
      reject(Error(timeout?'克隆超时（5 分钟）':failed?'Git 启动失败':gitProblem(err)||'克隆失败，请检查地址、网络和仓库访问权限'));
    });
  });
}

function freeDir(name) {
  let base = path.join(CFG.workspace, slugName(name)), n = 2;
  while (fs.existsSync(base) || CLONING_DIRS.has(base)) base = path.join(CFG.workspace, slugName(name) + "-" + n++);
  return base;
}

export async function routeProjects(req, res, u, p) {
  if (!p.startsWith("/api/projects") && !/^\/api\/sessions\/[^/]+\/move$/.test(p)) return NEXT;
  if (p === "/api/projects" && req.method === "GET") {
    return sendJson(res, 200, { projects: listProjects(), colors: PROJ_COLORS, workspace: CFG.workspace });
  }

  // 新建弹窗预览实际会落到哪：重名时和下面建目录一样加 -2、-3（审查 E13）
  if (p === "/api/projects/where" && req.method === "GET") {
    return sendJson(res, 200, { path: freeDir(String(u.searchParams.get("name") || "").trim().slice(0, 60)) });
  }

  if (p === "/api/projects" && req.method === "POST") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const name = String(b.name || "").trim().slice(0, 60);
    if (!name) return sendJson(res, 400, { error: tz("项目名不能为空") });
    let dir;
    if (b.mode === "dir") {
      if(typeof b.path!=="string"||!path.isAbsolute(b.path))return sendJson(res,400,{error:"请指定工作区中的绝对路径"});
      dir = real(b.path);
      if (!isDir(dir)) return sendJson(res, 400, { error: tz("目录不存在：{d}", { d: dir }) });
      // 应用私有目录（home、运行时；工作区除外）不能登记成项目：项目页会读写里面的 AGENTS.md，会话也会在里面跑（11-03 审查 L-4，同文件面板的政策）
      // 装着私有目录的上级（应用数据目录、/data/data/<包名> 这类别名、home 的上级）也不行：按目录身份判（0.6.9 审计 P0-2）
      if (pathBlocked(dir) || holdsPrivate(dir, { workspace: false })) return sendJson(res, 403, { error: tz("这个目录在应用私有目录里，不能当项目") });
    } else {
      dir = freeDir(name);
      if (b.mode === 'git') {
        const target=parseCloneTarget(b.url);
        if(!target)return sendJson(res,400,{error:'请输入有效的 HTTPS、HTTP、git@ 或 ssh:// 仓库地址，地址中不能包含密码或令牌'});
        if(!process.env.POCKET_NATIVE)return sendJson(res,503,{error:'Git 不可用'});
        CLONING_DIRS.add(dir);
        try{await gitClone(target,dir);}catch(e){return sendJson(res,409,{error:e.message});}
        finally{CLONING_DIRS.delete(dir);}
      } else fs.mkdirSync(dir, {recursive:false});
    }
    if(pathBlocked(dir)||real(dir)!==dir)return sendJson(res,403,{error:'项目目录已改变或不在工作区'});
    if (PROJECTS.some((x) => real(x.path) === real(dir))) return sendJson(res, 409, { error: tz("这个目录已经是一个项目了") });
    const instr = String(b.instr || "").trim();
    const agentsMd = path.join(dir, "AGENTS.md");
    let agentsMdMissing = false;
    try { fs.lstatSync(agentsMd); } catch (e) { agentsMdMissing = e.code === "ENOENT"; }
    // 悬空软链 existsSync 也是 false，但写下去会跟链在项目外创建文件：只认 lstat 真不存在
    if (instr && agentsMdMissing) fs.writeFileSync(agentsMd, instr + "\n", { flag: "wx" });
    const proj = { id: newId(), name, path: real(dir), color: PROJ_COLORS[PROJECTS.length % PROJ_COLORS.length], model: "", effort: "", perm: "", created: Date.now() };
    PROJECTS.push(proj);
    if (!save()) { PROJECTS = PROJECTS.filter((x) => x !== proj); return sendJson(res, 500, SAVE_FAIL()); }
    log(`📁 新项目「${name}」 ${proj.path}`);
    // 选了已有目录、里面本来就有 AGENTS.md：填的指令没写进去，要说一声（0.6.9 审计 195-K.4）
    return sendJson(res, 200, { ok: true, project: proj, ...(instr && !agentsMdMissing ? { instrSkipped: true } : {}) });
  }

  const m = p.match(/^\/api\/projects\/([^/]+)(\/[a-z]+)?$/);
  if (!m) return NEXT;
  const proj = PROJECTS.find(p=>p.id===dec(m[1]));
  if (!proj) return sendJson(res, 404, { error: tz("项目不存在") });
  if (req.method!=="DELETE" && (real(proj.path)!==proj.path||pathBlocked(real(proj.path)))) return sendJson(res,403,{error:'路径不属于工作区'});
  const sub = m[2] || "";

  if (!sub && req.method === "GET") {
    const one = listProjects().find((x) => x.id === proj.id);
    const sessions = members(proj.id)
      .map((s) => ({ id: s.id, title: s.title, mtime: s.mtime, pinned: s.pinned }));
    return sendJson(res, 200, { project: one, sessions, files: topFiles(proj), mcp: mcpNames(),
      memory: memoryEntries(proj) });
  }
  if (!sub && req.method === "PATCH") {
    const pid=identity.provider||'codex',scope=identity.scope;
    const b = await readJsonObj(req, res);
    if (!b) return;
    if(scope!==identity.scope||!PROJECTS.includes(proj)||pid!==(identity.provider||'codex'))return sendJson(res,409,{error:'接口已变化'});
    const current=projectView(proj,pid);
    const before = { providerDefaults:proj.providerDefaults,name: proj.name, color: proj.color, provider: proj.provider, model: proj.model, effort: proj.effort, perm: proj.perm };
    if('provider' in b&&!['','follow',pid].includes(b.provider))return sendJson(res,400,{error:'请先切换到目标接口'});
    if('perm' in b&&(!['','follow',...modes].includes(b.perm)))return sendJson(res,400,{error:'权限模式无效'});
    const model='model' in b?(SAME.includes(b.model)?'':b.model):current.model;
    const entry=identity.models.find(m=>m.id===(model||defaults(identity,SETTINGS).model));
    const affected='perm' in b&&(SAME.includes(b.perm)?'':b.perm)!==proj.perm?members(proj.id):[];
    if(affected.some(s=>busy(s.id)))return sendJson(res,409,{error:'项目中仍有运行或排队的任务'});
    if('model'in b&&model&&!entry)return sendJson(res,400,{error:'此模型不可用'});
    if('effort' in b&&!SAME.includes(b.effort)&&!entry?.efforts?.includes(b.effort))return sendJson(res,400,{error:'型号不支持此思考强度'});
    if(apiId(pid)){
      const effort='effort'in b?(SAME.includes(b.effort)?'':b.effort):'model'in b?'':current.effort;
      if('model'in b||'effort'in b)proj.providerDefaults={...proj.providerDefaults,[pid]:{model,effort}};
    }else{
      if('provider'in b)proj.provider=b.provider==='codex'?'codex':'';
      if('model'in b){proj.model=model;proj.effort='';}
      if('effort'in b)proj.effort=SAME.includes(b.effort)?'':b.effort;
    }
    if ('perm'in b)proj.perm=SAME.includes(b.perm)?'':b.perm;
    if (typeof b.name === "string" && b.name.trim()) proj.name = b.name.trim().slice(0, 60);
    if (typeof b.color === "string" && /^#[0-9a-f]{6}$/i.test(b.color)) proj.color = b.color;
    if (!save()) { Object.assign(proj, before); return sendJson(res, 500, SAVE_FAIL()); }
    for(const s of affected)revoke(s.id);
    return sendJson(res, 200, { ok: true, project: projectView(proj,pid) });
  }
  if (!sub && req.method === "DELETE") {
    if (DELETING_PROJS.has(proj.id)) return sendJson(res, 409, { error: "busy" });
    DELETING_PROJS.add(proj.id);
    try {
      const withDir = u.searchParams.get("withDir") === "1";
      if (withDir) {
        return sendJson(res,403,{error:'只支持从项目列表移除，不删除目录'});
      }
      const affected=members(proj.id);
      if(affected.some(s=>busy(s.id)))return sendJson(res,409,{error:'项目中仍有运行或排队的任务'});
      const beforeList = PROJECTS;
      PROJECTS = PROJECTS.filter((x) => x.id !== proj.id);
      if (!save()) { PROJECTS = beforeList; return sendJson(res, 500, SAVE_FAIL()); }
      for(const s of affected)revoke(s.id);
      return sendJson(res, 200, { ok: true });
    } finally { DELETING_PROJS.delete(proj.id); }
  }
  // 指令 = 项目目录里的 AGENTS.md。读写都不跟软链：克隆来的仓库可以把它做成指向密钥文件 / 设置文件的软链，
  // 读出来就进了界面，保存就把那个文件盖掉（审查 v0513b 低-13）
  if (sub === "/memory") {
    if (req.method !== "GET") {
      res.setHeader("Allow", "GET");
      return sendJson(res, 405, { error: "method_not_allowed", message: tz("记忆只读，不能在这里修改") });
    }
    const fileParam = u.searchParams.get("file");
    if (fileParam === null) return sendJson(res, 200, { files: memoryEntries(proj) });
    const r = readMemoryFile(proj, fileParam);
    return sendJson(res, r.status, r.body);
  }
  if (sub === "/instr") {
    const f = path.join(proj.path, "AGENTS.md");
    const NOFOLLOW = fs.constants.O_NOFOLLOW || 0;
    let lst = null; try { lst = fs.lstatSync(f); } catch {}
    if (lst && !lst.isFile()) return sendJson(res, 409, { message: tz("这个项目的 AGENTS.md 不是普通文件（可能是软链接），不在这里读写") });
    if (req.method === "GET") {
      // 只有「文件不存在」才算空：没权限、读错了要报出来，前端据此只读，免得一保存把原文盖掉（审查 #52 E06）
      if (lst && lst.size > 4 << 20) return sendJson(res, 413, { message: tz("AGENTS.md 太大了（超过 4 MB）") });
      let fd;
      try {
        fd = fs.openSync(f, fs.constants.O_RDONLY | NOFOLLOW | (fs.constants.O_NONBLOCK || 0));
        const fst = fs.fstatSync(fd);
        if (!fst.isFile()) return sendJson(res, 409, { message: tz("这个项目的 AGENTS.md 不是普通文件（可能是软链接），不在这里读写") });
        if (fst.size > (4 << 20)) return sendJson(res, 413, { message: tz("AGENTS.md 太大了（超过 4 MB）") });
        return sendJson(res, 200, { text: fs.readFileSync(fd, "utf8"), exists: true });
      }
      catch (e) { return e.code === "ENOENT" ? sendJson(res, 200, { text: "", exists: false }) : sendJson(res, 500, { message: e.code || e.message }); }
      finally { if (fd != null) fs.closeSync(fd); }
    }
    if (req.method === "PUT") {
      const b = await readJsonObj(req, res);
      if (!b) return;
      const text = String(b.text || "");
      if (!text.trim()) {
        try { fs.rmSync(f, { force: true }); } catch (e) { return sendJson(res, 500, { message: e.code || e.message }); }
      } else {
        // 先写同目录临时文件、fsync 再换名（files.mjs 的 writeNoFollow，也不跟软链）：以前 O_TRUNC 先把原文截成 0，
        // 写到一半满盘 / 被杀就只剩空文件或半截（0.6.9 审计 P1-7）
        try { writeNoFollow(f, text.endsWith("\n") ? text : text + "\n"); }
        catch (e) { return sendJson(res, e.code === "ELOOP" ? 409 : 500, { message: e.code || e.message }); }
      }
      return sendJson(res, 200, { ok: true });
    }
  }
  return NEXT;
}
