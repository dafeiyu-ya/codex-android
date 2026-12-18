package ai.codexia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 原生聊天背景纯 JVM 数据模型与几何计算（零 Android 依赖，供 ui/net、ui/shell、ui/settings 共用）。
 * - 固定满铺裁剪（cover），不提供完整显示（contain）；
 * - 软键盘弹出高度缩小时按当前宽度锁定最大高度，防止背景缩放或裁切跳动；
 * - 支持视频声音开关（默认关闭）与音量（0–100，默认 60）。
 */
public final class ChatWallpaperModels {
    public static final int DIM_MIN = 0, DIM_MAX = 85, DIM_DEFAULT = 45;
    public static final int BLUR_MIN = 0, BLUR_MAX = 20, BLUR_DEFAULT = 0;
    public static final int VOLUME_MIN = 0, VOLUME_MAX = 100, VOLUME_DEFAULT = 60;
    public static final long MAX_IMAGE_BYTES = 20L << 20;
    public static final long MAX_VIDEO_BYTES = 80L << 20;
    public static final int MAX_COUNT = 12;

    private static final Pattern ID_PATTERN = Pattern.compile("^[0-9a-f]{12}$");
    private static final List<String> SAFE_FMTS = List.of("jpg", "png", "webp", "gif", "avif", "mp4", "webm");

    private ChatWallpaperModels() {}

    public record WallpaperItem(
        String id, String name, String file, String fmt, String kind, long size, long at
    ) {
        public boolean isVideo() {
            return "video".equals(kind) || "mp4".equals(fmt) || "webm".equals(fmt);
        }
    }

    public record WallpaperList(List<WallpaperItem> items, long maxImage, long maxVideo, int count) {
        public static final WallpaperList EMPTY = new WallpaperList(List.of(), MAX_IMAGE_BYTES, MAX_VIDEO_BYTES, MAX_COUNT);
    }

    public record ChatBgConfig(
        String id, String kind, String fmt, int dim, int blur, boolean sound, int volume
    ) {
        public static final ChatBgConfig OFF = new ChatBgConfig("", "image", "", DIM_DEFAULT, BLUR_DEFAULT, false, VOLUME_DEFAULT);

        public boolean isActive() { return isValidId(id); }
        public boolean isVideo() { return "video".equals(kind); }

        public float effectiveAudioVolume() {
            if (!isActive() || !isVideo() || !sound || volume <= 0) return 0f;
            return clamp(volume, VOLUME_MIN, VOLUME_MAX) / 100f;
        }

        public ChatBgConfig withDim(int nextDim) {
            return new ChatBgConfig(id, kind, fmt, clamp(nextDim, DIM_MIN, DIM_MAX), blur, sound, volume);
        }

        public ChatBgConfig withBlur(int nextBlur) {
            return new ChatBgConfig(id, kind, fmt, dim, clamp(nextBlur, BLUR_MIN, BLUR_MAX), sound, volume);
        }

        public ChatBgConfig withSound(boolean nextSound) {
            return new ChatBgConfig(id, kind, fmt, dim, blur, nextSound, volume);
        }

        public ChatBgConfig withVolume(int nextVolume) {
            return new ChatBgConfig(id, kind, fmt, dim, blur, sound, clamp(nextVolume, VOLUME_MIN, VOLUME_MAX));
        }

        public Map<String, Object> toUiPatchValue() {
            if (!isActive()) return null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("kind", isVideo() ? "video" : "image");
            if (!fmt.isEmpty()) m.put("fmt", fmt);
            m.put("dim", clamp(dim, DIM_MIN, DIM_MAX));
            m.put("blur", clamp(blur, BLUR_MIN, BLUR_MAX));
            m.put("fit", "cover");
            m.put("sound", sound);
            m.put("volume", clamp(volume, VOLUME_MIN, VOLUME_MAX));
            return m;
        }

        public static ChatBgConfig fromItem(WallpaperItem item, ChatBgConfig prev) {
            if (item == null || !isValidId(item.id())) return OFF;
            ChatBgConfig base = prev != null ? prev : OFF;
            String kind = item.isVideo() ? "video" : "image";
            String fmt = sanitizeFmt(item.fmt());
            return new ChatBgConfig(
                item.id(), kind, fmt,
                clamp(base.dim(), DIM_MIN, DIM_MAX),
                clamp(base.blur(), BLUR_MIN, BLUR_MAX),
                item.isVideo() && base.sound(),
                clamp(base.volume(), VOLUME_MIN, VOLUME_MAX)
            );
        }

        public static ChatBgConfig parse(Object raw) {
            if (raw == null) return OFF;
            Map<String, Object> m;
            if (raw instanceof Map<?, ?>) {
                m = MiniJson.asObj(raw);
            } else if (raw instanceof String s) {
                String t = s.trim();
                if (t.isEmpty() || "null".equals(t)) return OFF;
                try { m = MiniJson.asObj(MiniJson.parse(t)); }
                catch (RuntimeException ignored) { return OFF; }
            } else {
                return OFF;
            }
            String id = MiniJson.str(m, "id", "").trim().toLowerCase(Locale.ROOT);
            if (!isValidId(id)) return OFF;
            String fmt = sanitizeFmt(MiniJson.str(m, "fmt", ""));
            String rawKind = MiniJson.str(m, "kind", "").trim().toLowerCase(Locale.ROOT);
            String kind = ("video".equals(rawKind) || "mp4".equals(fmt) || "webm".equals(fmt)) ? "video" : "image";
            int dim = clamp(MiniJson.numInt(m, "dim", DIM_DEFAULT), DIM_MIN, DIM_MAX);
            int blur = clamp(MiniJson.numInt(m, "blur", BLUR_DEFAULT), BLUR_MIN, BLUR_MAX);
            boolean sound = MiniJson.bool(m, "sound", false);
            int volume = clamp(MiniJson.numInt(m, "volume", VOLUME_DEFAULT), VOLUME_MIN, VOLUME_MAX);
            return new ChatBgConfig(id, kind, fmt, dim, blur, sound, volume);
        }
    }

