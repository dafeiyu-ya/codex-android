package ai.codexia;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.UUID;
import java.net.URI;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/** Stable subset of the generated 0.179.0 App Server schema. No ACP, TTY or HTTP API. */
final class Wire {
    static JSONObject obj(Object... entries) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < entries.length; i += 2) o.put((String)entries[i], entries[i+1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }

    static JSONObject init() {
        return obj("capabilities", obj("experimentalApi", true), "clientInfo", obj("name", "pocket_cli_android", "title", "Pocket CLI", "version", Pins.APP_VERSION));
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
        return obj("dynamicTools", new JSONArray().put(SampleRead.spec()),
                "cwd", cwd, "ephemeral", true, "sandbox", "read-only", "approvalPolicy", "on-request",
                "approvalsReviewer", "user", "config", obj("features", obj("shell_tool", shellTested,
                "unified_exec", shellTested)));
    }

    static String checkedThread(JSONObject r, String cwd) throws Exception {
        return checkedThread(r,cwd,true);
    }
    static String checkedThread(JSONObject r, String cwd, boolean ephemeral) throws Exception {
        JSONObject box = r.getJSONObject("sandbox");
        JSONObject thread = r.getJSONObject("thread");
        if (!"readOnly".equals(box.getString("type")) || box.getBoolean("networkAccess")
                || !"user".equals(r.getString("approvalsReviewer")) || !"on-request".equals(r.getString("approvalPolicy"))
                || !cwd.equals(r.getString("cwd")) || thread.getBoolean("ephemeral")!=ephemeral
                || !"openai".equals(r.getString("modelProvider")) || thread.getString("id").isEmpty())
            throw new IOException("线程权限、提供方或目录与请求不符");
        return thread.getString("id");
    }

    // Used once only when opening an eligible project, never at process startup or on full access.
    static JSONObject workspaceCapability(RuntimeFiles files){
        String name=".cap-"+UUID.randomUUID();
        String test="test -r sample.txt && mkdir "+name+" && rmdir "+name+" && printf POCKET_WORKSPACE";
        return obj("command",new JSONArray().put(files.shell).put("-c").put(test),"timeoutMs",6000,
            "cwd",files.cwd.getAbsolutePath(),"sandboxPolicy",workspacePolicy(files.cwd.getAbsolutePath()));
    }
    static JSONObject workspacePolicy(String cwd){
        return obj("type","workspaceWrite","writableRoots",new JSONArray().put(cwd),"networkAccess",false,
            "excludeTmpdirEnvVar",true,"excludeSlashTmp",true);
    }
    static void workspaceThread(JSONObject p,java.util.Map<String,String> tools)throws JSONException{
        p.put("sandbox","workspace-write").put("approvalPolicy","on-request");
        p.getJSONObject("config").put("shell_environment_policy",obj("inherit","core","set",new JSONObject(tools)))
            .put("sandbox_workspace_write",obj("network_access",false,"exclude_tmpdir_env_var",true,"exclude_slash_tmp",true));
        p.put("developerInstructions","Use the official workspace shell and apply_patch in the selected project. Request approval for operations requiring extra permissions. Do not use the pocket document tools, read credentials or modify unrelated files. Report actual results only.");
    }
    static String checkedWorkspaceThread(JSONObject r,String cwd)throws Exception{
        JSONObject box=r.getJSONObject("sandbox"),t=r.getJSONObject("thread");
        if(!"workspaceWrite".equals(box.getString("type"))||box.getBoolean("networkAccess")||!box.optBoolean("excludeTmpdirEnvVar")||!box.optBoolean("excludeSlashTmp")
            ||!"user".equals(r.getString("approvalsReviewer"))||!"on-request".equals(r.getString("approvalPolicy"))
            ||!"openai".equals(r.getString("modelProvider"))||!cwd.equals(r.getString("cwd"))||t.getBoolean("ephemeral")||t.getString("id").isEmpty())throw new IOException("工作区策略不匹配");
        JSONArray roots=box.optJSONArray("writableRoots");
        if(roots!=null)for(int i=0;i<roots.length();i++)if(!cwd.equals(roots.getString(i)))throw new IOException("意外写入范围");
        return t.getString("id");
    }
    static void nativeThread(JSONObject p,java.util.Map<String,String> tools)throws JSONException{
        p.put("sandbox","danger-full-access").put("approvalPolicy","never");
        p.getJSONObject("config").put("shell_environment_policy",obj("inherit","core","set",new JSONObject(tools)));
        p.put("developerInstructions","Use native shell and apply_patch in the real Android project. Changes are live. Use bash for Bash syntax. Do not use pocket document or review tools. Stay on the requested task, do not inspect credentials or unrelated data. Report actual command results, never claim unverified changes.");
    }
    static String checkedNativeThread(JSONObject r,String cwd)throws Exception{
        JSONObject t=r.getJSONObject("thread");
        if(!"dangerFullAccess".equals(r.getJSONObject("sandbox").getString("type"))||!"never".equals(r.getString("approvalPolicy"))
            ||!"openai".equals(r.getString("modelProvider"))||!cwd.equals(r.getString("cwd"))
            ||t.getBoolean("ephemeral")||t.getString("id").isEmpty())throw new IOException("原生线程权限与请求不符");
        return t.getString("id");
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

    private static boolean hasLoginId(JSONObject r) {
        return r.opt("loginId") instanceof String && !r.optString("loginId").trim().isEmpty();
    }

    /** Validate the original authorize URL without reconstructing it. The CLI owns PKCE and callback. */
    static boolean validBrowserLogin(JSONObject r) {
        if (!hasLoginId(r) || !"chatgpt".equals(r.optString("type"))) return false;
        String raw = r.optString("authUrl", "");
        if (raw.length() > 8192 || !raw.startsWith("https://auth.openai.com/oauth/authorize?")) return false;
        try {
            URI uri = new URI(raw);
            if (!"auth.openai.com".equals(uri.getRawAuthority()) || uri.getRawFragment() != null
                    || !"/oauth/authorize".equals(uri.getRawPath()) || uri.getRawQuery() == null) return false;
            Map<String,String> query = new HashMap<>();
            for (String pair : uri.getRawQuery().split("&", -1)) {
                int i = pair.indexOf('=');
                if (i <= 0) return false;
                String key = pair.substring(0, i);
                if (!key.matches("[a-zA-Z0-9_]+")) return false;
                String value = URLDecoder.decode(pair.substring(i + 1), "UTF-8");
                if (query.put(key, value) != null) return false;
            }
            String callback = query.get("redirect_uri");
            return ("http://127.0.0.1:1455/auth/callback".equals(callback)
                    || "http://127.0.0.1:1457/auth/callback".equals(callback))
                && "code".equals(query.get("response_type")) && "S256".equals(query.get("code_challenge_method"))
                && !query.getOrDefault("client_id", "").isEmpty()
                && query.getOrDefault("state", "").matches("[a-zA-Z0-9_-]{43}")
                && query.getOrDefault("code_challenge", "").matches("[a-zA-Z0-9_-]{43}");
        } catch (Exception malformed) { return false; } // Never log authorization parameters.
    }

    static boolean validLogin(JSONObject r) {
        return "chatgptDeviceCode".equals(r.optString("type"))
                && "https://auth.openai.com/codex/device".equals(r.optString("verificationUrl"))
                && r.optString("userCode").matches("[a-zA-Z0-9-]{6,32}") && hasLoginId(r);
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
        if (s.contains("failed to start login server") || s.contains("address already in use")) return "本机登录回调无法启动";
        if (s.contains("device code login is not enabled")) return "设备码登录未启用";
        if (s.contains("can't read /proc/sys/kernel/overflowuid")) return "bwrap 读取 overflowuid 失败";
        if (s.contains("can't read /proc/sys/kernel/overflowgid")) return "bwrap 读取 overflowgid 失败";
        if (s.contains("network namespace") || s.contains("net namespace")) return "网络命名空间不可用";
        if (s.contains("user namespace") || s.contains("unprivileged userns")) return "用户命名空间不可用";
        if (s.contains("creating new namespace") || s.contains("create new namespace")) return "创建沙箱命名空间失败";
        if (s.contains("mount isolation")) return "挂载隔离不可用";
        if ((s.contains("bwrap") || s.contains("bubblewrap")) && (s.contains("operation not permitted") || s.contains("permission denied"))) return "系统拒绝沙箱操作";
        if (s.contains("bwrap") || s.contains("bubblewrap") || s.contains("namespace")) return "系统沙箱不可用";
        if (s.contains("dns") || s.contains("lookup address") || s.contains("name resolution")) return "DNS 解析失败";
        if (s.contains("certificate") || s.contains("tls")) return "TLS / 证书验证失败";
        if (s.contains("429") || s.contains("rate limit")) return "请求或额度受限";
        if (s.contains("device code request failed with status 403")) return "申请设备码被拒绝 (403)";
        if (s.contains("status 403") || s.contains("403 forbidden") || s.contains("http 403")) return "服务拒绝请求 (403)";
        if (s.contains("forbidden")) return "服务拒绝请求";
        if (s.contains("401") || s.contains("unauthorized")) return "需要重新授权 (401)";
        if (s.contains("timed out") || s.contains("timeout")) return "超时";
        if (s.contains("permission denied") || s.contains("error=13")) return "系统拒绝访问";
        if (s.contains("exec format") || s.contains("error=8")) return "系统无法加载该 ELF";
        if (s.contains("connect") || s.contains("sending request")) return "连接服务失败";
        return "请求失败";
    }
}
