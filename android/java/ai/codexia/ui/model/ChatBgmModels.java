package ai.codexia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 聊天背景音乐纯 JVM 数据模型（零 Android 依赖，供 ui/net、ui/shell、ui/settings 共用）。
 * - 仅 AI 运行时自动伴奏淡入淡出，下轮从上次暂停位置续播；
 * - 支持单曲循环（single）、列表顺序（list）、随机播放（shuffle）与 0–100 音量。
 */
public final class ChatBgmModels {
    public static final int VOLUME_MIN = 0, VOLUME_MAX = 100, VOLUME_DEFAULT = 55;
    public static final long MAX_AUDIO_BYTES = 30L << 20;
    public static final int MAX_COUNT = 20;
    public static final String MODE_SINGLE = "single";
    public static final String MODE_LIST = "list";
    public static final String MODE_SHUFFLE = "shuffle";

    private static final Pattern ID_PATTERN = Pattern.compile("^[0-9a-f]{12}$");
    private static final List<String> SAFE_FMTS = List.of("mp3", "m4a", "ogg", "wav", "flac");

    private ChatBgmModels() {}

    public record BgmItem(String id, String name, String file, String fmt, long size, long at) {}

    public record BgmList(List<BgmItem> items, long maxSize, int count) {
        public static final BgmList EMPTY = new BgmList(List.of(), MAX_AUDIO_BYTES, MAX_COUNT);
    }

    public record ChatBgmConfig(boolean enabled, String id, String fmt, String mode, int volume) {
        public static final ChatBgmConfig OFF = new ChatBgmConfig(false, "", "", MODE_SINGLE, VOLUME_DEFAULT);

        public boolean hasTrack() { return isValidId(id); }
        public boolean isActive() { return enabled && hasTrack(); }

        public float effectiveVolume() {
            if (!isActive() || volume <= 0) return 0f;
            return clamp(volume, VOLUME_MIN, VOLUME_MAX) / 100f;
        }

        public ChatBgmConfig withEnabled(boolean nextEnabled) {
            return new ChatBgmConfig(nextEnabled, id, fmt, normalizeMode(mode), clamp(volume, VOLUME_MIN, VOLUME_MAX));
        }

        public ChatBgmConfig withItem(BgmItem item) {
            if (item == null || !isValidId(item.id())) {
                return new ChatBgmConfig(false, "", "", normalizeMode(mode), clamp(volume, VOLUME_MIN, VOLUME_MAX));
            }
            return new ChatBgmConfig(enabled, item.id(), sanitizeFmt(item.fmt()), normalizeMode(mode), clamp(volume, VOLUME_MIN, VOLUME_MAX));
        }

        public ChatBgmConfig withMode(String nextMode) {
            return new ChatBgmConfig(enabled, id, fmt, normalizeMode(nextMode), clamp(volume, VOLUME_MIN, VOLUME_MAX));
        }

        public ChatBgmConfig withVolume(int nextVolume) {
            return new ChatBgmConfig(enabled, id, fmt, normalizeMode(mode), clamp(nextVolume, VOLUME_MIN, VOLUME_MAX));
        }

        public Map<String, Object> toUiPatchValue() {
            if (!enabled && !hasTrack() && MODE_SINGLE.equals(normalizeMode(mode)) && volume == VOLUME_DEFAULT) return null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("enabled", enabled);
            if (hasTrack()) m.put("id", id);
            if (!fmt.isEmpty()) m.put("fmt", fmt);
            m.put("mode", normalizeMode(mode));
            m.put("volume", clamp(volume, VOLUME_MIN, VOLUME_MAX));
            return m;
        }

