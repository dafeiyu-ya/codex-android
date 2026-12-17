package dev.pocket.cli;

import java.util.LinkedHashMap;
import org.json.JSONObject;

/** Live frame reducer: final item text replaces its deltas, never appends them twice. */
final class Items {
    private final LinkedHashMap<String, String> byId = new LinkedHashMap<>();
    private int used;
    void clear() { byId.clear(); used = 0; }
    void put(String id, String text) {
        if (id.isEmpty() || (!byId.containsKey(id) && byId.size() >= 128)) return;
        used -= byId.getOrDefault(id, "").length();
        String part = Wire.clip(text, Math.max(0, 32000 - used));
        byId.put(id, part); used += part.length();
    }
    String render() { return String.join("\n", byId.values()); }
    void apply(String method, JSONObject p) {
        if (method.equals("item/agentMessage/delta")) {
            String id = p.optString("itemId");
            put(id, byId.getOrDefault(id, "") + p.optString("delta"));
            return;
        }
        if (!method.equals("item/completed") && !method.equals("item/started")) return;
        JSONObject item = p.optJSONObject("item");
        if (item == null) return;
        String id = item.optString("id");
        switch (item.optString("type")) {
            case "agentMessage":
                if (method.equals("item/completed") && !item.optString("text").isEmpty()) put(id, item.optString("text"));
                break;
            case "commandExecution":
                String text = "$ " + Wire.clip(item.optString("command"), 500) + "  ·  " + item.optString("status");
                if (!item.isNull("aggregatedOutput")) text += "\n" + Wire.clip(item.optString("aggregatedOutput"), 2000);
                put(id, text); break;
            case "fileChange": put(id, "[文件操作 · " + item.optString("status") + "]"); break;
            case "webSearch": put(id, "[检索 · " + Wire.clip(item.optString("query"), 200) + "]"); break;
            default: break;
        }
    }
}
