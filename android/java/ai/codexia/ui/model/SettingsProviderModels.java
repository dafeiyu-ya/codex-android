package ai.codexia.ui.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Drawer data only. Authentication and model discovery are owned by the official Codex process. */
public final class SettingsProviderModels {
    private SettingsProviderModels() {}
    public record ProviderEntry(String id, String label, String labelEn) {
        public String localizedLabel(boolean en) { return en && !labelEn.isEmpty() ? labelEn : label; }
    }
    public record ProvidersData(String activeId, List<ProviderEntry> providers) {
        public static final ProvidersData EMPTY = new ProvidersData("", List.of());
        public ProviderEntry find(String id) {
            for (ProviderEntry item : providers) if (item.id().equals(id)) return item;
            return null;
        }
    }
    public static final class AutoCompactMath {
        public static final int MIN_TOKENS = 100_000, MAX_TOKENS = 1_000_000;
        public record ManualParseResult(Integer value, int clampedFlag) {}
        private AutoCompactMath() {}
        public static boolean isWindowKnown(int win) { return win > MIN_TOKENS; }
        public static int cap(int win) { return Math.min(Math.max(0, win), MAX_TOKENS); }
        public static int clampTokens(int tok) { return Math.max(MIN_TOKENS, Math.min(MAX_TOKENS, tok)); }
        public static int step(int win) { int span = cap(win) - MIN_TOKENS; return span <= 0 ? 1000 : Math.max(1000, (int) Math.ceil((span / 100.0) / 1000.0) * 1000); }
        public static int percentToTokens(int win, double percent) {
            int c = cap(win); if (c <= MIN_TOKENS) return MIN_TOKENS;
            double p = Math.max(0.0, Math.min(100.0, Double.isFinite(percent) ? percent : 100.0)); int st = step(win);
            return (int) Math.max(MIN_TOKENS, Math.min(c, Math.round((MIN_TOKENS + (c - MIN_TOKENS) * p / 100.0) / st) * (long) st));
        }
        public static double tokensToPercent(int win, int tok) { int c = cap(win); return c <= MIN_TOKENS ? 100.0 : Math.max(0.0, Math.min(100.0, ((Math.min(tok, c) - MIN_TOKENS) / (double) (c - MIN_TOKENS)) * 100.0)); }
        public static double sliderPercent(int win, int setTok, int defTok) { return setTok > 0 ? tokensToPercent(win, setTok) : (defTok > 0 ? tokensToPercent(win, defTok) : 100.0); }
        public static int windowPercent(int win, int tok) { return (win <= 0 || tok <= 0) ? 0 : (int) Math.round(tok * 100.0 / win); }
        public static Integer defaultAcpLine(int win) {
            if (win <= 0) return null;
            int n = (int) (Math.floor(Math.min(Math.min(win * 0.8, win - 40_000.0), MAX_TOKENS) / 1000.0) * 1000.0);
            return n >= 40_000 ? n : null;
        }
        public static ManualParseResult parseManualInput(String raw) {
            if (raw == null || raw.trim().isEmpty()) return new ManualParseResult(null, 0);
            try {
                double d = Double.parseDouble(raw.trim()); if (!Double.isFinite(d) || d <= 0.0) return new ManualParseResult(null, 0);
                long n = Math.round(d);
                return n < MIN_TOKENS ? new ManualParseResult(MIN_TOKENS, -1) : (n > MAX_TOKENS ? new ManualParseResult(MAX_TOKENS, 1) : new ManualParseResult((int) n, 0));
            } catch (NumberFormatException ignored) { /* 非数字输入按清空交回自动处理 */ return new ManualParseResult(null, 0); }
        }
        public static String formatTokens(int tok) {
            int n = Math.max(0, tok); if (n < 1000) return String.valueOf(n);
            return n < 999_500 ? String.format(java.util.Locale.US, n < 9950 ? "%.1fk" : "%.0fk", n / 1000.0) : String.format(java.util.Locale.US, "%.2fM", n / 1_000_000.0);
        }
    }

    public static ProvidersData parseProviders(String json) {
        Map<String,Object> root=MiniJson.asObj(MiniJson.parse(json));
        List<ProviderEntry> entries=new ArrayList<>();
        for (Object raw: MiniJson.asArr(root.get("providers"))) {
            Map<String,Object> item=MiniJson.asObj(raw);
            String id=MiniJson.str(item,"id","");
            if ("codex".equals(id)||id.matches("p_[a-f0-9]{32}")) {
                entries.add(new ProviderEntry(id,MiniJson.str(item,"label","Codex"),MiniJson.str(item,"labelEn","")));
            }
        }
        return new ProvidersData(MiniJson.str(root,"active","codex"),List.copyOf(entries));
    }
}
