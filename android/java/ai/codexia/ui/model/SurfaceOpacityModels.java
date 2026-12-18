package ai.codexia.ui.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 聊天界面四组背景不透明度纯 JVM 配置模型（0–100%，默认 100% 不透明，零 Android 依赖）：
 * - topBar：顶栏 + 上下文进度条；
 * - bottomBar：底栏背景容器；
 * - inputBox：聊天主输入框填充底色（默认样式与海洋二次元样式均生效）；
 * - statusStrips：运行条 / 排队条 / 权限确认条 / 中断卡 / 待发附件条卡片底色。
 */
public final class SurfaceOpacityModels {
    public static final String PREF_KEY = "cc.surfaceOpacity";
    public static final int MIN_PCT = 0;
    public static final int MAX_PCT = 100;
    public static final int DEFAULT_PCT = 100;

    private SurfaceOpacityModels() {}

    public record OpacityConfig(int topBar, int bottomBar, int inputBox, int statusStrips) {
        public static final OpacityConfig DEFAULT = new OpacityConfig(DEFAULT_PCT, DEFAULT_PCT, DEFAULT_PCT, DEFAULT_PCT);

        public OpacityConfig {
            topBar = clampPct(topBar);
            bottomBar = clampPct(bottomBar);
            inputBox = clampPct(inputBox);
            statusStrips = clampPct(statusStrips);
        }

        public boolean isAllOpaque() {
            return topBar == MAX_PCT && bottomBar == MAX_PCT && inputBox == MAX_PCT && statusStrips == MAX_PCT;
        }

        public OpacityConfig withTopBar(int pct) { return new OpacityConfig(pct, bottomBar, inputBox, statusStrips); }
        public OpacityConfig withBottomBar(int pct) { return new OpacityConfig(topBar, pct, inputBox, statusStrips); }
        public OpacityConfig withInputBox(int pct) { return new OpacityConfig(topBar, bottomBar, pct, statusStrips); }
        public OpacityConfig withStatusStrips(int pct) { return new OpacityConfig(topBar, bottomBar, inputBox, pct); }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("top", topBar);
            m.put("bot", bottomBar);
            m.put("inp", inputBox);
            m.put("strip", statusStrips);
            return JsonWriter.stringify(m);
        }

        public static OpacityConfig parse(String raw) {
            if (raw == null || raw.isBlank()) return DEFAULT;
            try {
                Map<String, Object> m = MiniJson.asObj(MiniJson.parse(raw));
                if (m.isEmpty()) return DEFAULT;
                return new OpacityConfig(
                    MiniJson.numInt(m, "top", DEFAULT_PCT),
                    MiniJson.numInt(m, "bot", DEFAULT_PCT),
                    MiniJson.numInt(m, "inp", DEFAULT_PCT),
                    MiniJson.numInt(m, "strip", DEFAULT_PCT)
                );
            } catch (RuntimeException ignored) {
                /* 损坏的透明度偏好 JSON 安全回退为 100% 不透明 */
                return DEFAULT;
            }
        }
    }

    public static int clampPct(int pct) {
        return Math.max(MIN_PCT, Math.min(MAX_PCT, pct));
    }

    /** 按百分比缩放 ARGB 颜色的 Alpha 通道（100% 保持原样，0% 完全透明，RGB 不变）。 */
    public static int applyOpacity(int argbColor, int pct) {
        int clamped = clampPct(pct);
        if (clamped >= MAX_PCT) return argbColor;
        if (clamped <= MIN_PCT) return argbColor & 0x00FFFFFF;
        int baseAlpha = (argbColor >>> 24) & 0xFF;
        int nextAlpha = Math.max(0, Math.min(255, Math.round(baseAlpha * (clamped / 100f))));
        return (nextAlpha << 24) | (argbColor & 0x00FFFFFF);
    }
}
