package ai.codexia.ui.net;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.ChatBgmModels;
import ai.codexia.ui.model.MiniJson;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.UUID;

/**
 * 聊天背景音乐网关客户端与本地文件解析器（/api/bgm、/api/bgm/del）。
 * 与网关共享 files/home/bgm 目录，原生播放直接读本地文件，零网络开销。
 */
public final class ChatBgmClient {
    private static final long MAX_UPLOAD_BYTES = ChatBgmModels.MAX_AUDIO_BYTES;
    private static final long SPOOL_HEADROOM_BYTES = 48L << 20;
    private static final int SPOOL_BUF_BYTES = 64 * 1024;
    private static final int TIMEOUT_FAST_MS = 10_000;
    private static final int TIMEOUT_UPLOAD_MS = 120_000;

    public record ListResult(boolean ok, ChatBgmModels.BgmList data, String error) {}
    public record UploadResult(boolean ok, ChatBgmModels.BgmItem item, boolean duplicate, String error) {}
    public record OpResult(boolean ok, String message) {}

    private ChatBgmClient() {}

    public static ListResult fetchList(Context ctx) {
        DevBridgeClient.FetchResult r = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/bgm", TIMEOUT_FAST_MS);
        return r.ok() ? parseListBody(r.body()) : new ListResult(false, ChatBgmModels.BgmList.EMPTY, errOf(r.error()));
    }

    /** 流式暂存并上传音频（≤ 30 MB）至 /api/bgm?name=... */
    public static UploadResult upload(Context ctx, Uri uri, String displayName) {
        if (ctx == null || uri == null) return failUpload("empty uri");
        File part = null;
        try {
            NativeHostBridge.checkNotOwnPrivateUri(ctx, uri);
            String safeName = (displayName == null || displayName.trim().isEmpty())
                ? NativeHostBridge.readContentDisplayName(ctx, uri) : displayName.trim();
            if (safeName == null || safeName.isEmpty()) safeName = "bgm";
            if (querySize(ctx, uri) > MAX_UPLOAD_BYTES) return failUpload("音频文件过大（最大 30 MB）");

            File spoolDir = new File(ctx.getCacheDir(), "upload_tmp");
            cleanStaleParts(spoolDir);
            if (!spoolDir.isDirectory() && !spoolDir.mkdirs()) throw new IOException("无法创建临时上传目录");
            if (spoolDir.getUsableSpace() < SPOOL_HEADROOM_BYTES) throw new IOException("存储空间不足");

            part = new File(spoolDir, "bgm_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ".part");
            long total = spoolUriBounded(ctx, uri, part, MAX_UPLOAD_BYTES);
            if (total <= 0L) return failUpload("文件为空");

            final File prepared = part;
            DevBridgeClient.FetchResult res = DevBridgeClient.postStreamWithSha256(
                ctx, "/api/bgm?name=" + Uri.encode(safeName),
                () -> new FileInputStream(prepared), total, "application/octet-stream", null, TIMEOUT_UPLOAD_MS);
            if (!res.ok()) return failUpload(errOf(res.error()));
            return parseUploadBody(res.body());
        } catch (Exception e) {
            return failUpload(errOf(e.getMessage()));
        } finally {
            if (part != null && part.exists()) {
                if (!part.delete()) { /* 忽略临时分片清理失败 */ }
            }
        }
    }

    public static OpResult delete(Context ctx, String id) {
        if (!ChatBgmModels.isValidId(id)) return new OpResult(false, "invalid bgm id");
        DevBridgeClient.FetchResult r = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/bgm/del", Map.of("id", id), TIMEOUT_FAST_MS);
        return r.ok() ? parseOpBody(r.body()) : new OpResult(false, errOf(r.error()));
    }

    /** 解析本应用 files/home/bgm/<id>.<fmt> 本地路径，零网络开销。 */
    public static File resolveLocalFile(Context ctx, String id, String fmtHint) {
        if (ctx == null || !ChatBgmModels.isValidId(id)) return null;
        File filesDir = ctx.getFilesDir();
        if (filesDir == null) return null;
        File dir = new File(new File(filesDir, "home"), "bgm");
        if (!dir.isDirectory()) return null;
        String hint = ChatBgmModels.sanitizeFmt(fmtHint);
        if (!hint.isEmpty()) {
            File exact = new File(dir, id + "." + hint);
            if (exact.isFile() && exact.length() > 0L) return exact;
        }
        for (String ext : ChatBgmModels.knownFormats()) {
            if (ext.equals(hint)) continue;
            File cand = new File(dir, id + "." + ext);
            if (cand.isFile() && cand.length() > 0L) return cand;
        }
        return null;
    }

    public static ListResult parseListBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            if (isErrorObj(m)) return new ListResult(false, ChatBgmModels.BgmList.EMPTY, extractMsg(m));
            return new ListResult(true, ChatBgmModels.parseList(body), "");
        } catch (Exception e) {
            return new ListResult(false, ChatBgmModels.BgmList.EMPTY, parseErr(e));
        }
    }

    public static UploadResult parseUploadBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            if (!MiniJson.bool(m, "ok", false)) return failUpload(extractMsg(m));
            ChatBgmModels.BgmItem item = ChatBgmModels.parseItem(MiniJson.asObj(m.get("item")));
            if (item == null) return failUpload("服务端返回了无效音频信息");
            return new UploadResult(true, item, MiniJson.bool(m, "duplicate", false), "");
        } catch (Exception e) {
            return failUpload(parseErr(e));
        }
    }

    public static OpResult parseOpBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            return new OpResult(MiniJson.bool(m, "ok", false), extractMsg(m));
        } catch (Exception e) {
            return new OpResult(false, parseErr(e));
        }
    }

    private static UploadResult failUpload(String msg) { return new UploadResult(false, null, false, errOf(msg)); }
    private static boolean isErrorObj(Map<String, Object> m) { return m.containsKey("ok") && !MiniJson.bool(m, "ok", true); }
    private static String extractMsg(Map<String, Object> m) {
        String err = MiniJson.str(m, "error", "").trim();
        return !err.isEmpty() ? err : MiniJson.str(m, "message", "").trim();
    }
    private static String parseErr(Exception e) { return e == null ? "parse error" : errOf(e.getMessage()); }
    private static String errOf(String s) { return (s == null || s.trim().isEmpty()) ? "请求失败" : s.trim(); }

    private static void cleanStaleParts(File dir) {
        File[] files = dir.isDirectory() ? dir.listFiles() : null;
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - 3_600_000L;
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().startsWith("bgm_") && f.getName().endsWith(".part") && f.lastModified() < cutoff) {
                if (!f.delete()) { /* 忽略清理失败 */ }
            }
        }
    }

    private static long querySize(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[] { OpenableColumns.SIZE }, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (RuntimeException ignored) { /* 忽略无法预读大小的 Uri */ }
        return -1L;
    }

    private static long spoolUriBounded(Context ctx, Uri uri, File dst, long maxBytes) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) throw new IOException("无法打开所选音频文件");
            byte[] buf = new byte[SPOOL_BUF_BYTES];
            long total = 0L;
            for (int n; (n = in.read(buf)) != -1; ) {
                if (n == 0) continue;
                total += n;
                if (total > maxBytes) throw new IOException("音频文件过大（最大 30 MB）");
                out.write(buf, 0, n);
            }
            out.flush();
            return total;
        }
    }
}
