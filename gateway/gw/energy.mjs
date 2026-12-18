import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import {CFG,PREFIX,LIVE} from './config.mjs';
import {isObj,loadState,saveState} from './statefile.mjs';
import {hostRequest} from './native-actions.mjs';
const ENERGY_FILE=path.join(CFG.home,".cache","ccapp-energy.json");
const ENERGY_STEP = 5 * 60e3, ENERGY_HOUR = 3600e3;
const energyDefault = () => ({ v: 1, last: null, hours: {}, days: {}, levels: [], sys: null });
const energy = energyDefault();
// hours/days/levels 形状坏会让采样永久静默失败、/api/energy 500（200-5-04）：按形状规整，坏的留底
const energyShape = (j) => {
  if (!isObj(j)) return undefined;
  const e = { ...j };
  for (const k of ["hours", "days"]) { if (e[k] !== undefined && !isObj(e[k])) return undefined; e[k] = e[k] || {}; }
  if (!Array.isArray(e.levels)) return undefined;
  e.levels = e.levels.filter((x) => Array.isArray(x) && x.length >= 3 && Number.isFinite(+x[0]));
  return e;
};
Object.assign(energy, loadState(ENERGY_FILE, { shape: energyShape, fallback: energyDefault, max: 8 << 20 }).data);
const MY_UID = process.getuid();
const CLK_TCK = 100;   // 安卓内核一律 100

/** 本 uid 所有进程：pid → [启动时刻(tick), 自身+已回收子进程的 CPU(tick), ppid] */
function energyProcs() {
  const pids = {};
  let total = 0;
  for (const d of fs.readdirSync("/proc")) {
    if (!/^\d+$/.test(d)) continue;
    try {
      if (fs.statSync("/proc/" + d).uid !== MY_UID) continue;
      const st = fs.readFileSync(`/proc/${d}/stat`, "utf8");
      const f = st.slice(st.lastIndexOf(")") + 2).split(" ");
      const v = +f[11] + +f[12] + +f[13] + +f[14];   // utime stime cutime cstime
      pids[d] = [+f[19], v, +f[1]];
      total += v;
    } catch {}
  }
  return { pids, total };
}