        public static ChatBgmConfig parse(Object raw) {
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
            if (m.isEmpty()) return OFF;
            String id = MiniJson.str(m, "id", "").trim().toLowerCase(Locale.ROOT);
            if (!isValidId(id)) id = "";
            String fmt = sanitizeFmt(MiniJson.str(m, "fmt", ""));
            boolean enabled = MiniJson.bool(m, "enabled", false);
            String mode = normalizeMode(MiniJson.str(m, "mode", MODE_SINGLE));
            int volume = clamp(MiniJson.numInt(m, "volume", VOLUME_DEFAULT), VOLUME_MIN, VOLUME_MAX);
            return new ChatBgmConfig(enabled, id, fmt, mode, volume);
        }
    }

    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    public static String sanitizeFmt(String raw) {
        if (raw == null) return "";
        String f = raw.trim().toLowerCase(Locale.ROOT);
        return SAFE_FMTS.contains(f) ? f : "";
    }

    public static List<String> knownFormats() { return SAFE_FMTS; }

    public static String normalizeMode(String raw) {
        if (MODE_LIST.equals(raw)) return MODE_LIST;
        if (MODE_SHUFFLE.equals(raw)) return MODE_SHUFFLE;
        return MODE_SINGLE;
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static BgmItem parseItem(Map<String, Object> m) {
        if (m == null || m.isEmpty()) return null;
        String id = MiniJson.str(m, "id", "").trim().toLowerCase(Locale.ROOT);
        if (!isValidId(id)) return null;
        String fmt = sanitizeFmt(MiniJson.str(m, "fmt", ""));
        if (fmt.isEmpty()) return null;
        String name = MiniJson.str(m, "name", id).trim();
        if (name.isEmpty()) name = id;
        String file = MiniJson.str(m, "file", name + "." + fmt).trim();
        long size = Math.max(0L, MiniJson.numLong(m, "size", 0L));
        long at = Math.max(0L, MiniJson.numLong(m, "at", 0L));
        return new BgmItem(id, name, file, fmt, size, at);
    }

    public static BgmList parseList(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return BgmList.EMPTY;
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(rawJson));
            List<Object> rawItems = MiniJson.asArr(m.get("items"));
            List<BgmItem> out = new ArrayList<>(rawItems.size());
            for (Object o : rawItems) {
                BgmItem item = parseItem(MiniJson.asObj(o));
                if (item != null) out.add(item);
            }
            long maxSize = Math.max(1L, MiniJson.numLong(m, "maxSize", MAX_AUDIO_BYTES));
            int count = Math.max(1, MiniJson.numInt(m, "count", MAX_COUNT));
            return new BgmList(Collections.unmodifiableList(out), maxSize, count);
        } catch (RuntimeException ignored) {
            return BgmList.EMPTY;
        }
    }

    /** 解析实际要播的曲目：当前选中的仍存在则返回它，否则若列表非空则回退到首曲。 */
    public static BgmItem resolveActiveTrack(ChatBgmConfig cfg, List<BgmItem> items) {
        if (items == null || items.isEmpty()) return null;
        if (cfg != null && cfg.hasTrack()) {
            for (BgmItem it : items) if (cfg.id().equals(it.id())) return it;
        }
        return items.get(0);
    }

    /** 按播放模式决定一首播完后的下一首；single 保持当前，list 顺序循环，shuffle 避开当前曲目。 */
    public static BgmItem pickNextTrack(List<BgmItem> items, String currentId, String mode, int randomInt) {
        if (items == null || items.isEmpty()) return null;
        int n = items.size();
        int curIdx = -1;
        if (currentId != null) {
            for (int i = 0; i < n; i++) if (currentId.equals(items.get(i).id())) { curIdx = i; break; }
        }
        if (n == 1) return items.get(0);
        String norm = normalizeMode(mode);
        if (MODE_SINGLE.equals(norm)) return curIdx >= 0 ? items.get(curIdx) : items.get(0);
        if (MODE_LIST.equals(norm)) return items.get((curIdx + 1) % n);
        int pool = curIdx >= 0 ? (n - 1) : n;
        int pick = Math.floorMod(randomInt, pool);
        if (curIdx >= 0 && pick >= curIdx) pick++;
        return items.get(pick);
    }
}
