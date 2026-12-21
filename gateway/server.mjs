// Local authenticated HTTP/SSE gateway. Only the private stdio pipe talks to the Java Codex owner.
import http from 'node:http';
import fs from 'node:fs';
import readline from 'node:readline';
import {CFG, PREFIX, log, reqLang} from './gw/config.mjs';
import {COOKIE,SESSION,UI_HOST,cookieHostOk,denyLog,denyReason,localAddr,proofFor,tokenOk} from './gw/access.mjs';
import {NEXT,sendJson,serveStatic} from './gw/http.mjs';
import {routeNative} from './gw/native.mjs';
import {routeBus,onPublish} from './gw/bus.mjs';
import {routeQueue,onHost,QUEUE,flushRecovery} from './gw/queue.mjs';
import {routeProjects,PROJECTS} from './gw/projects.mjs';
import {syncGitProjects} from './gw/git-projects.mjs';
import {routeSessionApi} from './gw/session-api.mjs';
import {routeUi} from './gw/uistore.mjs';
import {routeFonts} from './gw/fonts.mjs';
import {routeWallpapers} from './gw/wallpapers.mjs';
import {routeBgm} from './gw/bgm.mjs';
import {routeFiles,UPLOAD_DIR} from './gw/files.mjs';
import {routeTerminal,stopTerms,activeTerminals,watchTerminals} from './gw/terminal.mjs';
import {routeGit} from './gw/git.mjs';
import {routeArc} from './gw/archiver.mjs';
import {installCrashGuard,runShutdown} from './gw/crashguard.mjs';
import {routeUsage} from './gw/usage.mjs';
import {routeExtensions} from './gw/extensions.mjs';
import {routeComponents,compRecover,componentBusy} from './gw/components.mjs';
import {routeModules,moduleBusy} from './gw/modules.mjs';
import {commandRoutes} from './gw/commands.mjs';
import {routePreview} from './gw/preview.mjs';
import {routeOffice} from './gw/office.mjs';
import {routeStorage,startAutoClean} from './gw/storage.mjs';
import {queueBusy} from './gw/queue.mjs';
import {RUNS} from './gw/runs.mjs';
import {routeReconcile} from './gw/reconcile.mjs';
import {routeWorkIsland,startWorkIsland,stopWorkIslandSync} from './gw/work-island.mjs';
import {routeWorkbench,hostReply,checking} from './gw/operations.mjs';
let maintenance=false,stopping=false,writes=0;
import {routeLibrary} from './gw/session-library.mjs';
import {routePdfTools} from './gw/pdf-tools.mjs';
import {routeToolInventory} from './gw/tool-inventory.mjs';
const ROUTES=[routeToolInventory,routeLibrary,routePdfTools,routeWorkbench,routeReconcile,routeWorkIsland,routeExtensions,routeComponents,routeModules,commandRoutes(()=>['skill','login','new','clear','rename','undo','compact','tools','permissions','diff','plan','review','device','full','insane']),routePreview,routeOffice,routeStorage,routeUsage,routeTerminal,routeGit,routeArc,routeNative,routeBus,routeQueue,routeSessionApi,routeUi,routeFiles,routeProjects,routeFonts,routeWallpapers,routeBgm];
const server = http.createServer(async (req, res) => {
  // 请求目标畸形（如 "//[" 或 "//host/path" 协议相对 URL）时直接拒绝 400（AccessAuth P3 / Z3 Q10）
  let u;
  try {
    const rawUrl = String(req.url || "");
    if (!rawUrl.startsWith("/") || rawUrl.startsWith("//")) throw new Error("bad target");
    u = new URL(rawUrl, `http://127.0.0.1:${CFG.port}`);
  } catch {
    req.resume();
    return sendJson(res, 400, { error: "bad request" });
  }
  const p = u.pathname;

  if(maintenance||stopping)return sendJson(res,503,{error:"正在更换工具包"});
  const deny = denyReason(req, u) || (p.startsWith("/api/") && !req.ccBodySha ? 403 : 0);
  if (deny) {
    // 限流：别的应用能连上来狂刷，别让它把 gateway.log 撑爆
    const now = Date.now();
    if (now - denyLog.at > 10000) {
      log(`拒绝请求 ${req.method} ${p} → ${deny}（host=${req.headers.host || "-"} origin=${req.headers.origin || "-"}）` +
        (denyLog.n ? `；此前 10 秒内另有 ${denyLog.n} 次被拒` : ""));
      denyLog.at = now; denyLog.n = 0;
    } else denyLog.n++;
    req.resume();
    return sendJson(res, deny, { error: deny === 421 ? "bad host" : "forbidden" });
  }
  if (req.socket && req.ccAuthed) {
    req.socket.__cc = 1;      // 带凭据过了鉴权：连接槽快满时不挤它（见 guardSlots）；/ 这类不要凭据的页面不算
    if (req.socket.__unauthTimer) { clearTimeout(req.socket.__unauthTimer); req.socket.__unauthTimer = null; }
  }
  // App 核身份用（见 access.mjs 的 proof）：不要令牌，回的东西没有令牌算不出来
  if (req.method === "GET" && p === "/__proof") {
    const r = proofFor(u, localAddr(req));
    if (!r) return sendJson(res, 400, { error: "bad nonce" });
    res.writeHead(200, { "content-type": "text/plain", "cache-control": "no-store" });
    return res.end(r);
  }
  // 宿主 WebView 首次加载首页时带 ?t=令牌：种 Cookie，之后同源请求自动带上
  // Android 生产布局（PREFIX 存在）由原生层 CookieManager 直接种 Cookie，关闭 GET /?t=TOKEN 入口（AccessAuth P3）
  if (!PREFIX && req.method === "GET" && (p === "/" || p === "/index.html") && cookieHostOk(req) && tokenOk(u.searchParams.get("t") || "")) {
    res.setHeader("Set-Cookie", `${COOKIE}=${SESSION}; Path=/; HttpOnly; SameSite=Strict`);
  }

  // 界面请求都带 X-CC-Lang，但以前只有 /api/reconcile、/api/issue-draft 和带 message 的错误响应会读它：
  // 普通聊天、会话列表从不更新，LAST_LANG 会一直是进程启动时的 "zh"；英文 / 西语界面下自动起名、
  // 建档提示、后台通知也跟着按中文走（#211）。仅允许已通过凭据鉴权的请求更新全局 LAST_LANG，
  // 防止未鉴权的本机请求借非 /api/ 路径篡改网关语言（Lean Access-CE3）。
  if (req.ccAuthed) reqLang(req);

  const writing=!['GET','HEAD'].includes(req.method);
  if(writing)writes++;
  try {
    for (const r of ROUTES) if ((await r(req, res, u, p)) !== NEXT) return;

    // HEAD 和 GET 同一条静态分发：头一样（含 content-length），Node 对 HEAD 自动不发正文（195-C.19 后半 / 196）
    if (req.method === "GET" || req.method === "HEAD") return serveStatic(req, res, p);

    return sendJson(res, 404, { error: "not found" });
  } catch (e) {
    log(`请求处理异常：${e.code || e.name}`);
    const status = Number.isInteger(e?.status) && e.status >= 400 && e.status < 600 ? e.status : 500;
    if (!res.headersSent) sendJson(res, status, { error: String(e.message || e) });
    else res.end();
  }finally{if(writing)writes--;}
});


