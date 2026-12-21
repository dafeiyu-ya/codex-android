import {attachmentRefs} from './attachment-input.mjs';
import {effectiveSession} from './session-defaults.mjs';
import {temporaryNote} from './stream-delivery.mjs';
// ─────────────────────────────────────────────────────────────────────
//  native.mjs —— 原生客户端旁路路由 /api/native/*
//
//  1. 复用 vendor/hljs/highlight.min.js（36 语言），分档高亮预算：
//     流式活跃尾块 ≤ 40 行 / 2 KB；定稿闭合块 ≤ 600 行 / 48 KB；HL_CACHE 上限 400 KB。
//  2. vm.runInNewContext(50ms) 无权限沙箱加载经典脚本 gateway/gw/ui-blocks.js；
//     工作区热重载受编译期 AppConfig.WITH_DEV_BRIDGE（CCAPP_WITH_DEV_BRIDGE=1）硬门控，
//     封包版下绝不凭 CCAPP_DEV_UIBLOCKS=1 放开，且仅限工作区单个 ui-blocks.js（≥ 500ms 节流）。
//  3. 完整接入 bus.mjs 重放链与独立原生连接配额；绝不改动原 /api/session/* 与 /api/events。
// ─────────────────────────────────────────────────────────────────────
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { CFG, HERE, PATHS, log } from "./config.mjs";
import { sealed } from "./edition.mjs";
import { APP } from "./appfiles.mjs";
import { NEXT, sendJson, writePaced } from "./http.mjs";
import { BOOT, beginNativeReplay, currentSeq, finishNativeReplay, flushAllPending, getBusReplay, onPublish, registerNativeClient, unregisterNativeClient, writeNativeClient } from "./bus.mjs";
import { runOfSession, getSession, identity } from './runs.mjs';
import {hostRequest} from './native-actions.mjs';
const WITH_DEV_BRIDGE = process.env.CCAPP_WITH_DEV_BRIDGE === "1";
const HOT_CHECK_INTERVAL_MS = 500;
const SANDBOX_TIMEOUT_MS = 50;
const MAX_UIBLOCKS_BYTES = 2 * 1024 * 1024;

// ── 1. 复用 vendor/hljs/highlight.min.js（无权限 vm 沙箱 + 400 KB LRU 缓存） ──
const HL_STREAM_MAX_CHARS = 2048;
const HL_STREAM_MAX_LINES = 40;
const HL_FINAL_MAX_CHARS = 48 * 1024;
const HL_FINAL_MAX_LINES = 600;
const HL_CACHE_MAX_BYTES = 400 * 1024;

const HL_CACHE = new Map();
let hlCacheBytes = 0;

function loadHljs() {
  try {
    let code = null;
    if (APP) {
      const buf = APP.code("web/vendor/hljs/highlight.min.js");
      if (buf) code = buf.toString("utf8");
    } else {
      const f = path.join(PATHS.web, "vendor", "hljs", "highlight.min.js");
      if (fs.existsSync(f)) code = fs.readFileSync(f, "utf8");
    }
    if (!code) return null;
    const ctx = Object.create(null);
    ctx.self = ctx;
    ctx.window = ctx;
    ctx.globalThis = ctx;
    vm.runInNewContext(code, ctx, { timeout: 2000, filename: "highlight.min.js" });
    return ctx.hljs && typeof ctx.hljs.highlight === "function" ? ctx.hljs : null;
  } catch (e) {
    log("[native] 加载 vendor/hljs 失败：" + (e?.message || e));
    return null;
  }
}

const HLJS = loadHljs();

function countLinesBounded(str, limit) {
  let lines = 1, at = -1;
  while ((at = str.indexOf("\n", at + 1)) >= 0) {
    if (++lines > limit) return lines;
  }
  return lines;
}

function normalizeHlClass(raw) {
  const s = String(raw || "");
  if (s.includes("comment") || s.includes("quote")) return "comment";
  if (s.includes("string") || s.includes("regexp") || s.includes("template")) return "string";
  if (s.includes("number")) return "number";
  if (s.includes("keyword") || s.includes("selector-tag")) return "keyword";
  if (s.includes("literal")) return "literal";
  if (s.includes("built_in") || s.includes("builtin")) return "built_in";
  if (s.includes("type") || s.includes("class")) return "type";
  if (s.includes("title") || s.includes("function") || s.includes("section")) return "title";
  if (s.includes("attr") || s.includes("property") || s.includes("tag") || s.includes("name")) return "attr";
  if (s.includes("meta") || s.includes("doctag")) return "meta";
  if (s.includes("addition")) return "addition";
  if (s.includes("deletion")) return "deletion";
  if (s.includes("variable") || s.includes("params")) return "variable";
  if (s.includes("operator") || s.includes("symbol")) return "operator";
  if (s.includes("punctuation")) return "punctuation";
  return "";
}

