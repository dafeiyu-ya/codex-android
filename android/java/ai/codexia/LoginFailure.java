package ai.codexia;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only local labels cross the diagnostic boundary. Never retain the OAuth error, URL, or request ID. */
final class LoginFailure {
    private static final String SERVER = "login server error: ";
    private static final String EXCHANGE = "token exchange failed: ";
    private static final Pattern TOKEN_HTTP = Pattern.compile("^token endpoint returned status ([45][0-9]{2})(?:\\s|:|$)");
    private static final Pattern DEVICE_HTTP = Pattern.compile("^(?:failed to request device code: )?(device code request|device auth) failed with status ([45][0-9]{2})(?:\\s|:|$)");
    private static final Pattern GENERIC_STATUS = Pattern.compile("^(?:(?:http(?:/\\d(?:\\.\\d)?)?|status)[: ]+([45][0-9]{2})\\b|403 forbidden\\b)");
    private static final String CHECK = "先不要连续重试。查看官方错误页的错误类型；不要分享链接、验证码或令牌。";
    private static final String SUPPORT = "服务拒绝了本次请求，未说明具体原因。请检查网络过滤或组织策略；如果持续出现，请向官方支持提供失败时间和阶段。";
    final String stage, reason, help;
    private LoginFailure(String stage, String reason, String help) {
        this.stage = stage; this.reason = reason; this.help = help;
    }
    String summary() { return stage + " · " + reason; }

    static LoginFailure analyze(String raw, boolean browser, boolean starting) {
        // Shape pinned to rust-v0.178.0 login/src/server.rs, oauth/error.rs and device_code_auth.rs.
        String s = raw.substring(0, Math.min(raw.length(), 16384)).trim().toLowerCase(Locale.ROOT);
        if (s.startsWith(SERVER)) s = s.substring(SERVER.length());
        String stage = starting ? (browser ? "本机回调启动" : "设备码申请") : (browser ? "浏览器登录结果" : "设备码确认");
        String http = "";
        if (browser && !starting && s.startsWith(EXCHANGE)) {
            stage = "授权码换令牌";
            s = s.substring(EXCHANGE.length());
            Matcher status = TOKEN_HTTP.matcher(s);
            if (status.find()) http = status.group(1);
        } else if (browser && !starting && s.startsWith("sign-in failed:")) {
            stage = "授权页回调拒绝";
            s = s.substring("sign-in failed:".length()).trim();
        } else if (!browser) {
            Matcher status = DEVICE_HTTP.matcher(s);
            if (status.find()) {
                stage = "device auth".equals(status.group(1)) ? "设备码轮询" : "设备码申请";
                http = status.group(2);
            }
        }
        if (http.isEmpty()) {
            Matcher status = GENERIC_STATUS.matcher(s);
            if (status.find()) http = status.group(1) == null ? "403" : status.group(1);
        }
        String prefix = http.isEmpty() ? "" : "HTTP " + http + " · ";
        if (s.contains("missing_codex_entitlement") || s.contains("codex is not enabled for your workspace"))
            return new LoginFailure("工作区权限", prefix + "工作区未启用 Codex", "请联系工作区管理员确认你的 Codex 使用权限。");
        if (s.startsWith("login is restricted to workspace") || s.startsWith("login is restricted to a specific workspace"))
            return new LoginFailure("工作区检查", "工作区不匹配", "请确认本次登录选择了组织允许的工作区。");
        if (s.startsWith("missing authorization code"))
            return new LoginFailure("授权页回调", "未收到授权码", "在同一部手机的浏览器完成授权，不要复制或手动修改回调网址。");
        if (s.startsWith("sign-in completed but credentials could not be saved locally"))
            return new LoginFailure("本机保存", "凭据未能保存", "检查手机存储空间。不要把认证文件发给他人。");
        if (s.startsWith("sign-in completed but redirecting back to codex failed"))
            return new LoginFailure("登录后跳转", "本机页面跳转失败", "请先断开并重新自检，查看账号是否已登录，不必立即再次授权。");
        if (s.startsWith("failed to start login server") || s.contains("address already in use"))
            return new LoginFailure("本机回调启动", "监听失败", "检查是否有其他登录窗口在等待回调，关闭旧流程后再试。");
        if (s.contains("login timed out") || s.contains("device auth timed out"))
            return new LoginFailure(stage, "授权等待超时", "请关闭过期的授权页。下一次授权时让 Pocket CLI 保持运行。");
        if (s.contains("device code login is not enabled"))
            return new LoginFailure(stage, "设备码登录未启用", "请核对账号或工作区的设备码权限，不要重复申请。");
        if (s.contains("unsupported_country_region_territory") || s.contains("country, region or territory not supported")
                || s.contains("country, region, or territory not supported"))
            return new LoginFailure(stage, prefix + "服务提示地区不受支持", "请核对服务支持范围。如认为识别错误，请联系官方支持。");
        if (s.contains("invalid_grant") || s.contains("authorization code has expired") || s.contains("authorization code has already been used"))
            return new LoginFailure(stage, prefix + "授权凭据无效或过期", "关闭旧的登录标签页。不要刷新或重复使用原来的回调网址。");
        if (s.contains("invalid_client") || s.contains("unauthorized_client"))
            return new LoginFailure(stage, prefix + "客户端授权被拒绝", CHECK);
        if (s.contains("cf-chl-") || s.contains("/cdn-cgi/challenge-platform/") || s.contains("<title>just a moment"))
            return new LoginFailure(stage, prefix + "收到网页验证提示", "请检查是否存在网络登录页、HTTPS 过滤或组织网关。不要复制挑战内容或浏览器 Cookie。");
        if (s.contains("<!doctype html") || s.contains("<html"))
            return new LoginFailure(stage, prefix + "返回了 HTML 页面", "尚不能确认页面来源。检查网络是否需要网页登录、是否存在过滤页面。");
        if (s.equals("access_denied") || s.contains("access denied"))
            return new LoginFailure(stage, prefix + "访问被拒绝", CHECK);
        if ("403".equals(http)) return new LoginFailure(stage, prefix + "未提供可识别的拒绝原因", SUPPORT);
        if ("429".equals(http)) return new LoginFailure(stage, prefix + "请求受限", "请暂停尝试，稍后按服务提示操作。");
        if (!http.isEmpty()) return new LoginFailure(stage, prefix + "授权请求失败", CHECK);
        if (s.contains("403 forbidden") || s.contains("status 403") || s.contains("http 403"))
            return new LoginFailure(stage, "错误提及 403，来源未确认", SUPPORT);
        if (s.contains("timed out") || s.contains("timeout")) return new LoginFailure(stage, "连接超时", CHECK);
        if (s.contains("dns") || s.contains("name resolution") || s.contains("lookup address"))
            return new LoginFailure(stage, "域名解析失败", "请检查本机网络和 DNS 设置。");
        if (s.contains("certificate") || s.contains("tls")) return new LoginFailure(stage, "证书或安全连接失败", "请检查系统时间和网络安全策略，不要关闭证书验证。");
        if (s.contains("error sending request for url") || s.contains("oauth token request failed")
                || s.contains("connection reset") || s.contains("connection refused") || s.contains("error trying to connect")) {
            return new LoginFailure(stage, "请求发送失败，未获得 HTTP 状态",
                "请检查 ai.codexia 的联网权限与当前网络。可以切换本机 DNS 后重新发起授权。不要刷新旧回调页。" );
        }
        return new LoginFailure(stage, "原因未识别", CHECK);
    }
}