// Aggregate signals only: no commands, paths, prompts or account data in service notifications.
let lastStatus='';
function reportWork(probe=0){
  if(stopping||(!process.env.POCKET_NATIVE&&!probe))return;
  const event={op:'workStatus',running:RUNS.size,queued:QUEUE.filter(q=>!q.held).length,terminals:activeTerminals(),
    waiting:[...RUNS.values()].some(r=>r.perms?.length),installing:!!(moduleBusy()||componentBusy()||checking()),
    writing:!!probe&&writes>0};
  const key=JSON.stringify(event);
  if(!probe&&key===lastStatus)return;
  lastStatus=key;process.stdout.write('@pocket '+JSON.stringify({...event,probe})+'\n');
}
onPublish(e=>{if(e.type==='state')reportWork();});watchTerminals(()=>reportWork());
installCrashGuard(stop);
fs.mkdirSync(UPLOAD_DIR,{recursive:true,mode:0o700});
syncGitProjects(PROJECTS);
server.maxConnections=80;
server.headersTimeout=15000;
const SOCKETS=new Set();
function guardSlots(sock){
  sock.__at=Date.now();
  SOCKETS.add(sock);
  const timer=setTimeout(()=>{if(!sock.__cc&&!sock.destroyed)sock.destroy();},10000);
  timer.unref?.();
  sock.__unauthTimer=timer;
  sock.once('close',()=>{
    SOCKETS.delete(sock);
    if(sock.__unauthTimer){clearTimeout(sock.__unauthTimer);sock.__unauthTimer=null;}
  });
  if(SOCKETS.size>=60){
    const unauth=[...SOCKETS].filter(s=>s!==sock&&!s.__cc&&!s.destroyed).sort((a,b)=>(a.__at||0)-(b.__at||0));
    let drop=SOCKETS.size-59;
    for(const s of unauth){if(drop--<=0)break;s.destroy();}
  }
}
server.on('connection',guardSlots);
server.on('error',err=>{process.stderr.write('Gateway startup: '+err.code+'\n');process.exit(1);});
const owner=readline.createInterface({input:process.stdin,crlfDelay:Infinity});
owner.on('line',line=>{if(stopping)return;try {const msg=JSON.parse(line);
  if(msg.op==='workStatus'&&Number.isSafeInteger(msg.probe)&&msg.probe>0){reportWork(msg.probe);return;}
  if(msg.op==='nativeReply'){hostReply(msg);return;}
  if(msg.op==='maintenance'){
    maintenance=!writes&&!activeTerminals()&&!checking()&&!moduleBusy()&&!componentBusy()&&!queueBusy();
    process.stdout.write('@pocket '+JSON.stringify({op:'maintenance',ok:maintenance,terminals:activeTerminals()})+'\n');
  }else onHost(msg);}catch {stop();}});
function stop(){
  if(stopping)return;stopping=true;
  try{flushRecovery();}catch{}
  try{stopWorkIslandSync();}catch{}
  const closing=stopTerms();runShutdown();server.close();
  // Keep the event loop alive long enough for the 1.6s terminal descendant cleanup.
  setTimeout(()=>process.exit(0),closing?2000:250);
}
owner.on('close',stop);process.once('SIGTERM',stop);process.once('SIGINT',stop);
if(PREFIX){startWorkIsland();startAutoClean();compRecover().catch(e=>log('组件恢复失败：'+e.message));}
server.listen(CFG.port,UI_HOST,()=>process.stdout.write('@pocket {"op":"ready"}\n'));
