// Calendar, frequency validation and task schema adapted from the native upstream scheduler.
import {hostRequest} from './native-actions.mjs';
import path from 'node:path';
import crypto from 'node:crypto';
import {CFG,tz} from './config.mjs';
import {isObj,loadState,saveState} from './statefile.mjs';
import {NEXT,sendJson,readJsonObj} from './http.mjs';
import {identity,RUNS} from './runs.mjs';
import {projectById} from './projects.mjs';
import {launchScheduled,interruptScheduled} from './queue.mjs';
import {onPublish,publish} from './bus.mjs';
// ── 下次什么时候跑 ──
// 真日历日期校验：拦掉 2026-99-99（NaN 永不过期）与 2099-02-31（Date 静默顺延到 03-03，Lean Sched-CE8）
const ymdParse = (s) => {
  const m = String(s || "").match(/^(\d{4})-(\d{2})-(\d{2})$/);
  if (!m) return null;
  const y = +m[1], mo = +m[2], day = +m[3];
  if (mo < 1 || mo > 12 || day < 1 || day > 31) return null;
  const d = new Date(0);
  d.setUTCFullYear(y, mo - 1, day);
  return d.getUTCFullYear() === y && d.getUTCMonth() === mo - 1 && d.getUTCDate() === day ? [y, mo, day] : null;
};
const ymdOk = (s) => ymdParse(s) !== null;
// 时/分要在范围内：以前 99:99 能过正则，setHours 会自己进位成错误时间（200-16-04）。解析数据时按默认值兜底，保存时另用 hmOk 拒绝
const hmParse = (s) => {
  const m = String(s || "").match(/^(\d{1,2}):(\d{2})$/); if (!m) return null;
  const h = +m[1], mi = +m[2];
  return h >= 0 && h <= 23 && mi >= 0 && mi <= 59 ? [h, mi] : null;
};
const hm = (s, d = "09:00") => hmParse(s) || hmParse(d) || [9, 0];
const hmOk = (s) => hmParse(s) !== null;
const at = (base, h, mi) => { const d = new Date(base); d.setHours(h, mi, 0, 0); return d; };
function cronField(spec, lo, hi) {
  const set = new Set();
  for (const part of String(spec).split(",")) {
    const slashParts = part.split("/");
    // 拒绝多余斜杠（如 */2/garbage 或 1-5/2/0，Fuzz P2）
    if (slashParts.length > 2) throw new Error(tz("cron 的步长不对：{f}", { f: String(part) }));
    const [rng, stepS] = slashParts;
    // 步长非法或溢出为 Infinity 时拒绝：*/0 保存后变成每分钟跑一次（199-16-01 + Fuzz P2）
    if (stepS !== undefined && (!/^\d+$/.test(stepS) || !Number.isFinite(+stepS) || +stepS < 1)) throw new Error(tz("cron 的步长不对：{f}", { f: String(part) }));
    if (!/^(\*|\d+)(-\d+)?$/.test(rng)) throw new Error(tz("cron 的字段值不对：{f}", { f: String(part) }));
    const step = stepS !== undefined ? +stepS : 1;
    let a = lo, b = hi;
    if (rng !== "*") {
      const m = rng.split("-");
      a = +m[0];
      b = m.length > 1 ? +m[1] : (stepS !== undefined ? hi : a);
      if (!Number.isFinite(a) || !Number.isFinite(b) || a > b || a < lo || a > hi) {
        throw new Error(tz("cron 的字段值超出了范围：{f}", { f: String(part) }));
      }
    }
    // 上界夹到 hi 再循环：「1-999999999999」这种范围原样循环会同步空转几十分钟，把网关整个卡死（审查 M1，sched.test.mjs 锁定）
    b = Math.min(hi, b);
    let added = false;
    for (let v = a; v <= b; v += step) if (v >= lo && v <= hi) { set.add(v); added = true; }
    // 单个逗号项展开为空（如 999,1 或 13,1）直接拒绝，不静默丢弃越界项（Fuzz P2）
    if (!added) throw new Error(tz("cron 的字段值超出了范围：{f}", { f: String(part) }));
  }
  // 「5-3」这种反向范围或越界值展开是空的：保存时就报错，别存下一个永远不跑的任务（审查 v0.5.3 B6）
  if (!set.size) throw new Error(tz("cron 的字段值超出了范围：{f}", { f: String(spec) }));
  return set;
}
export function parseCron(expr) {
  const f = String(expr || "").trim().split(/\s+/);
  if (f.length !== 5) throw new Error(tz("cron 要五段：分 时 日 月 周"));
  // 星期按 0..7 展开，再把 7（星期日的别名）并进 0。先替换字符串再展开会把 1-7 变成 1-0，范围就空了（issue #16）
  const dow = new Set([...cronField(f[4], 0, 7)].map((d) => (d === 7 ? 0 : d)));
  return { min: cronField(f[0], 0, 59), hour: cronField(f[1], 0, 23), dom: cronField(f[2], 1, 31), mon: cronField(f[3], 1, 12), dow, domAny: f[2] === "*", dowAny: f[4] === "*" };
}
export function nextAt(task, from = Date.now()) {
  if (!task || typeof task !== "object" || !Number.isFinite(from)) return null;
  const fq = isObj(task.freq) ? task.freq : {}, now = new Date(from);
  if (isNaN(now.getTime())) return null;
  const after = (d) => d.getTime() > from;
  if (fq.kind === "once") {
    if (!ymdOk(fq.date)) return null;
    const [h, mi] = hm(fq.time, "09:00"); const d = new Date(fq.date + "T00:00:00"); if (isNaN(d)) return null;   // 缺省与界面 freqText 的 09:00 对齐（200-16-07）
    d.setHours(h, mi, 0, 0); return after(d) ? d.getTime() : null;
  }
  if (fq.kind === "cron") {
    let c; try { c = parseCron(fq.cron); } catch { return null; }
    // 分、时按绝对毫秒往前走：本地时间的 setter 在秋季回拨的重复那一小时里会选到第一次的 02:00，
    // 算出来的「下次」反而比 from 早，下一次 tick 就当成错过了（#132）。跨天才用本地 setter，结果再核一遍晚于 from。
    // 按实际流逝分钟计数并放宽到 8 年上限（覆盖 2 月 29 日闰日、世纪非闰年 2096→2104 及闰年+夏令时回拨，Lean Sched-CE5）
    const maxMinutes = 8 * 366 * 24 * 60 + 1440;
    let d = new Date(Math.floor(from / 60000) * 60000 + 60000);
    for (let elapsed = 0; elapsed < maxMinutes; ) {
      const domOk = c.dom.has(d.getDate()), dowOk = c.dow.has(d.getDay());
      const dayOk = c.mon.has(d.getMonth() + 1) && (c.domAny && c.dowAny ? true : c.domAny ? dowOk : c.dowAny ? domOk : domOk || dowOk);
      if (!dayOk) {
        const n = new Date(d); n.setDate(n.getDate() + 1); n.setHours(0, 0, 0, 0);
        const next = n > d ? n : new Date(d.getTime() + 3600e3);
        elapsed += Math.max(1, Math.floor((next.getTime() - d.getTime()) / 60000));
        d = next;
        continue;
      }
      if (!c.hour.has(d.getHours())) {
        const step = 60 - d.getMinutes();
        d = new Date(d.getTime() + step * 60000);
        elapsed += Math.max(1, step);
        continue;
      }
      if (c.min.has(d.getMinutes()) && after(d)) return d.getTime();
      d = new Date(d.getTime() + 60000); elapsed++;
    }
    return null;
  }
  for (let k = 0; k < 400; k++) {
    const day = new Date(now); day.setDate(now.getDate() + k);
    if (fq.kind === "every") {
      const hrs = Number.isFinite(+fq.hours) && +fq.hours > 0 ? Math.min(24, +fq.hours) : 2;
      const [h0, m0] = hm(fq.from, "00:00"), [h1, m1] = hm(fq.to, "23:59"), step = Math.max(1, hrs) * 60;   // 缺省与 freqText 对齐（200-16-07）
      for (let t = h0 * 60 + m0; t <= h1 * 60 + m1; t += step) { const d = at(day, Math.floor(t / 60), t % 60); if (after(d)) return d.getTime(); }
      continue;
    }
    const [h, mi] = hm(fq.time);
    const d = at(day, h, mi);
    if (!after(d)) continue;
    if (fq.kind === "weekly") {
      if (fq.days !== undefined && fq.days !== null && !Array.isArray(fq.days)) return null;
      const wd = ((d.getDay() + 6) % 7) + 1;
      const days = Array.isArray(fq.days) ? fq.days : [1];
      if (!days.includes(wd)) continue;
    }
    if (fq.kind === "monthly") {
      const last = new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate();
      const rawDay = +fq.day;
      const want = fq.day === "last" ? last : Math.min(Number.isFinite(rawDay) && rawDay >= 1 ? Math.floor(rawDay) : 1, last);
      if (d.getDate() !== want) continue;
    }
    return d.getTime();
  }
  return null;
}
function refreshNext(t, from = Date.now()) {
  t.nextAt = t.on ? nextAt(t, Math.max(from, t.pausedUntil || 0)) : null;
}
const KINDS = ["daily", "weekly", "monthly", "every", "once", "cron"];
function clean(b, old = {}) {
  const t = { ...old };
  const s = (k, n = 200) => { if (typeof b[k] === "string") t[k] = b[k].trim().slice(0, n); };
  s("name", 60); s("prompt", 8000); s("tools", 500); s("model", 200); s("effort", 20); s("provider", 40); s("quiet", 60);
  if(b.provider && !['codex','follow'].includes(b.provider))throw new Error('仅支持 Codex');
  if(b.projectId && !projectById(b.projectId))throw new Error('原项目不存在');
  if(b.freq && !KINDS.includes(b.freq.kind))throw new Error('频率无效');
  if ("projectId" in b) t.projectId = b.projectId && projectById(b.projectId) ? b.projectId : null;
  if (b.freq && KINDS.includes(b.freq.kind)) {
    const f = b.freq, o = { ...(isObj(old.freq) ? old.freq : {}), kind: f.kind };   // F-5：部分 PATCH 未给的字段沿用 old.freq，别整体丢掉
    // 以前非法字段逐项静默丢掉：monthly 29–31 变成 1 号、weekly 空/小数永不跑、daily 99:99 归一成错时间（200-16-04）。
    // 只校验给了的字段，没给的那项仍沿用 old / 默认
    if ("time" in f) { if (!hmOk(f.time)) throw new Error(tz("时间要填 0–23 时、0–59 分")); o.time = f.time; }
    if ("days" in f) {
      if (!Array.isArray(f.days) || !f.days.length || !f.days.every((x) => Number.isInteger(+x) && +x >= 1 && +x <= 7))
        throw new Error(tz("星期要选 1–7 之间的整数值，至少一天"));
      o.days = [...new Set(f.days.map(Number))].sort((a, b2) => a - b2);
    }
    if ("day" in f) {
      if (f.day !== "last" && !(Number.isInteger(+f.day) && +f.day >= 1 && +f.day <= 31)) throw new Error(tz("每月几号要填 1–31 或「最后一天」"));
      o.day = f.day === "last" ? "last" : +f.day;
    }
    if ("hours" in f) { if (!(Number.isInteger(+f.hours) && +f.hours >= 1 && +f.hours <= 24)) throw new Error(tz("每隔几小时要填 1–24 的整数")); o.hours = +f.hours; }
    if ("from" in f) { if (!hmOk(f.from)) throw new Error(tz("开始时间要填 0–23 时、0–59 分")); o.from = f.from; }
    if ("to" in f) { if (!hmOk(f.to)) throw new Error(tz("结束时间要填 0–23 时、0–59 分")); o.to = f.to; }
    if (f.kind === "every" && o.from && o.to) {
      const [a, b] = hm(o.from), [c, d] = hm(o.to);
      // 22:00–02:00 这种跨午夜窗口在 nextAt 的每日循环里永远不命中：保存时就拒绝，别存下一个永不跑的任务
      if (a * 60 + b > c * 60 + d) throw new Error(tz("「每隔几小时」的开始时间要早于结束时间；跨午夜请拆成两个任务"));
    }
    if (f.kind === "once") {
      const date = f.date || o.date;
      if (!ymdOk(date)) throw new Error(tz("只跑一次要填一个日期"));
      o.date = date;
    } else if ("date" in f) { if (!ymdOk(f.date)) throw new Error(tz("日期格式是 YYYY-MM-DD")); o.date = f.date; }
    if (f.kind === "cron") {
      const expr = (typeof f.cron === "string" && f.cron.trim()) ? f.cron.trim() : o.cron;
      if (!expr) throw new Error(tz("cron 表达式要填五段：分 时 日 月 周"));
      parseCron(expr); o.cron = expr;
    } else if ("cron" in f && typeof f.cron === "string") { parseCron(f.cron); o.cron = f.cron.trim(); }
    t.freq = o;
  }
  const pick = (k, opts) => { if (opts.includes(b[k])) t[k] = b[k]; };
  pick("session", ["new", "same"]); pick("perm", ["ro", "proj", "custom"]); pick("busy", ["queue", "skip", "run"]);
  pick("missed", ["ask", "run", "skip"]); pick("notify", ["all", "fail", "found", "none"]);
  for (const k of ["on", "saveSession", "carryLast"]) if (typeof b[k] === "boolean") t[k] = b[k];
  if (b.cond && typeof b.cond === "object") t.cond = { wifi: !!b.cond.wifi, charging: !!b.cond.charging, battery: [0, 15, 30, 50].includes(+b.cond.battery) ? +b.cond.battery : 0 };
  if ("limitCost" in b) t.limitCost = Math.max(0, Math.min(100, +b.limitCost || 0));
  if ("limitMin" in b) t.limitMin = Math.max(1, Math.min(600, +b.limitMin || 15));
  if ("retry" in b) t.retry = Math.max(0, Math.min(3, +b.retry || 0));
  // 直接调接口也不收 0 次 / 没日期：不然 clean 后 count 成 undefined，详情显示「跑满 undefined 次」（审查 E10）
  if (b.until?.kind === "count" && !(Number.isInteger(+b.until.count) && +b.until.count >= 1)) throw new Error(tz("次数至少填 1"));
  if (b.until?.kind === "date" && !ymdOk(b.until.date)) throw new Error(tz("到期日要填一个日期"));
  if (b.until && ["ever", "date", "count"].includes(b.until.kind)) t.until = { kind: b.until.kind, date: ymdOk(b.until.date) ? b.until.date : undefined, count: +b.until.count || undefined };
  if(t.limitCost||t.cond?.wifi||t.retry||!t.saveSession||t.perm!=='ro')throw new Error('当前版本仅支持只读任务与时间限制');
  return {...t,provider:'codex',tools:'',missed:'ask',busy:t.busy==='skip'?'skip':'queue',notify:'none'};
}
const DEFAULTS = { on: true, session: "new", perm: "ro", busy: "queue", missed: "ask", notify: "all", saveSession: true, carryLast: false,
  cond: { wifi: false, charging: false, battery: 0 }, limitCost: 0, limitMin: 15, retry: 0, until: { kind: "ever" }, freq: { kind: "daily", time: "09:00" } };

