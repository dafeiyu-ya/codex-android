package dev.pocket.cli;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.UUID;

/** Stable subset of the generated 0.178.0 App Server schema. No ACP, TTY or HTTP API. */
final class Wire {
    static JSONObject obj(Object... entries) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < entries.length; i += 2) o.put((String)entries[i], entries[i+1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }

    static JSONObject init() {
        return obj("clientInfo", obj("name", "pocket_cli_android", "title", "Pocket CLI", "version", "0.1.0"));
    }

    static JSONObject probe(RuntimeFiles files) {
        String canary = "probe-" + UUID.randomUUID();
        // This directory belongs exclusively to the app. Test both liveness and write denial.
        String test = "test -r ./sample.txt || exit 81; "
                + "if mkdir ./" + canary + " 2>/dev/null; then rmdir ./" + canary + "; exit 82; fi; "
                + "command -v mkdir >/dev/null || exit 83; printf POCKET_RO";
        return obj("command", new JSONArray().put(files.shell).put("-c").put(test),
                "cwd", files.cwd.getAbsolutePath(), "timeoutMs", 6000,
                "sandboxPolicy", obj("type", "readOnly", "networkAccess", false));
    }

    static boolean probePassed(JSONObject r) {
        return r != null && r.optInt("exitCode", -1) == 0 && "POCKET_RO".equals(r.optString("stdout"));
    }

    static JSONObject start(String cwd, boolean shellTested) {
        return obj("cwd", cwd, "ephemeral", true, "sandbox", "read-only", "approvalPolicy", "on-request",
                "approvalsReviewer", "user", "config", obj("features", obj("shell_tool", shellTested,
                "unified_exec", shellTested)));
    }

    static String checkedThread(JSONObject r, String cwd) throws Exception {
        JSONObject box = r.getJSONObject("sandbox");
        JSONObject thread = r.getJSONObject("thread");
        if (!"readOnly".equals(box.getString("type")) || box.getBoolean("networkAccess")
                || !"user".equals(r.getString("approvalsReviewer")) || !"on-request".equals(r.getString("approvalPolicy"))
                || !cwd.equals(r.getString("cwd")) || !thread.getBoolean("ephemeral")
                || !"openai".equals(r.getString("modelProvider")) || thread.getString("id").isEmpty())
            throw new IOException("线程权限、提供方或目录与请求不符");
        return thread.getString("id");
    }

    static JSONObject prompt(String thread, String text) {
        return obj("threadId", thread, "input", new JSONArray().put(obj("type", "text", "text", text)));
    }

    static JSONObject refuse(String method, Object id) {
        // Explicitly decline elevation rather than letting an unanswered RPC hang.
        switch (method) {
            case "item/commandExecution/requestApproval":
            case "item/fileChange/requestApproval":
                return obj("id", id, "result", obj("decision", "decline"));
            case "item/permissions/requestApproval":
                return obj("id", id, "result", obj("permissions", obj(), "scope", "turn"));
            default: return obj("id", id, "error", obj("code", -32601, "message", "Unsupported client request"));
        }
    }

    static boolean validLogin(JSONObject r) {
        return "chatgptDeviceCode".equals(r.optString("type"))
                && "https://auth.openai.com/codex/device".equals(r.optString("verificationUrl"))
                && r.optString("userCode").matches("[a-zA-Z0-9-]{6,32}") && !r.optString("loginId").isEmpty();
    }

    static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, StreamRevealText.safeCutIndex(s, max)) + "…";
    }

    static String category(String error) {
        String s = error.toLowerCase(java.util.Locale.US);
        if (s.contains("sha-256")) return "程序摘要不匹配，拒绝运行";
        if (s.contains("不可执行")) return "程序未提取或不可执行";
        if (s.contains("--version 退出码")) {
            String rc = s.substring(s.lastIndexOf(' ') + 1);
            return "--version 异常退出" + (rc.matches("-?[0-9]{1,5}") ? " / rc=" + rc : "");
        }
        if (s.contains("--version 超时")) return "--version 超时";
        if (s.contains("mount isolation")) return "挂载隔离不可用";
        if (s.contains("bwrap") || s.contains("bubblewrap") || s.contains("namespace")) return "系统沙箱不可用";
        if (s.contains("dns") || s.contains("lookup address") || s.contains("name resolution")) return "DNS 解析失败";
        if (s.contains("certificate") || s.contains("tls")) return "TLS / 证书验证失败";
        if (s.contains("429") || s.contains("rate limit")) return "请求或额度受限";
        if (s.contains("403") || s.contains("forbidden")) return "服务拒绝请求 (403)";
        if (s.contains("401") || s.contains("unauthorized")) return "需要重新授权 (401)";
        if (s.contains("timed out") || s.contains("timeout")) return "超时";
        if (s.contains("permission denied") || s.contains("error=13")) return "系统拒绝访问";
        if (s.contains("exec format") || s.contains("error=8")) return "系统无法加载该 ELF";
        if (s.contains("connect") || s.contains("sending request")) return "连接服务失败";
        return "请求失败";
    }
}
