package ai.codexia;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 往外发文件：会话导出包、日志包，经系统分享面板交给别的应用。
 *
 * 自己写一个最小的 ContentProvider，不引 androidx 的 FileProvider（构建链里没有它）。
 * 不导出，只靠分享时随 Intent 发出的一次性读授权访问；只认三个目录，别的路径一概拒绝。
 */
public final class Share extends ContentProvider {
    static final String AUTH = AppConfig.APP_PKG + ".share";

    /** URI 第一段 → 允许的根目录 */
    private static File root(Context c, String name) {
        Env env = new Env(c);
        switch (name) {
            case "logs": return new File(env.files, "cache/share");
            case "exports": return new File(env.home, "exports");
            case "sexports": { File s = env.shared(); return s == null ? null : new File(s, "exports"); }
            case "camera": return Camera.dir(c);          // 拍照：系统相机往这里写（只有这个根可写）
            default: return null;
        }
    }

    /** 绝对路径 → content:// 地址；不在允许的目录里就返回 null */
    static Uri uriFor(Context c, File f) throws IOException {
        String p = f.getCanonicalPath();
        for (String r : new String[]{"logs", "exports", "sexports", "camera"}) {
            File d = root(c, r);
            if (d == null) continue;
            String dp = d.getCanonicalPath() + "/";
            if (p.startsWith(dp)) return new Uri.Builder().scheme("content").authority(AUTH).appendPath(r).appendEncodedPath(Uri.encode(p.substring(dp.length()), "/")).build();
        }
        return null;
    }

    private File fileFor(Uri u) throws FileNotFoundException {
        java.util.List<String> seg = u.getPathSegments();
        if (seg.size() < 2) throw new FileNotFoundException();
        File d = root(getContext(), seg.get(0));
        if (d == null) throw new FileNotFoundException();
        try {
            File f = new File(d, String.join("/", seg.subList(1, seg.size()))).getCanonicalFile();
            if (!f.getPath().startsWith(d.getCanonicalPath() + "/") || !f.isFile()) throw new FileNotFoundException();
            return f;
        } catch (IOException e) { throw new FileNotFoundException(); }
    }

    /** 不往外分享的：本应用的令牌与厂商密钥配置（审查 10-29 第六份 低7），Claude 登录凭据、SSH/GPG 目录、私钥与证书库（v0.5.7 独立审查 L7）。
     *  名称与路径统一转小写后匹配：/sdcard（FUSE）大小写不敏感，.SSH/ID_RSA 等大小写变体同样拦截。 */
    static boolean secret(File f) {
        String nm = f.getName().toLowerCase(Locale.ROOT), p = f.getPath().toLowerCase(Locale.ROOT);
        return nm.equals(".gateway-token") || nm.matches("ccapp-(providers|config|seed).*\\.json") || nm.equals("ccapp-key") || nm.equals("llama-api-key")
            || nm.equals(".credentials.json") || nm.matches("id_(rsa|dsa|ecdsa|ed25519)(_sk)?") || nm.matches(".*\\.(pem|key|p12|pfx|jks|keystore)")
            || nm.equals(".netrc") || nm.equals(".git-credentials")
            // Claude 的登录与设置（.claude.json 里有 OAuth 刷新令牌，settings.json 常放 ANTHROPIC_AUTH_TOKEN）、npm / pip 的令牌（审查 v0513b 低-19）
            || nm.equals(".claude.json") || nm.matches("\\.claude\\.json\\.backup.*") || p.matches(".*/\\.claude/settings(\\.local)?\\.json")
            || nm.equals(".npmrc") || nm.equals(".pypirc") || nm.equals("hosts.yml") && p.contains("/gh/")
            // 其他常见的包管理 / 数据库 / 云凭据（10-31 复核）
            || nm.equals(".yarnrc.yml") || nm.equals("pip.conf") || nm.equals(".pgpass") || nm.equals(".my.cnf") || nm.equals(".s3cfg") || nm.equals(".boto")
            || nm.equals(".terraformrc") || nm.equals("credentials.tfrc.json") || p.matches(".*/\\.m2/settings(-security)?\\.xml") || p.matches(".*/\\.gradle/gradle\\.properties")
            || p.matches(".*/\\.cargo/credentials(\\.toml)?")
            || nm.equals("auth.json") || p.contains("/.codex/") || p.contains("/.gemini/")
            || p.matches(".*/\\.(ssh|gnupg|aws|docker|kube|azure)/.*") || p.matches(".*/\\.config/gcloud/.*");
    }

