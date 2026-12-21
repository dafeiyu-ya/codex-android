package ai.codexia;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Single app-process owner. Signed UI traffic and Codex stdio never share authentication material. */
final class WorkspaceGateway {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService BOOT=Executors.newSingleThreadExecutor();
    private static volatile WorkspaceGateway current;
    private static WeakReference<MainActivity> screen=new WeakReference<>(null);
    private static CodexAccount panel;
    private static volatile String failure="";
    private final CountDownLatch listening=new CountDownLatch(1), connected=new CountDownLatch(1);
    private final Session session;
    private final WorkbenchActions actions;
    private final ReviewDialogs reviews=new ReviewDialogs();
    private static volatile boolean visible;
    static void reviewCleared(ReviewDialogs owner){
        WorkspaceGateway g=current;
        if(g!=null&&g.reviews==owner&&!g.questionWaiting&&!owner.waiting())g.actions.clearQuestion();
    }
    static void waitingReview(){
        WorkspaceGateway g=current;
        if(!visible&&g!=null&&!g.closing)g.actions.notifyTask(true);
    }
    static MainActivity visibleActivity(){
        MainActivity a=screen.get();return visible&&a!=null&&!a.isDestroyed()&&!a.isFinishing()?a:null;
    }
    static void foreground(MainActivity a,boolean on){
        if(a!=screen.get())return;
        boolean edge=visible!=on;visible=on;
        if(on)GatewayService.returned();
        WorkspaceGateway g=current;
        if(g!=null&&!g.closing){
            g.actions.foreground(on);
            if(on)g.reviews.show();
            else if(edge){
                if(g.reviews.waiting()||g.questionWaiting)g.actions.notifyTask(true);
                BOOT.execute(()->{if(current==g&&!g.closing)g.write(Wire.obj("op","background"));});
            }
        }
    }
    static void probeWork(long probe){
        WorkspaceGateway g=current;
        if(g==null||g.closing||g.node==null||!g.node.isAlive()){
            GatewayService.update(BackgroundLease.Work.NONE,probe);return;
        }
        BOOT.execute(()->{if(current==g&&!g.closing)g.write(Wire.obj("op","workStatus","probe",probe));});
    }
    private boolean questionWaiting;
    private void workStatus(JSONObject event){
        long probe=event.optLong("probe");
        MAIN.post(()->{
            if(current!=this||closing)return;
            questionWaiting=event.optBoolean("waiting");
            actions.work(event.optInt("running"),questionWaiting||reviews.waiting());
            GatewayService.update(new BackgroundLease.Work(event.optInt("running"),event.optInt("queued"),
                event.optInt("terminals"),questionWaiting||reviews.waiting(),event.optBoolean("installing"),event.optBoolean("writing")),probe);
        });
    }
    static void revokeDevices(){WorkspaceGateway g=current;if(g!=null&&!g.closing)g.session.revokeDevices();}
    static void revokeAll(){WorkspaceGateway g=current;if(g!=null&&!g.closing)g.session.revokeReads("");}
    static void undo(MainActivity a,String session){WorkspaceGateway g=current;if(g!=null)g.reviews.undo(a,session);}
    private final File workspace;
    private final Env env;
    private volatile Session.View view;
    private volatile Process node;
    private volatile boolean closing;
    private BufferedWriter writer;
    private volatile Consumer<String> progress;
    private volatile String nodeFault="";

