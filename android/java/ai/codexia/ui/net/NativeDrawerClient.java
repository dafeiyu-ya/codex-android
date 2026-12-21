package ai.codexia.ui.net;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.DrawerCodec;
import ai.codexia.ui.model.DrawerModels;
import ai.codexia.ui.model.JsonWriter;
import ai.codexia.ui.model.MiniJson;
import ai.codexia.ui.model.SessionsPageLogic;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * P2 左栏抽屉网络客户端（全文搜索、置顶/改名/杂项/删除、回收站恢复与清空、书签读写）。
 * 零 Android View 依赖。
 */
public final class NativeDrawerClient {
    private static final String TAG = "hachimia-native-drawer";
    private static final long SPOOL_HEADROOM_BYTES = 64L << 20;
    private static final int SPOOL_BUF_BYTES = 64 * 1024;

    public record SearchResult(boolean ok, DrawerModels.SearchResultPage page, String error) {}
    public record TrashResult(boolean ok, DrawerModels.TrashPage page, String error) {}
    public record OpResult(boolean ok, String error) {}
    public record BatchTrashResult(boolean ok, List<String> done, List<String> failed, List<String> busy, String error) {
        public int doneCount() { return done == null ? 0 : done.size(); }
        public int failedCount() { return failed == null ? 0 : failed.size(); }
        public int busyCount() { return busy == null ? 0 : busy.size(); }
        public int goneCount() { return Math.max(0, failedCount() - busyCount()); }
    }
    public record MoveResult(boolean ok, String cwd, String error) {}
    public record ProjectItem(String id, String name, String path, String color) {}
    public record ProjectsResult(boolean ok, List<ProjectItem> projects, String workspace, String error) {}
    public record ExportResult(boolean ok, int count, String file, boolean shared, String error) {}

    private NativeDrawerClient() {}

    public static SearchResult searchSessions(Context ctx, String query) {
        String q = query == null ? "" : query.trim();
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(
            ctx, "/api/sessions/search?q=" + Uri.encode(q));
        if (!res.ok()) return new SearchResult(false, null, res.error());
        try {
            return new SearchResult(true, DrawerCodec.parseSearchResults(res.body()), "");
        } catch (Exception e) {
            Log.w(TAG, "解析搜索结果失败", e);
            return new SearchResult(false, null, "解析搜索结果失败：" + e.getMessage());
        }
    }