    /** 路径是否在 root 目录内：同时比规范路径前缀与 (st_dev, st_ino) 目录身份，识别 /data/data/<pkg> ↔ /data/user/0/<pkg> 绑定挂载别名 */
    static boolean underDir(File cf, File root) {
        if (root == null) return false;
        try {
            String p = cf.getPath(), rp = root.getCanonicalPath();
            if (p.equals(rp) || p.startsWith(rp + "/")) return true;
        } catch (IOException ignored) {}
        try {
            android.system.StructStat rst = android.system.Os.stat(root.getPath());
            for (File cur = cf; cur != null; cur = cur.getParentFile()) {
                try {
                    android.system.StructStat cst = android.system.Os.stat(cur.getPath());
                    if (cst.st_dev == rst.st_dev && cst.st_ino == rst.st_ino) return true;
                } catch (android.system.ErrnoException ignored) {}
            }
        } catch (android.system.ErrnoException ignored) {}
        return false;
    }

    /** Allow only ordinary user files. No credential or private agent-artifact exceptions. */
    static void guard(Context c, File f) throws IOException {
        File cf = f.getCanonicalFile();
        if (secret(cf)) throw new IOException(Tr.t("这是凭据或私钥文件，不分享"));
        String p = cf.getPath();
        String pkg = c.getPackageName();
        boolean priv = p.equals("/data/data/" + pkg) || p.startsWith("/data/data/" + pkg + "/");
        if (!priv) {
            for (File d : new File[]{c.getDataDir(), c.createDeviceProtectedStorageContext().getDataDir()})
                if (underDir(cf, d)) { priv = true; break; }
        }
        if (priv) {
            Env env = new Env(c);
            boolean ok = false;
            for (File d : new File[]{new File(env.home, "workspace"), new File(env.home, "exports"), root(c, "logs"), Camera.dir(c)})
                if (underDir(cf, d)) { ok = true; break; }
            if (!ok) throw new IOException(Tr.t("应用私有目录里的这个文件不分享"));
            // 硬链接不改真实路径：工作区里一个硬链接就能指到凭据文件上（10-31 复核）。私有目录里正常的文件只有一个名字；stat 失败按拒绝处理（fail-closed）
            try { if (android.system.Os.stat(cf.getPath()).st_nlink > 1) throw new IOException(Tr.t("这个文件有多个硬链接，不分享")); }
            catch (android.system.ErrnoException e) { throw new IOException(Tr.t("无法核验文件属性，不分享"), e); }
        }
    }

