package ai.codexia;

import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** One serialized owner for process, transport and UI state, independent of Activity recreation. */
final class Session implements Closeable {
    enum Phase { IDLE, STARTING, READY, AUTH, SENDING, RUNNING, STOPPING, FAILED }
    static final class View {
        final Phase phase;
        final String status,authUrl,loginHelp,scope,plan;
        final boolean loggedIn,api;
        View(Session s){
            api=s.api();scope=s.accountScope;phase=s.phase;status=s.status;plan=s.plan;
            authUrl=s.authUrl;loggedIn=s.loggedIn;loginHelp=s.loginHelp;
        }
    }
    private interface Reply { void take(JSONObject result, String error) throws Exception; }
    private interface Action { void run() throws Exception; }
    private final ScheduledThreadPoolExecutor loop = new ScheduledThreadPoolExecutor(1);
    private final RuntimeFiles files;
    java.io.File workbenchHome;
    private java.io.File engineHome;
    private boolean rootsActive,catalogWriting;
    private final boolean android;
    private final Consumer<View> observer;
    private final Map<Integer, Reply> pending = new HashMap<>();
    private final Map<Integer, ScheduledFuture<?>> timers = new HashMap<>();
    private final LinkedHashSet<String> finished = new LinkedHashSet<>();
    private Phase phase = Phase.IDLE;
    private String status = "尚未启动", login = "", model = "", plan = "";
    // An authorization link lives only until the matching login completes or is cancelled.
    private String authUrl = "", loginHelp = "";
    private int loginStartId = -1;
    private ScheduledFuture<?> authTimer;
    private boolean loggedIn,hostReady;
    private int nextId, generation;
    private long lastEngineRetry;
    private String retryProvider,retryScope;
    interface ReviewFactory { ProjectReview.Ui create(String sid,String id,String cwd); }
    private ReviewFactory reviewFactory;
    void reviewWith(ProjectReview.Ui ui){reviewFactory=ui::scope;}
    void reviewFactory(ReviewFactory factory){reviewFactory=factory;}
    private String accountScope="";
    private String endpoint="",provider="codex",apiScope="",defaultModel="";
    private org.json.JSONArray available=new org.json.JSONArray();
    private ProviderConfig.Source source;
    private volatile String verifiedProvider="",modelEvidence="",toolEvidence="";
    String evidence(String id){
        if(!id.equals(verifiedProvider))return "未验证推理和工具调用";
        return "本次连接 · 最近推理："+(modelEvidence.isEmpty()?"未验证":modelEvidence)+"\n最近成功工具："+(toolEvidence.isEmpty()?"未验证":toolEvidence);
    }
    void providers(ProviderConfig.Source s){source=s;}
    private boolean api(){return !ProviderConfig.CHAT.equals(provider);}
    private String expectedProvider(){return api()?provider:"openai";}
    private void configure(ProcessBuilder b)throws Exception{
        verifiedProvider="";modelEvidence="";toolEvidence="";
        if(source==null)return;
        JSONObject db=source.read();available=ProviderConfig.summaries(db);provider=db.getString("active");
        if(!api())return;
        ProviderConfig selected=new ProviderConfig(db.getJSONObject("profiles").getJSONObject(provider));
        selected.apply(b,files.base);endpoint=selected.url;apiScope=selected.scope;defaultModel=selected.model;models=selected.catalog();
    }
    private void bindProvider(JSONObject params,String requested)throws Exception{
        params.put("modelProvider",expectedProvider());
        if(!api())return;
        String chosen=requested.isEmpty()?defaultModel:requested;
        params.put("model",chosen);
        JSONObject cfg=params.getJSONObject("config"),policy=cfg.optJSONObject("shell_environment_policy");
        if(policy==null){policy=obj("inherit","core");cfg.put("shell_environment_policy",policy);}
        policy.put("exclude",new org.json.JSONArray().put("POCKET_PROVIDER_*"));
    }
    private boolean configuredModel(String id){
        for(int i=0;i<models.length();i++)if(id.equals(models.optJSONObject(i).optString("id")))return true;
        return false;
    }
    // The gateway holds its queue admission lock until this serialized state transition completes.
    void replaceProviders(ProviderVaultChange change,boolean restart,Consumer<String> done){
        action(()->{
            if(catalogWriting||!running.isEmpty()||phase!=Phase.READY&&phase!=Phase.FAILED){done.accept("请先结束任务或授权操作");return;}
            try{change.commit();available=ProviderConfig.summaries(source.read());}
            catch(Exception e){done.accept(e instanceof ProviderConfig.Invalid?e.getMessage():"未能安全保存提供商配置");return;}
            if(restart){
                shutdown();loggedIn=false;model="";loginHelp="";
                step(Phase.STARTING,"正在切换模型提供商…");start();
            }else signal();
            done.accept("");
        });
    }
    interface ProviderVaultChange { void commit() throws Exception; }
    private org.json.JSONArray models=new org.json.JSONArray();
    private Consumer<JSONObject> relay;
    void attach(Consumer<JSONObject> sink) { relay=sink; }
    private void signal() {
        if(relay!=null) relay.accept(obj("op","identity","loggedIn",loggedIn,"ready",phase==Phase.READY||!running.isEmpty(),"documents",hostReady&&reviewFactory!=null,"shell",false,
            "scope",loggedIn?accountScope:"","model",model,"models",models,"provider",provider,"providers",available));
    }
    private Process proc;
    private BufferedWriter input;
    private volatile boolean closed;

