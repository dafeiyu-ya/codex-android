package ai.codexia;

import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

// Compiled in a separate test classpath. No real binary, user profile, network or credentials.
final class RuntimeFiles {
    final File cwd = new File(System.getProperty("java.io.tmpdir"));
    final File base=cwd;
    final java.util.Map<String,String> nativeTools=new java.util.HashMap<>();
    final String shell = "/bin/sh";
    void prepare() { /* fixture */ }
    String hostCheck() { return null; }
    void version() { /* fixture */ }
    int androidRoots() { throw new AssertionError(); }
    ProcessBuilder command(String... ignored) { return new ProcessBuilder("python3", "-u", "tests/frames.py").redirectError(ProcessBuilder.Redirect.INHERIT); }
}

public final class Trace {
    static final LinkedBlockingQueue<Session.View> updates = new LinkedBlockingQueue<>();
    static Session.View until(Predicate<Session.View> condition) throws Exception {
        for (;;) {
            Session.View v = updates.poll(6, TimeUnit.SECONDS);
            if (v == null) throw new AssertionError("no transition");
            if (v.phase == Session.Phase.FAILED) throw new AssertionError(v.diagnostics);
            if (v.diagnostics.contains("TEST-1234") || v.diagnostics.contains("PRIVATE") || v.diagnostics.contains("authUrl") || v.diagnostics.contains("authorize?")) throw new AssertionError("sensitive diagnostic");
            // Synthetic chat messages deliberately contain PRIVATE; they belong in history, never in login UI.
            if ((v.loginHelp + v.status).contains("PRIVATE") || (!v.loggedIn && v.history.contains("PRIVATE")))
                throw new AssertionError("sensitive login UI");
            if (condition.test(v)) return v;
        }
    }
    static org.json.JSONObject take(java.util.List<org.json.JSONObject> events,String op,String id)throws Exception{
        for(int i=0;i<300;i++){
            for(var e:events)if(id.equals(e.optString("id"))&&op.equals(e.optString("op")))return e;
            Thread.sleep(15);
        }
        throw new AssertionError(op+":"+id);
    }
    static Session.View ready() throws Exception { return until(v -> v.phase == Session.Phase.READY); }
    public static void main(String[] args) throws Exception {
        try (Session s = new Session(new RuntimeFiles(), false, updates::add)) {
            java.util.List<org.json.JSONObject> wire = new java.util.concurrent.CopyOnWriteArrayList<>();
            s.attach(wire::add);
            s.start(false);
            if (ready().loggedIn) throw new AssertionError();
            s.login(Session.LoginMethod.DEVICE); until(v -> v.code.equals("TEST-1234"));
            s.cancelLogin(); if (ready().loggedIn) throw new AssertionError();
            s.login(Session.LoginMethod.DEVICE); until(v -> v.phase == Session.Phase.AUTH);
            Session.View signed = ready();
            if (!signed.loggedIn || !signed.code.isEmpty()) throw new AssertionError();
            s.sendText("first PRIVATE");
            Session.View done = ready();
            if (!done.history.contains("correct!") || done.history.contains("wrong") || done.history.contains("correctcorrect")) throw new AssertionError(done.history);
            s.sendText("missing-host pocket_read_sample");
            Session.View failed = ready();
            if (!failed.status.equals("读文件验证未通过") || !failed.history.contains("未收到有效的工具调用"))
                throw new AssertionError("a completed turn is not a successful tool invocation");
            s.sendText("请调用 pocket_read_sample，只原样回复文件内容");
            Session.View result = ready();
            if (!result.status.equals("读文件验证通过") || !result.history.contains("本机文件与模型回复一致") || !result.history.contains("[本机文件] POCKET-")
                    || result.diagnostics.contains("POCKET-") || !result.diagnostics.contains("✓ pocket_read_sample · fs/readFile"))
                throw new AssertionError("missing file tool result or sensitive logging");
            s.sendText("second"); until(v -> v.phase == Session.Phase.SENDING); s.stop();
            Session.View stopped = ready();
            if (!stopped.status.equals("已停止")) throw new AssertionError(stopped.status);
            s.logout();
            Session.View out = ready();
            if (out.loggedIn || !out.history.isEmpty()) throw new AssertionError();
            s.login(Session.LoginMethod.DEVICE);
            Session.View refused = ready();
            if (!refused.status.contains("403") || !refused.authUrl.isEmpty() || !refused.code.isEmpty()) throw new AssertionError();
            s.login(Session.LoginMethod.BROWSER);
            Session.View prompt = until(v -> v.phase == Session.Phase.AUTH);
            if (!prompt.authUrl.contains("/oauth/authorize?") || !prompt.code.isEmpty()) throw new AssertionError();
            s.cancelLogin();
            if (!ready().authUrl.isEmpty()) throw new AssertionError("URL retained after cancellation");
            s.login(Session.LoginMethod.BROWSER);
            until(v -> v.phase == Session.Phase.AUTH);
            Session.View expired = ready();
            if (!expired.status.contains("超时") || !expired.authUrl.isEmpty()) throw new AssertionError("failed callback cleanup");
            s.login(Session.LoginMethod.BROWSER);
            until(v -> v.phase == Session.Phase.AUTH);
            Session.View tokenFailure = ready();
            if (!tokenFailure.status.contains("授权码换令牌 · HTTP 403") || tokenFailure.loginHelp.isEmpty()
                    || !tokenFailure.authUrl.isEmpty() || tokenFailure.loggedIn) throw new AssertionError("token refusal");
            s.login(Session.LoginMethod.BROWSER);
            until(v -> v.phase == Session.Phase.AUTH && v.loginHelp.isEmpty());
            Session.View providerRefusal = ready();
            if (!providerRefusal.status.contains("授权页回调拒绝 · HTTP 403") || providerRefusal.loggedIn)
                throw new AssertionError("provider refusal");
            s.login(Session.LoginMethod.BROWSER);
            until(v -> v.phase == Session.Phase.AUTH);
            Session.View complete = ready();
            if (!complete.loginHelp.isEmpty()) throw new AssertionError("stale issue after success");
            if (!complete.loggedIn || !complete.authUrl.isEmpty() || !complete.code.isEmpty()) throw new AssertionError("browser auth");
            File dir=new File(System.getProperty("java.io.tmpdir")).getCanonicalFile();
            String original="";
            for(int i=1;i<=3;i++){
                String id="work-"+i;
                s.workspaceTurn(Wire.obj("scope",complete.scope,"id",id,"thread",i==3?original:"","cwd",dir.getPath(),"message","relay-check:"+id),dir);
                until(v->v.phase==Session.Phase.SENDING); ready();
                StringBuilder output=new StringBuilder();String bound="";int ends=0;
                for(org.json.JSONObject ev:wire){
                    if(!id.equals(ev.optString("id")))continue;
                    if("thread".equals(ev.optString("op")))bound=ev.getString("thread");
                    if("delta".equals(ev.optString("op")))output.append(ev.getString("text"));
                    if("end".equals(ev.optString("op")))ends++;
                }
                if(bound.isEmpty()||ends!=1||!"原生工作台".contentEquals(output))throw new AssertionError("Codex relay");
                if(i==1)original=bound;
                if(i==2&&original.equals(bound))throw new AssertionError("cross-session reuse");
                if(i==3&&!original.equals(bound))throw new AssertionError("resume failed");
            }
            java.util.concurrent.LinkedBlockingQueue<WorkspaceFiles.Change> previews=new java.util.concurrent.LinkedBlockingQueue<>();
            s.reviewWith(new ProjectReview.Ui(){
                public void ask(String t,String d,java.util.function.Consumer<Boolean> cb){cb.accept(true);}
                public void cancel(){}
                public void preview(java.util.List<WorkspaceFiles.Change> changes){previews.addAll(changes);}
            });
            java.nio.file.Files.writeString(dir.toPath().resolve("trial.txt"),"old input");
            s.workspaceTurn(Wire.obj("scope",complete.scope,"id","edit","thread","","cwd",dir.getPath(),"message","document-fixture"),dir);
            until(v->v.phase==Session.Phase.SENDING);ready();
            WorkspaceFiles.Change proposal=previews.poll(3,TimeUnit.SECONDS);
            if(proposal==null || !proposal.after.equals("new input")|| !java.nio.file.Files.readString(dir.toPath().resolve("trial.txt")).equals("old input"))throw new AssertionError("workspace proposal");
            s.workspaceTurn(Wire.obj("scope",complete.scope,"id","schedule","thread","","cwd",dir.getPath(),"message","relay-check:auto","scheduled",true),dir);
            until(v->v.phase==Session.Phase.SENDING);ready();
            System.out.println("PASS: signed workspace bridge callbacks, deferred edit preview and scheduled isolation");
            if(wire.toString().contains("authUrl")||wire.toString().contains("TEST-1234"))throw new AssertionError("login leaked to gateway");
            for(String name:new String[]{"task-A","task-B"})s.workspaceTurn(Wire.obj("scope",complete.scope,"id",name,"sid",name,"cwd",dir.getPath(),"message",name),dir);
            String ticket=take(wire,"question","task-B").getString("token");
            take(wire,"plan","task-A");
            s.workspaceAnswer(Wire.obj("token",ticket,"id","task-A","answers",Wire.obj("Which language?","wrong")));
            s.workspaceAnswer(Wire.obj("token",ticket,"id","task-B","answers",Wire.obj("Which language?","Java")));
            take(wire,"end","task-B");
            String scope="";for(var e:wire)if("identity".equals(e.optString("op")))scope=e.optString("scope");
            s.workspaceSteer(Wire.obj("id","task-A","sid","task-A","scope",scope,"ticket","steer1","text","steer me"));
            if(!take(wire,"steered","task-A").getBoolean("ok"))throw new AssertionError("steer");
            s.workspaceStop("task-A");ready();
            if(!take(wire,"end","task-A").getBoolean("aborted")||!take(wire,"delta","task-B").getString("text").equals("B only")||wire.toString().contains("wrong lane"))throw new AssertionError("cross-run");
            System.out.println("PASS concurrent App Server routing, scoped answers, turn/steer and isolated stop");
            s.logout();ready();s.changeNetwork(true,true);
            Session.View fresh=until(v->v.phase==Session.Phase.AUTH);
            if(!fresh.diagnostics.contains("CONNECT")||fresh.authUrl.isEmpty()||fresh.loggedIn)throw new AssertionError("fresh login after switch");
            s.cancelLogin();ready();s.changeNetwork(false,false);until(v->v.phase==Session.Phase.STARTING);if(!ready().diagnostics.contains("直连"))throw new AssertionError("go direct");
            System.out.println("PASS: explicit network restart, fresh authorization, no token replay");
            System.out.println("PASS: Java client → workspace stream, A/B/A thread switching, no auth secrets on UI bus");
            System.out.println("PASS: synthetic file-tool exchange, offline login flows including device, callback and token exchange 403, callback timeout, cancellation, stale ID, OAuth successful completion, redaction, stream, refusal, interrupt and logout");
        }
    }
}
