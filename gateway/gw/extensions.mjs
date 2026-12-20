import * as prompts from './prompts.generated.mjs';
import {hostRequest} from './native-actions.mjs';
import {identity,RUNS} from './runs.mjs';
import {SETTINGS} from './settings-store.mjs';
import {extensionAction,registerComponent,unregisterComponent,ownerChanged} from './codex-extensions.mjs';
import fs from "node:fs";
import crypto from "node:crypto";
import path from "node:path";
import { CFG, PREFIX, SID_RE,log,tz } from './config.mjs';
import { Worker } from 'node:worker_threads';
import { NEXT, readBodyBuf, readJsonObj, sendJson } from "./http.mjs";
import { COMP_DIR, compIndex, compIndexCache, compRecord } from "./components.mjs";
import { readHeadFile, readSmallFile } from "./saferead.mjs";
import { extIdOk, extOff, saveExtOff } from "./extoff.mjs";
import { modulesInfo } from "./modules.mjs";
import { writeAtomic } from "./statefile.mjs";
export function skillDirOk(dir, listed) {
  const s = typeof dir === "string" ? dir : "";
  if (!s || s.length > 200 || s === "." || s === ".." || /[/\\\0]/.test(s)) return false;
  return Array.isArray(listed) && listed.includes(s);
}

const ZIP_MSG = { tooBig: "压缩包解开后太大（超过 {n} MB），没有导入", notZip: "不是 zip 文件", badDir: "zip 目录损坏", method: "不支持的压缩方式：{name}" };
const zipFail=(code,vars)=>new Error(tz(ZIP_MSG[code],vars));
export function zipReadAsync(buf, max = 512 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    // 只把这个包的字节交过去：buf 可能是大块共用内存（Buffer 池）里的一段，拷成独立的一份再转移
    const own = new Uint8Array(buf.byteLength);
    own.set(buf);
    let w;
    try { w = new Worker(new URL("./zip-worker.mjs", import.meta.url), { execArgv: [], workerData: { buf: own, max }, transferList: [own.buffer] }); }
    catch (err) { return reject(err); }
    let done = false;
    w.once("message", (m) => {
      done = true;
      w.terminate().catch(() => {});
      if (m.files) resolve(m.files.map((f) => ({ name: f.name, data: Buffer.from(f.data.buffer, f.data.byteOffset, f.data.byteLength) })));
      else reject(m.err.code ? zipFail(m.err.code, m.err.vars) : new Error(m.err.message));
    });
    w.once("error", (err) => { if (!done) { done = true; reject(err); } });
    w.once("exit", (code) => { if (!done) { done = true; reject(new Error(tz("zip 目录损坏") + ` (worker ${code})`)); } });
  });

}
let EXT_LOCK=Promise.resolve();
// Never convert a component install into an implicit grant to launch an MCP server.
export const addMcp=registerComponent;
export const removeMcp=unregisterComponent;
const USER_SETTINGS = () => path.join(CFG.home, ".pocket", "settings.json");
function readSettingsFile(file) {
  // FIFO/设备/软链不能裸读：会同步阻塞或无限读（审查 11-05）
  const txt = readSmallFile(file, 1 << 20);
  if (txt == null) { try { fs.lstatSync(file); return { error: "unreadable or not a regular file", exists: true }; } catch { return { j: {}, exists: false }; } }
  if (!txt.trim()) return { j: {}, exists: true };
  try {
    const j = JSON.parse(txt);
    if (!j || typeof j !== "object" || Array.isArray(j)) throw new Error("not an object");
    return { j, exists: true };
  } catch (e) { return { error: e.message, badJson: true, exists: true }; }
}

