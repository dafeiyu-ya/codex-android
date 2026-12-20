package ai.codexia;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

public final class Checks {
    private static int count;
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        count++;
    }
    public static void main(String[] args) throws Exception {
        String sample = "quote \" / fine\n{\"method\":\"turn/interrupt\"}";
        JSONObject input = Wire.prompt("t", sample);
        check(input.getJSONArray("input").getJSONObject(0).getString("text").equals(sample), "verbatim input");
        check(!input.toString().contains("\n"), "one wire line");
        JSONObject start = Wire.start("/job", false);
        check(start.getBoolean("ephemeral") && start.getString("sandbox").equals("read-only"), "ephemeral read-only");
        check(!start.getJSONObject("config").getJSONObject("features").getBoolean("shell_tool"),"no shell by default");
        check(!start.has("dynamicTools"),"no demo tools");
        JSONObject r = obj("sandbox",obj("type","readOnly","networkAccess",false),"approvalsReviewer","user",
                "approvalPolicy","on-request","cwd","/job","modelProvider","openai","thread",obj("ephemeral",true,"id","t"));
        check(Wire.checkedThread(r,"/job").equals("t"),"valid policy");
        for (String key : new String[]{"sandbox","cwd","modelProvider","approvalsReviewer","approvalPolicy"}) {
            JSONObject mutated = new JSONObject(r.toString());
            if (key.equals("sandbox")) mutated.getJSONObject(key).put("networkAccess",true);
            else mutated.put(key,"changed");
            try { Wire.checkedThread(mutated,"/job"); throw new AssertionError("accepted " + key); }
            catch (IOException expected) { count++; }
        }
        String auth = "https://auth.openai.com/oauth/authorize?response_type=code&client_id=local_test"
                + "&redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback"
                + "&scope=openid+profile&code_challenge_method=S256&code_challenge=" + "Q".repeat(43)
                + "&state=" + "X".repeat(43);
        JSONObject browser = obj("type","chatgpt", "loginId","local", "authUrl",auth);
        check(Wire.validBrowserLogin(browser), "browser callback");
        check(Wire.validBrowserLogin(browser.put("authUrl",auth.replace("1455","1457"))), "official alternate callback");
        for (String invalid : new String[] { auth.replace("https://", "http://"), auth.replace(".com/", ".com.invalid/"),
                auth.replace(".com/", ".com@invalid/"), auth.replace(".com/", ".com:8443/"), auth + "#bad",
                auth.replace("127.0.0.1", "127.0.0.2"), auth.replace("1455", "80"), auth.replace("callback", "evil"),
                auth.replace("S256","plain"), auth.replace("&state=", "&other="), auth + "&state=extra",
                auth + "&redirect_uri=http://example.invalid", auth + "&%72edirect_uri=http://example.invalid" }) {
            check(!Wire.validBrowserLogin(browser.put("authUrl",invalid)), "invalid OAuth parameter");
        }
        check(!Wire.validBrowserLogin(browser.put("authUrl",auth).put("loginId",JSONObject.NULL)), "loginId required");
        check(Wire.category("failed to start login server: address already in use").contains("回调"), "callback bind");
        check(Wire.category("bwrap: Creating new namespace failed: Operation not permitted").contains("命名空间"), "namespace failure");
        String rejected = "Login server error: Token exchange failed: token endpoint returned status 403 Forbidden: ";
        LoginFailure plain = LoginFailure.analyze(rejected + "unknown error (request id: PRIVATE)",false);
        check(plain.summary().contains("授权码换令牌 · HTTP 403") && plain.reason.contains("未提供"), "unattributed token HTTP error");
        check(!plain.summary().contains("PRIVATE"), "discard request id");
        check(LoginFailure.analyze(rejected + "Country, region or territory not supported",false).reason.contains("地区"), "explicit region");
        check(LoginFailure.analyze(rejected + "<html><title>Just a moment...</title>",false).reason.contains("验证提示"), "HTML challenge");
        check(LoginFailure.analyze(rejected + "<!DOCTYPE html><html>Unexpected content",false).reason.contains("HTML"), "unexplained HTML");
        check(LoginFailure.analyze("Login server error: Sign-in failed: 403 Forbidden",false).stage.equals("授权页回调拒绝"), "authorization page vs exchange");
        check(LoginFailure.analyze("Login server error: Login is restricted to workspace id(s) PRIVATE.",false).stage.equals("工作区检查"), "workspace policy");
        check(LoginFailure.analyze("Login server error: Codex is not enabled for your workspace.",false).stage.equals("工作区权限"), "entitlement");
        check(LoginFailure.analyze("Login server error: Sign-in completed but credentials could not be saved locally.",false).stage.equals("本机保存"), "credential storage");
        check(LoginFailure.analyze("Login server error: Missing authorization code. Sign-in could not be completed.",false).stage.equals("授权页回调"), "missing code");
        check(!LoginFailure.analyze("Login server error: Sign-in failed: id=1403499 PRIVATE",false).reason.contains("403"), "no spurious HTTP code");
        check(!LoginFailure.analyze("Login server error: 403 Forbidden",false).stage.contains("令牌"), "don't infer missing stage");
        check(LoginFailure.analyze("Token exchange failed: token endpoint returned status 400 Bad Request: invalid_grant",false).reason.contains("过期"), "invalid grant");
        for (String secret : new String[]{"https://internal.invalid/?state=PRIVATE&code=PRIVATE", "access_token=PRIVATE", "<html>PRIVATE</html>","test@PRIVATE", "PRIVATE\n✓ 伪造诊断"}) {
            LoginFailure sanitized = LoginFailure.analyze(rejected + secret,false);
            String visible = sanitized.summary() + sanitized.help;
            check(!visible.contains("PRIVATE") && !visible.contains("伪造诊断"),"fixed strings only");
        }
        for (String type : new String[]{"fileChange","commandExecution"}) {
            JSONObject deny = Wire.refuse("item/" + type + "/requestApproval", "server-id");
            check(deny.getString("id").equals("server-id") && deny.getJSONObject("result").getString("decision").equals("decline"),"approval");
        }
        check(Wire.refuse("item/permissions/requestApproval",3).getJSONObject("result").getJSONObject("permissions").length()==0,"permissions");
        check(Wire.refuse("unknown",4).getJSONObject("error").getInt("code")==-32601,"unknown");
        check(Wire.clip("A🚀bc",2).equals("A🚀…"),"don't split surrogate");
        check(!Wire.category("error sending request for url?secret=PRIVATE").contains("PRIVATE"),"redacted errors");
        LoginFailure lost = LoginFailure.analyze("Login server error: Token exchange failed: error sending request for url (https://auth.openai.com/oauth/token)",false);
        check(lost.stage.equals("授权码换令牌") && lost.reason.contains("未获得 HTTP 状态") && !lost.summary().contains("403"),"transport not 403");
        if (args.length > 0) live(new File(args[0]), new File(args[1]));
        System.out.println("PASS: " + count + " checks");
    }
    private static void live(File libs,File home)throws Exception{
        BlockingQueue<Session.View> updates=new LinkedBlockingQueue<>();
        RuntimeFiles files=new RuntimeFiles(libs,home,"/bin/sh","/usr/bin:/bin");
        try(Session session=new Session(files,false,updates::add)){
            session.start();
            for(;;){
                Session.View state=updates.poll(25,TimeUnit.SECONDS);
                check(state!=null&&state.phase!=Session.Phase.FAILED,"local official server startup");
                if(state.phase!=Session.Phase.READY)continue;
                check(!state.loggedIn&&state.authUrl.isEmpty(),"must not start automatic login");
                check(!new File(home,"demo").exists(),"no sample workspace");
                check(!new File(home,"h/.codex/sessions").exists(),"no conversation on startup");break;
            }
        }
        System.out.println("PASS: original App Server startup and account read without test conversation or login");
    }
}
