// ── 聊天背景音乐（BGM）────────────────────────────────────────────────
// 用户导入的音频文件存在 home/bgm/<id>.<ext>，清单 home/bgm/bgm.json。
// 只按文件头魔数认格式（mp3 / m4a / ogg / wav / flac），不信任扩展名。
// 上传采用流式落盘 + 增量 SHA-256 去重，下发支持 HTTP Range（206）。
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, log, tz } from "./config.mjs";
import { NEXT, rangeOf, readJsonObj, sendJson } from "./http.mjs";
import { writeAtomic } from "./statefile.mjs";
import { patchUi, readUi } from "./uistore.mjs";

const DIR = path.join(CFG.home, "bgm");
const LIST = path.join(DIR, "bgm.json");
export const BGM_MAX = 30 * 1024 * 1024;
export const BGM_COUNT = 20;
const ID_RE = /^[0-9a-f]{12}$/;
const MIME = {
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  ogg: "audio/ogg",
  wav: "audio/wav",
  flac: "audio/flac",
};

/** 按文件头魔数识别常见音频格式；不认的返回 null */
export function bgmFormat(buf) {
  if (!buf || buf.length < 12) return null;
  // MP3 with ID3v2 tag
  if (buf[0] === 0x49 && buf[1] === 0x44 && buf[2] === 0x33) {
    return { fmt: "mp3", mime: MIME.mp3 };
  }
  // MP3 raw MPEG audio frame sync (11-bit sync, valid version != 01, layer != 00)
  if (buf[0] === 0xff && (buf[1] & 0xe0) === 0xe0) {
    const ver = (buf[1] >> 3) & 0x03;
    const layer = (buf[1] >> 1) & 0x03;
    if (ver !== 1 && layer !== 0) return { fmt: "mp3", mime: MIME.mp3 };
  }
  // FLAC: fLaC
  if (buf.toString("latin1", 0, 4) === "fLaC") {
    return { fmt: "flac", mime: MIME.flac };
  }
  // Ogg: OggS (Vorbis / Opus)
  if (buf.toString("latin1", 0, 4) === "OggS") {
    return { fmt: "ogg", mime: MIME.ogg };
  }
  // WAV: RIFF....WAVE
  if (buf.toString("latin1", 0, 4) === "RIFF" && buf.toString("latin1", 8, 12) === "WAVE") {
    return { fmt: "wav", mime: MIME.wav };
  }
  // M4A / MP4 audio: ftyp box at offset 4
  if (buf.toString("latin1", 4, 8) === "ftyp") {
    const brand = buf.toString("latin1", 8, 12);
    if (brand === "avif" || brand === "avis" || brand === "heic" || brand === "heix" || brand === "hevc" || brand === "hevx" || brand === "mif1" || brand === "msf1") {
      return null;
    }
    return { fmt: "m4a", mime: MIME.m4a };
  }
  return null;
}

function load() {
  try {
    const j = JSON.parse(fs.readFileSync(LIST, "utf8"));
    if (Array.isArray(j)) return j.filter((x) => x && ID_RE.test(x.id) && MIME[x.fmt]);
  } catch {}
  return [];
}

function save(list) {
  if (!writeAtomic(LIST, JSON.stringify(list, null, 1))) throw new Error("save bgm list failed");
}

const fileOf = (x) => path.join(DIR, `${x.id}.${x.fmt}`);
const pub = (x) => ({ id: x.id, name: x.name, file: x.file, fmt: x.fmt, size: x.size, at: x.at });

/** 流式落盘到临时文件，同时算 SHA-256 与采集前 64 字节魔数 */
function streamToTemp(req, tmpPath, maxBytes) {
  return new Promise((resolve, reject) => {
    const ws = fs.createWriteStream(tmpPath, { mode: 0o600 });
    const hash = crypto.createHash("sha256");
    const headChunks = [];
    let headLen = 0;
    let total = 0;
    let failed = false;

    const fail = (err) => {
      if (failed) return;
      failed = true;
      try { ws.destroy(); } catch {}
      try { fs.unlinkSync(tmpPath); } catch {}
      reject(err);
    };

    req.on("data", (chunk) => {
      if (failed) return;
      total += chunk.length;
      if (total > maxBytes) {
        req.resume();
        return fail(Object.assign(new Error(tz("音频文件过大（最大 30 MB）")), { status: 413 }));
      }
      hash.update(chunk);
      if (headLen < 64) {
        const take = chunk.subarray(0, 64 - headLen);
        headChunks.push(take);
        headLen += take.length;
      }
      if (!ws.write(chunk)) {
        req.pause();
        ws.once("drain", () => { if (!failed) req.resume(); });
      }
    });
    req.on("error", (e) => fail(e));
    req.on("aborted", () => fail(Object.assign(new Error("upload aborted"), { status: 499 })));
    ws.on("error", (e) => fail(e));
    req.on("end", () => { if (!failed) ws.end(); });
    ws.on("finish", () => {
      if (failed) return;
      resolve({ size: total, head: Buffer.concat(headChunks), sha256: hash.digest("hex") });
    });
  });
}

