// Native drawer bookmark store, scoped to the active Codex projection, never to an external transcript.
import path from 'node:path';
import {CFG, tz} from './config.mjs';
import {isObj, loadState, saveState} from './statefile.mjs';
import {NEXT,readJsonObj,sendJson} from './http.mjs';
import {getSession,identity} from './runs.mjs';
import {publish} from './bus.mjs';
const PER_SESSION=50, TOTAL=2000;

// 语法坏 / 读不了 / 超过 4 MB：留底成 .bad-* 再从空的起；以前下一次添加就把整份盖掉（195-Z.8）
const bmShape = (j) => {
  if (!Array.isArray(j)) return undefined;
  return j.filter((b) => isObj(b) && typeof b.id === "string" && typeof b.sid === "string" && typeof b.uuid === "string")
    .map((b) => ({
      id: b.id, sid: b.sid, uuid: b.uuid,
      off: Number.isFinite(+b.off) ? +b.off : -1,
      para: Math.max(0, Math.min(10000, Math.floor(Number(b.para) || 0))),
      role: b.role === "user" ? "user" : "assistant",
      excerpt: typeof b.excerpt === "string" ? b.excerpt : "",
      at: Number.isFinite(+b.at) ? +b.at : 0,
    }))
    .slice(-TOTAL);
};

let FILE='', BM=[];
function save(){return saveState(FILE,BM,{pretty:false});}
const pub = (b) => ({ id: b.id, sid: b.sid, uuid: b.uuid, off: b.off, para: b.para, role: b.role, excerpt: b.excerpt, at: b.at });

export async function routeBookmarks(req,res,u,p){
  if(!['/api/bookmarks','/api/bookmarks/del'].includes(p))return NEXT;
  if(!identity.scope)return req.method==='GET'?sendJson(res,200,{items:[]}):sendJson(res,409,{error:'需要登录'});
  const current=path.join(CFG.home,'bookmarks',identity.scope+'.json');
  if(current!==FILE){FILE=current;BM=loadState(FILE,{shape:bmShape,fallback:()=>[],max:4<<20}).data;}
  if(req.method==='GET'){
    const sid=u.searchParams.get('session');
    const items=BM.filter(b=>{const s=getSession(b.sid);return s&&!s.deleted&&(!sid||sid===b.sid);})
      .map(b=>({...pub(b),title:getSession(b.sid).title}));
    return sendJson(res,200,{items});
  }
  if (req.method === "POST" && p === "/api/bookmarks") {
    const b=await readJsonObj(req,res);if(!b)return;
    const sid=String(b.session||''),role=b.role==='user'?'user':'assistant';
    const session=getSession(sid);if(!session||session.deleted)return sendJson(res,404,{error:'session not found'});
    const prefix=role==='user'?'u-':'a-';
    const head=String(b.head||b.excerpt||'').trim();
    let nth=Math.max(0,Number(b.nth)||0);
    const hit=session.turns.slice().reverse().find(t=>{
      if (b.uuid && b.uuid===prefix+t.id)return true;
      const text=role==='user'?t.user:t.answer;
      return head && text.trim().includes(head) && nth--===0;
    });
    if (!hit)return sendJson(res,404,{error:'message not found'});
    const uuid=prefix+hit.id,off=-1;
    const para = Math.max(0, Math.min(10000, Math.floor(Number(b.para) || 0)));
    // 同一处（同一条消息同一段）不重复加
    const dup = BM.find((x) => x.sid === sid && x.uuid === uuid && x.para === para);
    if (dup) return sendJson(res, 200, { ok: true, item: pub(dup) });
    if (BM.filter((x) => x.sid === sid).length >= PER_SESSION) return sendJson(res, 409, { error: "full", limit: PER_SESSION });
    const item = { id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6), sid, uuid, off, para, role,
      excerpt: String(b.excerpt || "").replace(/\s+/g, " ").trim().slice(0, 120), at: Date.now() };
    const before = BM.slice();
    BM.push(item);
    if (BM.length > TOTAL) BM.splice(0, BM.length - TOTAL);
    if (!save()) { BM = before; return sendJson(res, 500, { ok: false, error: "write_failed", message: tz("书签没保存上：存储满了或没有权限") }); }
    publish({ type: "bookmarks_changed", sessionId: sid, op: "add", id: item.id });
    return sendJson(res, 200, { ok: true, item: pub(item) });
  }
  if (req.method === "POST" && p === "/api/bookmarks/del") {
    const b = await readJsonObj(req, res);
    if (!b) return;
    const ids = new Set((Array.isArray(b.ids) ? b.ids : [b.id]).map(String));
    const before = BM, n = BM.length;
    BM = BM.filter((x) => !ids.has(x.id));
    if (BM.length !== n && !save()) { BM = before; return sendJson(res, 500, { ok: false, error: "write_failed", message: tz("书签没保存上：存储满了或没有权限") }); }
    if (BM.length !== n) publish({ type: "bookmarks_changed", sessionId: null, op: "del", removed: n - BM.length });
    return sendJson(res, 200, { ok: true, removed: n - BM.length });
  }
  return NEXT;
}