/** 将 hljs 输出的极简 HTML 线性扫描为 UTF-16 span 数组 [{ s, e, c }] */
export function hljsHtmlToTokens(html) {
  const s = String(html || "");
  const out = [];
  const stack = [];
  let i = 0, n = s.length, pos = 0;

  while (i < n) {
    if (s[i] === "<") {
      const gt = s.indexOf(">", i + 1);
      if (gt < 0) break;
      const tag = s.slice(i + 1, gt);
      if (tag.startsWith("/")) {
        if (stack.length) stack.pop();
      } else if (tag.startsWith("span")) {
        const m = /class="([^"]+)"/.exec(tag);
        stack.push(m ? normalizeHlClass(m[1]) : "");
      }
      i = gt + 1;
      continue;
    }
    const startPos = pos;
    while (i < n && s[i] !== "<") {
      if (s[i] === "&") {
        const semi = s.indexOf(";", i + 1);
        if (semi > i && semi - i <= 8) {
          const ent = s.slice(i + 1, semi);
          if (ent === "lt" || ent === "gt" || ent === "amp" || ent === "quot" || ent === "#x27" || ent === "#39") {
            pos += 1;
            i = semi + 1;
            continue;
          }
          if (ent.startsWith("#x")) {
            const cp = parseInt(ent.slice(2), 16);
            if (Number.isFinite(cp) && cp >= 0) {
              pos += cp > 0xffff ? 2 : 1;
              i = semi + 1;
              continue;
            }
          } else if (ent.startsWith("#")) {
            const cp = parseInt(ent.slice(1), 10);
            if (Number.isFinite(cp) && cp >= 0) {
              pos += cp > 0xffff ? 2 : 1;
              i = semi + 1;
              continue;
            }
          }
        }
      }
      pos += 1;
      i += 1;
    }
    const cls = stack.length ? stack[stack.length - 1] : "";
    if (cls && pos > startPos) {
      const prev = out.length ? out[out.length - 1] : null;
      if (prev && prev.c === cls && prev.e === startPos) prev.e = pos;
      else out.push({ s: startPos, e: pos, c: cls });
    }
  }
  return out;
}

function hlCachePut(key, tokens) {
  const bytes = key.length * 2 + tokens.length * 32 + 64;
  if (bytes > HL_CACHE_MAX_BYTES / 4) return tokens;
  if (HL_CACHE.has(key)) {
    hlCacheBytes -= HL_CACHE.get(key).bytes;
    HL_CACHE.delete(key);
  }
  while (hlCacheBytes + bytes > HL_CACHE_MAX_BYTES && HL_CACHE.size) {
    const oldestKey = HL_CACHE.keys().next().value;
    hlCacheBytes -= HL_CACHE.get(oldestKey).bytes;
    HL_CACHE.delete(oldestKey);
  }
  HL_CACHE.set(key, { tokens, bytes });
  hlCacheBytes += bytes;
  return tokens;
}

export function highlightCode(lang, code, streaming = false) {
  if (!HLJS || typeof lang !== "string" || !lang || typeof code !== "string" || !code) return [];
  const normLang = lang.trim().toLowerCase();
  const maxChars = streaming ? HL_STREAM_MAX_CHARS : HL_FINAL_MAX_CHARS;
  const maxLines = streaming ? HL_STREAM_MAX_LINES : HL_FINAL_MAX_LINES;
  if (code.length > maxChars || countLinesBounded(code, maxLines) > maxLines) return [];
  if (!HLJS.getLanguage(normLang)) return [];

  if (!streaming) {
    const key = normLang + "\0" + code;
    const hit = HL_CACHE.get(key);
    if (hit) {
      HL_CACHE.delete(key);
      HL_CACHE.set(key, hit);
      return hit.tokens;
    }
    try {
      const html = HLJS.highlight(code, { language: normLang, ignoreIllegals: true }).value;
      return hlCachePut(key, hljsHtmlToTokens(html));
    } catch { return []; }
  }
  try {
    const html = HLJS.highlight(code, { language: normLang, ignoreIllegals: true }).value;
    return hljsHtmlToTokens(html);
  } catch { return []; }
}

// ── 2. ui-blocks.js 无权限 vm 沙箱加载与热重载门控 ───────────────────
let schemaEpoch = 1;
let uiBlocksMod = null;
let loadedHotMtime = -1;
let lastHotCheckAt = 0;
let activeHighlightCode = highlightCode;
let deferHighlightDepth = 0;

function gatedHighlightCode(lang, code, streaming = false) {
  if (deferHighlightDepth > 0) return [];
  return activeHighlightCode(lang, code, streaming);
}

function withDeferredHighlight(fn) {
  deferHighlightDepth++;
  try {
    return fn();
  } finally {
    deferHighlightDepth--;
  }
}

function highlightCodeBlocksInPlace(blocks) {
  if (!Array.isArray(blocks) || typeof activeHighlightCode !== "function") return;
  for (const b of blocks) {
    if (!b || b.type !== "code" || !b.lang || !b.code) continue;
    if (Array.isArray(b.tokens) && b.tokens.length > 0) continue;
    try {
      const res = activeHighlightCode(b.lang, b.code, false);
      if (Array.isArray(res)) b.tokens = res;
    } catch { /* 沙箱高亮失败退回素颜 */ }
  }
}

/** 仅允许在非封包版或编译期开启 AppConfig.WITH_DEV_BRIDGE 时热读工作区单个 ui-blocks.js */
export function canHotReloadWorkspace(opts = {}) {
  if (opts && opts.withDevBridge !== undefined) {
    return !sealed() || !!opts.withDevBridge;
  }
  return !sealed() || WITH_DEV_BRIDGE;
}

/** 纯沙箱执行经典脚本源码：50ms 超时、无 Node 全局、禁 eval/new Function */
export function loadUiBlocksSandbox(source, { hl = highlightCode, timeout = SANDBOX_TIMEOUT_MS } = {}) {
  const exportsObj = Object.create(null);
  const sandbox = Object.create(null);
  sandbox.exports = exportsObj;
  sandbox.highlightCode = typeof hl === "function" ? hl : null;
  vm.runInNewContext(String(source || ""), sandbox, {
    timeout,
    filename: "ui-blocks.js",
    contextCodeGeneration: { strings: false, wasm: false },
  });
  if (typeof exportsObj.parseMarkdownBlocks !== "function" || typeof exportsObj.itemsToBlocks !== "function") {
    throw new Error("ui-blocks.js 缺少必需导出函数");
  }
  return exportsObj;
}

function readBundledUiBlocksSource() {
  if (APP) {
    const txt = APP.text("gw/ui-blocks.js");
    if (txt) return txt;
    const buf = APP.code("gw/ui-blocks.js");
    if (buf) return buf.toString("utf8");
  }
  return fs.readFileSync(path.join(HERE, "gw", "ui-blocks.js"), "utf8");
}

