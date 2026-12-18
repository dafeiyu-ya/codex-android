package ai.codexia;

import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
        check(!start.getJSONObject("config").getJSONObject("features").getBoolean("shell_tool"),"fail closed on probe");
        check(!Wire.probePassed(obj("exitCode", 82, "stdout", "POCKET_RO")), "write enabled");
        check(!Wire.probePassed(obj("exitCode", 0, "stdout", "")), "missing canary");
        check(Wire.probePassed(obj("exitCode", 0, "stdout", "POCKET_RO")), "clean probe");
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
        JSONObject device = obj("type","chatgptDeviceCode","loginId","id","userCode","TEST-1234",
                "verificationUrl","https://auth.openai.com/codex/device");
        check(Wire.validLogin(device), "device auth");
        device.put("verificationUrl","https://auth.openai.com.invalid/codex/device");
        check(!Wire.validLogin(device), "malicious host");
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
        check(!Wire.validBrowserLogin(device) && !Wire.validLogin(browser), "login modes stay separate");
        check(Wire.category("failed to request device code: device code request failed with status 403 Forbidden").contains("申请设备码"), "device stage");
        check(Wire.category("failed to start login server: address already in use").contains("回调"), "callback bind");
        check(Wire.category("bwrap: Creating new namespace failed: Operation not permitted").contains("命名空间"), "namespace failure");
        String rejected = "Login server error: Token exchange failed: token endpoint returned status 403 Forbidden: ";
        LoginFailure plain = LoginFailure.analyze(rejected + "unknown error (request id: PRIVATE)", true, false);
        check(plain.summary().contains("授权码换令牌 · HTTP 403") && plain.reason.contains("未提供"), "unattributed token HTTP error");
        check(!plain.summary().contains("PRIVATE"), "discard request id");
        check(LoginFailure.analyze(rejected + "Country, region or territory not supported",true,false).reason.contains("地区"), "explicit region");
        check(LoginFailure.analyze(rejected + "<html><title>Just a moment...</title>",true,false).reason.contains("验证提示"), "HTML challenge");
        check(LoginFailure.analyze(rejected + "<!DOCTYPE html><html>Unexpected content",true,false).reason.contains("HTML"), "unexplained HTML");
        check(LoginFailure.analyze("Login server error: Sign-in failed: 403 Forbidden",true,false).stage.equals("授权页回调拒绝"), "authorization page vs exchange");
        check(LoginFailure.analyze("Login server error: Login is restricted to workspace id(s) PRIVATE.",true,false).stage.equals("工作区检查"), "workspace policy");
        check(LoginFailure.analyze("Login server error: Codex is not enabled for your workspace.",true,false).stage.equals("工作区权限"), "entitlement");
        check(LoginFailure.analyze("Login server error: Sign-in completed but credentials could not be saved locally.",true,false).stage.equals("本机保存"), "credential storage");
        check(LoginFailure.analyze("Login server error: Missing authorization code. Sign-in could not be completed.",true,false).stage.equals("授权页回调"), "missing code");
        check(LoginFailure.analyze("device auth failed with status 403 Forbidden",false,false).stage.equals("设备码轮询"), "device polling");
        check(LoginFailure.analyze("failed to request device code: device code request failed with status 403 Forbidden",false,true).summary().contains("设备码申请 · HTTP 403"), "device sign in start");
        check(!LoginFailure.analyze("Login server error: Sign-in failed: id=1403499 PRIVATE",true,false).reason.contains("403"), "no spurious HTTP code");
        check(!LoginFailure.analyze("Login server error: 403 Forbidden",true,false).stage.contains("令牌"), "don't infer missing stage");
        check(LoginFailure.analyze("Token exchange failed: token endpoint returned status 400 Bad Request: invalid_grant",true,false).reason.contains("过期"), "invalid grant");
        for (String secret : new String[]{"https://internal.invalid/?state=PRIVATE&code=PRIVATE", "access_token=PRIVATE", "<html>PRIVATE</html>","test@PRIVATE", "PRIVATE\n✓ 伪造诊断"}) {
            LoginFailure sanitized = LoginFailure.analyze(rejected + secret,true,false);
            String visible = sanitized.summary() + sanitized.help;
            check(!visible.contains("PRIVATE") && !visible.contains("伪造诊断"),"fixed strings only");
        }
        for (String type : new String[]{"fileChange","commandExecution"}) {
            JSONObject deny = Wire.refuse("item/" + type + "/requestApproval", "server-id");
            check(deny.getString("id").equals("server-id") && deny.getJSONObject("result").getString("decision").equals("decline"),"approval");
        }
        check(Wire.refuse("item/permissions/requestApproval",3).getJSONObject("result").getJSONObject("permissions").length()==0,"permissions");
        check(Wire.refuse("unknown",4).getJSONObject("error").getInt("code")==-32601,"unknown");
        Items items = new Items();
        for (String chunk : new String[]{"答","复"}) items.apply("item/agentMessage/delta",obj("itemId","m","delta",chunk));
        check(items.render().equals("答复"),"stream");
        items.apply("item/completed",obj("item",obj("type","agentMessage","id","m","text","答复！")));
        check(items.render().equals("答复！"),"authoritative final");
        items.apply("item/completed",obj("item",obj("type","reasoning","id","x","text","secret")));
        check(!items.render().contains("secret"),"ignore internal payload");
        check(Wire.clip("A🚀bc",2).equals("A🚀…"),"don't split surrogate");
        check(!Wire.category("error sending request for url?secret=PRIVATE").contains("PRIVATE"),"redacted errors");
        byte[] token=LocalDnsTunnel.ascii("Basic demo");
        String ok = "CONNECT chatgpt.com:443 HTTP/1.1\r\nProxy-Authorization: Basic demo\r\n\r\n";
        check("chatgpt.com".equals(LocalDnsTunnel.allowed(ok,token)),"allowed host");
        for (String bad : new String[]{"localhost:443","chatgpt.com:80","api.openai.com.invalid:443","::1:443","user@chatgpt.com:443"})
            check(LocalDnsTunnel.allowed(ok.replace("chatgpt.com:443",bad),token)==null,"forbidden target");
        try (LocalDnsTunnel tunnel = new LocalDnsTunnel(); Socket socket = new Socket("127.0.0.1",URI.create(tunnel.endpoint()).getPort())) {
            socket.setSoTimeout(3000); socket.getOutputStream().write(LocalDnsTunnel.ascii(ok));
            check(new String(socket.getInputStream().readNBytes(12),StandardCharsets.US_ASCII).startsWith("HTTP/1.1 403"),"no token");
        }
        check(Wire.category("bwrap: Can't read /proc/sys/kernel/overflowuid: Permission denied").contains("overflowuid"),"bwrap kernel reason");
        check(Wire.category("bwrap: Can't read /proc/sys/kernel/overflowgid: Permission denied").contains("overflowgid"),"bwrap group reason");
        LoginFailure lost = LoginFailure.analyze("Login server error: Token exchange failed: error sending request for url (https://auth.openai.com/oauth/token)",true,false);
        check(lost.stage.equals("授权码换令牌") && lost.reason.contains("未获得 HTTP 状态") && !lost.summary().contains("403"),"transport not 403");
        int[] attempts={0};
        java.net.InetAddress v6=java.net.InetAddress.getByName("2606:4700:4700::1111"),v4=java.net.InetAddress.getByName("1.1.1.1");
        try(Socket test=LocalDnsTunnel.connectPublic(new java.net.InetAddress[]{v6,java.net.InetAddress.getLoopbackAddress(),v4},(a,t)->{
            attempts[0]++;if(a.equals(v6))throw new java.net.ConnectException();
            if(!a.equals(v4))throw new AssertionError("non-public address");return new Socket();
        })){check(attempts[0]==2,"dual stack fallback");}
        try{LocalDnsTunnel.connectPublic(new java.net.InetAddress[]{java.net.InetAddress.getLoopbackAddress()},(a,t)->new Socket());throw new AssertionError();}
        catch(java.net.UnknownHostException expected){count++;}
        testSample();
        if (args.length > 0) live(new File(args[0]), new File(args[1]));
        System.out.println("PASS: " + count + " checks");
    }
    private static JSONObject sampleParams() {
        return obj("threadId","t","turnId","u","callId","c","tool",SampleRead.NAME,"arguments",obj());
    }
    private static void testSample() throws Exception {
        Path dir = Files.createTempDirectory("sample-check");
        Path file;
        try (SampleRead read = new SampleRead(dir.toFile())) {
            file = Path.of(read.readParams().getString("path"));
            check(!read.accept(sampleParams(),"wrong","u"),"other thread");
            check(!read.accept(sampleParams(),"t","stale"),"old turn");
            check(!read.accept(sampleParams().put("arguments",obj("path","../other")),"t","u"),"no caller paths");
            check(!read.accept(sampleParams().put("tool","other"),"t","u"),"no other tool");
            check(!read.accept(sampleParams().put("namespace","other"),"t","u"),"no namespace");
            check(read.accept(sampleParams(),"t","u"),"valid sample call");
            check(!read.accept(sampleParams(),"t","u"),"one use only");
            check(read.validate(obj("dataBase64","***"))==null,"bad encoding");
            check(read.validate(obj("dataBase64","d3Jvbmc="))==null,"reject stale bytes");
            String text = read.validate(obj("dataBase64",Base64.getEncoder().encodeToString(Files.readAllBytes(file))));
            check(text.equals(Files.readString(file)) && text.startsWith("POCKET-"),"test file read");
            read.observe(obj("type","dynamicToolCall","text",text));
            check(!read.verified() && !read.outcome().contains("一致"),"tool output alone cannot be proof");
            read.observe(obj("type","agentMessage","text",text));
            check(read.verified() && read.outcome().contains("一致"),"independent message match");
        }
        check(!Files.exists(file),"remove sample");
        Files.delete(dir);
    }
    private static JSONObject request(BufferedReader reader, PrintWriter writer, String method, int id, JSONObject params) throws Exception {
        writer.println(obj("method",method,"id",id,"params",params));
        for (String line; (line=reader.readLine()) != null;) {
            JSONObject frame=new JSONObject(line);
            if (!frame.has("method") && frame.optInt("id",-1)==id) return frame.getJSONObject("result");
        }
        throw new AssertionError("CLI closed before " + method);
    }
    private static void liveRead(RuntimeFiles files) throws Exception {
        Process p=files.command("app-server","--stdio").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (SampleRead read = new SampleRead(files.cwd);
             BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(p.getOutputStream(), true, StandardCharsets.UTF_8)) {
            request(reader,writer,"initialize",1,Wire.init());
            writer.println(obj("method","initialized","params",obj()));
            String cwd=files.cwd.getCanonicalPath();
            String thread=Wire.checkedThread(request(reader,writer,"thread/start",2,Wire.start(cwd,false)),cwd);
            check(read.accept(sampleParams().put("threadId",thread),thread,"u"),"bind to original thread");
            String value=read.validate(request(reader,writer,"fs/readFile",3,read.readParams()));
            check(value!=null && value.startsWith("POCKET-"),"real App Server file read");
            System.out.println("PASS: real CLI read-only thread/start with dynamicTools and fs/readFile on random fixture (no model request)");
        } finally { if (!p.waitFor(3,TimeUnit.SECONDS)) p.destroyForcibly(); }
    }
    private static Session.View waitFor(BlockingQueue<Session.View> queue, Session.Phase phase) throws Exception {
        for (;;) {
            Session.View v = queue.poll(60, TimeUnit.SECONDS);
            if (v == null || v.phase == Session.Phase.FAILED) throw new AssertionError(v == null ? "timeout" : v.diagnostics);
            if (v.phase == phase) return v;
        }
    }
    private static void live(File nativeDir, File home) throws Exception {
        RuntimeFiles files = new RuntimeFiles(nativeDir,home,"/bin/sh","/usr/bin:/bin");
        try { RuntimeFiles.verify(files.bwrap, Pins.CODEX); throw new AssertionError("wrong binary passed"); }
        catch (IOException expected) { count++; }
        check(files.host.getName().equals("codex-code-mode-host") && files.host.getParentFile().equals(files.binary.getParentFile()),"sibling path");
        RuntimeFiles missing = new RuntimeFiles(home,home,"/bin/sh","/usr/bin:/bin");
        check(missing.hostCheck()!=null,"missing host detected");
        try { RuntimeFiles.verify(files.host, Pins.CODEX); throw new AssertionError("host hash mismatch allowed"); }
        catch (IOException expected) { count++; }
        BlockingQueue<Session.View> updates = new LinkedBlockingQueue<>();
        try (Session s = new Session(files,false,updates::add)) {
            s.start(false);
            Session.View first = waitFor(updates,Session.Phase.READY);
            System.out.print(first.diagnostics);
            check(first.hostReady,"host gRPC stdio unavailable");
            check(!first.loggedIn && !first.model.isEmpty(),"clean CLI profile");
            check(first.diagnostics.contains("thread/start"),"handshake");
            s.newThread(); waitFor(updates, Session.Phase.STARTING);
            Session.View next = waitFor(updates,Session.Phase.READY);
            check(next.history.isEmpty(),"unsubscribe and recreate");
            s.disconnect(); check(waitFor(updates,Session.Phase.IDLE).code.isEmpty(),"disconnect");
        }
        liveRead(files);
    }
}
