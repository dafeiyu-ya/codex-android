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
    boolean verifiedHost() { return true; }
    int androidRoots() { throw new AssertionError(); }
    ProcessBuilder command(String... ignored) { ProcessBuilder pb=new ProcessBuilder("python3", "-u", "tests/frames.py").redirectError(ProcessBuilder.Redirect.INHERIT);
        pb.environment().put("CODEX_HOME",new File(base,".codex").getAbsolutePath());return pb; }
}

public final class Trace {
    static final LinkedBlockingQueue<Session.View> updates = new LinkedBlockingQueue<>();
    static Session.View until(Predicate<Session.View> condition) throws Exception {
        for (;;) {
            Session.View v = updates.poll(6, TimeUnit.SECONDS);
            if (v == null) throw new AssertionError("no transition");
            if (v.phase==Session.Phase.FAILED)throw new AssertionError(v.status);
            if((v.loginHelp+v.status).contains("PRIVATE"))throw new AssertionError("raw login failure leaked");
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
            s.start();if(ready().loggedIn)throw new AssertionError();
            s.login();until(v->v.phase==Session.Phase.AUTH);s.cancelLogin();
            if(!ready().authUrl.isEmpty())throw new AssertionError("canceled URL retained");
            for(int i=0;i<3;i++){
                s.login();until(v->v.phase==Session.Phase.AUTH);Session.View failed=ready();
                if(failed.loggedIn||failed.loginHelp.isEmpty()||!failed.authUrl.isEmpty())throw new AssertionError("stale approval");
            }
            s.login();until(v->v.phase==Session.Phase.AUTH);Session.View complete=ready();
            if(!complete.loggedIn||!complete.authUrl.isEmpty()||!complete.loginHelp.isEmpty())throw new AssertionError("browser auth");
            if(wire.toString().contains("PRIVATE")||wire.toString().contains("authUrl"))throw new AssertionError("auth on gateway");
            if(args.length>0&&args[0].equals("--account")){
                s.logout();if(ready().loggedIn)throw new AssertionError("logout");
                System.out.println("PASS: browser-only cancel, stale result rejection, timeout, callback error, re-login, redaction, logout");return;
            }
            File dir=new File(System.getProperty("java.io.tmpdir")).getCanonicalFile();
            File moved=java.nio.file.Files.createDirectory(dir.toPath().resolve("moved")).toFile();
            String original="";
            for(int i=1;i<=3;i++){
                String id="work-"+i;
                s.workspaceTurn(Wire.obj("scope",complete.scope,"id",id,"thread",i==3?original:"","previousCwd",i==3?dir.getPath():"","cwd",i==3?moved.getPath():dir.getPath(),"message","relay-check:"+id),dir);
                until(v->v.phase==Session.Phase.SENDING); ready();
                StringBuilder output=new StringBuilder();String bound="";int ends=0;
                for(org.json.JSONObject ev:wire){
                    if(!id.equals(ev.optString("id")))continue;
                    if("thread".equals(ev.optString("op")))bound=ev.getString("thread");
                    if("delta".equals(ev.optString("op")))output.append(ev.getString("text"));
                    if("end".equals(ev.optString("op")))ends++;
                }
                if(bound.isEmpty()||ends!=1||!"原生工作台".contentEquals(output))throw new AssertionError("Codex relay");
                int pictures=0,starts=0;
                for(var event:wire)if(id.equals(event.optString("id"))){
                    if("activity".equals(event.optString("op"))&&"image".equals(event.optString("stage")))starts++;
                    if("note".equals(event.optString("op"))&&event.optString("text").contains("正在生成图片"))throw new AssertionError("transient image state in chat");
                }
                if(starts!=(i<3?1:0))throw new AssertionError("image activity");
                for(var e:wire)if(id.equals(e.optString("id"))&&"generatedImage".equals(e.optString("op"))){
                    pictures++;if(GeneratedMedia.read(dir,complete.scope,e.getString("path"),1024).length<16)throw new AssertionError("missing result");
                }
                if(pictures!=(i<3?1:0)||wire.toString().contains("iVBORw0KGgo"))throw new AssertionError("media routing");
                if(i==1)original=bound;
                if(i==2&&original.equals(bound))throw new AssertionError("cross-session reuse");
                if(i==3&&!original.equals(bound))throw new AssertionError("resume failed");
            }
            var mem=new java.util.concurrent.CompletableFuture<CodexMemory.State>();
            s.memory(complete.scope,moved.getPath(),false,mem::complete);
            var off=mem.get(3,TimeUnit.SECONDS);if(off==null||off.enabled())throw new AssertionError("unexpected memory state");
            var switched=new java.util.concurrent.CompletableFuture<String>();s.switchMemory(off,switched::complete);
            if(!switched.get(3,TimeUnit.SECONDS).isEmpty())throw new AssertionError("toggle");
            var summary=new java.util.concurrent.CompletableFuture<CodexMemory.State>();s.memory(complete.scope,moved.getPath(),true,summary::complete);
            var status=summary.get(3,TimeUnit.SECONDS);
            if(!status.enabled()||!"private-summary-fixture".equals(status.summary())||wire.toString().contains("private-summary-fixture")||status.toString().contains("private-summary-fixture"))throw new AssertionError("memory disclosure");
            var otherScope=new java.util.concurrent.CompletableFuture<CodexMemory.State>();s.memory("other",moved.getPath(),true,otherScope::complete);
            if(otherScope.get(3,TimeUnit.SECONDS)!=null)throw new AssertionError("memory scope");
            var previous=new java.util.concurrent.CompletableFuture<CodexMemory.State>();s.memory(complete.scope,new File(dir,"unopened").getPath(),true,previous::complete);
            if(previous.get(3,TimeUnit.SECONDS).summary()!=null)throw new AssertionError("unopened directory");
            System.out.println("PASS memory toggle confirmation, scoped thread read, private summary excluded from gateway");
            System.out.println("PASS stale warm resume, same-thread settings update, directory readback and turn binding");
            System.out.println("PASS protocol image event, deferred original read, deduplication, no stale image or raw payload on gateway");
            java.util.concurrent.LinkedBlockingQueue<WorkspaceFiles.Change> previews=new java.util.concurrent.LinkedBlockingQueue<>();
            s.reviewWith(new ProjectReview.Ui(){
                public void ask(String t,String d,java.util.function.Consumer<Boolean> cb){cb.accept(true);}
                public void cancel(){}
                public void preview(java.util.List<WorkspaceFiles.Change> changes){previews.addAll(changes);}
            });
            File project=java.nio.file.Files.createDirectory(dir.toPath().resolve("project")).toFile();
            java.nio.file.Files.writeString(project.toPath().resolve("trial.txt"),"old input");
            s.workspaceTurn(Wire.obj("scope",complete.scope,"id","edit","mode","plan","thread","","cwd",project.getPath(),"message","document-fixture"),dir);
            until(v->v.phase==Session.Phase.SENDING);ready();
            WorkspaceFiles.Change proposal=previews.poll();
            if(proposal!=null|| !java.nio.file.Files.readString(project.toPath().resolve("trial.txt")).equals("old input"))throw new AssertionError("read-only plan accepted an edit");
            s.workspaceTurn(Wire.obj("scope",complete.scope,"id","schedule","thread","","cwd",dir.getPath(),"message","relay-check:auto","scheduled",true),dir);
            until(v->v.phase==Session.Phase.SENDING);ready();
            System.out.println("PASS: signed workspace bridge callbacks, plan-mode edit rejection and legacy isolation");
            if(wire.toString().contains("authUrl"))throw new AssertionError("login leaked to gateway");
            for(String name:new String[]{"task-A","task-B"})s.workspaceTurn(Wire.obj("scope",complete.scope,"id",name,"sid",name,"mode","plan","cwd",dir.getPath(),"message",name),dir);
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
            // An EOF after acknowledgement is not authorization to replay a turn.
            s.workspaceTurn(Wire.obj("scope",scope,"id","lost","sid","lost","mode","plan","cwd",dir.getPath(),"message","transport-loss"),dir);
            take(wire,"accepted","lost");
            if(!take(wire,"end","lost").optBoolean("disconnected"))throw new AssertionError("missing transport loss");
            until(v->v.phase==Session.Phase.STARTING);if(ready().loggedIn)throw new AssertionError("silent login");
            if(wire.stream().filter(e->e.optString("id").equals("lost")&&e.optString("op").equals("accepted")).count()!=1)throw new AssertionError("duplicate start");
            System.out.println("PASS local process EOF, one acknowledged start, interrupted result and reconnect with no implicit login or turn");
        }
    }
}