function ensureUiBlocksLoaded() {
  if (!uiBlocksMod) {
    uiBlocksMod = loadUiBlocksSandbox(readBundledUiBlocksSource(), { hl: gatedHighlightCode });
  }
  return uiBlocksMod;
}

/** 原子捕获 { mod, epoch } 对，确保跨 await 后返回与构造块使用同一代版本号（B5-08） */
function captureUiBlocks() {
  return { mod: ensureUiBlocksLoaded(), epoch: schemaEpoch };
}

function readRegularFileBounded(filePath, maxBytes) {
  const flags = fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0);
  const fd = fs.openSync(filePath, flags);
  try {
    const st = fs.fstatSync(fd);
    if (!st.isFile()) return null;
    if (st.size > maxBytes) throw new Error(`ui-blocks.js exceeds ${maxBytes} bytes`);
    const buf = Buffer.allocUnsafe(st.size);
    let off = 0;
    while (off < st.size) {
      const n = fs.readSync(fd, buf, off, st.size - off, off);
      if (n <= 0) break;
      off += n;
    }
    return { st, src: buf.subarray(0, off).toString("utf8") };
  } finally {
    try { fs.closeSync(fd); } catch { /* 忽略关闭异常 */ }
  }
}

const nativeStreams = new Set(); // 已连接的 /api/native/events 订阅上下文

function broadcastResetLive(epoch) {
  const line = `data: ${JSON.stringify({ type: "reset_live", schemaEpoch: epoch })}\n\n`;
  for (const ctx of nativeStreams) {
    if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
    ctx.pendDelta = null;
    ctx.liveRuns.clear();
    ctx.liveBytes = 0;
    if (ctx.replaying) {
      ctx.resetDuringReplayEpoch = epoch;
      // 丢弃热重载前的活块事件，仅保留全局透传与 ACP 换号 init，避免旧代残片越过 reset_live
      ctx.replayLiveBuffer = ctx.replayLiveBuffer.filter(
        (it) => it && it.ev && (PASSTHROUGH_TYPES.has(it.ev.type) || (it.ev.type === "init" && it.ev.switchedFrom))
      );
      let bytes = 0;
      for (const it of ctx.replayLiveBuffer) bytes += approxEventBytes(it.ev);
      ctx.replayLiveBytes = bytes;
      continue;
    }
    writeNativeClient(ctx.res, line);
  }
}

/** 按 mtimeMs ≥ 500ms 节流检查工作区唯一文件 <workspace>/ui-blocks.js */
export function maybeHotReload(opts = {}) {
  const force = !!opts.force;
  if (!canHotReloadWorkspace(opts)) return { reloaded: false, allowed: false, schemaEpoch };
  const now = Date.now();
  if (!force && now - lastHotCheckAt < HOT_CHECK_INTERVAL_MS) {
    return { reloaded: false, allowed: true, throttled: true, schemaEpoch };
  }
  lastHotCheckAt = now;
  const wsFile = path.join(opts.workspace || CFG.workspace, "ui-blocks.js");
  try {
    const st0 = fs.lstatSync(wsFile);
    if (!st0.isFile() || st0.isSymbolicLink()) return { reloaded: false, allowed: true, schemaEpoch };
    if (st0.mtimeMs === loadedHotMtime && uiBlocksMod) return { reloaded: false, allowed: true, schemaEpoch };
    const opened = readRegularFileBounded(wsFile, MAX_UIBLOCKS_BYTES);
    if (!opened) return { reloaded: false, allowed: true, schemaEpoch };
    const nextMod = loadUiBlocksSandbox(opened.src, { hl: gatedHighlightCode });
    uiBlocksMod = nextMod;
    loadedHotMtime = opened.st.mtimeMs;
    schemaEpoch++;
    log(`[native] 已热重载工作区 ui-blocks.js（schemaEpoch=${schemaEpoch}）`);
    broadcastResetLive(schemaEpoch);
    return { reloaded: true, allowed: true, schemaEpoch };
  } catch (e) {
    if (e && e.code === "ENOENT") return { reloaded: false, allowed: true, schemaEpoch };
    log(`[native] 工作区 ui-blocks.js 热重载失败，保留旧版：${e?.message || e}`);
    return { reloaded: false, allowed: true, error: String(e?.message || e), schemaEpoch };
  }
}

export function getSchemaEpoch() { return schemaEpoch; }
const MAX_LIVE_RUNS = 32;
const MAX_LIVE_BYTES = 16 << 20;
const MAX_SINGLE_RUN_BYTES = 8 << 20;
const MAX_REPLAY_LIVE_EVENTS = 8192;
const STREAM_FLUSH_MS = 16;
const STREAM_LEADING_GRACE_MS = 2;
const SESSION_SNAP_MAX = 128;
const SESSION_SNAP_MAX_BYTES = 16 << 20;
const sessionSnapLru = new Map();
let sessionSnapBytes = 0;

/** 边深拷贝边计费，超限立刻中止返回 null，避免先整份深拷贝再因超预算丢弃（B5-04） */
function cloneLogEntriesBounded(log, maxBytes = SESSION_SNAP_MAX_BYTES) {
  if (!Array.isArray(log) || !log.length) return { logSnap: [], bytes: 64 };
  const out = [];
  let bytes = 64 + log.length * 48;
  if (bytes > maxBytes) return null;
  for (let i = 0; i < log.length; i++) {
    const e = log[i];
    if (!e || typeof e !== "object") {
      bytes += 16;
      if (bytes > maxBytes) return null;
      out.push(e);
      continue;
    }
    let json = "";
    try { json = JSON.stringify(e); } catch { return null; }
    bytes += json.length * 2;
    if (bytes > maxBytes) return null;
    out.push(JSON.parse(json));
  }
  return { logSnap: out, bytes };
}