export const SKILLS_DIR = path.join(CFG.home, ".pocket", "skills");
// SKILL.md 开头的 YAML：只取顶层的单个键；支持 description: > / | 这类多行块
function fmField(md, k) {
  const fm = String(md).replace(/^\uFEFF/, "").replace(/\r\n/g, "\n").match(/^---\n([\s\S]*?)\n---/);
  if (!fm) return "";
  const lines = fm[1].split("\n"), i = lines.findIndex((l) => l.startsWith(k + ":"));
  if (i < 0) return "";
  const v = lines[i].slice(k.length + 1).trim();
  if (!/^[>|][+-]?$/.test(v)) {
    // 双引号标量按转义解开（自定义组件的说明用 JSON.stringify 写，里面的 \" 不该显示成反斜杠）；单引号里 '' 是一个 '
    if (v.length >= 2 && v[0] === '"' && v.endsWith('"')) try { return String(JSON.parse(v)).trim(); } catch {}
    if (v.length >= 2 && v[0] === "'" && v.endsWith("'")) return v.slice(1, -1).replace(/''/g, "'").trim();
    return v.replace(/^["']|["']$/g, "").trim();
  }
  const body = [];
  for (const l of lines.slice(i + 1)) { if (l.trim() && !/^\s/.test(l)) break; body.push(l.trim()); }
  return (v[0] === ">" ? body.join(" ") : body.join("\n")).replace(/\s+$/, "").trim();
}
export function skillMeta(dir) {
  try {
    const s = readHeadFile(path.join(dir, "SKILL.md"), 4000); if (s == null) return null;
    return { name: fmField(s, "name"), description: fmField(s, "description").slice(0, 300) };
  } catch { return null; }
}
function listEditableSkillDirs() {
  let ents = [];
  try {
    ents = fs.readdirSync(SKILLS_DIR, { withFileTypes: true });
  } catch {
    /* ~/.pocket/skills 不存在或不可读时返回空列表 */
    return [];
  }
  return ents.filter((d) => d.isDirectory() || d.isSymbolicLink()).map((d) => d.name);
}
function listSkillsFromDir(baseDir, source, seen) {
  let ents = [];
  try {
    ents = fs.readdirSync(baseDir, { withFileTypes: true });
  } catch {
    /* 外部技能目录不存在或不可读时跳过 */
    return [];
  }
  const items = [];
  for (const d of ents) {
    if (d.name.startsWith(".") || seen.has(d.name)) continue;
    if (!d.isDirectory()) {
      if (!d.isSymbolicLink()) continue;
      try {
        if (!fs.statSync(path.join(baseDir, d.name)).isDirectory()) continue;
      } catch {
        /* 忽略失效符号链接 */
        continue;
      }
    }
    seen.add(d.name);
    const m = skillMeta(path.join(baseDir, d.name));
    items.push({
      dir: d.name,
      name: m?.name || d.name,
      description: m?.description || "",
      descEn: "",
      component: "",
      official: false,
      ...(m ? {} : { orphan: true }),
      source,
      readonly: true,
      mode: "on",
    });
  }
  return items;
}
export function listSkills() {
  let ents = [];
  try {
    ents = fs.readdirSync(SKILLS_DIR, { withFileTypes: true });
  } catch {
    /* ~/.pocket/skills 不存在或不可读时继续扫描外部技能目录 */
  }
  // 哪些是组件带来的：组件的安装记录里有 skill 名（分类索引条分「组件自带 / 自己装的」）
  const fromComp = new Map(), ov = skillOverrides(), disabled=new Set(extOff().comp);
  try {
    for (const f of fs.readdirSync(COMP_DIR)) {
      if (f.endsWith(".json")) { const r = compRecord(f.slice(0, -5)); if (r && r.skill) fromComp.set(r.skill, f.slice(0, -5)); }
    }
  } catch {
    /* 组件目录不可读时忽略 */
  }
  const seen = new Set();
  const items = [];
  for (const d of ents) {
    if (!d.isDirectory() || d.isSymbolicLink()) continue;
    seen.add(d.name);
    const m = skillMeta(path.join(SKILLS_DIR, d.name));
    // 组件技能的 SKILL.md 是中文写的（给模型看的触发说明）：非中文界面显示组件索引里的英文简介
    const cid = fromComp.get(d.name) || "", ce = cid && compIndexCache.data && compIndexCache.data.components[cid];
    // 没有 SKILL.md 的目录也列出来（orphan）：官方目录里同名安装会提示「已有同名技能」，这里不列就删不掉，
    // 用户在「显示未安装 / 安装说同名」之间打转（195-J.10）
    const mode = disabled.has(cid) ? "off" : SKILL_MODES.includes(ov[d.name]) ? ov[d.name] : "on";
    if (!m) items.push({ dir: d.name, name: d.name, description: "", descEn: "", component: cid, official: false, orphan: true, source: "codex", readonly: false, mode });
    else items.push({ dir: d.name, name: m.name || d.name, description: m.description, descEn: (ce && ce.desc && ce.desc.en) || "", component: cid, official: false, source: "codex", readonly: false, mode });
  }
  return items;
}
const SKILL_MODES = ["on", "name-only", "user-invocable-only", "off"];
export function skillOverrides() {
  const r = readSettingsFile(USER_SETTINGS());
  const o = r.j && r.j.skillOverrides;
  return o && typeof o === "object" && !Array.isArray(o) ? o : {};
}
/** 改用户级 settings.json 里的一个键（和存钩子同一把锁、同一套写法：先留 .bak，换名写入，userconf 只认这一个键）。
 *  edit(j) 就地改整份设置；返回 false 表示不用写 */
function writeUserSetting(key, edit) {
  const job = EXT_LOCK.then(() => {
    const file = USER_SETTINGS(), r = readSettingsFile(file);
    if (r.error) throw new Error(r.badJson ? tz("~/.pocket/settings.json 不是合法的 JSON，先修好它") : r.error);
    const j = r.j;
    if (edit(j) === false) return { ok: true, changed: false };
    fs.mkdirSync(path.dirname(file), { recursive: true });
    if (r.exists) { try { writeAtomic(file + ".bak", fs.readFileSync(file)); } catch {} }
    if (!writeAtomic(file, JSON.stringify(j, null, 2) + "\n")) throw new Error(tz("写入 ~/.pocket/settings.json 失败"));
    return { ok: true, changed: true };
  });
  EXT_LOCK = job.catch(() => {});
  return job;
}
function writeSkillOverrides(edit) {
  return writeUserSetting("skillOverrides", (j) => {
    const cur = j.skillOverrides && typeof j.skillOverrides === "object" && !Array.isArray(j.skillOverrides) ? { ...j.skillOverrides } : {};
    edit(cur);
    if (Object.keys(cur).length) j.skillOverrides = cur; else delete j.skillOverrides;
  });
}
async function setSkillMode(dir, mode) {
  if (!skillDirOk(dir, listEditableSkillDirs())) return { ok: false, message: "bad name" };
  const allowed = SKILL_MODES;
  if (!allowed.includes(mode)) return { ok: false, message: "bad mode" };
  await writeSkillOverrides((o) => { if (mode === "on") delete o[dir]; else o[dir] = mode; });
  log(`技能 ${dir} → ${mode}`);
  return { ok: true };
}
async function setOff(kind, id, on) {
  if (!extIdOk(id)) return { ok: false, message: "bad id" };
  let skill = "";
  if (kind === "comp") {
    const rec = compRecord(id);
    if (!rec) return { ok: false, message: tz("没装这个组件") };
    skill = typeof rec.skill === "string" && extIdOk(rec.skill) ? rec.skill : "";
  } else if (kind === "mod") {
    const mj = modulesInfo();
    const m = mj && (mj.modules || []).find((x) => x && x.id === id);
    if (!m || m.required || m.kind === "shared") return { ok: false, message: tz("这个模块不能停用") };
  } else return { ok: false, message: "bad kind" };
  const off = extOff(), prevKind = [...off[kind]], set = new Set(off[kind]);
  if (on) set.delete(id); else set.add(id);
  off[kind] = [...set];
  if (!saveExtOff(off)) return { ok: false, message: tz("停用名单写不进去") };
  if (skill && fs.existsSync(path.join(SKILLS_DIR, skill))) {
    try {
      await writeSkillOverrides((o) => { if (on) { if (o[skill] === "off") delete o[skill]; } else o[skill] = "off"; });
    } catch (e) {
      off[kind] = prevKind;
      saveExtOff(off);
      return { ok: false, message: e.message || tz("技能开关没写进去") };
    }
  }
  if(kind==="comp")ownerChanged(id);
  log(`${kind === "comp" ? "组件" : "模块"} ${id} ${on ? "已启用" : "已停用"}`);
  return { ok: true };
}

function deleteSkill(dir) {
  // 只认 ~/.pocket/skills 可编辑目录里真有的目录名（中文 / 空格名字的技能也能删；195-J.5）；外部只读技能拒绝删除
  if (!skillDirOk(dir, listEditableSkillDirs())) return { ok: false, message: "bad name" };
  const p = path.join(SKILLS_DIR, dir);
  let st; try { st = fs.lstatSync(p); } catch { return { ok: false, message: "not found" }; }
  // 没有 SKILL.md 的目录（导入到一半失败留下的）也要能删：列表里现在会把它列出来并说明（195-J.10）。
  // 只删 skills 目录下这一级的目录 / 软链本身，不跟链接
  if (!st.isDirectory() && !st.isSymbolicLink()) return { ok: false, message: "not found" };
  fs.rmSync(p, { recursive: true, force: true });
  return { ok: true };
}

/** 从 zip 装技能：包里找 SKILL.md，它所在的目录就是技能根（兼容「包一层文件夹」和「直接打包」两种） */
function skillDirName(text, fallback) {
  const fm = /^\uFEFF?---\r?\n([\s\S]*?)\r?\n---/.exec(text);
  const nm = fm && (/^name:\s*(.+?)\s*$/m.exec(fm[1]) || [])[1];
  const raw=fmField(text,'name')||nm||fallback||'skill';
  const dir=String(raw).trim().replace(/^["']|["']$/g,"").replace(/[^A-Za-z0-9._-]/g,"-").replace(/^-+|-+$/g,"").slice(0,64);
  return dir||'skill-'+crypto.createHash('sha256').update(raw).digest('hex').slice(0,12);
}
/** 压缩包目录尾记录（EOCD）里写的条目总数；不是 zip / 找不到目录尾返回 -1。
 *  目录尾只可能在最后 22+65535 字节里，扫法和 zipcore.mjs 的 zipReadCore 相同 */
function zipEntryCount(buf) {
  const floor = Math.max(0, buf.length - 22 - 65535);
  for (let e = buf.length - 22; e >= floor; e--) if (buf.readUInt32LE(e) === 0x06054b50) return buf.readUInt16LE(e + 10);
  return -1;
}
const SKILL_ZIP_MAX_ENTRIES = 4096;   // 技能包正常几十个文件；到几千个多半是整包，解压前就拒（196-供应链.5）
/** 导入技能：zip（含 .skill）里每个 SKILL.md 各算一个技能，一次全装；也接受单独一个 SKILL.md。
 *  同名已存在的跳过并说明，不覆盖。解出的文件逐条异步写，长包不整段卡住事件循环 */
async function importSkill(buf) {
  const isZip = buf.length >= 4 && buf.readUInt32LE(0) === 0x04034b50;
  if (!isZip) {
    const text = buf.toString("utf8");
    if (!/^\uFEFF?---\r?\n[\s\S]*?\r?\n---/.test(text)) throw new Error(tz("不是 zip，也不是带 name 的 SKILL.md"));
    const dir = skillDirName(text, "");
    if (!dir || !SID_RE.test(dir)) throw new Error(tz("技能名不合法"));
    const dst = path.join(SKILLS_DIR, dir);
    if (fs.existsSync(dst)) throw new Error(tz("已有同名技能「{name}」，先删掉旧的", { name: dir }));
    const tmp = path.join(path.dirname(SKILLS_DIR), ".ccapp-skill-import-" + crypto.randomBytes(4).toString("hex"));
    try {
      fs.mkdirSync(tmp, { recursive: true });
      fs.writeFileSync(path.join(tmp, "SKILL.md"), buf);
      fs.mkdirSync(SKILLS_DIR, { recursive: true });
      fs.renameSync(tmp, dst);
    } catch (e) {
      try { fs.rmSync(tmp, { recursive: true, force: true }); } catch {}
      throw e;
    }
    return { ok: true, dir, dirs: [dir], skipped: [] };
  }
  // 先按目录尾记录核对条目数再解压：几万个小条目的包光解出来就能占满内存/时间，别等解开才后悔
  const nEntries = zipEntryCount(buf);
  if (nEntries > SKILL_ZIP_MAX_ENTRIES)
    throw new Error(tz("压缩包里的文件太多（{n} 个，最多 {max} 个），没有导入", { n: nEntries, max: SKILL_ZIP_MAX_ENTRIES }));
  const files = (await zipReadAsync(buf, 200 * 1024 * 1024)).filter((f) => !/(^|\/)(__MACOSX|\.git)\//.test(f.name) && !/(^|\/)\._/.test(f.name));
  // 浅的先占：一个技能目录里面再出现的 SKILL.md（示例、模板）归它自己，不另算
  const mds = files.filter((f) => /(^|\/)skill\.md$/i.test(f.name)).sort((a, b) => a.name.split("/").length - b.name.split("/").length);
  if (!mds.length) throw new Error(tz("压缩包里没有 SKILL.md"));
  const roots = [];
  for (const md of mds) {
    const root = md.name.slice(0, md.name.length - "SKILL.md".length);
    if (roots.some((r) => root.startsWith(r.root))) continue;
    roots.push({ root, md });
  }
  const dirs = [], skipped = [];
  for (const { root, md } of roots) {
    const dir = skillDirName(md.data.toString("utf8"), root.replace(/\/$/, "").split("/").pop());
    if (!dir || !SID_RE.test(dir)) { skipped.push({ name: root || md.name, why: tz("技能名不合法") }); continue; }
    const dst = path.join(SKILLS_DIR, dir);
    if (fs.existsSync(dst) && !fs.existsSync(path.join(dst, "SKILL.md"))) { skipped.push({ name: dir, why: tz("已有同名目录，但里面没有 SKILL.md（多半是以前导入到一半失败留下的）。到文件里删掉 ~/.pocket/skills/{d} 再导入", { d: dir }) }); continue; }
    if (fs.existsSync(dst) || dirs.includes(dir)) { skipped.push({ name: dir, why: tz("已有同名技能") }); continue; }
    // 先写进临时目录，整个写完再改名过去：写到一半失败（满盘）不留下没有 SKILL.md 的半截目录占着名字（#151-2）。
    // 临时目录在 .pocket 下、不在用户配置的监控范围里，和技能目录同一个文件系统，改名是原子的
    const tmp = path.join(path.dirname(SKILLS_DIR), ".ccapp-skill-import-" + crypto.randomBytes(4).toString("hex"));
    try {
      for (const f of files) {
        if (!f.name.startsWith(root)) continue;
        let rel = f.name.slice(root.length);
        if (f === md) rel = "SKILL.md";       // 统一成 Claude 认的大写文件名
        if (!rel || rel.split("/").some((x) => !x || x === "." || x === "..")) continue;
        if (rel === ".cc-source.json") continue;   // 来源记录只由官方目录安装时写：导入的包自带一份就能冒充「官方」（11-03 审查 I-13）
        const out = path.join(tmp, rel);
        await fs.promises.mkdir(path.dirname(out), { recursive: true });
        await fs.promises.writeFile(out, f.data);
      }
      fs.mkdirSync(SKILLS_DIR, { recursive: true });
      fs.renameSync(tmp, dst);
    } catch (e) {
      try { fs.rmSync(tmp, { recursive: true, force: true }); } catch {}
      throw e;
    }
    dirs.push(dir);
  }
  if (!dirs.length) throw new Error(skipped.map((x) => `${x.name}：${x.why}`).join("；"));
  return { ok: true, dir: dirs.join("、"), dirs, skipped };
}
// ── 路由：/api/ext/ ──
export async function routeExtensions(req, res, u, p) {
  // ── 扩展：插件 / 市场 / MCP / 技能 ──
  if (p.startsWith("/api/ext/")) {
    let body = {};
    if (req.method === "POST" && p !== "/api/ext/skills/import") {
      body = await readJsonObj(req, res);
      if (!body) return;
    }
    try {

      if(p==='/api/ext/codex'){
        if(!identity.scope||!identity.loggedIn)throw Error('请先连接提供商');
        const op=req.method==='GET'?'list':String(body?.action||'');
        if(!['list','bundled','apps','image_generation','system'].includes(op))throw Error('未知的官方能力');
        if(op!=='list'&&(RUNS.size||SETTINGS.safeMode||typeof body?.enabled!=='boolean'))throw Error('请在任务结束并关闭安全模式后更改');
        const scope=identity.scope;
        const result=await hostRequest('codexCatalog',{scope,operation:op,enabled:body?.enabled===true,name:String(body?.name||'').slice(0,140)});
        if(scope!==identity.scope)throw Error('接口已切换，请刷新');
        return sendJson(res,200,result);
      }
      if(/^\/api\/ext\/(mcp|plugins)(\/|$)/.test(p))return sendJson(res,200,await extensionAction(req,u,p,body));
      if (req.method === "POST" && p === "/api/ext/skills/mode") return sendJson(res, 200, await setSkillMode(String(body.dir || ""), String(body.mode || "")));
      if (req.method === "GET" && p === "/api/ext/off") { const o = extOff(); return sendJson(res, 200, { comp: o.comp, mod: o.mod }); }
      if (req.method === "POST" && p === "/api/ext/off") return sendJson(res, 200, await setOff(String(body.kind || ""), String(body.id || ""), !!body.on));
      if (req.method === "GET" && p === "/api/ext/skills") {
        if (PREFIX) await compIndex(false).catch(() => {});   // 组件技能的英文简介来自索引（有缓存，一般不联网）
        const items=listSkills().map(x=>({...x,source:discoveryLabel(x)}));
        return sendJson(res, 200, { items, dir: SKILLS_DIR, sealed: false });
      }
      if (req.method === "POST" && p === "/api/ext/skills/delete") return sendJson(res, 200, deleteSkill(String(body.dir || "")));
      if (req.method === "POST" && p === "/api/ext/skills/import") return sendJson(res, 200, await importSkill(await readBodyBuf(req, 64 * 1024 * 1024)));
    } catch (e) { return sendJson(res, 200, { ok: false, message: e.message }); }
    return sendJson(res, 404, { error: "not found" });
  }
  return NEXT;
}

// A package is only registered as an individual, non-linked skill root. Never scan a user-supplied path.
let discovered=new Map();
export function clearSkillDiscovery(){discovered.clear();}
export function noteSkillDiscovery(roots,found){
  const enabled=new Set(Array.isArray(found)?found:[]);discovered.clear();
  for(const {dir,stamp} of roots||[])discovered.set(dir,{stamp,enabled:enabled.has(dir),scope:identity.scope});
}
function discoveryLabel(x){
  if(x.orphan)return '无效';
  if(!x.description||!nativeMetadata(x))return '仅兼容手动调用';
  const state=discovered.get(x.dir);
  if(!state||state.scope!==identity.scope||x.mode==='off')return 'codex';
  try{if(state.stamp===skillStamp(x.dir))return state.enabled?'上次已发现':'上次未发现';}catch{}
  return 'codex';
}
function nativeMetadata(x){
  const meta=skillMeta(path.join(SKILLS_DIR,x.dir));
  return !!meta?.name&&!!meta?.description;
}
function skillStamp(dir){
  const root=path.join(SKILLS_DIR,dir),doc=path.join(root,'SKILL.md');
  const expected=path.join(fs.realpathSync(CFG.home),'.pocket','skills',dir);
  if(fs.realpathSync(root)!==expected||!fs.lstatSync(root).isDirectory())throw Error('技能目录不是受管目录');
  const stat=fs.lstatSync(doc);
  if(!stat.isFile()||stat.nlink!==1||stat.size>1024*1024)throw Error('技能文件无效或超过 1 MiB');
  const content=readSmallFile(doc,1024*1024,null);if(!content)throw Error('技能文件不可读');
  return crypto.createHash('sha256').update(content).digest('hex');
}
export function parseSkill(text,items=listSkills()){
  const m=/^\/skill\s+(?:"([^"\r\n]+)"|([^\s"]+))(?:\s+([\s\S]*))?$/.exec(text);
  const named=/^\$([\w.-]+)(?:\s+([\s\S]*))?$/.exec(text);
  if(!m&&!named){if(/^\/skill(?:\s|$)/.test(text))throw Error('请指定技能，含空格时用双引号包围');return null;}
  const key=m?m[1]||m[2]:named[1],request=(m?m[3]:named[2])||'';
  const system=key.startsWith('system:');
  const exact=items.find(x=>x.dir===key);
  const matches=system?[]:exact?[exact]:items.filter(x=>x.name===key);
  if(matches.length>1)throw Error('有同名技能，请指定目录名');
  if(!matches.length){
    if(named)return null; // Keep unrelated shell variables and official $mentions intact.
    const name=system?key.slice(7):key;
    if(!/^[A-Za-z0-9_.-]{1,120}$/.test(name))throw Error('未找到此技能');
    return {system:name,request};
  }
  const x=matches[0];if(x.orphan||x.mode==='off')throw Error('技能已停用或缺少 SKILL.md');
  if(!skillDirOk(x.dir,listEditableSkillDirs()))throw Error('无效的技能目录');
  return {dir:x.dir,name:x.name,request,stamp:skillStamp(x.dir),mode:x.mode,legacy:!nativeMetadata(x)};
}
export function expandSkill(text){
  const picked=parseSkill(text);if(!picked)return null;
  if(!picked.legacy)return picked.request||'$'+(picked.name||picked.system);
  const body=readSmallFile(path.join(SKILLS_DIR,picked.dir,'SKILL.md'),36000);
  if(!body)throw Error('旧技能文档不可读或过大，请补充 name 和 description');
  return prompts.extensionsSkillInjection(picked.request,picked.dir,body);
}
export function skillPlan(text,intake){
  const prefs=readSettingsFile(USER_SETTINGS());
  if(prefs.error||prefs.j?.skillOverrides!=null&&(!prefs.j.skillOverrides||typeof prefs.j.skillOverrides!=='object'||Array.isArray(prefs.j.skillOverrides)))throw Error('技能配置不可读，请检查 .pocket/settings.json');
  const items=listSkills(),roots=[],names=[];let skipped=0;
  const selected=intake?parseSkill(text,items):null;
  if(intake&&JSON.stringify(selected)!==JSON.stringify(intake))throw Error('技能配置或文件已变化，请重新发送');
  for(const x of items){
    if(x.orphan||x.mode==='off')continue;
    if(!skillDirOk(x.dir,[x.dir])||/[\x00-\x1f]/.test(x.dir)){skipped++;continue;}
    if(x.mode==='name-only'&&selected?.dir!==x.dir&&/^[\p{L}\p{N}._ -]{1,120}$/u.test(x.name))names.push(x.name);
    if(x.mode!=='on'&&selected?.dir!==x.dir)continue;
    try{
      if(!nativeMetadata(x))continue;
      const stamp=skillStamp(x.dir);if(selected?.dir===x.dir&&stamp!==selected.stamp)throw Error();
      roots.push({dir:x.dir,stamp});
    }catch{if(selected?.dir===x.dir)throw Error('所选技能不可用');skipped++;}
  }
  if(roots.length>128||names.length>128)throw Error('启用的技能过多，请减少至 128 个以内');
  roots.sort((a,b)=>a.dir.localeCompare(b.dir));
  const legacy=selected?.legacy?expandSkill(text):'';
  if(legacy&&Buffer.byteLength(legacy)>60000)throw Error('旧技能文档过大，请补充 name 和 description');
  return {roots,skipped,selected:selected?.legacy?null:selected,legacy,names:names.length?JSON.stringify(names):''};
}