// ── 路由：/api/bgm（GET 清单 / POST 上传）/api/bgm/del /api/bgm/file/<id> ──
export async function routeBgm(req, res, u) {
  const p = u.pathname;
  if (!p.startsWith("/api/bgm")) return NEXT;

  if (req.method === "GET" && p === "/api/bgm") {
    return sendJson(res, 200, { items: load().map(pub), maxSize: BGM_MAX, count: BGM_COUNT });
  }

  if (req.method === "POST" && p === "/api/bgm") {
    const cl = parseInt(req.headers["content-length"] || "0", 10);
    if (Number.isFinite(cl) && cl > BGM_MAX) {
      return sendJson(res, 413, { ok: false, error: tz("音频文件过大（最大 30 MB）") });
    }
    fs.mkdirSync(DIR, { recursive: true, mode: 0o700 });
    const tmpPath = path.join(DIR, `.upload.${process.pid}.${Date.now()}.${Math.random().toString(16).slice(2, 8)}.tmp`);
    let info;
    try {
      info = await streamToTemp(req, tmpPath, BGM_MAX);
    } catch (e) {
      return sendJson(res, e.status || 400, { ok: false, error: e.message || "upload failed" });
    }
    if (req.ccBodySha && info.sha256 !== req.ccBodySha) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 403, { ok: false, error: "body does not match signature" });
    }
    if (!info.size) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 400, { ok: false, error: tz("文件是空的") });
    }
    const fmt = bgmFormat(info.head);
    if (!fmt) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 400, { ok: false, error: tz("不支持的音频格式（支持 MP3 / M4A / OGG / WAV / FLAC）") });
    }
    const id = info.sha256.slice(0, 12);
    const list = load();
    const dup = list.find((x) => x.id === id);
    if (dup && fs.existsSync(fileOf(dup))) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 200, { ok: true, duplicate: true, item: pub(dup) });
    }
    if (list.length >= BGM_COUNT && !dup) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 400, { ok: false, error: tz("背景音乐最多保留 20 首，先删掉不用的吧") });
    }
    const rawName = path.basename(String(u.searchParams.get("name") || "track")).replace(/[\r\n\0]/g, "");
    const base = rawName.replace(/\.[^.]{1,10}$/, "").trim().slice(0, 48) || id;
    const item = { id, name: base, file: `${base}.${fmt.fmt}`, fmt: fmt.fmt, size: info.size, at: Date.now() };
    try {
      fs.renameSync(tmpPath, fileOf(item));
      const next = dup ? list.map((x) => (x.id === id ? item : x)) : [item, ...list];
      save(next);
    } catch (e) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 500, { ok: false, error: e.message });
    }
    log(`[bgm] 导入 ${item.file}（${item.fmt}，${item.size}B）→ ${item.id}`);
    return sendJson(res, 200, { ok: true, item: pub(item) });
  }

  if (req.method === "POST" && p === "/api/bgm/del") {
    const j = await readJsonObj(req, res, 4096);
    if (!j) return;
    const id = String(j.id || "");
    if (!ID_RE.test(id)) return sendJson(res, 400, { ok: false, error: "bad id" });
    const list = load();
    const hit = list.find((x) => x.id === id);
    if (!hit) return sendJson(res, 404, { ok: false, error: "not found" });
    try { fs.unlinkSync(fileOf(hit)); } catch {}
    const rest = list.filter((x) => x.id !== id);
    save(rest);
    try {
      const curUi = readUi();
      if (curUi && curUi.chatBgm && curUi.chatBgm.id === hit.id) {
        if (rest.length > 0) {
          patchUi({ chatBgm: { ...curUi.chatBgm, id: rest[0].id, fmt: rest[0].fmt } });
        } else {
          patchUi({ chatBgm: null });
        }
      }
    } catch {}
    log(`[bgm] 删除 ${hit.file}（${hit.id}）`);
    return sendJson(res, 200, { ok: true });
  }

  const m = /^\/api\/bgm\/file\/([0-9a-f]{12})$/.exec(p);
  if (m && (req.method === "GET" || req.method === "HEAD")) {
    const hit = load().find((x) => x.id === m[1]);
    const fp = hit && fileOf(hit);
    let st;
    try { st = fp && fs.statSync(fp); } catch {}
    if (!hit || !st || !st.isFile()) {
      res.writeHead(404);
      return res.end("not found");
    }
    const baseHeaders = {
      "Content-Type": MIME[hit.fmt] || "application/octet-stream",
      "Accept-Ranges": "bytes",
      "Cache-Control": "private, max-age=31536000, immutable",
      "X-Content-Type-Options": "nosniff",
    };
    const rg = rangeOf(req.headers.range, st.size);
    if (rg && rg.bad) {
      res.writeHead(416, { ...baseHeaders, "Content-Range": `bytes */${st.size}` });
      return res.end();
    }
    const streamAudio = (opts) => {
      const rs = fs.createReadStream(fp, opts);
      rs.on("error", () => {
        if (!res.headersSent) res.writeHead(500);
        if (!res.writableEnded) res.end();
      });
      res.on("close", () => { if (!rs.destroyed) rs.destroy(); });
      return rs.pipe(res);
    };
    if (rg) {
      res.writeHead(206, { ...baseHeaders, "Content-Range": `bytes ${rg.start}-${rg.end}/${st.size}`, "Content-Length": rg.end - rg.start + 1 });
      if (req.method === "HEAD") return res.end();
      return streamAudio({ start: rg.start, end: rg.end });
    }
    res.writeHead(200, { ...baseHeaders, "Content-Length": st.size });
    if (req.method === "HEAD") return res.end();
    return streamAudio();
  }
  return NEXT;
}