function putSessionSnap(liveRunId, busBoot, busSeq, logSnap, sessionId, preBytes) {
  if (!liveRunId || !Array.isArray(logSnap)) return;
  const bytes = typeof preBytes === "number" ? preBytes : (64 + logSnap.length * 64);
  if (bytes > SESSION_SNAP_MAX_BYTES) return;
  const key = `${liveRunId}:${busBoot}.${busSeq}`;
  const existing = sessionSnapLru.get(key);
  if (existing) {
    sessionSnapBytes = Math.max(0, sessionSnapBytes - (existing.bytes || 0));
    sessionSnapLru.delete(key);
  }
  while ((sessionSnapLru.size >= SESSION_SNAP_MAX || sessionSnapBytes + bytes > SESSION_SNAP_MAX_BYTES) && sessionSnapLru.size > 0) {
    const oldestKey = sessionSnapLru.keys().next().value;
    const old = sessionSnapLru.get(oldestKey);
    sessionSnapLru.delete(oldestKey);
    sessionSnapBytes = Math.max(0, sessionSnapBytes - (old?.bytes || 0));
  }
  sessionSnapLru.set(key, { liveRunId, busBoot, busSeq, logSnap, sessionId: sessionId || "", bytes });
  sessionSnapBytes += bytes;
}

function takeSessionSnap(skipRunId, lastId) {
  if (!skipRunId || !lastId) return null;
  const key = `${skipRunId}:${lastId}`;
  const hit = sessionSnapLru.get(key);
  if (!hit) return null;
  sessionSnapLru.delete(key);
  sessionSnapLru.set(key, hit);
  return hit;
}

const PASSTHROUGH_TYPES = new Set([
  "state", "session_created", "session_gone", "session_meta", "sessions_changed",
  "session_msg_deleted", "session_msg_restored",
  "session_model", "perm_mode", "tasks", "run_start", "run_end",
  "usage", "compacted", "compacting",
  "ag", "sub_done", "sub_progress", "sub_text", "sub_resume", "bg_done",
  "quota", "billing", "run_tokens",
  "caps_updated",
]);
const GATED_LIVE_TYPES = new Set(["session_created", "ag", "sub_done", "bg_done", "sub_progress", "sub_text", "sub_resume"]);
const BLOCK_BASELINE_TYPES = new Set([
  "delta", "text_delta", "thinking_delta", "thinking", "assistant_text",
  "tool_use", "tool_update", "tool_result", "perm_request", "perm_resolved",
  "inject", "discard_partial", "run_end", "error", "note", "hook_ctx",
  "compacting", "compacted", "run_idle", "run_busy", "turn_activity",
]);

function trimLiveMap(ctx) {
  while ((ctx.liveRuns.size > MAX_LIVE_RUNS || ctx.liveBytes > MAX_LIVE_BYTES) && ctx.liveRuns.size > 1) {
    const oldestKey = ctx.liveRuns.keys().next().value;
    const old = ctx.liveRuns.get(oldestKey);
    ctx.liveRuns.delete(oldestKey);
    ctx.liveBytes = Math.max(0, ctx.liveBytes - (old?.bytes || 0));
  }
}

function getOrCreateRunState(ctx, mod, epoch, runId, sessionId, cwd = "") {
  let entry = ctx.liveRuns.get(runId);
  if (entry) {
    ctx.liveRuns.delete(runId);
    ctx.liveRuns.set(runId, entry);
    return entry;
  }
  entry = { state: mod.createLiveTurnState(runId, sessionId, epoch, { mergeProse: true, compactToolPatches: true, cwd }), bytes: 256 };
  ctx.liveRuns.set(runId, entry);
  ctx.liveBytes += entry.bytes;
  trimLiveMap(ctx);
  return entry;
}

function approxPayloadBytes(v, depth = 0, state = { nodes: 0 }) {
  if (v == null) return 8;
  if (typeof v === "string") return v.length * 2;
  if (typeof v !== "object") return 16;
  if (depth > 3 || state.nodes >= 64) return 64;
  state.nodes++;
  let n = 32;
  if (Array.isArray(v)) {
    for (let i = 0; i < v.length && state.nodes < 64; i++) n += approxPayloadBytes(v[i], depth + 1, state);
    return n;
  }
  for (const k of Object.keys(v)) {
    if (state.nodes >= 64) break;
    n += k.length * 2 + approxPayloadBytes(v[k], depth + 1, state);
  }
  return n;
}

function approxEventBytes(ev) {
  if (!ev || typeof ev !== "object") return 128;
  let bytes = 128;
  if (typeof ev.text === "string") bytes += ev.text.length * 2;
  if (typeof ev.output === "string") bytes += ev.output.length * 2;
  if (typeof ev.delta === "string") bytes += ev.delta.length * 2;
  if (typeof ev.summary === "string") bytes += ev.summary.length * 2;
  if (typeof ev.error === "string") bytes += ev.error.length * 2;
  if (typeof ev.detail === "string") bytes += ev.detail.length * 2;
  if (ev.input && typeof ev.input === "object") bytes += approxPayloadBytes(ev.input);
  return bytes;
}

