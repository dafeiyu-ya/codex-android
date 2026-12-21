// ── 聊天背景（图片 / 动态视频）────────────────────────────────────────
// 用户上传的壁纸文件存在 home/wallpapers/<id>.<ext>，清单 home/wallpapers/wallpapers.json。
// 只按文件头魔数认格式（图片：jpg / png / webp / gif / avif；视频：mp4 / webm），不信任扩展名。
// 上传采用流式落盘 + 增量 SHA-256，避免大视频整块读进内存；下发支持 HTTP Range（206），
// 供 Android WebView 的 <video autoplay muted loop playsinline> 平滑循环播放。
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { CFG, log, tz } from "./config.mjs";
import { NEXT, rangeOf, readJsonObj, sendJson } from "./http.mjs";
import { writeAtomic } from "./statefile.mjs";
import { patchUi, readUi } from "./uistore.mjs";

const DIR = path.join(CFG.home, "wallpapers");
const LIST = path.join(DIR, "wallpapers.json");
export const BG_IMG_MAX = 20 * 1024 * 1024;
export const BG_VID_MAX = 80 * 1024 * 1024;
export const BG_COUNT = 12;
const ID_RE = /^[0-9a-f]{12}$/;
const MIME = {
  jpg: "image/jpeg",
  png: "image/png",
  webp: "image/webp",
  gif: "image/gif",
  avif: "image/avif",
  mp4: "video/mp4",
  webm: "video/webm",
};
const KIND = {
  jpg: "image",
  png: "image",
  webp: "image",
  gif: "image",
  avif: "image",
  mp4: "video",
  webm: "video",
};

/** 按文件头魔数识别图片 / 视频格式；不认的返回 null */
export function wallpaperFormat(buf) {
  if (!buf || buf.length < 12) return null;
  // JPEG
  if (buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) {
    return { fmt: "jpg", kind: "image", mime: MIME.jpg };
  }
  // PNG
  if (
    buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47 &&
    buf[4] === 0x0d && buf[5] === 0x0a && buf[6] === 0x1a && buf[7] === 0x0a
  ) {
    return { fmt: "png", kind: "image", mime: MIME.png };
  }
  // WebP: RIFF....WEBP
  if (buf.toString("latin1", 0, 4) === "RIFF" && buf.toString("latin1", 8, 12) === "WEBP") {
    return { fmt: "webp", kind: "image", mime: MIME.webp };
  }
  // GIF87a / GIF89a
  const g = buf.toString("latin1", 0, 6);
  if (g === "GIF87a" || g === "GIF89a") {
    return { fmt: "gif", kind: "image", mime: MIME.gif };
  }
  // WebM / Matroska EBML header
  if (buf[0] === 0x1a && buf[1] === 0x45 && buf[2] === 0xdf && buf[3] === 0xa3) {
    return { fmt: "webm", kind: "video", mime: MIME.webm };
  }
  // ISO BMFF (ftyp box at offset 4)
  if (buf.toString("latin1", 4, 8) === "ftyp") {
    const brand = buf.toString("latin1", 8, 12);
    if (brand === "avif" || brand === "avis") {
      return { fmt: "avif", kind: "image", mime: MIME.avif };
    }
    if (brand === "heic" || brand === "heix" || brand === "hevc" || brand === "hevx" || brand === "mif1" || brand === "msf1") {
      return null;
    }
    return { fmt: "mp4", kind: "video", mime: MIME.mp4 };
  }
  return null;
}

function load() {
  try {
    const j = JSON.parse(fs.readFileSync(LIST, "utf8"));
    if (Array.isArray(j)) {
      return j.filter((w) => w && ID_RE.test(w.id) && MIME[w.fmt] && KIND[w.fmt]);
    }
  } catch {}
  return [];
}

function save(list) {
  if (!writeAtomic(LIST, JSON.stringify(list, null, 1))) throw new Error("save wallpapers failed");
}

const fileOf = (w) => path.join(DIR, `${w.id}.${w.fmt}`);
const pub = (w) => ({ id: w.id, name: w.name, file: w.file, fmt: w.fmt, kind: w.kind || KIND[w.fmt], size: w.size, at: w.at });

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
      try { req.resume(); } catch {}
      reject(err);
    };

    let ended = false;
    ws.on("error", fail);
    req.on("error", fail);
    req.on("aborted", () => fail(Object.assign(new Error("upload aborted"), { status: 499 })));
    req.on("close", () => { if (!ended && !failed) fail(Object.assign(new Error("upload closed"), { status: 499 })); });
    req.on("data", (chunk) => {
      if (failed) return;
      total += chunk.length;
      if (total > maxBytes) {
        fail(Object.assign(new Error("body too large"), { status: 413 }));
        return;
      }
      hash.update(chunk);
      if (headLen < 64) {
        const take = chunk.subarray(0, 64 - headLen);
        headChunks.push(take);
        headLen += take.length;
      }
      if (!ws.write(chunk)) req.pause();
    });
    ws.on("drain", () => { if (!failed) req.resume(); });
    req.on("end", () => {
      if (failed) return;
      ended = true;
      ws.end(() => {
        if (failed) return;
        const sha = hash.digest("hex");
        if (req.ccBodySha && sha !== req.ccBodySha) {
          fail(new Error("body does not match signature"));
          return;
        }
        resolve({ sha, size: total, head: Buffer.concat(headChunks, headLen) });
      });
    });
  });
}

