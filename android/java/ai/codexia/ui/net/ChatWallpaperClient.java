package ai.codexia.ui.net;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.ChatWallpaperModels;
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
 * 聊天背景网关客户端与本地文件解析器（/api/wallpapers、/api/wallpapers/del）。
 * 零 View / WebView 依赖；与网关同属本应用 files/home/wallpapers，可直接解析本地文件供原生图/视频渲染。
 */
public final class ChatWallpaperClient {
    private static final long MAX_UPLOAD_BYTES = ChatWallpaperModels.MAX_VIDEO_BYTES;
    private static final long SPOOL_HEADROOM_BYTES = 96L << 20;
    private static final int SPOOL_BUF_BYTES = 64 * 1024;
    private static final int TIMEOUT_FAST_MS = 10_000;
    private static final int TIMEOUT_UPLOAD_MS = 180_000;

    public record ListResult(boolean ok, ChatWallpaperModels.WallpaperList data, String error) {}
    public record UploadResult(boolean ok, ChatWallpaperModels.WallpaperItem item, boolean duplicate, String error) {}
    public record OpResult(boolean ok, String message) {}

    private ChatWallpaperClient() {}

    public static ListResult fetchList(Context ctx) {
        DevBridgeClient.FetchResult r = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/wallpapers", TIMEOUT_FAST_MS);
        return r.ok() ? parseListBody(r.body()) : new ListResult(false, ChatWallpaperModels.WallpaperList.EMPTY, errOf(r.error()));
    }