    /** 保留中文与常规标点的安全分享文件名：只剔除路径分隔符、控制字符与前导点，避免把中文名洗成下划线。 */
    static String sanitizeShareName(String rawName) {
        String s = rawName == null ? "" : rawName.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 0x20 || ch == 0x7f || ch == '/' || ch == '\\' || ch == '\0') sb.append('_');
            else sb.append(ch);
        }
        s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1).trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) return "file";
        if (s.length() > 180) {
            int dot = s.lastIndexOf('.');
            String ext = (dot > 0 && s.length() - dot <= 16) ? s.substring(dot) : "";
            int keep = Math.max(1, 180 - ext.length());
            if (keep < s.length() && Character.isHighSurrogate(s.charAt(keep - 1))) keep--;
            s = s.substring(0, Math.max(1, keep)) + ext;
        }
        return s;
    }

    /** 不在允许目录里的文件（工作区、/sdcard、brain 产物）：拷一份到 exports/shared 再分享，别的应用拿到的是这一份的只读授权 */
    static File shareable(Context c, File f) throws Exception {
        if (!f.isFile()) throw new FileNotFoundException(Tr.t("文件不存在：") + f);
        File cf = f.getCanonicalFile();
        guard(c, cf);
        if (uriFor(c, cf) != null) return cf;
        long maxBytes = 512L << 20;
        java.io.FileDescriptor fd;
        try {
            fd = android.system.Os.open(cf.getPath(), android.system.OsConstants.O_RDONLY | android.system.OsConstants.O_NOFOLLOW | android.system.OsConstants.O_CLOEXEC, 0);
        } catch (android.system.ErrnoException e) {
            throw new IOException(Tr.t("无法安全打开要分享的文件"), e);
        }
        try {
            android.system.StructStat st = android.system.Os.fstat(fd);
            if (!android.system.OsConstants.S_ISREG(st.st_mode)) throw new IOException(Tr.t("只能分享普通文件"));
            if (st.st_nlink > 1) throw new IOException(Tr.t("这个文件有多个硬链接，不分享"));
            if (st.st_size > maxBytes) throw new IOException(Tr.t("文件超过 512 MB，不分享"));
            File dir = new File(new Env(c).home, "exports/shared");
            dir.mkdirs();
            // 拷出来的副本放一天就清：以前分享过什么就永远留一份
            File[] old = dir.listFiles();
            long cut = System.currentTimeMillis() - 24L * 3600 * 1000;
            if (old != null) for (File o : old) if (o.lastModified() < cut) {
                File[] in = o.isDirectory() ? o.listFiles() : null;
                if (in != null) for (File x : in) x.delete();
                o.delete();
            }
            // 每次分享一个新的子目录：同名的两次分享以前共用一个副本，后一次会把前一次接收方还没读的内容换掉（审查 v0.5.20 09-004）
            File sub;
            do { sub = new File(dir, Long.toString(System.currentTimeMillis(), 36) + "-" + Integer.toHexString(new java.security.SecureRandom().nextInt())); } while (sub.exists());
            if (!sub.mkdirs()) throw new IOException(Tr.t("建不了分享目录"));
            File dst = new File(sub, sanitizeShareName(cf.getName()));
            long copied = 0;
            try (java.io.FileInputStream in = new java.io.FileInputStream(fd);
                 java.io.FileOutputStream out = new java.io.FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) != -1; ) {
                    if (n == 0) continue;
                    copied += n;
                    if (copied > maxBytes) { dst.delete(); throw new IOException(Tr.t("文件超过 512 MB，不分享")); }
                    out.write(buf, 0, n);
                }
            }
            fd = null; // FileInputStream.close() 已关闭 fd
            return dst;
        } catch (android.system.ErrnoException e) {
            throw new IOException(Tr.t("无法核验文件属性，不分享"), e);
        } finally {
            if (fd != null) try { android.system.Os.close(fd); } catch (android.system.ErrnoException ignored) {}
        }
    }

    /** 按扩展名猜类型；猜不出就当二进制 */
    static String mimeOf(File f) { return mimeOfName(f.getName()); }
    /** 只看最后一个点后面的后缀。以前先 Uri.encode 再交给 getFileExtensionFromUrl：后者整名只认 [a-zA-Z_0-9.\-()%]，
     *  O'Reilly.pdf、report~draft.pdf、photo!.jpg 这种普通名字就取不到后缀，一律报成二进制（#147-2） */
    static String mimeOfName(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        if (ext.isEmpty() || !ext.matches("[a-z0-9]{1,16}")) return "application/octet-stream";
        String m = null;
        try {
            android.webkit.MimeTypeMap map = android.webkit.MimeTypeMap.getSingleton();
            if (map != null) m = map.getMimeTypeFromExtension(ext);
        } catch (Throwable ignored) {}
        if (m != null && !m.isEmpty()) return m;
        return switch (ext) {
            case "md", "markdown", "mdx", "txt", "log", "yaml", "yml", "toml", "ini", "cfg", "conf",
                 "sh", "bash", "zsh", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "java", "kt", "kts",
                 "c", "h", "cc", "cpp", "hpp", "go", "rs", "rb", "php", "sql", "css", "scss", "less",
                 "xml", "gradle", "properties" -> "text/plain";
            case "html", "htm" -> "text/html";
            case "csv" -> "text/csv";
            case "json" -> "application/json";
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "doc" -> "application/msword";
            case "xls" -> "application/vnd.ms-excel";
            case "ppt" -> "application/vnd.ms-powerpoint";
            case "zip" -> "application/zip";
            case "apk" -> "application/vnd.android.package-archive";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "bmp" -> "image/bmp";
            case "avif" -> "image/avif";
            case "heic" -> "image/heic";
            case "heif" -> "image/heif";
            case "svg" -> "image/svg+xml";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            case "ogg", "opus" -> "audio/ogg";
            case "m4a", "aac" -> "audio/mp4";
            case "mp4" -> "video/mp4";
            case "webm" -> "video/webm";
            case "mkv" -> "video/x-matroska";
            default -> "application/octet-stream";
        };
    }

    /** 分享面板按类型筛目标应用：text/markdown、text/x-python 这类冷门文本类型，有的应用（实测 QQ 的「发送给好友」）不接，
     *  只剩收藏 / 发到电脑。文本统一按 text/plain 报（html、csv 各家都认，保留）；接收方按文件名认格式，内容不变 */
    static String sendMime(String mime) {
        if (mime == null || mime.isEmpty()) return "application/octet-stream";
        String base = mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (base.isEmpty() || "*/*".equals(base)) return "application/octet-stream";
        return base.startsWith("text/") && !base.equals("text/html") && !base.equals("text/csv") ? "text/plain" : base;
    }

    /** 弹系统分享面板（补齐 ClipData、EXTRA_SUBJECT 与 chooser 读权限，兼容 QQ 等接收方） */
    static JSONObject send(Context c, File f, String mime) throws Exception {
        Uri u = uriFor(c, f);
        if (u == null || !f.isFile()) return new JSONObject().put("ok", false).put("message", Tr.t("这个文件不能分享：") + f);
        String resolved = (mime == null || mime.isEmpty()) ? mimeOf(f) : mime;
        Intent send = new Intent(Intent.ACTION_SEND).setType(sendMime(resolved))
            .putExtra(Intent.EXTRA_STREAM, u).putExtra(Intent.EXTRA_SUBJECT, f.getName())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(android.content.ClipData.newRawUri(f.getName(), u));
        Intent chooser = Intent.createChooser(send, f.getName()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (!(c instanceof android.app.Activity)) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(chooser);
        return new JSONObject().put("ok", true).put("file", f.getPath());
    }

    // ── ContentProvider ────────────────────────────────────────────────
    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if ("r".equals(mode)) {
            // 交出去之前照「分享」的规矩再查一遍（凭据、私有目录、硬链接），不只看在不在分享根下面（11-03 审查 L-12）
            File f = fileFor(uri);
            try { guard(getContext(), f); } catch (IOException e) { throw new FileNotFoundException(e.getMessage()); }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        // 只有拍照目录可写：相机按 EXTRA_OUTPUT 写进我们事先建好的空文件
        if (uri.getPathSegments().size() == 2 && "camera".equals(uri.getPathSegments().get(0)))
            return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.parseMode(mode));
        throw new FileNotFoundException("只读");
    }

    @Override public Cursor query(Uri uri, String[] proj, String sel, String[] args, String sort) {
        File f;
        try { f = fileFor(uri); } catch (FileNotFoundException e) { return null; }
        String[] cols = proj != null ? proj : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
        }
        c.addRow(row);
        return c;
    }

    @Override public String getType(Uri uri) {
        // 和发出去时 Intent 里写的类型同一套（月报 PNG、PDF 以前在这里都报成二进制，按类型打开的接收方会被系统拒掉，#147-3）
        return mimeOfName(uri.getLastPathSegment());
    }
    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