// ── 路由：/api/wallpapers（GET 清单 / POST 上传）/api/wallpapers/del /api/wallpapers/file/<id> ──
export async function routeWallpapers(req, res, u, p) {
  if (!p.startsWith("/api/wallpapers")) return NEXT;

  if (req.method === "GET" && p === "/api/wallpapers") {
    return sendJson(res, 200, { items: load().map(pub), maxImage: BG_IMG_MAX, maxVideo: BG_VID_MAX, count: BG_COUNT });
  }

  if (req.method === "POST" && p === "/api/wallpapers") {
    fs.mkdirSync(DIR, { recursive: true });
    const tmpPath = path.join(DIR, `.upload-${process.pid}-${Date.now()}-${crypto.randomBytes(4).toString("hex")}.tmp`);
    let uploaded;
    try {
      uploaded = await streamToTemp(req, tmpPath, BG_VID_MAX);
    } catch (e) {
      if (e && e.status === 413) {
        return sendJson(res, 413, { error: "too large", message: tz("背景文件过大（图片 ≤ 20 MB，视频 ≤ 80 MB）") });
      }
      return sendJson(res, 400, { error: "upload failed", message: e?.message || tz("上传失败") });
    }

    const info = wallpaperFormat(uploaded.head);
    if (!info) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 400, { error: "bad format", message: tz("不支持的文件格式，仅支持 JPG、PNG、WebP、GIF、AVIF 图片及 MP4、WebM 视频") });
    }
    if (info.kind === "image" && uploaded.size > BG_IMG_MAX) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 413, { error: "too large", message: tz("背景图片不能超过 20 MB") });
    }

    const id = uploaded.sha.slice(0, 12);
    const target = path.join(DIR, `${id}.${info.fmt}`);
    const list = load();
    const dup = list.find((w) => w.sha === uploaded.sha);
    if (dup) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 200, { ok: true, item: pub(dup), dup: true });
    }
    if (list.length >= BG_COUNT) {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 400, { error: "too many", message: tz("最多保存 12 个聊天背景，先删掉一个再添加") });
    }

    try {
      fs.renameSync(tmpPath, target);
    } catch {
      try { fs.unlinkSync(tmpPath); } catch {}
      return sendJson(res, 500, { error: "write_failed", message: tz("保存背景文件失败") });
    }

    const rawName = path.basename(u.searchParams.get("name") || "").slice(0, 120);
    const stem = rawName.replace(/\.[^.]+$/, "") || (info.kind === "video" ? "video" : "wallpaper");
    const item = {
      id,
      name: stem,
      file: rawName || `${stem}.${info.fmt}`,
      fmt: info.fmt,
      kind: info.kind,
      size: uploaded.size,
      sha: uploaded.sha,
      at: Date.now(),
    };
    list.push(item);
    try {
      save(list);
    } catch (e) {
      try { fs.unlinkSync(target); } catch {}
      throw e;
    }
    log(`[wallpapers] 导入 ${item.file}（${item.kind}/${item.fmt}，${item.size}B）→ ${item.id}`);
    return sendJson(res, 200, { ok: true, item: pub(item) });
  }

  if (req.method === "POST" && p === "/api/wallpapers/del") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const list = load();
    const i = list.findIndex((w) => w.id === b.id);
    if (i < 0) return sendJson(res, 404, { error: "not found" });
    const [w] = list.splice(i, 1);
    try {
      save(list);
    } catch (e) {
      return sendJson(res, 500, { ok: false, error: "write_failed", message: e.message });
    }
    try { fs.unlinkSync(fileOf(w)); } catch {}
    try {
      const curUi = readUi();
      if (curUi && curUi.chatBg && curUi.chatBg.id === w.id) patchUi({ chatBg: null });
    } catch {}
    log(`[wallpapers] 删除 ${w.file}（${w.id}）`);
    return sendJson(res, 200, { ok: true });
  }

  const m = /^\/api\/wallpapers\/file\/([0-9a-f]{12})$/.exec(p);
  if ((req.method === "GET" || req.method === "HEAD") && m) {
    const w = load().find((x) => x.id === m[1]);
    if (!w) return sendJson(res, 404, { error: "not found" });
    const fp = fileOf(w);
    let st;
    try { st = await fs.promises.stat(fp); } catch { return sendJson(res, 404, { error: "not found" }); }

    const rg = rangeOf(req.headers.range, st.size);
    if (rg && rg.bad) {
      res.writeHead(416, { "content-range": `bytes */${st.size}` });
      res.end();
      return;
    }

    const head = {
      "content-type": MIME[w.fmt],
      "accept-ranges": "bytes",
      "cache-control": "private, max-age=31536000, immutable",
      "x-content-type-options": "nosniff",
      "content-length": rg ? (rg.end - rg.start + 1) : st.size,
    };
    if (rg) head["content-range"] = `bytes ${rg.start}-${rg.end}/${st.size}`;
    res.writeHead(rg ? 206 : 200, head);
    if (req.method === "HEAD") { res.end(); return; }

    const rs = rg ? fs.createReadStream(fp, { start: rg.start, end: rg.end }) : fs.createReadStream(fp);
    rs.on("error", () => { try { res.destroy(); } catch {} });
    res.on("close", () => rs.destroy());
    rs.pipe(res);
    return;
  }

  return NEXT;
}