    /** 流式暂存并上传图片（≤ 20 MB）或视频（≤ 80 MB）至 /api/wallpapers?name=... */
    public static UploadResult upload(Context ctx, Uri uri, String displayName) {
        if (ctx == null || uri == null) return failUpload("empty uri");
        File part = null;
        try {
            NativeHostBridge.checkNotOwnPrivateUri(ctx, uri);
            String safeName = (displayName == null || displayName.trim().isEmpty())
                ? NativeHostBridge.readContentDisplayName(ctx, uri) : displayName.trim();
            if (safeName == null || safeName.isEmpty()) safeName = "wallpaper";
            if (querySize(ctx, uri) > MAX_UPLOAD_BYTES) return failUpload("背景文件过大（图片 ≤ 20 MB，视频 ≤ 80 MB）");

            File spoolDir = new File(ctx.getCacheDir(), "upload_tmp");
            cleanStaleParts(spoolDir);
            if (!spoolDir.isDirectory() && !spoolDir.mkdirs()) throw new IOException("无法创建临时上传目录");
            if (spoolDir.getUsableSpace() < SPOOL_HEADROOM_BYTES) throw new IOException("存储空间不足");

            part = new File(spoolDir, "wp_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ".part");
            long total = spoolUriBounded(ctx, uri, part, MAX_UPLOAD_BYTES);
            if (total <= 0L) return failUpload("文件为空");

            final File prepared = part;
            DevBridgeClient.FetchResult res = DevBridgeClient.postStreamWithSha256(
                ctx, "/api/wallpapers?name=" + Uri.encode(safeName),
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
        if (!ChatWallpaperModels.isValidId(id)) return new OpResult(false, "invalid wallpaper id");
        DevBridgeClient.FetchResult r = DevBridgeClient.postJsonWithAutoRefresh(
            ctx, "/api/wallpapers/del", Map.of("id", id), TIMEOUT_FAST_MS);
        return r.ok() ? parseOpBody(r.body()) : new OpResult(false, errOf(r.error()));
    }

    /** 解析本应用 files/home/wallpapers/<id>.<fmt> 本地路径，零网络开销。 */
    public static File resolveLocalFile(Context ctx, String id, String fmtHint) {
        if (ctx == null || !ChatWallpaperModels.isValidId(id)) return null;
        File filesDir = ctx.getFilesDir();
        if (filesDir == null) return null;
        File dir = new File(new File(filesDir, "home"), "wallpapers");
        if (!dir.isDirectory()) return null;
        String hint = ChatWallpaperModels.sanitizeFmt(fmtHint);
        if (!hint.isEmpty()) {
            File exact = new File(dir, id + "." + hint);
            if (exact.isFile() && exact.length() > 0L) return exact;
        }
        for (String ext : ChatWallpaperModels.knownFormats()) {
            if (ext.equals(hint)) continue;
            File cand = new File(dir, id + "." + ext);
            if (cand.isFile() && cand.length() > 0L) return cand;
        }
        return null;
    }

    // ── Pure-JVM Testable Parsers ────────────────────────────────────────────

    public static ListResult parseListBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            if (isErrorObj(m)) return new ListResult(false, ChatWallpaperModels.WallpaperList.EMPTY, extractMsg(m));
            return new ListResult(true, ChatWallpaperModels.parseList(body), "");
        } catch (Exception e) {
            return new ListResult(false, ChatWallpaperModels.WallpaperList.EMPTY, parseErr(e));
        }
    }

    public static UploadResult parseUploadBody(String body) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            if (!MiniJson.bool(m, "ok", false)) return failUpload(extractMsg(m));
            ChatWallpaperModels.WallpaperItem item = ChatWallpaperModels.parseItemMap(MiniJson.asObj(m.get("item")));
            return item == null ? failUpload("invalid wallpaper response")
                : new UploadResult(true, item, MiniJson.bool(m, "dup", false), "");
        } catch (Exception e) {
            return failUpload(parseErr(e));
        }
    }

    public static OpResult parseOpBody(String body) {
        if (body == null || body.isEmpty()) return new OpResult(true, "");
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
            boolean ok = m.containsKey("ok") ? MiniJson.bool(m, "ok", false) : MiniJson.str(m, "error", "").isEmpty();
            String msg = rawMsg(m);
            return new OpResult(ok, ok ? msg : errOf(msg));
        } catch (Exception e) {
            return new OpResult(false, parseErr(e));
        }
    }

    // ── Internal Helpers ─────────────────────────────────────────────────────

    private static long spoolUriBounded(Context ctx, Uri uri, File dest, long maxBytes) throws IOException {
        byte[] buf = new byte[SPOOL_BUF_BYTES];
        long total = 0L;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(dest)) {
            if (in == null) throw new IOException("无法读取该文件");
            for (int n; (n = in.read(buf)) != -1; ) {
                if (n == 0) continue;
                if (n > maxBytes - total) throw new IOException("背景文件过大（图片 ≤ 20 MB，视频 ≤ 80 MB）");
                out.write(buf, 0, n);
                total += n;
            }
        }
        return total;
    }

    private static long querySize(Context ctx, Uri uri) {
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) return new File(uri.getPath()).length();
        try (Cursor c = ctx.getContentResolver().query(uri, new String[] { OpenableColumns.SIZE }, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) { /* Provider 不支持 SIZE 列时由流式上限拦截 */ }
        return -1L;
    }

    private static void cleanStaleParts(File spoolDir) {
        File[] files = spoolDir.isDirectory() ? spoolDir.listFiles() : null;
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - (2L * 3600L * 1000L);
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().startsWith("wp_") && f.getName().endsWith(".part") && f.lastModified() < cutoff) {
                if (!f.delete()) { /* 忽略清理失败 */ }
            }
        }
    }

    private static UploadResult failUpload(String err) { return new UploadResult(false, null, false, errOf(err)); }
    private static boolean isErrorObj(Map<String, Object> m) { return (m.containsKey("ok") && !MiniJson.bool(m, "ok", false)) || !MiniJson.str(m, "error", "").isEmpty(); }
    private static String rawMsg(Map<String, Object> m) { String s = MiniJson.str(m, "message", ""); return s.isEmpty() ? MiniJson.str(m, "error", "") : s; }
    private static String extractMsg(Map<String, Object> m) { return errOf(rawMsg(m)); }
    private static String errOf(String s) { return (s == null || s.isEmpty()) ? NativeHostBridge.t("失败") : s; }
    private static String parseErr(Exception e) { return e.getMessage() == null ? "parse error" : e.getMessage(); }
}