    static void connect(MainActivity a, Consumer<String> progress, Runnable ready, Consumer<String> error) {
        screen=new WeakReference<>(a);
        Context app=a.getApplicationContext();
        BOOT.execute(()->{
            WorkspaceGateway created=null;
            try {
                WorkspaceGateway g=current;
                if(g==null||g.closing||g.node==null||!g.node.isAlive()) {
                    if(g!=null)g.close();
                    a.prepareDevkit();
                    g=new WorkspaceGateway(app,progress);created=g;current=g;
                    g.start(app);
                }
                if(!NativeHostBridge.proveGateway(true))throw new IOException("本地网关身份验证失败");
                failure="";
                MAIN.post(()->{if(screen.get()==a)ready.run();});
            } catch(Exception ex) {
                failure=ex instanceof IOException ? Wire.clip(String.valueOf(ex.getMessage()),250) : ex.getClass().getSimpleName();
                if(created!=null)created.close();
                MAIN.post(()->{if(screen.get()==a)error.accept(failure);});
            }
        });
    }
    static void onShown(MainActivity a) {
        if(visible)foreground(a,true);
    }
    static void accountPage(ai.codexia.ui.settings.SettingsHost host,ai.codexia.ui.theme.NativeTheme theme){
        MainActivity a=visibleActivity();WorkspaceGateway g=current;
        if(a==null||g==null||g.closing){host.toast("工作台未就绪");return;}
        if(panel!=null)panel.close();
        CodexAccount[] entry=new CodexAccount[1];
        entry[0]=new CodexAccount(a,g.session,host,theme,()->{if(panel==entry[0])panel=null;});
        panel=entry[0];panel.show(g.view);
    }
    static void detach(MainActivity a){
        if(screen.get()==a){foreground(a,false);if(current!=null)current.reviews.detach();screen.clear();if(panel!=null)panel.close();}
    }
    private WorkspaceGateway(Context app, Consumer<String> progress) {
        env=new Env(app);this.progress=progress;workspace=new File(env.home,"workspace");
        RuntimeFiles runtime=new RuntimeFiles(new File(env.nativeLib),app.getNoBackupFilesDir(),"/system/bin/sh","/system/bin:/system/xbin");
        Map<String,String> dev=new java.util.HashMap<>();env.apply(dev);
        for(String k:new String[]{"PREFIX","HOME","TMPDIR","TERM","LANG","CCAPP_EXEC","CCAPP_LD","CCAPP_LOADER_BIN",
                "CCAPP_LOADER_RUN","CCAPP_SHELL","CCAPP_BIONIC_PRELOAD","CCAPP_GLIBC_LIB","CCAPP_GLIBC_PRELOAD",
                "ANDROID__BUILD_VERSION_SDK","TERMUX_APP__DATA_DIR","TERMUX_APP__LEGACY_DATA_DIR",
                "TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE","NODE_OPTIONS","GOROOT"})
            if(dev.containsKey(k))runtime.nativeTools.put(k,dev.get(k));
        String loaders=dev.get("CCAPP_LOADER_BIN");
        runtime.nativeTools.put("PATH",(loaders==null?"":loaders+":")+dev.get("PATH"));
        runtime.nativeTools.put("SHELL",loaders==null?dev.get("SHELL"):new File(loaders,"bash").getPath());
        // Same protected, scoped include as the Git panel and manual terminals. No global trust wildcard.
        runtime.nativeTools.put("GIT_CONFIG_COUNT","1");
        runtime.nativeTools.put("GIT_CONFIG_KEY_0","include.path");
        runtime.nativeTools.put("GIT_CONFIG_VALUE_0",new File(env.files,"pocket-git-projects.conf").getPath());
        File cert=new File(env.usr,"etc/tls/cert.pem");
        if(cert.isFile())for(String key:new String[]{"SSL_CERT_FILE","GIT_SSL_CAINFO","CURL_CA_BUNDLE"})runtime.nativeTools.put(key,cert.getPath());
        actions=new WorkbenchActions(app,env);
        reviews.journal(new SaveJournal(new File(app.getNoBackupFilesDir(),"approved-recovery").toPath(),workspace.toPath()));
        WorkspaceFiles.platform=new AndroidFileOps();
        session=new Session(runtime,true,this::update);session.workbenchHome=env.home;session.providers(new ProviderVault(app));session.access=new DeviceAccess(app);session.basic=new DeviceTools(app);
        session.attach(this::write);session.reviewFactory(reviews::forRun);
    }
    private void update(Session.View data) {
        Session.View previous=view; view=data;
        if(data.phase==Session.Phase.READY||data.phase==Session.Phase.FAILED)connected.countDown();
        Consumer<String> progressAtUpdate=progress;
        if(progressAtUpdate!=null && (previous==null||!previous.status.equals(data.status)))progressAtUpdate.accept(data.status);
        if(previous!=null && previous.scope.equals(data.scope) && previous.phase==data.phase && previous.status.equals(data.status) && previous.loggedIn==data.loggedIn)return;
        MAIN.post(()->{
            if(current!=this || closing)return;
            if(previous!=null&&previous.loggedIn&&(!data.loggedIn||!previous.scope.equals(data.scope)))reviews.clear();
            if(data.loggedIn&&data.phase==Session.Phase.READY)reviews.account(data.scope);
            if(panel!=null)panel.update(data);
            MainActivity owner=screen.get();
            if(previous!=null && previous.loggedIn!=data.loggedIn && owner!=null)owner.refreshAccount();
        });
    }
    private void start(Context app) throws Exception {
        byte[] random=new byte[32];new SecureRandom().nextBytes(random);
        StringBuilder key=new StringBuilder();for(byte b:random)key.append(Integer.toHexString((b&255)+256).substring(1));
        NativeHostBridge.resetGatewayBoot();Env.spawnKey=key.toString();
        String boot=AppFiles.assetText(app,"app/boot.mjs");
        if(boot==null)throw new IOException("网关引导资源缺失");
        GwRuntime gw=new GwRuntime(app,env);gw.verify();
        ProcessBuilder builder=new ProcessBuilder(env.cmd(gw.node().getPath(),"--openssl-config=/dev/null",
                "--input-type=module","-e",boot,env.app.getPath(),String.valueOf(AppConfig.PORT))).directory(env.app);
        Map<String,String> vars=builder.environment();vars.clear();
        env.apply(vars);
        vars.put("CCAPP_BUILTIN_ISLAND","1");
        vars.put("POCKET_NATIVE",env.nativeLib);
        vars.put("POCKET_CLI_VERSION",Pins.VERSION);
        vars.put("CCAPP_COMP_TARGET_PKG",env.pkg);
        String childPreload=vars.get("LD_PRELOAD");
        vars.put("CCAPP_CHILD_LD_PRELOAD",childPreload);
        vars.put("LD_PRELOAD",childPreload.replace(new File(env.usr,"lib/libtermux-exec-linker-ld-preload.so").getPath(),gw.preload().getPath()));
        vars.put("LD_LIBRARY_PATH",gw.dir.getPath());
        vars.put("CCAPP_CHILD_LD_LIBRARY_PATH","");
        vars.put("CCAPP_CHILD_NODE",env.bin("node").getPath());
        vars.put("CCAPP_NODE_OPTIONS",vars.remove("NODE_OPTIONS"));
        vars.put("TERMUX_EXEC__PROC_SELF_EXE",gw.node().getPath());
        vars.put("TZ",java.util.TimeZone.getDefault().getID());
        vars.put("CCAPP_PREFIX",env.usr.getPath());vars.put("CCAPP_WORKSPACE",workspace.getCanonicalPath());
        vars.put("CCAPP_UI_HOST",Env.host());vars.put("CCAPP_SPAWN_KEY","stdin");
        vars.put("CCAPP_FILES_SHA",AppFiles.listSha(app));
        node=builder.start();writer=new BufferedWriter(new OutputStreamWriter(node.getOutputStream(),StandardCharsets.UTF_8));
        writer.write(Env.spawnKey);writer.newLine();writer.flush();
        new Thread(this::readNode,"native-workspace").start();
        new Thread(this::drainErrors,"gateway-errors").start();
        if(!listening.await(25,TimeUnit.SECONDS)||!node.isAlive())
            throw new IOException("网关启动失败："+(!nodeFault.isEmpty()?nodeFault:node.isAlive()?"等待超时":"退出码 "+node.exitValue()));
        session.start();
        // Local projects, terminals and package management are usable even if the agent is offline.
        connected.await(3,TimeUnit.SECONDS);
        progress=null;
        if(!node.isAlive()||closing)throw new IOException("本地工作台连接断开");
    }
    private void drainErrors(){
        try(BufferedReader r=new BufferedReader(new InputStreamReader(node.getErrorStream(),StandardCharsets.UTF_8))){
            for(String s; (s=r.readLine())!=null;) {
                if(listening.getCount()>0 && nodeFault.isEmpty() && !s.isBlank())nodeFault=Wire.clip(s,170);
            }
        }catch(IOException ignored){ /* peer exited */ }
    }
    private synchronized void write(JSONObject obj){
        if(closing||writer==null)return;
        if("workspaceChanged".equals(obj.optString("op"))){
            MAIN.post(()->{
                MainActivity owner=visibleActivity();
                if(current==this&&owner!=null&&!owner.hasDirtyViewer())owner.refreshDocuments();
            });return;
        }
        try{writer.write(obj.toString());writer.newLine();writer.flush();}
        catch(IOException e){if(node!=null)node.destroy();}
    }
    private void readNode(){
        try(BufferedReader r=new BufferedReader(new InputStreamReader(node.getInputStream(),StandardCharsets.UTF_8))){
            for(String line; (line=r.readLine())!=null && !closing;) {
                if(!line.startsWith("@pocket ")||line.length()>180000)continue;
                JSONObject m=new JSONObject(line.substring(8));
                switch(m.optString("op")) {
                    case "native":
                        if("recoverImages".equals(m.optString("action")))session.restoreImages(m);
                        else if("codexCatalog".equals(m.optString("action")))session.catalogAction(m);
                        else if("codexPlugins".equals(m.optString("action")))session.pluginAction(m);
                        else if("stopTerminal".equals(m.optString("action")))session.terminalStop(m);
                        else if("mcpRefresh".equals(m.optString("action")))session.refreshMcpStatus(m);
                        else actions.handle(m,this::write);
                        break;
                    case "workIsland": actions.frame(m.optJSONObject("frame"));break;
                    case "workStatus":workStatus(m);break;
                    case "taskEnded": if(!visible)actions.notifyTask(false);break;
                    case "providerLock":
                        if(m.optString("ticket").equals(providerTicket)){
                            providerGranted=m.optBoolean("ok");providerReply.countDown();
                        }break;
                    case "maintenance": activeTerminals=m.optInt("terminals");canStop=m.optBoolean("ok");if(reply!=null)reply.countDown();break;
                    case "ready": listening.countDown();break;
                    case "turn": session.workspaceTurn(m,workspace); break;
                    case "steer": session.workspaceSteer(m);break;
                    case "revokeReads": session.revokeReads(m.optString("sid"));break;
                    case "answer": session.workspaceAnswer(m);break;
                    case "questionNotice": MAIN.post(WorkspaceGateway::waitingReview);break;
                    case "stop": session.workspaceStop(m.optString("id")); break;
                    case "account": MAIN.post(()->{if(current==this&&visibleActivity()!=null)visibleActivity().showCodex();});break;
                    default:break;
                }
            }
        }catch(Exception ex){nodeFault=ex.getClass().getSimpleName();}
        finally {
            listening.countDown();connected.countDown();
            if(!closing&&current==this){
                close();
                MAIN.post(()->{
                    if(current!=this)return;
                    GatewayService.gatewayLost();
                    MainActivity a=screen.get();if(a!=null&&!a.isDestroyed())a.gatewayLost();
                });
            }
        }
    }
    private volatile String providerTicket;
    private volatile CountDownLatch providerReply;
    private volatile boolean providerGranted;
    static String mediaScope(){
        WorkspaceGateway g=current;Session.View state=g==null||g.closing?null:g.view;
        return state!=null&&state.loggedIn?state.scope:"";
    }
    static String providerEvidence(String id){
        WorkspaceGateway g=current;return g==null?"":g.session.evidence(id);
    }
    static void memory(String cwd,boolean summary,Consumer<CodexMemory.State> done){
        WorkspaceGateway g=current;String scope=mediaScope();
        if(g==null||g.closing||scope.isEmpty()||visibleActivity()==null){done.accept(null);return;}
        java.util.concurrent.atomic.AtomicBoolean pending=new java.util.concurrent.atomic.AtomicBoolean(true);
        Runnable timeout=()->{if(pending.getAndSet(false))done.accept(null);};
        MAIN.postDelayed(timeout,15000);
        g.session.memory(scope,cwd,summary,state->MAIN.post(()->{
            if(!pending.getAndSet(false))return;
            MAIN.removeCallbacks(timeout);
            done.accept(current==g&&visibleActivity()!=null&&scope.equals(mediaScope())?state:null);
        }));
    }
    static void switchMemory(CodexMemory.State from,Consumer<String> done){
        if(from==null||!from.current()){done.accept("账号已变化，请刷新");return;}
        withIdleQueue(false,(session,finish)->session.switchMemory(from,finish),done);
    }
    static void changeProviders(Session.ProviderVaultChange edit,boolean restart,Consumer<String> result){
        withIdleQueue(restart,(session,finish)->session.replaceProviders(edit,restart,finish),result);
    }
    private interface IdleEdit {void apply(Session session,Consumer<String> finish);}
    private static void withIdleQueue(boolean restart,IdleEdit operation,Consumer<String> result){
        WorkspaceGateway g=current;MainActivity a=visibleActivity();
        if(g==null||g.closing||a==null||restart&&a.hasDirtyViewer()){
            result.accept("请先保存编辑内容并等待工作台就绪");return;
        }
        BOOT.execute(()->{
            String ticket=java.util.UUID.randomUUID().toString();
            Consumer<String> finish=error->{
                g.write(Wire.obj("op","providerUnlock","ticket",ticket));
                MAIN.post(()->{if(!a.isDestroyed()&&a==screen.get())result.accept(error);});
            };
            try{
                if(g!=current||g.closing||g.reviews.saving()){finish.accept("请稍后重试");return;}
                g.providerGranted=false;g.providerReply=new CountDownLatch(1);g.providerTicket=ticket;
                g.write(Wire.obj("op","providerLock","ticket",ticket));
                if(!g.providerReply.await(5,TimeUnit.SECONDS)||!g.providerGranted||g.closing||visibleActivity()!=a){
                    finish.accept("未更改。请等待运行中和排队任务结束，或清空队列");return;
                }
                operation.apply(g.session,finish);
            }catch(Exception ex){finish.accept("未能完成更改");}
        });
    }
    private volatile int activeTerminals;
    private volatile boolean canStop;
    static void maintenance(MainActivity a,Runnable run,Consumer<String> error){
        BOOT.execute(()->{
            try{
                WorkspaceGateway g=current;
                if(g!=null&&!g.closing){
                    if(g.reviews.saving()||g.view==null||(g.view.phase!=Session.Phase.READY&&g.view.phase!=Session.Phase.FAILED))throw new IOException("请先结束当前任务或登录");
                    g.maintenanceReplyReset();
                    g.write(new JSONObject().put("op","maintenance"));
                    if(!g.reply.await(6,TimeUnit.SECONDS)||!g.canStop)throw new IOException(Tr.t(g.activeTerminals>0?"请先关闭仍在运行的终端，再更换工具包":"请等待队列、模块或组件安装完成"));
                    g.close();
                    if(g.node!=null&&!g.node.waitFor(2,TimeUnit.SECONDS))throw new IOException("网关未停止，请重启应用");
                    current=null;
                }
                MAIN.post(()->{if(!a.isDestroyed())run.run();});
            }catch(Exception ex){MAIN.post(()->error.accept(ex.getMessage()));}
        });
    }
    private volatile CountDownLatch reply;
    private void maintenanceReplyReset(){activeTerminals=0;canStop=false;reply=new CountDownLatch(1);}
    private final Object closeLock=new Object();
    private void close(){
        Process p;
        synchronized(closeLock){
            if(closing)return;
            closing=true;
            p=node;
            try{if(writer!=null)writer.close();}catch(IOException ignored){}
        }
        actions.close();MAIN.post(()->{
            reviews.shutdown();
            if(current==this||current==null)GatewayService.update(BackgroundLease.Work.NONE,0);
        });progress=null;session.close();
        if(p!=null&&p.isAlive()){
            // Closing the owner pipe asks Node to flush checkpoints, close PTYs and
            // run shutdown hooks. Give it the full descendant cleanup interval first.
            Runnable reap=()->{
                try{
                    if(p.waitFor(2600,TimeUnit.MILLISECONDS))return;
                    p.destroy();
                    if(!p.waitFor(600,TimeUnit.MILLISECONDS))p.destroyForcibly();
                }catch(InterruptedException ex){p.destroyForcibly();Thread.currentThread().interrupt();}
            };
            if(Looper.myLooper()==Looper.getMainLooper())BOOT.execute(reap);else reap.run();
        }
    }
}