function translateBusEvent(ctx, mod, ev, epoch = schemaEpoch) {
  if (!ev || typeof ev !== "object") return [];
  const out = [];

  if (ev.type === "session_gone" && ev.id) {
    for (const [rid, entry] of ctx.liveRuns) {
      if (entry.state.sessionId === ev.id) {
        ctx.liveBytes = Math.max(0, ctx.liveBytes - entry.bytes);
        ctx.liveRuns.delete(rid);
      }
    }
    out.push(ev);
    return out;
  }

  // #17: ACP 回落新建会话导致同轮 runId 从旧会话 A 换号到新会话 B，必须先于 focus 过滤更新 ctx.focus 与 liveRuns
  if (ev.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom) {
    const entry = ctx.liveRuns.get(ev.runId);
    if (entry) entry.state.sessionId = ev.sessionId;
    if (!ctx.focus || ctx.focus === ev.switchedFrom || ctx.focus === ev.sessionId) {
      if (ctx.focus === ev.switchedFrom) ctx.focus = ev.sessionId;
      if (ctx.pendingFocus === ev.switchedFrom) ctx.pendingFocus = ev.sessionId;
      out.push({
        type: "session_switched",
        runId: ev.runId,
        fromSessionId: ev.switchedFrom,
        sessionId: ev.sessionId,
      });
    }
    return out;
  }

  // 分离焦点外透传与块翻译：非焦点会话只透传全局状态通知，绝不进入 reduceLiveEvent 或污染 liveRuns（B5-07）
  if (ctx.focus && ev.sessionId && ev.sessionId !== ctx.focus) {
    if (PASSTHROUGH_TYPES.has(ev.type)) out.push(ev);
    return out;
  }

  if (ev.runId && (!GATED_LIVE_TYPES.has(ev.type) || ctx.liveRuns.has(ev.runId))) {
    const runCwd = ev.cwd || (ev.sessionId ? runOfSession(ev.sessionId)?.cwd : "") || "";
    const entry = getOrCreateRunState(ctx, mod, epoch, ev.runId, ev.sessionId || "", runCwd);
    const beforeLen = entry.state.segText ? entry.state.segText.length : 0;
    const patches = mod.reduceLiveEvent(entry.state, ev);
    const afterLen = entry.state.segText ? entry.state.segText.length : 0;
    let deltaBytes = Math.max(0, afterLen - beforeLen) * 2;
    if (ev.type === "thinking_delta" || ev.type === "thinking") {
      deltaBytes += (typeof ev.text === "string" ? ev.text.length * 2 : 0) + 128;
    } else if (ev.type === "tool_use" || ev.type === "tool_update" || ev.type === "tool_result") {
      deltaBytes += 512 + (ev.input && typeof ev.input === "object" ? approxPayloadBytes(ev.input) : 0)
        + (typeof ev.output === "string" ? Math.min(ev.output.length * 2, 4096) : 0);
    } else if (ev.type === "note" || ev.type === "error" || ev.type === "perm_request" || ev.type === "ag") {
      deltaBytes += Math.min(approxEventBytes(ev), MAX_SINGLE_RUN_BYTES + 1);
    }
    entry.bytes += deltaBytes;
    ctx.liveBytes += deltaBytes;
    trimLiveMap(ctx);
    // 单轮或单连接超硬预算：清掉膨胀状态并请求客户端重取一致快照，绝不继续静默增长（B5-04）
    if (entry.bytes > MAX_SINGLE_RUN_BYTES || ctx.liveBytes > MAX_LIVE_BYTES) {
      ctx.liveRuns.clear();
      ctx.liveBytes = 0;
      ctx.budgetExceeded = true;
      return out;
    }
    for (const p of patches) out.push(p);
    if (ev.type === "run_end") {
      ctx.liveBytes = Math.max(0, ctx.liveBytes - entry.bytes);
      ctx.liveRuns.delete(ev.runId);
    }
  }

  if (PASSTHROUGH_TYPES.has(ev.type)) {
    out.push(ev);
  }
  return out;
}

function writeSseEv(res, ev, seq) {
  const idPart = seq != null ? `id: ${BOOT}.${seq}\n` : "";
  writeNativeClient(res, `${idPart}data: ${JSON.stringify(ev)}\n\n`);
}

/** 同一 bus 事件的多帧只在尾帧提交 id: BOOT.seq，防止中段断线越过同组余帧（B5-05） */
function writeSseBatch(res, list, seq) {
  for (let i = 0; i < list.length; i++) {
    writeSseEv(res, list[i], i === list.length - 1 ? seq : null);
  }
}