const energyDayKey = (ts) => { const d = new Date(ts); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`; };
// 用本地分/秒/毫秒反推这一小时的真实起点：回拨的重复小时里，setMinutes(0) 会选到第一次的那一小时，
// 第二次 02:30 算出 00:00Z 而不是 01:00Z，h+1h 落在 t 之前，energySpread 的游标会倒退甚至卡死（#119-1）
export const energyHourStart = (ts) => { const d = new Date(ts); return ts - (d.getMinutes() * 60 + d.getSeconds()) * 1000 - d.getMilliseconds(); };

/** 把一段时间 [a, b) 里的量按时长摊进各小时桶和天桶 */
function energySpread(a, b, add) {
  if (!(b > a)) return;
  for (let t = a; t < b;) {
    const h = energyHourStart(t), end = Math.min(b, h + ENERGY_HOUR);
    if (!(end > t)) break;   // 时区规则异常也不让游标倒退（#119-1）
    const frac = (end - t) / (b - a);
    for (const box of [energy.hours[h] ||= {}, energy.days[energyDayKey(t)] ||= {}]) {
      for (const [k, v] of Object.entries(add)) if (v) box[k] = Math.round(((box[k] || 0) + v * frac) * 1000) / 1000;
    }
    t = end;
  }
}

async function energySample() {
  const now = Date.now();
  const cur = energyProcs();
  const bat = PREFIX ? await hostRequest('battery') : null;
  const prev = energy.last;
  if (prev) {
    // CPU 增量：活着的进程看差值；退出的进程时间会并进父进程的 cutime（父进程也是我们的，就已经在 total 里），
    // 父进程不在了（被 init 收养）它的时间就跟着消失，要补回来
    let d = cur.total - prev.total;
    // 往上找第一个还活着的祖先：子进程被回收时 CPU 并进父进程，父进程再被回收又并进祖父……一路并上去。
    // 只看直接父进程的话，孙进程和父进程在同一个采样间隔里先后被回收，孙进程那段会再补一次（#150-3）。
    // 残余：父进程先退、孙进程被 init 收养后才结束，那段会算成已并入而少记 —— 正常的「CLI 等工具跑完」不是这样
    const pp = prev.pids || {};
    const folded = (ppid) => {
      for (let p = ppid, k = 0; p && k < 64; k++) {
        const was = pp[p], now = cur.pids[p];
        if (!was) return false;                       // 上一级不是我们的进程（init、别的 uid）：时间跟着丢了
        if (now && now[0] === was[0]) return true;    // 这一级还活着，已经计进它的 cutime
        p = was[2];
      }
      return false;
    };
    for (const [pid, [start, v, ppid]] of Object.entries(pp)) {
      const n = cur.pids[pid];
      if (n && n[0] === start) continue;
      if (!folded(ppid)) d += v;
    }
    // 中间断了很久（网关没跑 / 关机）：只摊到现存最老的进程起来以后
    let from = prev.ts;
    if (now - prev.ts > 2 * ENERGY_STEP) {
      try {
        let up = 0;
        try { up = parseFloat(fs.readFileSync("/proc/uptime", "utf8")) * 1000; } catch {}
        if (!(up > 0)) { try { up = Math.floor(os.uptime()) * 1000; } catch {} }
        if (up > 0) {
          const boot = now - up;
          const oldest = Math.min(...Object.values(cur.pids).map((x) => x[0])) * (1000 / CLK_TCK) + boot;
          if (oldest > from) from = Math.min(oldest, now - 1000);
        }
      } catch {}
    }
    const add = { c: Math.max(0, d) / CLK_TCK };
    if (bat && bat.ok && prev.bat) {
      const df = (o, k) => (o[k] >= prev.bat[k] ? o[k] - prev.bat[k] : o[k]) / 1000;   // 变小 = 应用进程重启过，从零数
      add.f = df(bat, "fgMs");
      add.s = df(bat, "screenMs");
      // 整机掉电（百分点）：两头都没在充电才算
      if (!bat.charging && !prev.bat.charging && bat.level >= 0 && prev.bat.level > bat.level) add.d = prev.bat.level - bat.level;
    }
    energySpread(from, now, add);
  }
  energy.last = { ts: now, total: cur.total, pids: cur.pids, bat: bat && bat.ok ? { fgMs: bat.fgMs, screenMs: bat.screenMs, level: bat.level, charging: bat.charging } : null };
  if (bat && bat.ok && bat.level >= 0) energy.levels.push([now, Math.round(bat.level * 10) / 10, bat.charging ? 1 : 0]);
  // 修剪：小时桶 8 天、天桶 120 天、电量曲线 26 小时
  const hCut = now - 8 * 86400e3, dCut = energyDayKey(now - 120 * 86400e3), lCut = now - 26 * ENERGY_HOUR;
  for (const k of Object.keys(energy.hours)) if (+k < hCut) delete energy.hours[k];
  for (const k of Object.keys(energy.days)) if (k < dCut) delete energy.days[k];
  while (energy.levels.length && energy.levels[0][0] < lCut) energy.levels.shift();
  saveState(ENERGY_FILE, energy, { pretty: false });
  return bat;
}
let energyBusy = null;
const energySampleOnce = () => (energyBusy ||= energySample().finally(() => { energyBusy = null; }));
if (LIVE && process.env.POCKET_NATIVE) {
  setTimeout(() => energySampleOnce().catch(() => {}), 20e3).unref();
  setInterval(() => energySampleOnce().catch(() => {}), ENERGY_STEP).unref();
}

/** 给设置页：view = hour（近 24 小时）/ day（近 14 天）/ week（近 12 周，周一起） */
export async function energyReport(view) {
  const bat = await energySampleOnce().catch(() => null);
  const now = Date.now(), bars = [];
  const sum = (to, o) => { for (const k of ["c", "f", "s", "d"]) to[k] = (to[k] || 0) + (o[k] || 0); return to; };
  if (view === "day" || view === "week") {
    const n = view === "day" ? 14 : 12, d0 = new Date(now); d0.setHours(12, 0, 0, 0);
    if (view === "week") d0.setDate(d0.getDate() - ((d0.getDay() + 6) % 7));   // 本周一
    for (let i = n - 1; i >= 0; i--) {
      const s = new Date(d0); s.setDate(s.getDate() - i * (view === "day" ? 1 : 7));
      const b = { t: energyDayKey(s.getTime()) };
      for (let j = 0; j < (view === "day" ? 1 : 7); j++) {
        const x = new Date(s); x.setDate(x.getDate() + j);
        const o = energy.days[energyDayKey(x.getTime())];
        if (o) sum(b, o);
      }
      bars.push(b);
    }
  } else {
    const h0 = energyHourStart(now);
    for (let i = 23; i >= 0; i--) {
      const h = h0 - i * ENERGY_HOUR;   // 夏令时那天会有一格错位，不影响看趋势
      bars.push(sum({ t: h }, energy.hours[h] || {}));
    }
  }
  const first = Math.min(...Object.keys(energy.hours).map(Number), now);
  return {
    ok: true, view, now, bars, since: first,
    levels: view === "hour" || !view ? energy.levels.filter((l) => l[0] >= now - 24 * ENERGY_HOUR) : [],
    battery: bat && bat.ok ? { level: bat.level, charging: bat.charging, currentUa: bat.currentUa, temp: bat.temp, screen: bat.screen } : null,
    native: !!PREFIX, sys: energy.sys,
  };
}