function summary(t) {
  const runs = RUNLOG.filter((r) => r.taskId === t.id);
  const last = runs[runs.length - 1] || null;
  return { ...t, last: last && { st: last.st, at: last.at, msg: last.msg, sid: last.sid }, runs: runs.length };
}
let FILE='', DB=null, RUNLOG=[];
const live = new Map();
function load(){
  if(!identity.scope){FILE='';DB=null;RUNLOG=[];return false;}
  const file=path.join(CFG.home,'schedule',identity.scope+'.json');
  if(file!==FILE){
    FILE=file;
    DB=loadState(FILE,{shape:v=>isObj(v)&&Array.isArray(v.tasks)&&Array.isArray(v.log)&&Array.isArray(v.missed)?v:undefined,
      fallback:()=>({tasks:[],allowLogin:false,missed:[],sids:[],log:[]})}).data;
    RUNLOG=DB.log;
  }
  return true;
}
function save(){
  if(!FILE||!saveState(FILE,DB,{pretty:false})){FILE='';throw new Error('定时设置未保存');}
  publish({type:'sched',at:Date.now()});
}
function record(task,st,msg,at=Date.now(),extra={}){
  RUNLOG.push({taskId:task.id,at,st,msg,...extra});if(RUNLOG.length>600)RUNLOG.shift();
}
const running=id=>[...live.values()].some(r=>r.taskId===id&&r.file===FILE);
function fire(task,trial=false){
  if(!DB.allowLogin||!identity.loggedIn||running(task.id))return null;
  const run=launchScheduled(task);if(!run)return null;
  const stamp=Date.now();
  const timer=setTimeout(()=>interruptScheduled(run.id),task.limitMin*60000);timer.unref();
  live.set(run.id,{taskId:task.id,file:FILE,at:stamp,sid:run.sid,timer,trial});
  task.lastSid=run.sid;DB.sids=[...new Set([...DB.sids,run.sid])].slice(-2000);
  if(!trial) task.runsDone=(task.runsDone||0)+1;
  save();return run;
}
onPublish(ev=>{
  if(ev.type!=='run_end'||!live.has(ev.runId))return;
  const m=live.get(ev.runId);live.delete(ev.runId);clearTimeout(m.timer);
  if(m.file!==FILE||!DB)return;
  const task=DB.tasks.find(t=>t.id===m.taskId);if(!task)return;
  const failed=ev.failed||ev.aborted;
  record(task,failed?'err':'ok',failed?'任务失败或被停止':'已完成',m.at,{sid:m.sid,runId:ev.runId,dur:Date.now()-m.at,trial:m.trial});
  save();
});
let checkingBattery=false;
async function tick(){
  if(!load()||!DB.allowLogin||!identity.loggedIn)return;
  if(checkingBattery)return;
  const now=Date.now(),scope=identity.scope,db=DB;
  let battery;
  if(DB.tasks.some(t=>t.on&&t.nextAt&&t.nextAt<=now&&(t.cond?.battery||t.cond?.charging))){
    checkingBattery=true;try{battery=await hostRequest('battery')}finally{checkingBattery=false}
    if(DB!==db||scope!==identity.scope||!identity.loggedIn||!DB.allowLogin)return;
  }
  const date=new Date(now);const today=`${date.getFullYear()}-${String(date.getMonth()+1).padStart(2,'0')}-${String(date.getDate()).padStart(2,'0')}`;
  for(const t of DB.tasks){
    if(!t.on || !t.nextAt || t.nextAt>now||running(t.id))continue;
    if(t.until?.kind==='count'&&t.runsDone>=t.until.count || t.until?.kind==='date'&&today>t.until.date){t.on=false;t.nextAt=null;save();continue;}
    const due=t.nextAt, late=now-due, unavailable=RUNS.size>0||!identity.ready;
    if(unavailable&&t.busy==='queue'&&late<60000)continue;
    // Persist the claim before any call to the CLI, never silently replay old occurrences.
    t.lastFiredAt=due;refreshNext(t,Math.max(now,due));if(!t.nextAt)t.on=false;
    if(t.skipNext){t.skipNext=false;record(t,'skip','已跳过本次');save();continue;}
    if(late>60000){DB.missed.push({taskId:t.id,at:due});DB.missed=DB.missed.slice(-100);save();continue;}
    save();
    if((t.cond?.charging&&!battery?.charging)||(t.cond?.battery&&!(battery?.level>=t.cond.battery))){record(t,'skip','未满足充电或电量条件');save();continue;}
    if(unavailable||!fire(t)){record(t,'skip','工作台忙或项目不可用');save();}
  }
}
setInterval(()=>tick().catch(()=>{FILE=''}),10000).unref();
export async function routeSched(req,res,u,p){
  if(p!=='/api/sched'&&!p.startsWith('/api/sched/'))return NEXT;
  const ok=b=>sendJson(res,200,b), fail=(message,code=400)=>sendJson(res,code,{ok:false,error:message});
  if(!load())return req.method==='GET'?ok({tasks:[],allowLogin:false}):fail('请先登录 Codex',409);
  const account=identity.scope;
  const b=['POST','PUT','PATCH'].includes(req.method)?await readJsonObj(req,res,65536):{};if(!b)return;
  if(account!==identity.scope)return fail('账号已切换',409);
  if(p==='/api/sched'&&req.method==='GET')return ok({tasks:DB.tasks.map(summary),allowLogin:DB.allowLogin,loginTasks:DB.tasks.map(t=>t.id),running:DB.tasks.filter(t=>running(t.id)).map(t=>t.id),missed:DB.missed,sids:DB.sids});
  if(p==='/api/sched/allow-login'&&req.method==='PUT'){
    DB.allowLogin=b.on===true;
    for(const t of DB.tasks)if(t.on)refreshNext(t);
    save();return ok({ok:true,allowLogin:DB.allowLogin});
  }
  if(p==='/api/sched/missed'&&req.method==='POST'){
    const i=DB.missed.findIndex(m=>m.taskId===b.taskId&&m.at===b.at);if(i<0)return fail('没有该记录');
    const task=DB.tasks.find(t=>t.id===b.taskId);if(b.act==='run'&&(!task||!fire(task,true)))return fail('未允许或工作台正忙',409);
    DB.missed.splice(i,1);save();return ok({ok:true});
  }
  if((p==='/api/sched'||p==='/api/sched/preview')&&req.method==='POST'){
    try{
      const t=clean(b,{...DEFAULTS,id:crypto.randomUUID(),created:Date.now(),runsDone:0});
      refreshNext(t);
      if(p.endsWith('/preview'))return ok({next:[t.nextAt,t.nextAt&&nextAt(t,t.nextAt)].filter(Boolean)});
      if(!t.name||!t.prompt||!b.freq||!t.nextAt||DB.tasks.length>=100)return fail('请检查任务、频率和下次执行时间');
      DB.tasks.push(t);save();return ok({ok:true,task:summary(t)});
    }catch(e){return fail(e.message);}
  }
  const [, , ,id,op]=p.split('/');const task=DB.tasks.find(t=>t.id===id);if(!task)return fail('任务不存在',404);
  if(req.method==='GET'){
    const rows=RUNLOG.filter(r=>r.taskId===id);return ok({task:summary(task),runs:rows.slice(-100).reverse(),runsTotal:rows.length,running:running(id)});
  }
  if(running(id))return fail('任务正在运行',409);
  if(req.method==='DELETE'&&!op){DB.tasks=DB.tasks.filter(t=>t!==task);DB.missed=DB.missed.filter(t=>t.taskId!==id);save();return ok({ok:true});}
  if(req.method==='PATCH'&&!op){
    try{const patch=clean(b,task);if(!patch.name||!patch.prompt)return fail('任务名称与内容不能为空');
      if(patch.projectId!==task.projectId)patch.lastSid='';refreshNext(patch);if(patch.on&&!patch.nextAt)return fail('没有下次执行时间');Object.assign(task,patch);
    }catch(e){return fail(e.message);}save();return ok({ok:true,task:summary(task)});
  }
  if(op==='pause'&&req.method==='POST'){
    task.pausedUntil=b.mode==='1d'?Date.now()+86400000:b.mode==='1w'?Date.now()+604800000:0;
    task.skipNext=b.mode==='skip';refreshNext(task);save();return ok({ok:true,task:summary(task)});
  }
  if(op==='run'&&req.method==='POST'){
    const run=fire(task,!!b.trial);return run?ok({ok:true,id:run.id}):fail('请先允许使用订阅账户，并等待工作台空闲',409);
  }
  return NEXT;
}
