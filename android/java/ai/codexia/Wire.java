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

    static JSONArray workEnvironment(){
        return new JSONArray().put(obj("environmentId",LinuxVm.ENV,"cwd","/workspace","runtimeWorkspaceRoots",new JSONArray().put("/workspace")));
    }
    static JSONObject workPolicy(){
        return obj("type","workspaceWrite","writableRoots",new JSONArray().put("/workspace"),
            "networkAccess",false,"excludeSlashTmp",true,"excludeTmpdirEnvVar",true);
    }
    // A dedicated development thread uses a private, empty host control directory, never the phone project.
    // Resume is deliberately read-only. The ONLY write override is paired with the sole guest on turn/start.
    static JSONObject workThread(String control,String previous)throws JSONException{
        boolean resume=!previous.isEmpty();JSONObject params=start(control,true);params.remove("dynamicTools");
        params.put("developerInstructions",LinuxVm.WORK_GUIDE);
        if(resume){
            params.remove("ephemeral");params.put("threadId",previous).put("excludeTurns",true);
        }else{
            params.put("ephemeral",false).put("environments",workEnvironment()).put("sandbox","workspace-write");
            params.getJSONObject("config").put("sandbox_workspace_write",obj("network_access",false,"exclude_slash_tmp",true,"exclude_tmpdir_env_var",true));
        }
        return params;
    }
    static String checkedWorkThread(JSONObject reply,String control,String previous)throws Exception{
        if(!previous.isEmpty()){
            String actual=checkedThread(reply,control,false);
            if(!actual.equals(previous))throw new IOException("线程标识改变");
            return actual;
        }
        JSONObject box=reply.getJSONObject("sandbox"),t=reply.getJSONObject("thread");
        JSONArray roots=box.getJSONArray("writableRoots"),env=t.getJSONArray("environments");
        if(!"workspaceWrite".equals(box.getString("type"))||box.getBoolean("networkAccess")
              ||!box.getBoolean("excludeSlashTmp")||!box.getBoolean("excludeTmpdirEnvVar")
              ||roots.length()!=1||!"/workspace".equals(roots.getString(0))||env.length()!=1
              ||!"user".equals(reply.getString("approvalsReviewer"))||!"on-request".equals(reply.getString("approvalPolicy"))
              ||!control.equals(reply.getString("cwd"))||t.getBoolean("ephemeral")||!"openai".equals(reply.getString("modelProvider")))
            throw new IOException("隔离开发权限不匹配");
        JSONObject e=env.getJSONObject(0);JSONArray rw=e.getJSONArray("runtimeWorkspaceRoots");
        if(!LinuxVm.ENV.equals(e.getString("environmentId"))||!"/workspace".equals(e.getString("cwd"))
               ||rw.length()!=1||!"/workspace".equals(rw.getString(0))||t.getString("id").isEmpty())throw new IOException("副本目录不匹配");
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