// Only actual assistant image blocks referencing the same authenticated thread can be recovered.
// No general private-directory file route and no network requests for historical URLs.
export async function recoverGenerated(record,blocks,owner=hostRequest){
  const thread=record?.threadId,scope=identity.scope;
  if(!scope||!identity.loggedIn||record.imported||record.deleted||!/^[-A-Za-z0-9_]{8,128}$/.test(thread||''))return;
  const paths=[];
  for(const b of blocks){
    if(b.role!=='assistant'||b.type!=='image'||!b.path||typeof b.path!=='string'||b.path.length>2048)continue;
    const m=/^\/[^\r\n]*\/\.codex\/generated_images\/([-A-Za-z0-9_]+)\/[-A-Za-z0-9_]+\.(?:png|gif|webp|jpg|jpeg)$/.exec(b.path);
    if(m&&m[1]===thread&&!paths.includes(b.path))paths.push(b.path);
    if(paths.length>=8)break;
  }
  if(!paths.length)return;
  const r=await owner('recoverImages',{scope,thread,paths});
  if(!r?.ok||identity.scope!==scope||thread!==record.threadId||record.deleted)return;
  for(const b of blocks){
    if(b.role!=='assistant'||b.type!=='image')continue;
    const i=paths.indexOf(b.path);if(i<0)continue;
    const ref=r.refs?.[i];
    if(/^\/\.pocket-images\/[a-f0-9]{32}\.(png|jpg|webp|gif)$/.test(ref||''))b.path=ref;
    else b.missing=true;
  }
}
export async function routeNative(req, res, u, p) {
  if (!p.startsWith("/api/native/")) return NEXT;

  // 原生会话块分页：GET /api/native/session/:id
  if (req.method === "GET" && p.startsWith("/api/native/session/")) {
    let sid;
    try { sid = decodeURIComponent(p.slice("/api/native/session/".length)); }
    catch { return sendJson(res, 400, { error: "bad path" }); }
    if (!/^[A-Za-z0-9_-]{1,80}$/.test(sid || "")) return sendJson(res, 400, { error: "bad session id" });

    const beforeTrimmed = (u.searchParams.get("before") || "").trim();
    const needLiveSnap = !beforeTrimmed;
    flushAllPending();
    const busBoot = BOOT;
    const busSeq = currentSeq();
    const live = runOfSession(sid);
    const liveRunId = live ? live.id : null;
    const liveSessionId = live ? (live.sessionId || sid) : sid;
    const clonedLive = (live && needLiveSnap) ? cloneLogEntriesBounded(live.log) : null;
    const liveLogSnap = clonedLive ? clonedLive.logSnap : null;
    if (liveRunId && needLiveSnap && clonedLive) putSessionSnap(liveRunId, busBoot, busSeq, liveLogSnap, liveSessionId, clonedLive.bytes);
    const record = getSession(sid);
    if (!record || record.deleted) return sendJson(res,404,{error:'session not found'});
    const {mod, epoch} = captureUiBlocks();
    const end = beforeTrimmed ? Math.min(record.turns.length, parseInt(beforeTrimmed,10)||0) : record.turns.length;
    const start = Math.max(0,end-16);
    const history = [];
    for (let i=start;i<end;i++) {
      const t = record.turns[i];
      if(t.hideUser)history.push({role:'turn_boundary'});
      else history.push({role:'user',uuid:'u-'+t.id,text:t.user,attachments:attachmentRefs(t.attachments,true)});
      if(t.hideAnswer)continue;
      const common={uuid:'a-'+t.id,durationMs:t.durationMs,interrupted:t.interrupted};
      let pos=0;
      for(const entry of Array.isArray(t.timeline)?t.timeline:[]){
        if(temporaryNote(entry))continue;
        const at=Math.min(t.answer.length,Math.max(pos,Number(entry.at)||0));
        if(pos<at)history.push({...common,role:'assistant',text:t.answer.slice(pos,at)});
        pos=at;
        if(entry.kind==='tool'){
          history.push({...common,role:'tool_use',id:entry.key,name:entry.name,input:entry.input||{}});
          if(typeof entry.ok==='boolean')history.push({role:'tool_result',id:entry.key,ok:entry.ok,text:entry.text,outcome:entry.outcome||(entry.name==='Bash'&&entry.ok&&entry.exit===1?'no_match':entry.serverStatus==='declined'?'declined':''),cancelled:entry.outcome==='cancelled'});
        }else if(entry.kind==='inject'){
          history.push({role:'user',uuid:'i-'+entry.key,text:entry.text});common.uuid='continued-'+entry.key;
        }else if(entry.kind==='note')history.push({...common,role:'turn_note',text:entry.text});
      }
      if(pos<t.answer.length||!t.timeline?.length)history.push({...common,role:'assistant',text:t.answer.slice(pos)});
    }
    const built = mod.itemsToBlocks(history, {pageKey:sid+':'+start,cwd:record.cwd,mergeProse:true});
    let blocks = built.blocks;
    const scope=identity.scope;
    await recoverGenerated(record,blocks);
    if(scope!==identity.scope||getSession(sid)!==record||record.deleted)return sendJson(res,409,{error:'会话或账号已变化'});
    if(liveLogSnap) {
      const st=mod.createLiveTurnState(live.id,sid,epoch,{mergeProse:true,compactToolPatches:true,cwd:record.cwd});
      let doc={schemaEpoch:epoch,blocks:[]};
      for(const ev of liveLogSnap) for(const patch of mod.reduceLiveEvent(st,ev)) doc=mod.applyNativePatch(doc,patch);
      blocks=blocks.concat(doc.blocks);
    }
    const last=record.turns.at(-1);
    const activeModel=live?.model||effectiveSession(record).model;
    const sameModel=!last?.model||last.model===activeModel;
    const knownWindow=activeModel&&record.lastWindow?.model===activeModel?record.lastWindow.tokens:0;
    return sendJson(res,200,{id:sid,title:record.title,cwd:record.cwd,schemaEpoch:epoch,blocks,
      lastRunDurationMs:last?.durationMs,lastRunOutputTokens:last?.outputTokens,
      contextTokens:live?.context??(sameModel?last?.contextTokens:undefined),contextWindow:live?.window||knownWindow||(sameModel?last?.contextWindow:0),
      cursor:`${start}:0`,hasMore:start>0,size:record.turns.length,liveRunId,busBoot,busSeq,toolResults:{},tasks:live?.tasks||record.tasks||[]});
  }
  // 原生增量事件流：GET /api/native/events
  if (req.method === "GET" && p === "/api/native/events") {
    maybeHotReload();
    const { mod, epoch } = captureUiBlocks();
    res.writeHead(200, {
      "content-type": "text/event-stream; charset=utf-8",
      "cache-control": "no-cache, no-transform",
      connection: "keep-alive",
      "x-accel-buffering": "no",
    });
    res.socket?.setNoDelay?.(true);

    const lastId = String(req.headers["last-event-id"] || u.searchParams.get("since") || "");
    const focus = String(u.searchParams.get("focus") || "");
    const skipRunId = String(u.searchParams.get("skipRunId") || "");
    let replay = getBusReplay(lastId);
    const cid = registerNativeClient(res);

    const ctx = {
      res,
      cid,
      focus,
      pendingFocus: focus,
      liveRuns: new Map(),
      liveBytes: 0,
      pendDelta: null,
      pendTimer: null,
      lastDeltaFlushAt: 0,
      budgetExceeded: false,
      closed: false,
      replaying: true,
      resetDuringReplayEpoch: 0,
      replayLiveBuffer: [],
      replayLiveBytes: 0,
    };

    let offPub = () => {};
    const cleanup = () => {
      if (ctx.closed) return;
      ctx.closed = true;
      ctx.replaying = false;
      ctx.replayLiveBuffer = [];
      ctx.replayLiveBytes = 0;
      if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
      ctx.pendDelta = null;
      offPub();
      nativeStreams.delete(ctx);
      ctx.liveRuns.clear();
      ctx.liveBytes = 0;
      unregisterNativeClient(res);
    };
    const abortForBudget = () => {
      cleanup();
      try { res.end(); } catch { /* 忽略关闭异常 */ }
    };

    const flushPending = () => {
      if (ctx.pendTimer) { clearTimeout(ctx.pendTimer); ctx.pendTimer = null; }
      const pEv = ctx.pendDelta;
      ctx.pendDelta = null;
      if (!pEv || ctx.closed) return;
      const snap = captureUiBlocks();
      const translated = translateBusEvent(ctx, snap.mod, pEv.ev, snap.epoch);
      if (ctx.budgetExceeded) { abortForBudget(); return; }
      if (translated.length > 0) {
        ctx.lastDeltaFlushAt = Date.now();
        writeSseBatch(res, translated, pEv.seq);
      }
    };

    const enqueueLive = (ev, seq) => {
      if (ctx.closed || res.destroyed || res.writableEnded) return;
      if (ctx.replaying) {
        if (ev?.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom) {
          if (ctx.pendingFocus && ctx.pendingFocus === ev.switchedFrom) {
            ctx.pendingFocus = ev.sessionId;
          }
        } else if (ctx.pendingFocus && ev?.sessionId && ev.sessionId !== ctx.pendingFocus && !PASSTHROUGH_TYPES.has(ev.type)) {
          return;
        }
        const est = approxEventBytes(ev);
        ctx.replayLiveBytes += est;
        if (ctx.replayLiveBuffer.length >= MAX_REPLAY_LIVE_EVENTS || ctx.replayLiveBytes > MAX_LIVE_BYTES) {
          ctx.budgetExceeded = true;
          abortForBudget();
          return;
        }
        ctx.replayLiveBuffer.push({ ev, seq });
        return;
      }
      if (ev && (ev.type === "delta" || ev.type === "text_delta" || ev.type === "thinking_delta") && ev.runId) {
        if (ctx.focus && ev.sessionId && ev.sessionId !== ctx.focus) return;
        const now = Date.now();
        const sinceFlush = now - ctx.lastDeltaFlushAt;
        if (!ctx.pendDelta && (sinceFlush >= STREAM_FLUSH_MS - STREAM_LEADING_GRACE_MS || sinceFlush < 0)) {
          const snap = captureUiBlocks();
          const translated = translateBusEvent(ctx, snap.mod, ev, snap.epoch);
          if (ctx.budgetExceeded) { abortForBudget(); return; }
          if (translated.length > 0) {
            ctx.lastDeltaFlushAt = now;
            writeSseBatch(res, translated, seq);
          }
          return;
        }
        if (ctx.pendDelta && ctx.pendDelta.ev.type === ev.type && ctx.pendDelta.ev.runId === ev.runId) {
          const nextText = (ctx.pendDelta.ev.text || "") + (ev.text || "");
          ctx.pendDelta.ev = {
            ...ctx.pendDelta.ev,
            ...(ev.sessionId && !ctx.pendDelta.ev.sessionId ? { sessionId: ev.sessionId } : {}),
            text: nextText,
          };
          ctx.pendDelta.seq = seq;
          if (nextText.length * 2 > MAX_SINGLE_RUN_BYTES) { flushPending(); return; }
        } else {
          flushPending();
          if (ctx.closed) return;
          ctx.pendDelta = { ev: { ...ev }, seq };
          if ((ev.text || "").length * 2 > MAX_SINGLE_RUN_BYTES) { flushPending(); return; }
        }
        if (!ctx.pendTimer) {
          const elapsed = Date.now() - ctx.lastDeltaFlushAt;
          const delay = elapsed < 0 ? 1 : Math.max(1, Math.min(STREAM_FLUSH_MS, STREAM_FLUSH_MS - elapsed));
          ctx.pendTimer = setTimeout(flushPending, delay);
          ctx.pendTimer.unref?.();
        }
        return;
      }
      flushPending();
      if (ctx.closed) return;
      const snap = captureUiBlocks();
      const translated = translateBusEvent(ctx, snap.mod, ev, snap.epoch);
      if (ctx.budgetExceeded) { abortForBudget(); return; }
      writeSseBatch(res, translated, seq);
    };

    offPub = onPublish(enqueueLive);
    nativeStreams.add(ctx);
    const onOnce = (t, evName, fn) => (typeof t?.once === "function" ? t.once(evName, fn) : typeof t?.on === "function" ? t.on(evName, fn) : null);
    onOnce(req, "close", cleanup);
    onOnce(res, "close", cleanup);
    onOnce(res, "error", cleanup);

    // 2a) 续传前先核验译码基线：若缺少必需的 run 状态（快照淘汰或中途直连续传），退回完整重放防止覆盖前半段正文（B5-06）
    let effectiveResume = !!replay.resume;
    if (effectiveResume) {
      const focusLive = focus ? runOfSession(focus) : null;
      const snapRunId = skipRunId || (focusLive && !focusLive.ended ? focusLive.id : "");
      const snap = snapRunId ? takeSessionSnap(snapRunId, lastId) : null;
      if (snap && Array.isArray(snap.logSnap) && snap.logSnap.length) {
        const warmSid = snap.sessionId || focus || "";
        for (const rawEv of snap.logSnap) {
          if (!rawEv || typeof rawEv !== "object") continue;
          const ev = (!rawEv.runId || (!rawEv.sessionId && warmSid))
            ? { ...rawEv, runId: rawEv.runId || snapRunId, sessionId: rawEv.sessionId || warmSid }
            : rawEv;
          translateBusEvent(ctx, mod, ev, epoch);
          if (ctx.budgetExceeded) break;
        }
      }
      if (ctx.budgetExceeded) {
        effectiveResume = false;
      }
      const hasBaseline = new Set(ctx.liveRuns.keys());
      for (const item of replay.catchupEvents || []) {
        if (!effectiveResume) break;
        const ev = item && item.ev;
        if (!ev || typeof ev !== "object") continue;
        if (focus && ev.sessionId && ev.sessionId !== focus) continue;
        if (!ev.runId) continue;
        if (ev.type === "run_start") { hasBaseline.add(ev.runId); continue; }
        if (BLOCK_BASELINE_TYPES.has(ev.type) && !hasBaseline.has(ev.runId)) {
          effectiveResume = false;
          break;
        }
      }
      if (effectiveResume) {
        for (const r of replay.runs || []) {
          if (!r || r.ended || !Array.isArray(r.log) || r.log.length === 0) continue;
          if (focus && r.sessionId !== focus) continue;
          if (!hasBaseline.has(r.id)) {
            effectiveResume = false;
            break;
          }
        }
      }
      if (!effectiveResume) {
        ctx.liveRuns.clear();
        ctx.liveBytes = 0;
        ctx.budgetExceeded = false;
        replay = getBusReplay("");
      }
    }

    // 非续传时必须在首个 await writePaced 前同步定格各轮 run.log 快照，
    // 否则背压挂起期间 record() 就地拼接 tail.text 且同时入队 replayLiveBuffer，会导致重放与实时接力双写重字！
    const replayRunLogs = !effectiveResume
      ? replay.runs.slice().sort((a, b) => {
          const am = focus && a.sessionId === focus ? 0 : 1;
          const bm = focus && b.sessionId === focus ? 0 : 1;
          return am - bm || (a.startedAt || 0) - (b.startedAt || 0);
        }).map((run) => {
          if (!Array.isArray(run.log) || !run.log.length) return [];
          const n = run.log.length;
          const last = run.log[n - 1];
          return [...run.log.slice(0, n - 1), last && typeof last === "object" ? { ...last } : last];
        })
      : null;

    // 预扫重放集合中的 ACP 换号 init，避免慢重放背压期间紧随其后的新会话实时 delta 被 pendingFocus 误过滤
    if (ctx.pendingFocus) {
      const scanSwitch = (ev) => {
        if (ev?.type === "init" && ev.runId && ev.sessionId && ev.switchedFrom && ctx.pendingFocus === ev.switchedFrom) {
          ctx.pendingFocus = ev.sessionId;
        }
      };
      if (effectiveResume) {
        for (const item of replay.catchupEvents || []) scanSwitch(item?.ev);
      } else {
        for (const items of replayRunLogs || []) for (const ev of items) scanSwitch(ev);
      }
    }

    // 原生重放进入背压节流模式：享有 REPLAY_MAX(64 MiB) 额度并逐帧 writePaced，避免 >8 MiB 大轮次撞 LIVE_MAX 陷入重连死循环（Bus-CE5）
    beginNativeReplay(res);
    const writeReplayLine = async (line) => {
      if (ctx.closed || res.destroyed || res.writableEnded) return false;
      const w = writePaced(res, line);
      if (w) await w;
      return !ctx.closed && !res.destroyed && !res.writableEnded;
    };
    const writeReplayEv = async (ev, seq) => {
      const idPart = seq != null ? `id: ${BOOT}.${seq}\n` : "";
      return writeReplayLine(`${idPart}data: ${JSON.stringify(ev)}\n\n`);
    };
    const writeReplayBatch = async (list, seq) => {
      for (let i = 0; i < list.length; i++) {
        if (!(await writeReplayEv(list[i], i === list.length - 1 ? seq : null))) return false;
      }
      return true;
    };

    try {
      // 1) hello
      if (!(await writeReplayLine("retry: 1500\n\n"))) return;
      if (!(await writeReplayEv({
        type: "hello",
        boot: replay.boot,
        cid,
        busSeq: replay.seq,
        schemaEpoch: epoch,
        resume: effectiveResume,
        ...replay.snapshot,
      }, null))) return;

      // 2b) 重放（续传走 BUS.ring，断久或缺少译码基线走 replayableRuns()，全部经同一套 ui-blocks.js 产出确定性 blockId）
      if (effectiveResume) {
        for (const item of replay.catchupEvents) {
          if (ctx.resetDuringReplayEpoch) break;
          const translated = translateBusEvent(ctx, mod, item.ev, epoch);
          if (ctx.budgetExceeded) { abortForBudget(); return; }
          if (!(await writeReplayBatch(translated, item.seq))) return;
        }
      } else {
        outerReplay:
        for (const items of replayRunLogs) {
          for (const ev of items) {
            if (ctx.resetDuringReplayEpoch) break outerReplay;
            const translated = translateBusEvent(ctx, mod, ev, epoch);
            if (ctx.budgetExceeded) { abortForBudget(); return; }
            if (!(await writeReplayBatch(translated, null))) return;
          }
        }
      }

      // 3) sync 尾帧；若重放期间发生热重载，在切入实时态前补发最新 reset_live，确保后续全部用新 schemaEpoch 建态
      if (!(await writeReplayEv({ type: "sync", schemaEpoch: epoch }, replay.seq))) return;
      while (ctx.resetDuringReplayEpoch) {
        const resetEp = ctx.resetDuringReplayEpoch;
        ctx.resetDuringReplayEpoch = 0;
        if (!(await writeReplayEv({ type: "reset_live", schemaEpoch: resetEp }, null))) return;
      }

      // 4) 按序译码重放期间缓存的实时事件并排空队列，切回实时直写
      ctx.replaying = false;
      const buffered = ctx.replayLiveBuffer;
      ctx.replayLiveBuffer = [];
      ctx.replayLiveBytes = 0;
      for (const item of buffered) {
        if (ctx.closed || res.destroyed || res.writableEnded) return;
        if (item.seq != null && item.seq <= replay.seq) continue;
        enqueueLive(item.ev, item.seq);
      }
      if (ctx.closed || res.destroyed || res.writableEnded) return;
      await finishNativeReplay(res);
    } catch {
      cleanup();
      try { res.destroy(); } catch {}
    }
    return;
  }

  return NEXT;
}