    Session(RuntimeFiles files, boolean android, Consumer<View> observer) {
        this.files = files; this.android = android; this.observer = observer;
        loop.setRemoveOnCancelPolicy(true);
    }
    private void step(Phase state,String text){phase=state;status=text;if(!closed)observer.accept(new View(this));signal();}
    private void action(Action action) {
        if (closed) return;
        loop.execute(() -> {
            if (closed) return;
            try { action.run(); }
            catch (Exception e) { fail("异常 / " + e.getClass().getSimpleName() + " · " + Wire.category(e.toString())); }
        });
    }
    void start() {
        action(() -> {
            if (proc != null) return;
            models=new org.json.JSONArray();
            loggedIn=hostReady=false;login=model=plan="";finished.clear();
            step(Phase.STARTING,"正在连接 Codex…");
            files.prepare();
            TurnMedia.cleanOrphans(files.base);
            hostReady=files.verifiedHost();
            if(android)files.androidRoots();
            ProcessBuilder pb = files.command("app-server", "--stdio");
            try{configure(pb);}catch(Exception unavailable){fail("提供商配置或密钥不可用，未自动切换。请检查接口设置");return;}
            if(retryProvider!=null){
                boolean same=retryProvider.equals(provider)&&(!api()||apiScope.equals(retryScope));
                retryProvider=retryScope=null;
                if(!same){fail("提供商配置已变化，请手动重新连接");return;}
            }
            engineHome=new java.io.File(pb.environment().get("CODEX_HOME"));rootsActive=catalogWriting=false;
            Process p = pb.start(); proc = p;
            int current = ++generation;
            input = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            new Thread(() -> drain(p.getErrorStream()), "cli-stderr").start();
            new Thread(() -> read(p, current), "cli-stdout").start();
            rpc("initialize", Wire.init(), (r, e) -> {
                if (e != null) { fail(e); return; }
                send(obj("method", "initialized", "params", obj()));
                if(!api()){readAccount();return;}
                rpc("config/read",obj("includeLayers",false),(reply,problem)->{
                    JSONObject cfg=reply==null?null:reply.optJSONObject("config");
                    JSONObject entries=cfg==null?null:cfg.optJSONObject("model_providers");
                    JSONObject effective=entries==null?null:entries.optJSONObject(provider);
                    if(problem!=null||effective==null||!provider.equals(cfg.optString("model_provider"))
                        ||!endpoint.equals(effective.optString("base_url"))||!"responses".equals(effective.optString("wire_api"))
                        ||effective.optBoolean("requires_openai_auth")){
                        fail("官方配置返回的服务或协议与选择不符，已停止");return;
                    }
                    readAccount();
                });
            });
        });
    }
    private static void drain(InputStream stream) {
        try (InputStream in = stream) {
            byte[] buf = new byte[4096];
            while (in.read(buf) != -1) { /* Do not store or print sensitive stderr. */ }
        } catch (IOException ignored) { /* The child may already have stopped. */ }
    }
    private void read(Process p, int gen) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            // An inline generated image can exceed the old 4 MiB line budget. Read in chunks and
            // discard the large buffer immediately instead of holding it for the life of the engine.
            StringBuilder line=new StringBuilder();char[] chunk=new char[16384];int n;
            while(!closed&&(n=reader.read(chunk))!=-1){
                for(int offset=0;offset<n;){
                    int stop=offset;while(stop<n&&chunk[stop]!='\n')stop++;
                    if(line.length()+stop-offset>18*1024*1024)throw new IOException("oversize");
                    line.append(chunk,offset,stop-offset);offset=stop+1;
                    if(stop==n||line.length()==0)continue;
                    JSONObject msg=new JSONObject(line.toString());
                    if(line.capacity()>1048576)line=new StringBuilder();else line.setLength(0);
                    loop.submit(()->{if(!closed&&generation==gen)receive(msg);return null;}).get();
                }
            }
            String exit = p.waitFor(800, TimeUnit.MILLISECONDS) ? " · rc=" + p.exitValue() : "";
            action(() -> { if (gen == generation) lostTransport("CLI 已断开" + exit); });
        } catch (Exception bad) {
            action(() -> {
                if(gen!=generation)return;
                if(bad instanceof IOException&&!p.isAlive())lostTransport("CLI 已断开");
                else fail("协议中断 · " + bad.getClass().getSimpleName());
            });
        }
    }
    // Only an unexpected exit of an authenticated local process can schedule a
    // single reconnect. No task is replayed, and protocol or policy failures stay failed.
    private void lostTransport(String reason){
        long now=System.nanoTime();
        if(closed||!loggedIn||accountScope.isEmpty()||catalogWriting||phase==Phase.AUTH||phase==Phase.STARTING
                ||lastEngineRetry!=0&&now-lastEngineRetry<TimeUnit.MINUTES.toNanos(1)){
            fail(reason);return;
        }
        lastEngineRetry=now;
        String selected=provider,scope=accountScope;
        shutdown();loggedIn=false;
        int ticket=generation;
        step(Phase.STARTING,"Codex 已断开，正在恢复本地连接…");
        loop.schedule(()->{
            if(closed||generation!=ticket||proc!=null||phase!=Phase.STARTING)return;
            retryProvider=selected;retryScope=scope;start();
        },1200,TimeUnit.MILLISECONDS);
    }
    private void send(JSONObject frame) throws IOException {
        input.write(frame.toString()); input.write('\n'); input.flush();
    }
    private int rpc(String method, JSONObject params, Reply reply) throws IOException {
        final int id = ++nextId;
        pending.put(id, reply);
        timers.put(id, loop.schedule(() -> {
            if(method.equals("thread/memory/read")||method.startsWith("skills/")||method.equals("experimentalFeature/list")||method.equals("thread/images/read")||method.equals("config/read")||method.equals("config/value/write")){
                timers.remove(id);Reply cb=pending.remove(id);if(cb!=null)try{cb.take(null,"timeout");}catch(Exception err){fail("官方服务响应超时");}return;
            }
            if(method.equals("mcpServerStatus/list")){
                timers.remove(id);Reply cb=pending.remove(id);
                if(cb!=null)try{cb.take(null,"timeout");}catch(Exception ignored){}return;
            }
            if(method.startsWith("thread/backgroundTerminals/")){
                timers.remove(id);Reply cb=pending.remove(id);if(cb!=null)try{cb.take(null,"后台任务响应超时");}catch(Exception ignored){}return;
            }
            if(method.startsWith("plugin/")||method.equals("config/value/write")){
                timers.remove(id);pending.remove(id);return;
            }
            if ("model/list".equals(method)) {
                timers.remove(id); pending.remove(id);return;
            }
            if (pending.containsKey(id)) fail(method + " · 等待超时");
        }, method.equals("thread/memory/read")||method.startsWith("skills/")||method.equals("experimentalFeature/list")||method.equals("thread/images/read")?10:method.equals("mcpServerStatus/list")?26:45, TimeUnit.SECONDS));
        send(obj("method", method, "params", params, "id", id));
        return id;
    }
    private void receive(JSONObject msg) throws Exception {
        String method = msg.optString("method");
        if (method.isEmpty()) {
            int id = msg.getInt("id");
            Reply callback = pending.remove(id);
            if (callback == null) return;
            timers.remove(id).cancel(false);
            JSONObject err = msg.optJSONObject("error");
            if (id == loginStartId) {
                loginStartId = -1;
                if (err != null) {
                    loginFailed(err.optString("message"),true);
                    return;
                }
            }
            if (err == null) callback.take(msg.getJSONObject("result"), null);
            else callback.take(null, Wire.category(err.optString("message")) + " / RPC " + err.optInt("code"));
            return;
        }
        if (msg.has("id")) {
            JSONObject q=msg.optJSONObject("params");Object request=msg.get("id");
            Lane lane=q==null?null:subscribed.get(q.optString("threadId"));
            if(lane!=null){lane.request(method,request,q);return;}
            if(method.equals("item/tool/requestUserInput")){send(obj("id",request,"result",obj("answers",obj())));return;}
            if(method.equals("item/tool/call")){send(WorkspaceFiles.reply(request,false,"Not available"));return;}
            send(Wire.refuse(method,request));return;
        }
        JSONObject params = msg.optJSONObject("params");
        if (params == null) return;
        if (method.equals("account/login/completed")) {
            if (login.isEmpty() || !login.equals(params.optString("loginId"))) return;
            if (!params.optBoolean("success")) {
                loginFailed(params.optString("error"),false);
            } else {
                clearLogin();
                step(Phase.STARTING, "更新账号状态…"); readAccount();
            }
            return;
        }
        if (!api() && method.equals("account/rateLimits/updated") && loggedIn && relay!=null) {
            JSONObject r=params.optJSONObject("rateLimits");
            if(r!=null){
                JSONObject limits=obj("at",System.currentTimeMillis());
                for(String name:new String[]{"primary","secondary"}) {
                    JSONObject w=r.optJSONObject(name);if(w==null||w.isNull("usedPercent"))continue;
                    int mins=w.optInt("windowDurationMins");if(mins!=300&&mins!=10080)continue;
                    double percent=w.optDouble("usedPercent",-1);if(percent<0||percent>100)continue;
                    limits.put(mins==300?"fiveHour":"sevenDay",obj("used",percent,"remaining",100-percent,"resetsAt",w.optLong("resetsAt",0)));
                }
                if(limits.length()>1)relay.accept(obj("op","limits","limits",limits));
            }
            return;
        }
        if (!api() && method.equals("account/updated") && loggedIn && params.isNull("authMode") && phase != Phase.STARTING) {
            loggedIn = false; fail("授权已失效，请重新连接"); return;
        }
        Lane lane=subscribed.get(params.optString("threadId"));
        if(lane!=null){lane.event(method,params);return;}
    }
    /** Authentication never creates a model thread. Workspace lanes own thread/start and resume. */
    private void readAccount() throws IOException {
        rpc("account/read",obj("refreshToken",false),(reply,error)->{
            if(error!=null){fail("无法读取账户状态 · "+error);return;}
            memoryThreads.clear();projectGrants.clear();nativeGrants.clear();plan="";
            JSONObject account=reply.optJSONObject("account");
            if(api()){
                if(reply.optBoolean("requiresOpenaiAuth",true)||account!=null){fail("提供商与认证方式不一致");return;}
                loggedIn=true;accountScope=apiScope;model=defaultModel;verifiedProvider=provider;
                step(Phase.READY,"接口已就绪");return;
            }
            loggedIn=account!=null;
            accountScope=CodexTurn.scope(reply);models=new org.json.JSONArray();model="";
            if(!loggedIn){step(Phase.READY,"未登录");return;}
            String type=account.optString("planType","");
            if(type.matches("[a-zA-Z][a-zA-Z0-9_-]{0,27}")&&!type.equals("unknown")&&!type.equals("null"))
                plan=Character.toUpperCase(type.charAt(0))+type.substring(1);
            step(Phase.READY,"已登录");
            final String scope=accountScope;
            rpc("model/list",obj("limit",100),(catalog,problem)->{
                if(problem!=null||!loggedIn||!scope.equals(accountScope))return;
                org.json.JSONArray list=catalog.optJSONArray("data");if(list==null)return;
                org.json.JSONArray visible=new org.json.JSONArray();
                for(int i=0;i<list.length();i++){
                    JSONObject m=list.optJSONObject(i);if(m==null||m.optBoolean("hidden"))continue;
                    String id=m.optString("model",m.optString("id"));if(id.isEmpty())continue;
                    if(m.optBoolean("isDefault"))model=id;
                    org.json.JSONArray efforts=new org.json.JSONArray(),choices=m.optJSONArray("supportedReasoningEfforts");
                    for(int k=0;choices!=null&&k<choices.length();k++){
                        JSONObject choice=choices.optJSONObject(k);String name=choice==null?"":choice.optString("reasoningEffort");
                        if(!name.isEmpty())efforts.put(name);
                    }
                    visible.put(obj("id",id,"name",m.optString("displayName",id),"efforts",efforts,"inputModalities",m.optJSONArray("inputModalities")));
                }
                models=visible;signal();
            });
        });
    }
    private void loginFailed(String raw,boolean starting){
        LoginFailure failure=LoginFailure.analyze(raw,starting);clearLogin();
        loginHelp=failure.help;step(Phase.READY,failure.reason);
    }
    void login(){
        action(()->{
            if(api()||phase!=Phase.READY||loggedIn)return;
            loginHelp="";step(Phase.STARTING,"准备登录…");
            loginStartId=rpc("account/login/start",obj("type","chatgpt"),(r,e)->{
                if(e!=null||!Wire.validBrowserLogin(r)){fail("授权链接校验失败，已停止登录");return;}
                login=r.getString("loginId");authUrl=r.getString("authUrl");
                step(Phase.AUTH,"等待浏览器授权");
                authTimer=loop.schedule(this::cancelLogin,615,TimeUnit.SECONDS);
            });
        });
    }
    void retryConnection(){action(()->{if(phase==Phase.FAILED&&proc==null)start();});}
    private void clearLogin() {
        if (authTimer != null) authTimer.cancel(false);
        authTimer = null;
        loginStartId = -1;
        login = authUrl = loginHelp = "";
    }
    void cancelLogin() {
        action(() -> {
            if (phase != Phase.AUTH) return;
            String cancel = login;
            clearLogin();
            step(Phase.STARTING, "取消登录…");
            rpc("account/login/cancel", obj("loginId", cancel), (r,e) -> {
                if (e != null) { fail("取消登录失败，已断开"); return; }
                readAccount();
            });
        });
    }
    void logout() {
        action(() -> {
            if (api() || phase != Phase.READY || !loggedIn) return;
            step(Phase.STARTING, "正在退出…");
            rpc("account/logout", null, (r,e) -> {
                if (e != null) { fail("退出失败 · " + e); return; }
                loggedIn = false; readAccount();
            });
        });
    }
    /** The CLI process owns all threads. No mutable turn fields are shared between workspace lanes. */
    private final Map<String,ProjectReview.Grant> projectGrants=new java.util.LinkedHashMap<>();
    record DeviceInfo(String lease,String source,String text){}
    record ExecResult(int code,String text){}
    interface BasicAccess {
        void register(org.json.JSONArray tools);
        boolean enabled(String name);
        void execute(String name,JSONObject args,String cwd,java.util.function.BooleanSupplier live,Consumer<JSONObject> done);
    }
    BasicAccess basic;
    interface Access {
        void execute(String lease,AndroidCommand command,boolean confirmed,java.util.function.BooleanSupplier live,Consumer<ExecResult> done);
        void device(String expected,Consumer<DeviceInfo> done);
        boolean trusted(String id);
        boolean remember(String id);
    }
    Access access;
    static final String DEVICE=AndroidCommand.NAME;
    private record NativeGrant(String account,String path,Object directory,String thread,String servers){}
    private final Map<String,NativeGrant> nativeGrants=new java.util.LinkedHashMap<>();
    void revokeDevices(){action(()->{
        nativeGrants.entrySet().removeIf(e->e.getValue().servers().startsWith("insane:"));
        for(Lane lane:java.util.List.copyOf(running.values()))if(lane.run.insane())lane.stopRun();
    });}
    void revokeReads(String sid){
        action(()->{
            if(sid.isEmpty())nativeGrants.clear();else nativeGrants.remove(sid);
            if(sid.isEmpty())projectGrants.clear();else projectGrants.remove(sid);
            for(Lane lane:java.util.List.copyOf(running.values()))if(sid.isEmpty()||lane.run.session.equals(sid)){
                if(lane.review!=null)lane.review.revoke();
                if(!lane.run.scheduled)lane.stopRun();
            }
        });
    }
    // Retry only a failed unsubscribe on this same stdio connection. Never replay a turn.
    private final java.util.Set<String> releaseUncertain=new java.util.HashSet<>();
    private final Map<String,Lane> running=new HashMap<>(),subscribed=new HashMap<>();
    private final class Lane {
        final CodexTurn run;
        String tid="",turnId="";
        boolean ending,interruptSent;
        String control;
        ProjectReview review;
        final Map<String,TurnQuestion> questions=new HashMap<>();
        final Map<String,String> toolCalls=new HashMap<>();
        ProjectReview.Ui nativeConsent;
        Lane(CodexTurn run){this.run=run;}
        NativeGrant nativeGrant;
        DeviceInfo device;
        volatile int deviceReads;
        record DeviceCall(Object id,JSONObject params,AndroidCommand command){}
        final java.util.ArrayDeque<DeviceCall> deviceQueue=new java.util.ArrayDeque<>();
        final java.util.Set<String> acceptedDeviceCalls=new java.util.HashSet<>();
        volatile boolean privilegedClosed;
        boolean reading;
        String grantKey(){return run.mode+":"+run.serverKey+":"+(device==null?"":device.lease());}
        String trustId(){return CodexTurn.serverFingerprint(accountScope+"\0"+run.cwd+"\0"+nativeGrant.directory()+"\0"+grantKey());}
        private record BasicCall(Object requestId,ProjectReview.Ui ui){}
        final Map<String,BasicCall> basicRequests=new HashMap<>();
        void basicRequest(Object id,JSONObject p,String name)throws IOException{
            String key=p.optString("callId");JSONObject args=p.optJSONObject("arguments");
            if(!run.fullAccess()||!nativeAllowed()||basic==null||!basic.enabled(name)||args==null||args.toString().length()>12000||!p.isNull("namespace")||key.isEmpty()||basicRequests.size()>=4||basicRequests.containsKey(key)){
                send(WorkspaceFiles.reply(id,false,"Device tool unavailable or disabled"));return;
            }
            String prompt=switch(name){
                case "clipboard_read"->"读取当前剪贴板文字并发送给模型？请确认没有密码、验证码或令牌。";
                case "clipboard_write"->"覆盖当前剪贴板内容？";
                case "app_list"->"将匹配的可启动应用名称和包名发送给模型？";
                case "open"->"打开并预填以下内容？后续操作需在系统界面确认。";
                case "notify"->"发送本机通知？";
                case "share_file"->"打开此文件的系统分享面板？请在面板中选择接收方。";
                default->"将电量、存储、机型和系统状态发送给模型？";
            };
            ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);
            BasicCall call=new BasicCall(id,ui);
            basicRequests.put(key,call);
            ui.ask("设备工具 · "+name,prompt+(args.length()==0?"":"\n\n"+args),yes->action(()->{
                if(!live()||basicRequests.get(key)!=call)return;
                if(!yes||!accepts(p)||!nativeAllowed()||!basic.enabled(name)){
                    basicRequests.remove(key,call);send(WorkspaceFiles.reply(id,false,"Declined or expired"));return;
                }
                basic.execute(name,args,run.cwd,()->!privilegedClosed,r->action(()->{
                    if(!live()||!basicRequests.remove(key,call))return;
                    boolean allowed=accepts(p)&&nativeAllowed()&&basic.enabled(name);
                    send(WorkspaceFiles.reply(id,allowed&&r.optBoolean("ok"),allowed?r.toString():"Authorization expired"));
                }));
            }));
        }
        void resolveBasic(Object requestId){
            if(requestId==null)return;
            String want=approvalKey(requestId);
            for(var it=basicRequests.entrySet().iterator();it.hasNext();){
                var entry=it.next();
                if(!approvalKey(entry.getValue().requestId()).equals(want))continue;
                it.remove();
                entry.getValue().ui().cancel();
                return;
            }
        }
        void deviceRequest(Object id,JSONObject p)throws IOException{
            JSONObject args=p.optJSONObject("arguments");String key=p.optString("callId");
            if(!run.insane()||device==null||access==null||!nativeAllowed()||privilegedClosed||reviewFactory==null
                    ||args==null||args.length()!=1||!p.isNull("namespace")||!(args.opt("command") instanceof String raw)
                    ||key.isBlank()||key.length()>160||deviceQueue.size()>=8||acceptedDeviceCalls.size()>=128||!acceptedDeviceCalls.add(key)){
                send(WorkspaceFiles.reply(id,false,Prompts.feedbackAndroidInvalidPrivilegedRequest()));return;
            }
            AndroidCommand command;
            try{command=AndroidCommand.parse(raw);}catch(IllegalArgumentException invalid){
                run.deviceResult(key,new ExecResult(-4,invalid.getMessage()));
                send(WorkspaceFiles.reply(id,false,invalid.getMessage()));return;
            }
            deviceQueue.addLast(new DeviceCall(id,p,command));nextDeviceCall();
        }
        void nextDeviceCall()throws IOException{
            if(reading||commandConsent!=null||privilegedClosed||!live())return;
            DeviceCall call=deviceQueue.peekFirst();if(call==null)return;
            if(!accepts(call.params())||!nativeAllowed()){finishDevice(call,new ExecResult(-1,"授权已失效"));return;}
            if(!call.command().needsApproval()){runAndroid(call,false);return;}
            ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);commandConsent=ui;
            ui.askCommand(device.source(),call.command().display(),yes->action(()->{
                if(commandConsent!=ui||!live()||deviceQueue.peekFirst()!=call)return;commandConsent=null;
                if(!yes){finishDevice(call,new ExecResult(-3,Prompts.feedbackAndroidPermissionDeclined()));return;}
                if(!accepts(call.params())||!nativeAllowed()){finishDevice(call,new ExecResult(-1,"授权已失效"));return;}
                runAndroid(call,true);
            }));
        }
        void resolveDevice(Object requestId)throws IOException{
            for(DeviceCall call:java.util.List.copyOf(deviceQueue)){
                if(!approvalKey(call.id()).equals(approvalKey(requestId)))continue;
                boolean head=deviceQueue.peekFirst()==call;
                deviceQueue.remove(call);
                if(head){
                    deviceReads++;reading=false;
                    if(commandConsent!=null){commandConsent.cancel();commandConsent=null;}
                    nextDeviceCall();
                }
                return;
            }
        }
        void finishDevice(DeviceCall call,ExecResult result)throws IOException{
            if(deviceQueue.peekFirst()!=call||!live())return;
            deviceQueue.removeFirst();reading=false;
            if(!nativeAllowed()||!accepts(call.params()))result=new ExecResult(-1,"授权已失效");
            run.deviceResult(call.params().optString("callId"),result);
            String status=result.code()<0?"未取得退出码":"exit "+result.code();
            send(WorkspaceFiles.reply(call.id(),result.code()==0,device.source()+" · "+status+"\n"+result.text()));
            if(result.code()==-1)nativeGrants.remove(run.session);
            nextDeviceCall();
        }
        void runAndroid(DeviceCall call,boolean confirmed){
            reading=true;int seq=++deviceReads;
            access.execute(device.lease(),call.command(),confirmed,()->!privilegedClosed&&deviceReads==seq,result->action(()->{
                if(live()&&seq==deviceReads&&reading)finishDevice(call,result);
            }));
            loop.schedule(()->action(()->{if(live()&&reading&&seq==deviceReads){deviceReads++;finishDevice(call,new ExecResult(-2,"命令超时"));}}),24,TimeUnit.SECONDS);
        }
        ProjectReview.Ui commandConsent;
        private record PendingApproval(ProjectReview.Ui dialog,OfficialApproval.Prompt prompt,Object request,String method,String itemId){}
        final Map<String,PendingApproval> approvals=new HashMap<>();
        final Map<String,JSONObject> fileItems=new HashMap<>();
        String approvalKey(Object id){return (id instanceof Number?"n:":"s:")+id;}
        void discardApproval(Object id){
            PendingApproval a=approvals.remove(approvalKey(id));if(a!=null)a.dialog.cancel();
        }
        void invalidateFileApprovals(String itemId)throws IOException{
            if(itemId==null||itemId.isEmpty())return;
            for(var it=approvals.entrySet().iterator();it.hasNext();){
                PendingApproval a=it.next().getValue();
                if(OfficialApproval.FILE.equals(a.method())&&itemId.equals(a.itemId())){
                    it.remove();a.dialog.cancel();send(a.prompt.no());
                }
            }
        }
        void clearApprovals(boolean reply)throws IOException{
            for(PendingApproval a:approvals.values()){a.dialog.cancel();if(reply)send(a.prompt.no());}
            approvals.clear();fileItems.clear();
        }
        void requestApproval(String method,Object id,JSONObject p)throws Exception{
            String key=approvalKey(id);
            if(approvals.containsKey(key))return;
            if(!run.fullAccess()||!nativeAllowed()||approvals.size()>=6||reviewFactory==null){send(Wire.refuse(method,id));return;}
            String itemId=p.optString("itemId");
            OfficialApproval.Prompt prompt=OfficialApproval.parse(method,id,p,fileItems.get(itemId));
            if(prompt==null){send(Wire.refuse(method,id));run.notice("授权范围不完整或不可展示，已拒绝此次请求");return;}
            ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);
            PendingApproval token=new PendingApproval(ui,prompt,id,method,itemId);approvals.put(key,token);
            Consumer<Boolean> choose=allowed->action(()->{
                if(!approvals.remove(key,token))return;
                send(allowed&&accepts(p)&&nativeAllowed()?prompt.yes():prompt.no());
            });
            if(method.equals(OfficialApproval.PERMS))ui.askScope(prompt.title(),prompt.detail(),false,choose);
            else ui.ask(prompt.title(),prompt.detail(),choose);
        }
        private Object directoryIdentity(){
            try{return WorkspaceFiles.platform.directory(java.nio.file.Paths.get(run.cwd));}
            catch(Exception missing){return null;}
        }
        boolean nativeAllowed(){
            return nativeGrant!=null&&nativeGrant.equals(nativeGrants.get(run.session))&&loggedIn
                &&accountScope.equals(nativeGrant.account())&&nativeGrant.directory().equals(directoryIdentity());
        }
        void prepareNative()throws Exception{
            Object directory=directoryIdentity();
            if(directory==null||run.session.isEmpty()||reviewFactory==null||!accountScope.equals(run.scope)||accountScope.isEmpty()){
                end("无法确认会话、工作目录或账号，未开始任务",false);return;
            }
            String bash=files.nativeTools.get("SHELL");
            if(bash==null||!new java.io.File(bash).isFile()){
                end("开发工具加载器未就绪，请检查 Bash 组件",false);return;
            }
            nativeGrant=new NativeGrant(accountScope,run.cwd,directory,run.thread,grantKey());
            if(nativeAllowed()){open();return;}
            nativeGrants.remove(run.session);
            boolean canRemember=run.projectScope&&!run.insane()&&access!=null;
            if(canRemember&&access.trusted(trustId())){authorize(false);return;}
            nativeConsent=reviewFactory.create(run.session,run.id,run.cwd);
            step(Phase.SENDING,"等待本机执行授权…");
            String title=run.insane()?"开启疯狂模式？":"为本会话开启完全访问？";
            String detail="起始目录："+run.cwd+
                (run.skill==null||run.skill.optJSONArray("roots")==null||run.skill.optJSONArray("roots").length()==0?"":"\n登记本机技能："+run.skill.optJSONArray("roots").length()+" 个")+(run.serverNames.isEmpty()?"":"\n已启用 MCP："+run.serverNames)+
                "\n\n允许直接修改、删除文件、运行命令和联网，不限此目录。当前应用中的其他项目和账号凭据也可能被读取或外传。直接写入不能保证通过 /undo 恢复。";
            if(run.insane())detail+="\n\n执行身份："+device.source()+"。基础查询可直接执行。其余系统命令逐条确认，结果会发送给模型并保存在会话中。普通项目命令仍使用应用身份。";
            boolean legacy=run.insane()&&!run.knownExec&&!run.thread.isEmpty()&&!run.text.equals("/compact")&&hostReady;
            if(legacy)detail+="\n\n旧线程的特权工具注册状态未知。保留原线程可延续上下文；若工具缺失，可选择换新线程。新线程只接收本次请求，旧记录在本地保留，不重发历史。";
            if(canRemember)detail+="\n\n信任项目后，同账号与相同配置下的新会话和重启后不再询问。使用 /device 撤销。";
            Consumer<String> choice=answer->action(()->{
                if(!live()||run.cancelled)return;nativeConsent=null;
                if(legacy&&answer.equals("renew"))run.renewThread=true;
                if(!run.renewThread&&!answer.equals("yes")&&!answer.equals("trust")){end("未授权，任务未发送",true);return;}
                boolean remember=canRemember&&answer.equals("trust");
                if(run.insane())checkDevice(()->authorize(false));else authorize(remember);
            });
            if(legacy)nativeConsent.askThread(detail,choice);
            else if(canRemember)nativeConsent.askTrust(detail,choice);
            else nativeConsent.askScope(title,detail,true,ok->choice.accept(ok?"yes":"declined"));
        }
        void authorize(boolean remember)throws Exception{
            if(!loggedIn||!nativeGrant.account().equals(accountScope)||!nativeGrant.directory().equals(directoryIdentity())||!grantKey().equals(nativeGrant.servers())){
                end("授权来源、账号或目录已变化，未发送任务",true);return;
            }
            if(remember&&!access.remember(trustId()))run.notice("无法记住项目，本次仅授权当前会话");
            if(nativeGrants.size()>=64)nativeGrants.remove(nativeGrants.keySet().iterator().next());
            nativeGrants.put(run.session,nativeGrant);open();
        }
        void checkDevice(Action next)throws Exception{
            if(access==null){end("系统授权不可用",false);return;}
            step(Phase.SENDING,"正在确认设备授权…");
            access.device(device==null?"":device.lease(),info->action(()->{
                if(!live()||run.cancelled)return;
                if(info==null||device!=null&&!device.lease().equals(info.lease())){
                    nativeGrants.remove(run.session);end("疯狂模式未获授权。点击疯狂模式选择 Shizuku 或 Root，或使用 /device。未发送任务。",false);return;
                }
                device=info;run.deviceSource=info.source();next.run();
            }));
        }
        void prepare()throws Exception{
            if(run.fullAccess()){
                projectGrants.remove(run.session);
                if(run.insane())checkDevice(this::prepareNative);else prepareNative();
                return;
            }
            open();
        }
        void cancelConsent(){
            if(attachmentJob!=null)attachmentJob.cancel(true);
            privilegedClosed=true;deviceReads++;deviceQueue.clear();
            for(BasicCall b:basicRequests.values())b.ui().cancel();basicRequests.clear();
            if(nativeConsent!=null){nativeConsent.cancel();nativeConsent=null;}
            if(commandConsent!=null){commandConsent.cancel();commandConsent=null;}
        }
        java.util.concurrent.FutureTask<Void> attachmentJob;
        void prepareInputs(java.nio.file.Path root)throws Exception{
            if(!run.hasAttachments()){prepare();return;}
            Object directory=directoryIdentity();
            if(directory==null){end("项目目录不可用",false);return;}
            org.json.JSONArray modes=null;
            String chosen=run.model.isEmpty()?model:run.model;
            for(int i=0;i<models.length();i++)if(chosen.equals(models.getJSONObject(i).optString("id")))modes=models.getJSONObject(i).optJSONArray("inputModalities");
            if(!run.acceptsMedia(modes)){run.attachmentRejected=true;end("当前型号不支持所选媒体，附件未发送",false);return;}
            step(Phase.SENDING,"准备所选附件…");
            attachmentJob=new java.util.concurrent.FutureTask<>(()->{
                try{
                    run.prepareAttachments(root,files.base);
                    action(()->{
                        if(!live()||run.cancelled)return;
                        if(!loggedIn||!accountScope.equals(run.scope)||!directory.equals(directoryIdentity())){end("账号或目录变化，附件未发送",true);return;}
                        attachmentJob=null;prepare();
                    });
                }catch(Exception|OutOfMemoryError bad){action(()->{if(live()){run.attachmentRejected=true;end("附件未发送。请检查文件是否变化、图片或音频格式，以及 PDF 是否加密、超过 8 页或转图后超过 3 MiB",false);}});}
                return null;
            });
            new Thread(attachmentJob,"codex-input").start();
        }
        boolean opening,sawModelOutput,skillReady;
        CodexSkills skills;
        void prepareSkills()throws Exception{
            if(run.fullAccess()&&!nativeAllowed()){end("执行授权已失效",true);return;}
            try{if(run.skill!=null)skills=new CodexSkills(workbenchHome,run.skill);}
            catch(Exception bad){end("技能文件发生变化或目录无效，请检查后重试",false);return;}
            org.json.JSONArray roots=skills==null?new org.json.JSONArray():skills.roots;
            if(roots.length()==0&&!rootsActive){verifySkills();return;}
            // Extra roots belong to the App Server. Only an exclusive development lane can add roots.
            rootsActive=true;
            rpc("skills/extraRoots/set",obj("extraRoots",roots),(reply,error)->{
                if(!live()||run.cancelled)return;
                if(error!=null){end("Codex 未确认技能目录更新，任务未发送",false);return;}
                rootsActive=roots.length()>0;verifySkills();
            });
        }
        void verifySkills()throws Exception{
            if(skills==null||skills.roots.length()==0&&skills.selected==null){skillReady=true;open();return;}
            rpc("skills/list",obj("cwds",new org.json.JSONArray().put(run.cwd),"forceReload",true),(reply,err)->{
                if(!live()||run.cancelled)return;
                if(err!=null){end("无法核对 Codex 技能目录，任务未发送",false);return;}
                try{skills.match(reply);}catch(Exception notLoaded){
                    relay.accept(obj("op","skillDiscovery","id",run.id,"found",new org.json.JSONArray(skills.found)));
                    end("所选技能未被 Codex 识别或已停用。请检查名称和 SKILL.md 的 name、description。",false);return;}
                relay.accept(obj("op","skillDiscovery","id",run.id,"found",new org.json.JSONArray(skills.found)));
                if(skills.missing>0)run.notice("Codex 未识别或停用了 "+skills.missing+" 个本机技能，请在扩展中检查。");
                skillReady=true;open();
            });
        }
        boolean live(){return running.get(run.id)==this&&!ending;}
        void open()throws Exception{
            if(run.cancelled){end("",true);return;}
            if(!skillReady&&(rootsActive||run.skill!=null)){prepareSkills();return;}
            boolean resume=!run.renewThread&&!run.thread.isEmpty();
            if(resume&&releaseUncertain.contains(run.thread)){
                rpc("thread/unsubscribe",obj("threadId",run.thread),(reply,err)->{
                    if(!live()||run.cancelled)return;
                    if(!unsubscribed(reply,err)){end("旧线程仍未释放，本轮未发送。请稍后重试。",false);return;}
                    releaseUncertain.remove(run.thread);open();
                });return;
            }
            opening=true;
            boolean silent=run.mode.equals("dontAsk"),planning=run.mode.equals("plan")||run.reviewOnly;
            // The server persists tools at thread creation. Keep schemas available when a later turn switches modes.
            // A schema never grants access: accepts() and the document reviewer enforce the mode on every call.
            boolean register=!run.scheduled&&!silent&&hostReady&&reviewFactory!=null;
            boolean interactive=register&&!silent&&!run.fullAccess();
            control=run.cwd;
            JSONObject params=Wire.start(control,run.fullAccess());
            if(run.autoCompactWindow>=100000&&run.autoCompactWindow<=1000000)
                params.getJSONObject("config").put("model_auto_compact_token_limit",run.autoCompactWindow);
            // Stable across supported mode switches. A resume only compares expected tool names locally;
            // App Server does not accept updated dynamicTools on thread/resume.
            org.json.JSONArray tools=new org.json.JSONArray();
            if(register){
                WorkspaceFiles.registerReadTools(tools);tools.put(TurnQuestion.spec());
                if(basic!=null)basic.register(tools);
                tools.put(WorkspaceFiles.spec(DEVICE,AndroidCommand.description(),"command"));
            }
            run.bindToolSchema(params,resume,tools);
            if(!run.scheduled){
                if(run.reviewOnly)params.put("developerInstructions",Prompts.profileReview());
                else if(run.planOnly)params.put("developerInstructions",Prompts.profilePlan());
                else if(planning)params.put("developerInstructions",Prompts.profileSafe());
                else if(silent)params.put("developerInstructions",Prompts.profileConversationOnly());
            }
            if(run.fullAccess()){
                if(!nativeAllowed()){end("完全访问授权失效",true);return;}
                Wire.nativeThread(params,files.nativeTools);
                params.put("developerInstructions",run.insane()
                    ? Prompts.profileInsane(run.deviceSource,run.installedTools,run.extraDirs)
                    : Prompts.profileFullAccess(run.installedTools,run.extraDirs));
                if(run.mcp.length()>0){
                    try{mcpLoaded=McpRuntime.prepare(run.mcp,files.nativeTools,run.cwd,mcpUnavailable);}
                    catch(Exception bad){end("MCP 环境变量与本机运行环境冲突，请检查扩展配置",false);return;}
                    if(mcpLoaded.length()>0){
                        // The default shared grace is 1 second. Allow the configured per-server startup timeout.
                        params.getJSONObject("config").put("mcp_servers",mcpLoaded).put("mcp_optional_startup_grace_ms",0);
                    }
                }
            }
            if(skills!=null&&!skills.names.isEmpty())params.put("developerInstructions",params.optString("developerInstructions")+"\n"+Prompts.extensionsSkillNames(skills.names));
            bindProvider(params,run.model);
            requestThread(params,resume,interactive,false);
        }
        void requestThread(JSONObject params,boolean resume,boolean interactive,boolean rechecked)throws Exception{
            rpc(resume?"thread/resume":"thread/start",params,(r,e)->{
                if(!live())return;
                if(e!=null){end((resume?"无法恢复原线程：":"无法新建线程：")+e,false);return;}
                // A warm resume may ignore overrides. Never accept an arbitrary directory,
                // another thread or a different permission profile as a move.
                String actual;
                boolean oldCwd=resume&&!rechecked&&!run.previousCwd.isEmpty()&&!control.equals(run.previousCwd)
                    &&run.previousCwd.equals(r.optString("cwd"));
                String expectedCwd=oldCwd?run.previousCwd:control;
                try{actual=run.fullAccess()?Wire.checkedNativeThread(r,expectedCwd,expectedProvider())
                    :Wire.checkedThread(r,expectedCwd,false,expectedProvider());}
                catch(Exception mismatch){fail("官方线程权限、目录或环境核对不通过，未提交任务");return;}
                if((resume&&!actual.equals(run.thread))||subscribed.containsKey(actual)&&subscribed.get(actual)!=this){
                    fail("线程返回了错误的会话标识");return;
                }
                tid=actual;subscribed.put(tid,this);
                if(run.cancelled||!sameAccount(run.scope)||run.fullAccess()&&!nativeAllowed()){end("",true);return;}
                String wanted=run.model.isEmpty()?defaultModel:run.model;
                boolean oldModel=api()&&!wanted.equals(r.optString("model"));
                if(oldCwd||oldModel){
                    if(!resume||rechecked){end("线程型号或目录未更新，未发送任务",false);return;}
                    JSONObject update=obj("threadId",tid);
                    if(oldCwd)update.put("cwd",control);
                    if(oldModel)update.put("model",wanted);
                    rpc("thread/settings/update",update,(ignored,problem)->{
                        if(!live())return;
                        if(run.cancelled||!sameAccount(run.scope)||run.fullAccess()&&!nativeAllowed()){end("",true);return;}
                        if(problem!=null){end("官方线程设置未更新，未发送任务",false);return;}
                        // Read back all of the original assertions before any turn/start.
                        requestThread(params,true,interactive,true);
                    });return;
                }
                if(!run.scheduled){
                    memoryThreads.values().removeIf(tid::equals);
                    memoryThreads.remove(control);memoryThreads.put(control,tid);
                    if(memoryThreads.size()>32)memoryThreads.remove(memoryThreads.keySet().iterator().next());
                }
                run.bound(tid,run.model.isEmpty()?r.optString("model",model):run.model,r.optJSONArray("instructionSources"));
                if(run.cancelled){end("",true);return;}
                if(run.fullAccess()){
                    if(!nativeAllowed()){end("完全访问授权已撤销，未发送任务",true);return;}
                    nativeGrant=new NativeGrant(accountScope,run.cwd,nativeGrant.directory(),tid,nativeGrant.servers());
                    nativeGrants.put(run.session,nativeGrant);
                    for(String unavailable:mcpUnavailable)mcpReport(unavailable,obj("phase","unavailable"));
                    if(!mcpUnavailable.isEmpty())run.notice("部分 MCP 缺少启动程序："+String.join("、",mcpUnavailable)+"。请在扩展中检查工具安装。");
                    if(!run.text.equals("/compact"))refreshMcp();
                }
                if(interactive){
                    ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);
                    review=new ProjectReview(run.cwd,ui,job->action(job::run),this::documentReply);
                    if(projectGrants.size()>=128&&!projectGrants.containsKey(run.session))projectGrants.remove(projectGrants.keySet().iterator().next());
                    review.configure("plan",run.projectScope,projectGrants.computeIfAbsent(run.session,key->new ProjectReview.Grant()));
                }
                if(!run.scheduled&&run.text.equals("/compact")&&!run.thread.isEmpty()){
                    step(Phase.RUNNING,"正在压缩上下文…");
                    rpc("thread/compact/start",obj("threadId",tid),(result,why)->{
                        if(!live())return;
                        if(why!=null){end("压缩请求失败："+why,false);return;}
                        loop.schedule(()->action(()->{if(live()&&turnId.isEmpty())end("未收到压缩开始通知",false);}),30,TimeUnit.SECONDS);
                    });return;
                }
                JSONObject prompt=run.prompt(tid);
                if(skills!=null)skills.addInput(prompt);
                if(run.fullAccess())prompt.put("sandboxPolicy",obj("type","dangerFullAccess")).put("approvalPolicy","never");
                rpc("turn/start",prompt,(reply,error)->{
                    if(!live())return;
                    if(error!=null){end("发送失败 · "+error,false);return;}
                    if(skills!=null&&skills.input!=null)run.notice("已向 Codex 指定技能 · "+Wire.clip(skills.input.optString("name"),120));
                    if(skills!=null&&!skills.legacy.isEmpty())run.notice("旧技能缺少官方元数据，本轮仅附加参考文档。");
                    adoptTurn(reply.getJSONObject("turn").getString("id"));
                });
            });
        }
        JSONObject mcpLoaded=new JSONObject();
        final java.util.List<String> mcpUnavailable=new java.util.ArrayList<>();
        final java.util.Set<String> inspecting=new java.util.HashSet<>();
        final java.util.ArrayDeque<String> waitingMcp=new java.util.ArrayDeque<>();
        final Map<String,Integer> mcpRevision=new HashMap<>();
        final java.util.Set<String> mcpQueried=new java.util.HashSet<>();
        void mcpReport(String name,JSONObject state){
            if(!live()||run.cancelled||!run.fullAccess()||!run.mcp.has(name)||relay==null||!nativeAllowed())return;
            relay.accept(obj("op","mcpStatus","id",run.id,"name",name,"state",state));
        }
        void refreshMcp()throws IOException{
            if(!live()||run.cancelled||tid.isEmpty()||!nativeAllowed())return;
            for(var it=mcpLoaded.keys();it.hasNext();){
                String n=it.next();if(!inspecting.contains(n)&&!waitingMcp.contains(n))waitingMcp.add(n);
            }
            pumpMcp();
        }
        void pumpMcp()throws IOException{
            while(!waitingMcp.isEmpty()&&inspecting.size()<4&&live()&&!run.cancelled&&nativeAllowed()){
                String name=waitingMcp.removeFirst();if(!inspecting.add(name))continue;
                mcpQueried.add(name);int seq=mcpRevision.getOrDefault(name,0);
                rpc("mcpServerStatus/list",McpRuntime.query(tid,name),(result,error)->{
                    inspecting.remove(name);if(!live()||run.cancelled||!nativeAllowed())return;
                    JSONObject snap=McpRuntime.inventory(name,result,error);
                    if(mcpRevision.getOrDefault(name,0)==seq)mcpReport(name,snap);
                    else if(!waitingMcp.contains(name))waitingMcp.addLast(name);
                    pumpMcp();
                });
            }
        }
        void adoptTurn(String id)throws Exception{
            if(!live()||!turnId.isEmpty()||id.isEmpty()||finished.contains(tid+":"+id))return;
            turnId=id;
            if(relay!=null)relay.accept(obj("op","accepted","id",run.id,"thread",tid));
            if(run.cancelled)interruptTurn();else step(Phase.RUNNING,"正在生成 · "+running.size()+" 个会话");
        }
        boolean accepts(JSONObject p){
            return live()&&!run.cancelled&&loggedIn&&!run.scheduled&&!run.mode.equals("dontAsk")&&!turnId.isEmpty()&&turnId.equals(p.optString("turnId"))&&tid.equals(p.optString("threadId"));
        }
        void documentReply(JSONObject result){
            if(!live())return;
            try{
                String key=toolCalls.remove(result.optString("id"));
                if(key!=null)run.documentResult(key,result.getJSONObject("result"));
                send(result);
            }catch(Exception e){fail("文件请求连接已断开");}
        }
        void request(String method,Object id,JSONObject p)throws Exception{
            boolean tool=method.equals("item/tool/call"),ask=method.equals("item/tool/requestUserInput");
            if(!accepts(p)){
                if(ask)send(obj("id",id,"result",obj("answers",obj())));
                else send(tool?WorkspaceFiles.reply(id,false,"No matching interactive turn"):Wire.refuse(method,id));
                return;
            }
            if(OfficialApproval.handles(method)){requestApproval(method,id,p);return;}
            String name=p.optString("tool");
            if(tool&&basic!=null&&basic.enabled(name)){basicRequest(id,p,name);return;}
            if(tool&&DEVICE.equals(name)){deviceRequest(id,p);return;}
            if(ask||tool&&name.equals(TurnQuestion.ASK)){
                try{
                    if(questions.size()>=4||tool&&(!p.isNull("namespace")||p.optString("callId").isEmpty()||review==null&&!run.fullAccess()))throw new IllegalArgumentException();
                    TurnQuestion q=new TurnQuestion(id,p,tool);
                    questions.put(q.token,q);relay.accept(q.card(run.id));
                    loop.schedule(()->action(()->answer(q.token,null)),300,TimeUnit.SECONDS);
                }catch(Exception bad){send(ask?obj("id",id,"result",obj("answers",obj())):WorkspaceFiles.reply(id,false,"Unsupported question"));}
            }else if(tool&&review!=null&&WorkspaceFiles.supports(name)){
                String key=p.optString("callId");
                if(key.isEmpty()||key.length()>160){send(WorkspaceFiles.reply(id,false,"Invalid call"));return;}
                run.documentStart(key,name,p.optJSONObject("arguments"));
                toolCalls.put(String.valueOf(id),key);review.handle(id,p);
            }else{
                send(tool?WorkspaceFiles.reply(id,false,"Not available"):Wire.refuse(method,id));
                if(method.endsWith("requestApproval"))run.notice("已拒绝额外权限，未改变沙箱策略");
            }
        }
        void answer(String token,JSONObject answers)throws Exception{
            TurnQuestion q=questions.remove(token);if(q==null||!live())return;
            send(q.response(answers));relay.accept(obj("op","resolved","id",run.id,"token",token,"accepted",answers!=null));
        }
        void resolveQuestion(Object requestId){
            if(requestId==null)return;
            String want=approvalKey(requestId);
            for(var it=questions.entrySet().iterator();it.hasNext();){
                TurnQuestion q=it.next().getValue();
                if(!approvalKey(q.requestId).equals(want))continue;
                it.remove();
                relay.accept(obj("op","resolved","id",run.id,"token",q.token,"accepted",false));
                return;
            }
        }
        void cancelQuestions()throws Exception{
            for(String token:java.util.List.copyOf(questions.keySet()))answer(token,null);
        }
        final Map<String,String> terminalIds=new HashMap<>();
        final Map<String,Long> terminalStarts=new HashMap<>();
        final java.util.Set<String> executing=new java.util.HashSet<>();
        boolean checkingTerminals,terminalRouteDisabled;
        ScheduledFuture<?> nextPoll;
        void scheduleTerminals(long delay){
            if(!live()||run.cancelled||!run.fullAccess()||terminalRouteDisabled||checkingTerminals||nextPoll!=null)return;
            nextPoll=loop.schedule(()->action(()->{
                nextPoll=null;if(!live()||run.cancelled||!nativeAllowed())return;
                checkingTerminals=true;
                rpc("thread/backgroundTerminals/list",obj("threadId",tid,"limit",40),(r,err)->{
                    checkingTerminals=false;if(!live()||run.cancelled)return;
                    org.json.JSONArray data=r==null?null:r.optJSONArray("data"),rows=new org.json.JSONArray();
                    terminalIds.clear();
                    if(data==null)terminalRouteDisabled=true;
                    for(int i=0;data!=null&&i<Math.min(40,data.length());i++){
                        JSONObject entry=data.optJSONObject(i);if(entry==null)continue;
                        String pid=entry.optString("processId"),item=entry.optString("itemId");
                        if(pid.isBlank()||item.isBlank()||pid.length()>128||item.length()>160)continue;
                        String handle=CodexTurn.serverFingerprint(run.id+"\0"+item+"\0"+pid);
                        terminalIds.put(handle,pid);terminalStarts.putIfAbsent(handle,System.currentTimeMillis());
                        String desc=entry.optString("command").strip().split("\\s+",2)[0];
                        if(!desc.matches("[A-Za-z0-9_./+-]{1,100}"))desc="Shell";
                        String load=entry.isNull("rssKb")?"":(entry.optLong("rssKb")/1024)+" MiB";
                        if(!entry.isNull("cpuPercent"))load+=" CPU "+Math.round(entry.optDouble("cpuPercent"))+"%";
                        rows.put(obj("id",handle,"type","shell","desc",desc,"startedAt",terminalStarts.get(handle),"progress",load));
                    }
                    terminalStarts.keySet().retainAll(terminalIds.keySet());
                    relay.accept(obj("op","terminals","id",run.id,"rows",rows));
                    if(!terminalIds.isEmpty()||!executing.isEmpty())scheduleTerminals(4000);
                });
            }),delay,TimeUnit.MILLISECONDS);
        }
        private final java.util.Set<String> imageIds=new java.util.HashSet<>();
        private final java.util.LinkedHashMap<String,String> generated=new java.util.LinkedHashMap<>();
        private final java.util.LinkedHashSet<String> deferredImages=new java.util.LinkedHashSet<>();
        private boolean finalizingImages;
        private final java.util.Set<String> activeImages=new java.util.HashSet<>();
        private void updateImageState(){
            run.activity(!activeImages.isEmpty()?"image":!deferredImages.isEmpty()?"imageRead":"");
        }
        void imageItem(JSONObject item,boolean done){
            if(run.cancelled||!accountScope.equals(run.scope))return;
            String key=item.optString("id","");if(key.isEmpty()||key.length()>220)return;
            if(!done){if(!generated.containsKey(key)&&imageIds.add(key)){activeImages.add(key);updateImageState();}return;}
            activeImages.remove(key);
            if(generated.containsKey(key))return;
            try{
                if(!item.isNull("failure")||!java.util.Set.of("completed","success","succeeded").contains(item.optString("status"))){
                    if(imageIds.add("failed:"+key))run.notice("图片生成未完成，未收到有效结果。");deferredImages.remove(key);return;
                }
                if(generated.size()>=8){if(imageIds.add("limit"))run.notice("本轮图片数量超出预览上限。");return;}
                try{
                    generated.put(key,GeneratedMedia.store(files.base,run.scope,engineHome,tid,item));deferredImages.remove(key);
                }catch(Exception unavailable){if(deferredImages.size()<8)deferredImages.add(key);}
            }finally{updateImageState();}
        }
        void finishImages(String error,boolean stopped)throws Exception{
            if(!live())return;
            if(stopped||run.cancelled||!accountScope.equals(run.scope)){end(error,true);return;}
            if(!deferredImages.isEmpty()&&generated.size()<8){
                run.activity("imageRead");
                String key=deferredImages.iterator().next();deferredImages.remove(key);
                rpc("thread/images/read",obj("threadId",tid,"turnId",turnId,"itemId",key,"index",0),(r,e)->{
                    if(!live()||run.cancelled||!accountScope.equals(run.scope)){if(live())end("",true);return;}
                    try{
                        if(e!=null||r==null)throw new IOException();
                        generated.put(key,GeneratedMedia.store(files.base,run.scope,engineHome,tid,r));
                    }catch(Exception invalid){run.notice("未能取得可预览的图片。文件可能缺失、格式不支持或超过 12 MiB。");}
                    finishImages(error,false);
                });return;
            }
            run.activity("");
            for(String path:generated.values())relay.accept(obj("op","generatedImage","id",run.id,"path",path));
            end(error,false);
        }
        void event(String method,JSONObject p)throws Exception{
            if(!live())return;
            if(method.equals("mcpServer/startupStatus/updated")){
                String n=p.optString("name");if(!mcpLoaded.has(n))return;
                JSONObject state=McpRuntime.startup(p);String phase=state.optString("phase");
                if(!phase.equals("starting"))mcpRevision.merge(n,1,Integer::sum);
                mcpReport(n,state);
                if(phase.equals("connected")&&!mcpQueried.contains(n)&&!waitingMcp.contains(n)&&!inspecting.contains(n)){
                    waitingMcp.addLast(n);pumpMcp();
                }
                return;
            }
            if(method.equals("serverRequest/resolved")){
                Object rid=p.opt("requestId");
                discardApproval(rid);resolveDevice(rid);resolveBasic(rid);resolveQuestion(rid);
                if(review!=null)review.resolveRequest(rid);
                return;
            }
            if(method.equals("turn/started")){adoptTurn(p.getJSONObject("turn").getString("id"));return;}
            if(method.equals("thread/closed")){end("线程已关闭",true);return;}
            if(turnId.isEmpty())return;
            if(method.equals("turn/completed")){
                JSONObject result=p.getJSONObject("turn");
                if(!turnId.equals(result.optString("id")))return;
                String state=result.optString("status");
                JSONObject error=result.optJSONObject("error");
                boolean stopped=state.equals("interrupted")||run.cancelled;
                if(api()&&!stopped&&!run.text.equals("/compact")){
                    String chosen=run.model.isEmpty()?defaultModel:run.model;
                    modelEvidence=chosen+" · "+(state.equals("completed")&&sawModelOutput?"已收到回复":error!=null?Wire.category(error.optString("message")):"未确认回复");
                }
                if(finalizingImages)return;
                finalizingImages=true;
                org.json.JSONArray output=result.optJSONArray("items");
                for(int i=0;output!=null&&i<output.length();i++){
                    JSONObject it=output.optJSONObject(i);if(it!=null&&"imageGeneration".equals(it.optString("type")))imageItem(it,true);
                }
                finishImages(stopped||state.equals("completed")?"":"本轮失败 · "+(error==null?"未完成":Wire.category(error.optString("message"))),stopped);
            }else if(turnId.equals(p.optString("turnId"))){
                JSONObject item=p.optJSONObject("item");
                if(item!=null&&"imageGeneration".equals(item.optString("type"))&&(method.equals("item/started")||method.equals("item/completed"))){
                    imageItem(item,method.equals("item/completed"));return;
                }
                if(api()&&item!=null&&method.equals("item/completed")){
                    String type=item.optString("type");
                    if(type.equals("agentMessage")&&!item.optString("text").isBlank())sawModelOutput=true;
                    if(type.matches("commandExecution|fileChange|mcpToolCall|dynamicToolCall")&&"completed".equals(item.optString("status"))
                        &&item.isNull("error")&&item.optBoolean("success",true)&&item.optInt("exitCode",0)==0)
                        toolEvidence=(run.model.isEmpty()?defaultModel:run.model)+" · "+type;
                }
                if(run.fullAccess()&&item!=null&&"commandExecution".equals(item.optString("type"))){
                    if(method.equals("item/started")){executing.add(item.optString("id"));scheduleTerminals(1500);}
                    if(method.equals("item/completed")){executing.remove(item.optString("id"));scheduleTerminals(350);}
                }
                if(run.fullAccess()&&method.equals("item/fileChange/patchUpdated")){
                    String k=p.optString("itemId");org.json.JSONArray changes=p.optJSONArray("changes");
                    if(!k.isEmpty()&&changes!=null){
                        JSONObject updated=obj("id",k,"type","fileChange","changes",changes);
                        if((fileItems.containsKey(k)||fileItems.size()<12)&&updated.toString().length()<=20000)fileItems.put(k,updated);
                        else fileItems.remove(k);
                        invalidateFileApprovals(k);
                    }
                }
                if(run.fullAccess()&&item!=null&&"fileChange".equals(item.optString("type"))){
                    String k=item.optString("id");
                    if(method.equals("item/started")&&fileItems.size()<12&&item.toString().length()<=20000)fileItems.put(k,item);
                    if(method.equals("item/completed"))fileItems.remove(k);
                }
                if(method.equals("item/completed")&&item!=null&&"mcpToolCall".equals(item.optString("type"))&&mcpLoaded.has(item.optString("server"))){
                    boolean success="completed".equals(item.optString("status"))&&item.isNull("error");
                    mcpReport(item.optString("server"),obj("call",success?"completed":"failed"));
                }
                run.event(method,p);
            }
        }
        void stopRun()throws Exception{
            if(!live()||run.cancelled)return;
            run.cancelled=true;
            if(!opening||finalizingImages){end("",true);return;}
            for(DeviceCall c:deviceQueue)send(WorkspaceFiles.reply(c.id(),false,"Cancelled"));
            for(BasicCall b:basicRequests.values())send(WorkspaceFiles.reply(b.requestId(),false,"Cancelled"));
            cancelConsent();clearApprovals(true);
            if(review!=null)review.close(false,true);
            cancelQuestions();
            if(!turnId.isEmpty())interruptTurn();
        }
        void interruptTurn()throws IOException{
            if(interruptSent)return;interruptSent=true;
            rpc("turn/interrupt",obj("threadId",tid,"turnId",turnId),(r,e)->{
                if(e!=null&&live())run.notice("正在等待 Codex 确认停止");
            });
            loop.schedule(()->{if(live())fail("中断超时，已关闭进程");},12,TimeUnit.SECONDS);
        }
        void end(String error,boolean stopped)throws Exception{
            if(!live())return;
            clearApprovals(false);cancelQuestions();ending=true;
            cancelConsent();
            if(review!=null)review.close(!stopped&&error.isEmpty(),false);
            if(!turnId.isEmpty()){
                finished.add(tid+":"+turnId);if(finished.size()>128)finished.remove(finished.iterator().next());
            }
            if(!stopped&&!tid.isEmpty())run.activity("finishing");
            releaseThread(error,"",stopped);
        }
        boolean unsubscribed(JSONObject result,String error){
            return error==null&&result!=null&&java.util.Set.of("unsubscribed","notLoaded","notSubscribed").contains(result.optString("status"));
        }
        void releaseThread(String error,String note,boolean stopped)throws IOException{
            if(tid.isEmpty()){release(error,note,stopped);return;}
            rpc("thread/unsubscribe",obj("threadId",tid),(r,e)->{
                if(!unsubscribed(r,e)){releaseUncertain.add(tid);}
                else releaseUncertain.remove(tid);
                release(error,note,stopped);
            });
        }
        void release(String error,String note,boolean stopped){
            subscribed.remove(tid,this);running.remove(run.id,this);
            if((run.fullAccess())&&!turnId.isEmpty()&&relay!=null)relay.accept(obj("op","workspaceChanged","id",run.id));
            run.complete(error,note,stopped);
            if(running.isEmpty())step(Phase.READY,stopped?"已停止":error.isEmpty()?"已完成":error);
            else step(Phase.RUNNING,"正在生成 · "+running.size()+" 个会话");
        }
        void shutdownLane(){
            for(PendingApproval a:approvals.values())a.dialog.cancel();approvals.clear();
            cancelConsent();ending=true;if(review!=null)review.close(false,false);questions.clear();
            run.disconnected();
        }
    }
    // Only installed IDs returned by the official server are eligible. Never forward arbitrary RPCs.
    private void pluginReply(String id,JSONObject result){
        if(relay!=null)relay.accept(obj("op","nativeReply","id",id,"result",result));
    }
    void refreshMcpStatus(JSONObject msg){
        action(()->{
            JSONObject args=msg.optJSONObject("args");String id=msg.optString("id");
            Lane lane=args==null?null:running.get(args.optString("runId"));
            if(lane==null||!accountScope.equals(args.optString("scope"))||!lane.run.session.equals(args.optString("sid"))
                    ||!lane.live()||lane.tid.isEmpty()||!lane.nativeAllowed()||lane.run.cancelled){pluginReply(id,obj("ok",false));return;}
            lane.refreshMcp();pluginReply(id,obj("ok",true));
        });
    }
    void pluginAction(JSONObject msg){
        action(()->{
            JSONObject args=msg.optJSONObject("args");String id=msg.optString("id");
            if(args==null||!loggedIn||!args.optString("scope").equals(accountScope)||proc==null){
                pluginReply(id,obj("ok",false,"message","请先登录 Codex"));return;
            }
            String operation=args.optString("operation"),target=args.optString("pluginId"),scope=accountScope;
            rpc("plugin/installed",obj(),(r,e)->{
                if(e!=null||r==null||!loggedIn||!scope.equals(accountScope)){pluginReply(id,obj("ok",false,"message","未能读取 Codex 插件列表"));return;}
                org.json.JSONArray markets=r.optJSONArray("marketplaces"),items=new org.json.JSONArray();boolean found=false;
                for(int a=0;markets!=null&&a<markets.length();a++){
                    JSONObject market=markets.optJSONObject(a);if(market==null)continue;
                    org.json.JSONArray list=market.optJSONArray("plugins");
                    for(int b=0;list!=null&&b<list.length();b++){
                        JSONObject x=list.optJSONObject(b);if(x==null||!x.optBoolean("installed",true))continue;
                        String key=x.optString("id");if(key.isEmpty())continue;
                        if(target.equals(key))found=true;
                        items.put(obj("id",key,"enabled",x.optBoolean("enabled"),"scope","Codex","version",x.isNull("localVersion")?x.optString("version",""):x.optString("localVersion")));
                    }
                }
                if(operation.equals("list")){pluginReply(id,obj("ok",true,"installed",items));return;}
                if(!found||!target.matches("[A-Za-z0-9_@.-]{1,200}")||!running.isEmpty()||!java.util.Set.of("enable","disable","uninstall").contains(operation)){
                    pluginReply(id,obj("ok",false,"message","请等待当前任务完成并刷新插件列表"));return;
                }
                boolean remove=operation.equals("uninstall");
                JSONObject params=remove?obj("pluginId",target):obj("keyPath","plugins.\""+target+"\".enabled","value",operation.equals("enable"),"mergeStrategy","replace");
                rpc(remove?"plugin/uninstall":"config/value/write",params,(answer,error)->{
                    if(!loggedIn||!scope.equals(accountScope)){pluginReply(id,obj("ok",false,"message","账号已变化，请刷新"));return;}
                    if(error==null)nativeGrants.clear();
                    pluginReply(id,obj("ok",error==null,"message",error==null?"已保存":"Codex 未接受此变更"));
                });
            });
        });
    }
    // A history request is limited to rendered assistant image blocks in the owning local session.
    void restoreImages(JSONObject message){
        action(()->{
            String id=message.optString("id");JSONObject args=message.optJSONObject("args");
            if(args==null||!sameAccount(args.optString("scope"))||engineHome==null){pluginReply(id,obj("ok",false));return;}
            org.json.JSONArray paths=args.optJSONArray("paths"),refs=new org.json.JSONArray();String thread=args.optString("thread");
            for(int i=0;paths!=null&&i<Math.min(paths.length(),8);i++){
                try{refs.put(GeneratedMedia.restore(files.base,accountScope,engineHome,thread,paths.getString(i)));}
                catch(Exception bad){refs.put("");}
            }
            pluginReply(id,obj("ok",true,"refs",refs));
        });
    }
    // Only remember verified, already opened threads for the current CLI process.
    // Reading memory must never start/resume a conversation or initiate inference.
    private final java.util.LinkedHashMap<String,String> memoryThreads=new java.util.LinkedHashMap<>();
    private Consumer<String> memoryWriter;
    void memory(String scope,String cwd,boolean summary,Consumer<CodexMemory.State> done){
        action(()->{
            if(!sameAccount(scope)||catalogWriting){done.accept(null);return;}
            rpc("experimentalFeature/list",obj("limit",500),(flags,error)->{
                if(error!=null||!sameAccount(scope)){done.accept(null);return;}
                rpc("config/read",obj("includeLayers",false),(cfg,why)->{
                    if(why!=null||!sameAccount(scope)){done.accept(null);return;}
                    CodexMemory.State status;
                    try{status=CodexMemory.decode(scope,flags,cfg);}catch(Exception invalid){done.accept(null);return;}
                    String thread=memoryThreads.get(cwd);
                    if(status==null||!summary||!status.enabled()||status.useBlocked()||thread==null){done.accept(status);return;}
                    rpc("thread/memory/read",obj("threadId",thread),(reply,problem)->{
                        if(!sameAccount(scope)||!thread.equals(memoryThreads.get(cwd))){done.accept(null);return;}
                        if(problem!=null||reply==null){done.accept(status);return;}
                        String text=reply.isNull("summary")?"":reply.optString("summary","");
                        if(text.length()>32000)text=Wire.clip(text,32000)+"…";
                        done.accept(new CodexMemory.State(scope,true,false,status.generationBlocked(),text));
                    });
                });
            });
        });
    }
    void switchMemory(CodexMemory.State from,Consumer<String> done){
        action(()->{
            if(!sameAccount(from.scope())||catalogWriting||!running.isEmpty()||phase!=Phase.READY){done.accept("请等待任务结束后再修改");return;}
            catalogWriting=true;memoryWriter=done;
            rpc("config/value/write",obj("keyPath","features.memories","value",!from.enabled(),"mergeStrategy","replace"),(reply,error)->{
                if(error!=null||!sameAccount(from.scope())||reply==null||!"ok".equals(reply.optString("status"))){finishMemory(false);return;}
                rpc("experimentalFeature/list",obj("limit",500),(flags,why)->{
                    boolean confirmed=false;
                    org.json.JSONArray rows=flags==null?null:flags.optJSONArray("data");
                    for(int i=0;rows!=null&&i<rows.length();i++){
                        JSONObject row=rows.optJSONObject(i);
                        if(row!=null&&"memories".equals(row.optString("name")))confirmed=Boolean.valueOf(!from.enabled()).equals(row.opt("enabled"));
                    }
                    finishMemory(why==null&&sameAccount(from.scope())&&confirmed);
                });
            });
        });
    }
    private void finishMemory(boolean ok){
        Consumer<String> done=memoryWriter;memoryWriter=null;catalogWriting=false;
        if(done!=null)done.accept(ok?"":"未能确认设置是否生效。请刷新查看当前值。变更不会自动重试。");
    }
    private boolean sameAccount(String scope){return proc!=null&&loggedIn&&!scope.isEmpty()&&scope.equals(accountScope);}
    private void catalogFailure(String id){pluginReply(id,obj("ok",false,"message","Codex 配置不可用或账户已变化，请刷新"));}
    private void catalogWriteDone(String id,String scope,boolean ok){
        catalogWriting=false;
        if(!sameAccount(scope)||!ok){catalogFailure(id);return;}
        nativeGrants.clear();pluginReply(id,obj("ok",true,"message","已保存。新会话生效，已有上下文不会被删除。"));
    }
    void catalogAction(JSONObject message){
        action(()->{
            String id=message.optString("id");JSONObject args=message.optJSONObject("args");
            if(args==null||!sameAccount(args.optString("scope"))||catalogWriting){catalogFailure(id);return;}
            String scope=accountScope,op=args.optString("operation");
            JSONObject query=obj("cwds",new org.json.JSONArray().put(files.cwd.getCanonicalPath()),"forceReload",true);
            if(op.equals("list")){
                rpc("config/read",obj("includeLayers",false),(cfg,e)->{
                    if(e!=null||!sameAccount(scope)){catalogFailure(id);return;}
                    rpc("experimentalFeature/list",obj("limit",500),(flags,f)->{
                        if(f!=null||!sameAccount(scope)){catalogFailure(id);return;}
                        rpc("skills/list",query,(rows,x)->{
                            if(x!=null||!sameAccount(scope)){catalogFailure(id);return;}
                            try{pluginReply(id,CodexSkills.catalog(cfg,flags,rows));}catch(Exception invalid){catalogFailure(id);}
                        });
                    });
                });return;
            }
            if(!running.isEmpty()||phase!=Phase.READY||!(args.opt("enabled") instanceof Boolean)){
                pluginReply(id,obj("ok",false,"message","请等待任务结束后再修改"));return;
            }
            boolean enabled=args.getBoolean("enabled");
            if(op.equals("system")){
                catalogWriting=true;
                rpc("skills/list",query,(rows,x)->{
                    JSONObject entry=null;
                    try{if(x==null)entry=CodexSkills.findSystem(rows,args.optString("name"));}catch(Exception ignored){}
                    if(entry==null||!sameAccount(scope)||!running.isEmpty()||phase!=Phase.READY){catalogWriteDone(id,scope,false);return;}
                    rpc("skills/config/write",obj("path",entry.getString("path"),"enabled",enabled),(r,e)->
                        catalogWriteDone(id,scope,e==null&&r!=null&&r.optBoolean("effectiveEnabled",!enabled)==enabled));
                });return;
            }
            String key=switch(op){case "bundled"->"skills.bundled.enabled";case "apps"->"features.apps";case "image_generation"->"features.image_generation";default->"";};
            if(key.isEmpty()){catalogFailure(id);return;}
            catalogWriting=true;
            rpc("config/value/write",obj("keyPath",key,"value",enabled,"mergeStrategy","replace"),(r,e)->
                catalogWriteDone(id,scope,e==null&&r!=null&&"ok".equals(r.optString("status"))));
        });
    }
    void workspaceTurn(JSONObject m,java.io.File root){
        action(()->{
            CodexTurn next=new CodexTurn(m,relay);
            if(catalogWriting||!loggedIn||phase!=Phase.READY&&running.isEmpty()||next.id.isEmpty()||running.size()>=4||running.containsKey(next.id)
                 ||(next.text.isBlank()&&!next.hasAttachments())||next.text.length()>12000||!accountScope.equals(next.scope)){
                next.complete("Codex 当前不可用，请检查登录和运行状态","",false);return;
            }
            if(api()&&!next.model.isEmpty()&&!configuredModel(next.model)){
                next.complete("当前接口未配置该型号，请重新选择模型","",false);return;
            }
            for(Lane old:running.values())if(next.scheduled||old.run.scheduled||next.fullAccess()||old.run.fullAccess()||old.run.session.equals(next.session)
                 ||!next.thread.isEmpty()&&(next.thread.equals(old.run.thread)||next.thread.equals(old.tid))){
                next.complete("该线程正在运行","",false);return;
            }
            try{
                java.io.File dir=new java.io.File(next.cwd).getCanonicalFile();
                String base=root.getCanonicalPath(),cwd=dir.getPath();
                if(!dir.isDirectory()||(!base.equals(cwd)&&!cwd.startsWith(base+"/"))||!next.cwd.equals(cwd)
                     ||(!next.thread.isEmpty()&&!next.thread.matches("[A-Za-z0-9_-]{8,128}"))){
                    next.complete("会话目录或线程标识无效","",false);return;
                }
                next.projectScope=!base.equals(cwd);

            }catch(Exception bad){next.complete("无法读取工作区文件或附件，请检查路径、大小与类型","",false);return;}
            Lane lane=new Lane(next);running.put(next.id,lane);
            step(Phase.SENDING,"正在发送…");lane.prepareInputs(root.getCanonicalFile().toPath());
        });
    }
    void workspaceSteer(JSONObject m){
        action(()->{
            Lane lane=running.get(m.optString("id"));String ticket=m.optString("ticket");
            String text=m.optString("text");
            if(lane==null||!lane.live()||lane.run.scheduled||!loggedIn||lane.run.cancelled||lane.turnId.isEmpty()
                    ||!accountScope.equals(m.optString("scope"))||!lane.run.session.equals(m.optString("sid"))||text.isBlank()||text.length()>12000){
                relay.accept(obj("op","steered","ticket",ticket,"ok",false));return;
            }
            String expected=lane.turnId;
            JSONObject params=Wire.prompt(lane.tid,text).put("expectedTurnId",expected).put("clientUserMessageId",ticket);
            rpc("turn/steer",params,(response,error)->{
                boolean ok=error==null&&expected.equals(response.optString("turnId"));
                relay.accept(obj("op","steered","id",lane.run.id,"ticket",ticket,"ok",ok));
            });
        });
    }
    void terminalStop(JSONObject message){action(()->{
        JSONObject a=message.optJSONObject("args");String id=message.optString("id");
        Lane lane=a==null?null:running.get(a.optString("runId"));
        String handle=a==null?"":a.optString("taskId");
        String process=lane==null?null:lane.terminalIds.get(handle);
        if(process==null||!lane.live()||lane.run.cancelled||!lane.nativeAllowed()||!lane.run.fullAccess()
            ||!accountScope.equals(a.optString("scope"))||!lane.run.session.equals(a.optString("sessionId"))){
            pluginReply(id,obj("ok",false,"message","后台任务不属于当前活动会话或已结束"));return;
        }
        lane.terminalIds.remove(handle);
        rpc("thread/backgroundTerminals/terminate",obj("threadId",lane.tid,"processId",process),(r,e)->{
            boolean ok=r!=null&&r.optBoolean("terminated");pluginReply(id,obj("ok",ok,"message",ok?"已停止":"进程已退出或未能停止"));lane.scheduleTerminals(100);
        });
    });}
    void workspaceStop(String id){action(()->{Lane lane=running.get(id);if(lane!=null)lane.stopRun();});}
    void workspaceAnswer(JSONObject m){action(()->{
        Lane lane=running.get(m.optString("id"));
        if(lane!=null&&loggedIn&&!lane.run.cancelled)lane.answer(m.optString("token"),m.optJSONObject("answers"));
    });}
    private void fail(String reason) {
        shutdown(); loggedIn = false; step(Phase.FAILED, reason);
    }
    private void shutdown() {
        retryProvider=retryScope=null;
        memoryThreads.clear();if(memoryWriter!=null)finishMemory(false);
        for(Lane lane:running.values())lane.shutdownLane();
        running.clear();subscribed.clear();releaseUncertain.clear();projectGrants.clear();nativeGrants.clear();
        accountScope="";models=new org.json.JSONArray();
        ++generation;hostReady=false;catalogWriting=false;rootsActive=false;clearLogin();plan="";
        verifiedProvider="";modelEvidence="";toolEvidence="";
        for (ScheduledFuture<?> timer : timers.values()) timer.cancel(false);
        timers.clear(); pending.clear();
        Process p = proc; proc = null;
        if (p != null) {
            try { input.close(); } catch (IOException ignored) { /* peer may be gone */ }
            try { if (!p.waitFor(1300, TimeUnit.MILLISECONDS)) p.destroyForcibly(); }
            catch (InterruptedException ex) { p.destroyForcibly(); Thread.currentThread().interrupt(); }
        }
    }
    public void close() {
        if (closed) return;
        closed = true;
        loop.execute(() -> { shutdown(); loop.shutdownNow(); });
    }
}
