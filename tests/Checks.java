package dev.pocket.cli;

import java.io.File;
import java.io.InputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import static dev.pocket.cli.Wire.obj;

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
        if (args.length > 0) live(new File(args[0]), new File(args[1]));
        System.out.println("PASS: " + count + " checks");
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
        BlockingQueue<Session.View> updates = new LinkedBlockingQueue<>();
        try (Session s = new Session(files,false,updates::add)) {
            s.start(false);
            Session.View first = waitFor(updates,Session.Phase.READY);
            System.out.print(first.diagnostics);
            check(!first.loggedIn && !first.model.isEmpty(),"clean CLI profile");
            check(first.diagnostics.contains("thread/start"),"handshake");
            s.newThread(); waitFor(updates, Session.Phase.STARTING);
            Session.View next = waitFor(updates,Session.Phase.READY);
            check(next.history.isEmpty(),"unsubscribe and recreate");
            s.disconnect(); check(waitFor(updates,Session.Phase.IDLE).code.isEmpty(),"disconnect");
        }
    }
}