    public static OpResult pinSession(Context ctx, String sessionId, boolean pin) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/pin", Map.of("pin", pin), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult renameSession(Context ctx, String sessionId, String title) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/rename", Map.of("title", title == null ? "" : title.trim()), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult setMiscSession(Context ctx, String sessionId, boolean misc) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId) + "/misc", Map.of("misc", misc), 8000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static OpResult trashSession(Context ctx, String sessionId) {
        DevBridgeClient.FetchResult res = DevBridgeClient.deleteWithAutoRefresh(
            ctx, "/api/session/" + Uri.encode(sessionId));
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static BatchTrashResult trashSessionsBatchDetailed(Context ctx, List<String> ids) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/sessions/trash", Map.of("ids", ids == null ? List.of() : ids), 12000);
        return parseBatchTrashBody(res.ok() ? 200 : res.statusCode(), res.body(), res.error());
    }

    /** 纯 JVM 可测批量移入回收站回执解析：保留 done/failed/busy 逐项结果，防部分失败误报全成功。 */
    public static BatchTrashResult parseBatchTrashBody(int statusCode, String body, String transportErr) {
        if (statusCode < 200 || statusCode >= 300) {
            String err = transportErr == null ? "" : transportErr;
            try {
                Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
                String msg = MiniJson.str(m, "message", MiniJson.str(m, "error", ""));
                if (!msg.isEmpty()) err = msg;
            } catch (Exception ignored) { /* 非 JSON 错误体保留原 error */ }
            return new BatchTrashResult(false, List.of(), List.of(), List.of(), err);
        }
        try {
            Object parsed = MiniJson.parse(body);
            if (!(parsed instanceof Map<?, ?>)) {
                return new BatchTrashResult(false, List.of(), List.of(), List.of(), NativeHostBridge.t("清空结果未确认，请刷新核对"));
            }
            Map<String, Object> m = MiniJson.asObj(parsed);
            if (m.containsKey("ok") && !MiniJson.bool(m, "ok", false)) {
                String msg = MiniJson.str(m, "message", MiniJson.str(m, "error", NativeHostBridge.t("清空失败")));
                return new BatchTrashResult(false, List.of(), List.of(), List.of(), msg);
            }
            if (!MiniJson.bool(m, "ok", false) && !(m.get("done") instanceof List<?>)) {
                return new BatchTrashResult(false, List.of(), List.of(), List.of(), NativeHostBridge.t("清空结果未确认，请刷新核对"));
            }
            List<String> done = stringList(m.get("done"));
            List<String> failed = stringList(m.get("failed"));
            List<String> busy = m.containsKey("busy") ? stringList(m.get("busy")) : failed;
            return new BatchTrashResult(true, done, failed, busy, "");
        } catch (Exception e) {
            return new BatchTrashResult(false, List.of(), List.of(), List.of(), NativeHostBridge.t("清空结果未确认，请刷新核对"));
        }
    }

    private static List<String> stringList(Object raw) {
        List<Object> arr = MiniJson.asArr(raw);
        if (arr.isEmpty()) return List.of();
        List<String> out = new ArrayList<>(arr.size());
        for (Object item : arr) if (item instanceof String s && !s.isEmpty()) out.add(s);
        return List.copyOf(out);
    }

    public static TrashResult fetchTrash(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/trash");
        if (!res.ok()) return new TrashResult(false, null, res.error());
        try {
            return new TrashResult(true, DrawerCodec.parseTrashPage(res.body()), "");
        } catch (Exception e) {
            return new TrashResult(false, null, "解析回收站失败：" + e.getMessage());
        }
    }

    public static OpResult restoreTrash(Context ctx, List<String> ids) {
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/trash/restore", Map.of("ids", ids == null ? List.of() : ids), 10000);
        if (!res.ok()) return new OpResult(false, res.error());
        return parseRestoreTrashBody(res.body());
    }

    /** 纯 JVM 可测回收站恢复回执解析：截断/非 JSON/缺少成功契约字段时不得误报成功。 */
    public static OpResult parseRestoreTrashBody(String body) {
        try {
            Object parsed = MiniJson.parse(body);
            if (!(parsed instanceof Map<?, ?>)) {
                return new OpResult(false, "恢复结果解析失败，请刷新回收站确认");
            }
            Map<String, Object> m = MiniJson.asObj(parsed);
            List<Object> failed = MiniJson.asArr(m.get("failed"));
            if (!failed.isEmpty()) {
                Map<String, Object> f0 = MiniJson.asObj(failed.get(0));
                return new OpResult(false, mapRestoreError(MiniJson.str(f0, "error", "")));
            }
            if (m.containsKey("ok") && !MiniJson.bool(m, "ok", false)) {
                return new OpResult(false, mapRestoreError(MiniJson.str(m, "error", "")));
            }
            if (!MiniJson.bool(m, "ok", false) && !(m.get("done") instanceof List<?>)) {
                return new OpResult(false, "恢复结果未确认，请刷新回收站核对");
            }
            return new OpResult(true, "");
        } catch (Exception e) {
            return new OpResult(false, "恢复结果解析失败，请刷新回收站确认");
        }
    }

    public static OpResult purgeTrash(Context ctx, List<String> ids) {
        Map<String, Object> body = Map.of("ids", ids == null ? List.of() : ids);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(ctx, "/api/trash/purge", body, 15000);
        return new OpResult(res.ok(), res.ok() ? "" : res.error());
    }

    public static ProjectsResult fetchProjects(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/projects");
        if (!res.ok()) return new ProjectsResult(false, List.of(), "", res.error());
        try {
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(res.body()));
            List<Object> raw = MiniJson.asArr(root.get("projects"));
            List<ProjectItem> out = new ArrayList<>(raw.size());
            for (Object o : raw) {
                Map<String, Object> pm = MiniJson.asObj(o);
                String id = MiniJson.str(pm, "id", "");
                String name = MiniJson.str(pm, "name", "");
                if (!id.isEmpty()) {
                    out.add(new ProjectItem(id, name.isEmpty() ? id : name,
                        MiniJson.str(pm, "path", ""), MiniJson.str(pm, "color", "")));
                }
            }
            return new ProjectsResult(true, out, MiniJson.str(root, "workspace", ""), "");
        } catch (Exception e) {
            return new ProjectsResult(false, List.of(), "", e.getMessage());
        }
    }

    public static MoveResult moveSessionWithCwd(Context ctx, String sessionId, String projectId) {
        if (sessionId == null || sessionId.isEmpty()) return new MoveResult(false, "", "会话为空");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectId", (projectId == null || projectId.isEmpty()) ? null : projectId);
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/sessions/" + Uri.encode(sessionId) + "/move", body, 12000);
        return parseMoveSessionBody(res.ok() ? 200 : res.statusCode(), res.body(), res.error());
    }

    public static MoveResult parseMoveSessionBody(int statusCode, String body, String transportErr) {
        if (statusCode >= 200 && statusCode < 300) {
            String cwd = "";
            try {
                Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
                cwd = MiniJson.str(m, "cwd", "");
                if (MiniJson.bool(m, "ok", false) && cwd.startsWith("/")) return new MoveResult(true, cwd, "");
            } catch (Exception ignored) { /* 未收到目录时不更新会话视图。 */ }
            return new MoveResult(false, "", NativeHostBridge.t("操作失败"));
        }
        String err = transportErr == null ? "" : transportErr;
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            String msg = MiniJson.str(m, "error", MiniJson.str(m, "message", ""));
            if (!msg.isEmpty()) err = msg;
        } catch (Exception ignored) { /* 非 JSON 错误体保留原 error */ }
        return new MoveResult(false, "", err);
    }

    public static DevBridgeClient.SessionsResult fetchSessions(Context ctx, int limit) {
        return DevBridgeClient.fetchSessions(ctx, limit <= 0 ? SessionsPageLogic.DEFAULT_PAGE_LIMIT : limit);
    }

    public static ExportResult exportSession(Context ctx, String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return new ExportResult(false, 0, "", false, "会话为空");
        return exportSessions(ctx, List.of(sessionId));
    }

    public static ExportResult exportSessions(Context ctx, List<String> ids) {
        List<String> clean = new ArrayList<>();
        if (ids != null) for (String id : ids) if (id != null && !id.isEmpty()) clean.add(id);
        if (clean.isEmpty()) return new ExportResult(false, 0, "", false, NativeHostBridge.t("没有可导出的会话"));
        DevBridgeClient.FetchResult res = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/sessions/export", Map.of("ids", clean), 120_000);
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(res.body()));
            boolean ok = res.ok() && MiniJson.bool(m, "ok", true);
            if (!ok) {
                String msg = MiniJson.str(m, "message", MiniJson.str(m, "error", res.error()));
                return new ExportResult(false, 0, "", false, msg);
            }
            return new ExportResult(true, MiniJson.numInt(m, "count", clean.size()),
                MiniJson.str(m, "file", ""), MiniJson.bool(m, "shared", false), "");
        } catch (Exception e) {
            return new ExportResult(false, 0, "", false, res.ok() ? e.getMessage() : res.error());
        }
    }

    /** 单遍暂存 + SHA-256 流式导入会话 ZIP（仅打开一次 URI，零整包读入堆内存，先验非本应用私有 URI）。 */
    public static SessionsPageLogic.ImportResult importSessionsZip(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, NativeHostBridge.t("没选文件"));
        }
        File part = null;
        try {
            NativeHostBridge.checkNotOwnPrivateUri(ctx, uri);
            File spoolDir = new File(ctx.getCacheDir(), "upload_tmp");
            cleanStaleImportParts(spoolDir);
            if (!spoolDir.isDirectory() && !spoolDir.mkdirs()) throw new IOException(NativeHostBridge.t("建不了暂存目录"));
            if (spoolDir.getUsableSpace() < SPOOL_HEADROOM_BYTES) throw new IOException(NativeHostBridge.t("存储空间不够了"));
            part = new File(spoolDir, "imp_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ".part");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[SPOOL_BUF_BYTES];
            long total = 0L, nextSpaceCheck = 16L << 20;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(part)) {
                if (in == null) throw new IOException(NativeHostBridge.t("读不了这个文件"));
                for (int n; (n = in.read(buf)) != -1; ) {
                    if (n == 0) continue;
                    if (n > (25L << 20) - total) throw new IOException(NativeHostBridge.t("会话 ZIP 不能超过 25 MiB"));
                    md.update(buf, 0, n); out.write(buf, 0, n); total += n;
                    if (total >= nextSpaceCheck) {
                        nextSpaceCheck = total + (16L << 20);
                        if (spoolDir.getUsableSpace() < SPOOL_HEADROOM_BYTES) throw new IOException(NativeHostBridge.t("存储空间不够了"));
                    }
                }
            }
            if (total <= 0L) return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, NativeHostBridge.t("不是 zip 文件"));
            String proveErr = DevBridgeClient.refreshAndProve(ctx);
            if (proveErr != null) return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, proveErr);
            return sendPreparedImportZip(part, hexLower(md.digest()), total, buf);
        } catch (Exception e) {
            String msg = e.getMessage();
            return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false,
                (msg == null || msg.isEmpty()) ? NativeHostBridge.t("操作失败") : msg);
        } finally {
            if (part != null && part.exists() && !part.delete()) { /* 忽略清理导入暂存分片失败 */ }
        }
    }

    private static SessionsPageLogic.ImportResult sendPreparedImportZip(File part, String shaHex, long total, byte[] buf) {
        HttpURLConnection conn = null; boolean dispatched = false; long sent = 0L;
        try {
            conn = NativeHostBridge.openGatewayWithBodySha("POST", "/api/sessions/import", shaHex);
            conn.setConnectTimeout(5000); conn.setReadTimeout(300_000); conn.setUseCaches(false);
            conn.setDoOutput(true); conn.setFixedLengthStreamingMode(total);
            conn.setRequestProperty("Content-Type", "application/zip");
            String lang = NativeHostBridge.lang();
            if (lang != null && !lang.isEmpty()) conn.setRequestProperty("X-CC-Lang", lang);
            try (InputStream in = new FileInputStream(part); OutputStream out = conn.getOutputStream()) {
                dispatched = true;
                for (int n; (n = in.read(buf)) != -1; ) {
                    if (n == 0) continue;
                    if (n > total - sent) throw new IOException(NativeHostBridge.t("读不了这个文件"));
                    out.write(buf, 0, n); sent += n;
                }
            }
            if (sent != total) throw new IOException(NativeHostBridge.t("读不了这个文件"));
            int code = conn.getResponseCode(); boolean ok2xx = code >= 200 && code < 300;
            String body = DevBridgeClient.readUtf8Bounded(
                ok2xx ? conn.getInputStream() : conn.getErrorStream(),
                ok2xx ? DevBridgeClient.MAX_DEFAULT_RESPONSE_BYTES : DevBridgeClient.MAX_ERROR_RESPONSE_BYTES);
            return SessionsPageLogic.parseImportResponse(code, body, ok2xx ? NativeHostBridge.t("操作失败") : ("HTTP " + code));
        } catch (DevBridgeClient.ResponseTooLargeException e) {
            return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, e.getMessage());
        } catch (SocketTimeoutException e) {
            return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, e.getMessage() == null ? "连接网关超时" : e.getMessage());
        } catch (IOException e) {
            String msg = (dispatched && sent == total) ? "请求可能已执行但读取回执失败，请刷新确认"
                : (e.getMessage() == null ? "连接网关失败" : e.getMessage());
            return new SessionsPageLogic.ImportResult(false, List.of(), List.of(), false, msg);
        } finally { if (conn != null) conn.disconnect(); }
    }

    private static void cleanStaleImportParts(File spoolDir) {
        File[] files = spoolDir.isDirectory() ? spoolDir.listFiles() : null;
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - (2L * 3600L * 1000L);
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().startsWith("imp_") && f.getName().endsWith(".part") && f.lastModified() < cutoff) {
                if (!f.delete()) { /* 忽略清理过期导入暂存分片失败 */ }
            }
        }
    }

    private static String hexLower(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String mapRestoreError(String err) {
        return switch (err == null ? "" : err) {
            case "exists" -> NativeHostBridge.t("同名会话已存在");
            case "purge_pending" -> NativeHostBridge.t("正在彻底删除中，不能恢复");
            case "busy" -> NativeHostBridge.t("这个会话正在生成中。");
            case "write_failed" -> NativeHostBridge.t("没保存上：存储满了或没有权限");
            case "not_found" -> NativeHostBridge.t("回收站里没有这个会话");
            default -> (err == null || err.isEmpty()) ? NativeHostBridge.t("操作失败") : err;
        };
    }
}