    public record LockedSize(int width, int height) {}

    public record CoverTransform(float scaleX, float scaleY, float tx, float ty) {}

    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    public static String sanitizeFmt(String fmt) {
        if (fmt == null) return "";
        String f = fmt.trim().toLowerCase(Locale.ROOT);
        return SAFE_FMTS.contains(f) ? f : "";
    }

    public static List<String> knownFormats() { return SAFE_FMTS; }

    public static WallpaperItem parseItemMap(Map<String, Object> m) {
        if (m == null || m.isEmpty()) return null;
        String id = MiniJson.str(m, "id", "").trim().toLowerCase(Locale.ROOT);
        String fmt = sanitizeFmt(MiniJson.str(m, "fmt", ""));
        if (!isValidId(id) || fmt.isEmpty()) return null;
        String rawKind = MiniJson.str(m, "kind", "").trim().toLowerCase(Locale.ROOT);
        String kind = ("video".equals(rawKind) || "mp4".equals(fmt) || "webm".equals(fmt)) ? "video" : "image";
        String name = MiniJson.str(m, "name", id);
        String file = MiniJson.str(m, "file", name + "." + fmt);
        long size = Math.max(0L, MiniJson.numLong(m, "size", 0L));
        long at = Math.max(0L, MiniJson.numLong(m, "at", 0L));
        return new WallpaperItem(id, name, file, fmt, kind, size, at);
    }

    public static WallpaperList parseList(String body) {
        if (body == null || body.isEmpty()) return WallpaperList.EMPTY;
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(body));
        List<Object> rawItems = MiniJson.asArr(m.get("items"));
        List<WallpaperItem> out = new ArrayList<>(rawItems.size());
        for (Object o : rawItems) {
            WallpaperItem item = parseItemMap(MiniJson.asObj(o));
            if (item != null) out.add(item);
        }
        long maxImg = MiniJson.numLong(m, "maxImage", MAX_IMAGE_BYTES);
        long maxVid = MiniJson.numLong(m, "maxVideo", MAX_VIDEO_BYTES);
        int count = MiniJson.numInt(m, "count", MAX_COUNT);
        return new WallpaperList(Collections.unmodifiableList(out), maxImg, maxVid, count);
    }

    /**
     * 软键盘弹出时锁定背景高度：同宽（±2px 内）只取历史最大高度，避免键盘压扁/缩放/重裁壁纸；
     * 屏幕旋转或折叠屏宽度变化时立即按新宽高重锁。
     */
    public static LockedSize nextLockedSize(int prevW, int prevH, int curW, int curH) {
        if (curW <= 0 || curH <= 0) return new LockedSize(Math.max(0, prevW), Math.max(0, prevH));
        if (prevW <= 0 || Math.abs(curW - prevW) > 2) return new LockedSize(curW, curH);
        return new LockedSize(prevW, Math.max(prevH, curH));
    }

    /** 计算 TextureView 的居中满铺（CENTER_CROP）变换矩阵参数。 */
    public static CoverTransform computeCenterCrop(int viewW, int viewH, int mediaW, int mediaH) {
        if (viewW <= 0 || viewH <= 0 || mediaW <= 0 || mediaH <= 0) {
            return new CoverTransform(1f, 1f, 0f, 0f);
        }
        float viewRatio = (float) viewW / (float) viewH;
        float mediaRatio = (float) mediaW / (float) mediaH;
        float sx, sy;
        if (mediaRatio > viewRatio) {
            sx = mediaRatio / viewRatio;
            sy = 1f;
        } else {
            sx = 1f;
            sy = viewRatio / mediaRatio;
        }
        float tx = (viewW - viewW * sx) * 0.5f;
        float ty = (viewH - viewH * sy) * 0.5f;
        return new CoverTransform(sx, sy, tx, ty);
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
