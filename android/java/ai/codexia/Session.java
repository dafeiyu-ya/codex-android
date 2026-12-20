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
    enum LoginMethod {
        BROWSER("chatgpt", "浏览器"), DEVICE("chatgptDeviceCode", "设备码");
        final String type, label;
        LoginMethod(String type, String label) { this.type = type; this.label = label; }
    }
    static final class View {
        final Phase phase;
        final String status, diagnostics, code, authUrl, history, model, loginHelp, scope;
        final boolean loggedIn, shell, hostReady, api;
        View(Session s) {
            api=s.api();scope=s.accountScope;phase = s.phase; status = s.status; code = s.code; authUrl = s.authUrl; model = s.model;
            loggedIn = s.loggedIn; shell = s.shell; hostReady = s.hostReady; loginHelp = s.loginHelp;
            diagnostics = s.diag.toString(); history = s.history.toString() + s.items.render();
        }
    }
    private interface Reply { void take(JSONObject result, String error) throws Exception; }
    private interface Action { void run() throws Exception; }
    private final ScheduledThreadPoolExecutor loop = new ScheduledThreadPoolExecutor(1);
    private final RuntimeFiles files;
    private final boolean android;
    private final Consumer<View> observer;
    private final Map<Integer, Reply> pending = new HashMap<>();
    private final Map<Integer, ScheduledFuture<?>> timers = new HashMap<>();
    private final StringBuilder diag = new StringBuilder(), history = new StringBuilder();
    private final Items items = new Items();
    private final LinkedHashSet<String> finished = new LinkedHashSet<>();
    private Phase phase = Phase.IDLE;
    private String status = "尚未启动", code = "", login = "", thread = "", turn = "", model = "";
    // An authorization link lives only until the matching login completes or is cancelled.
    private String authUrl = "", loginHelp = "";
    private int loginStartId = -1;
    private LoginMethod loginMode;
    private ScheduledFuture<?> authTimer;
    private boolean loggedIn, shell, hostReady, dirty, stopPending;
    private int nextId, generation;
    private long turnSerial;
    interface ReviewFactory { ProjectReview.Ui create(String sid,String id,String cwd); }
    private ReviewFactory reviewFactory;
    void reviewWith(ProjectReview.Ui ui){reviewFactory=ui::scope;}
    void reviewFactory(ReviewFactory factory){reviewFactory=factory;}
    private SampleRead sample;
    private String accountScope="";
    private String endpoint="",provider="codex",apiScope="",apiLabel="",defaultModel="";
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
        selected.apply(b,files.base);endpoint=selected.url;apiScope=selected.scope;apiLabel=selected.label;defaultModel=selected.model;models=selected.catalog();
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
    void replaceProviders(ProviderVaultChange change,boolean restart,boolean dns,Consumer<String> done){
        action(()->{
            if(!running.isEmpty()||phase!=Phase.READY&&phase!=Phase.FAILED){done.accept("请先结束任务或授权操作");return;}
            try{change.commit();available=ProviderConfig.summaries(source.read());}
            catch(Exception e){done.accept(e instanceof ProviderConfig.Invalid?e.getMessage():"未能安全保存提供商配置");return;}
            if(restart){
                browserAfterRestart=false;shutdown();loggedIn=false;model="";loginHelp="";
                step(Phase.STARTING,"正在切换模型提供商…");start(dns);
            }else signal();
            done.accept("");
        });
    }
    interface ProviderVaultChange { void commit() throws Exception; }
    private org.json.JSONArray models=new org.json.JSONArray();
    private Consumer<JSONObject> relay;
    void attach(Consumer<JSONObject> sink) { relay=sink; }
    private void signal() {
        if(relay!=null) relay.accept(obj("op","identity","loggedIn",loggedIn,"ready",phase==Phase.READY||!running.isEmpty(),"documents",hostReady&&reviewFactory!=null,"shell",shell,
            "scope",loggedIn?accountScope:"","model",model,"models",models,"provider",provider,"providers",available));
    }
    private Process proc;
    private BufferedWriter input;
    private String toolStatus="";
    void toolStatus(String status){toolStatus=status;}
    private LocalDnsTunnel tunnel;
    private boolean browserAfterRestart;
    void changeNetwork(boolean localDns, boolean freshLogin) {
        action(()->{
            if((phase!=Phase.READY && phase!=Phase.FAILED)||!running.isEmpty())return;
            browserAfterRestart=freshLogin&&!loggedIn;
            step(Phase.STARTING,"正在切换 Codex 网络…");
            shutdown();
            start(localDns);
        });
    }
    private volatile boolean closed;

    Session(RuntimeFiles files, boolean android, Consumer<View> observer) {
        this.files = files; this.android = android; this.observer = observer;
        loop.setRemoveOnCancelPolicy(true);
    }
    private void publish() { dirty = false; if (!closed) observer.accept(new View(this)); }
    private void changed() {
        if (dirty) return;
        dirty = true;
        loop.schedule(() -> { if (dirty) publish(); }, 65, TimeUnit.MILLISECONDS);
    }
    private void step(Phase state, String text) { phase = state; status = text; publish(); signal(); }
    private void log(String line) {
        if (diag.length() > 3200) diag.delete(0, diag.indexOf("\n", 700) + 1);
        diag.append(line).append('\n');
    }
    private void action(Action action) {
        if (closed) return;
        loop.execute(() -> {
            if (closed) return;
            try { action.run(); }
            catch (Exception e) { fail("异常 / " + e.getClass().getSimpleName() + " · " + Wire.category(e.toString())); }
        });
    }
    void start(boolean localDns) {
        action(() -> {
            if (proc != null) return;
            models=new org.json.JSONArray();
            diag.setLength(0); history.setLength(0); items.clear();
            loggedIn = shell = hostReady = false; code = login = thread = turn = model = "";
            log("Pocket CLI " + Pins.APP_VERSION + "    /    ARM64");
            if(!toolStatus.isEmpty())log(toolStatus);
            step(Phase.STARTING, "检查官方程序的 SHA-256…");
            files.prepare();
            log("✓ CLI + bwrap · SHA-256 匹配");
            step(Phase.STARTING, "检测原版可执行文件…");
            files.version();
            log("✓ codex-cli " + Pins.VERSION);
            step(Phase.STARTING, "检查 Code Mode Host…");
            String hostError = files.hostCheck();
            hostReady = hostError == null;
            log(hostReady ? "✓ Code Mode Host · SHA-256 匹配 · stdio 就绪" : "! Code Mode Host · " + hostError);
            if (android) {
                step(Phase.STARTING, "读取 Android 系统根证书…");
                log("✓ Android 系统根证书 · " + files.androidRoots());
            }
            ProcessBuilder pb = files.command("app-server", "--stdio");
            try{configure(pb);}catch(Exception unavailable){fail("提供商配置或密钥不可用，未自动切换。请检查接口设置");return;}
            if (localDns&&!api()) {
                tunnel = new LocalDnsTunnel();
                tunnel.apply(pb.environment());
                log("网络 · 已启用本机 CONNECT（仅指定域名）");
            } else log("网络 · 直连");
            step(Phase.STARTING, "连接本地 App Server…");
            Process p = pb.start(); proc = p;
            int current = ++generation;
            input = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            new Thread(() -> drain(p.getErrorStream()), "cli-stderr").start();
            new Thread(() -> read(p, current), "cli-stdout").start();
            rpc("initialize", Wire.init(), (r, e) -> {
                if (e != null) { fail(e); return; }
                send(obj("method", "initialized", "params", obj()));
                log("✓ App Server · initialize");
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
            StringBuilder line = new StringBuilder(); int c;
            while ((c = reader.read()) != -1 && !closed) {
                if (c != '\n') {
                    if (line.length() > 4 * 1024 * 1024) throw new IOException("oversize");
                    line.append((char)c); continue;
                }
                if (line.length() == 0) continue;
                JSONObject msg = new JSONObject(line.toString()); line.setLength(0);
                // Back-pressure: one decoded frame at a time, no unlimited UI queue.
                loop.submit(() -> { if (!closed && generation == gen) receive(msg); return null; }).get();
            }
            String exit = p.waitFor(800, TimeUnit.MILLISECONDS) ? " · rc=" + p.exitValue() : "";
            action(() -> { if (gen == generation) fail("CLI 已断开" + exit); });
        } catch (Exception bad) {
            action(() -> { if (gen == generation) fail("协议中断 · " + bad.getClass().getSimpleName()); });
        }
    }
    private void send(JSONObject frame) throws IOException {
        input.write(frame.toString()); input.write('\n'); input.flush();
    }
    private int rpc(String method, JSONObject params, Reply reply) throws IOException {
        final int id = ++nextId;
        pending.put(id, reply);
        timers.put(id, loop.schedule(() -> {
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
                timers.remove(id); pending.remove(id);log("模型列表等待超时，保留当前模型");return;
            }
            if (pending.containsKey(id)) fail(method + " · 等待超时");
        }, method.equals("mcpServerStatus/list")?26:45, TimeUnit.SECONDS));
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
                    loginFailed(err.optString("message"), true, " / RPC " + err.optInt("code"));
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
            if(method.equals("item/tool/call")){readSample(request,q);return;}
            send(Wire.refuse(method,request));log("! 已拒绝额外授权或不支持的工具请求");
            if(inTurn()&&q!=null&&thread.equals(q.optString("threadId"))&&turn.equals(q.optString("turnId")))
                items.put("denied", "\n[未授予额外权限]\n");
            changed();return;
        }
        JSONObject params = msg.optJSONObject("params");
        if (params == null) return;
        if (method.equals("account/login/completed")) {
            if (login.isEmpty() || !login.equals(params.optString("loginId"))) return;
            if (!params.optBoolean("success")) {
                loginFailed(params.optString("error"), false, "");
            } else {
                log("✓ " + loginMode.label + " · account/login/completed");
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
        if (!running.isEmpty() || !inTurn() || !thread.equals(params.optString("threadId"))) return;
        if (method.equals("turn/started")) {
            adopt(params.getJSONObject("turn").getString("id")); return;
        }
        if (turn.isEmpty()) return;
        if (method.equals("turn/completed")) {
            JSONObject result = params.getJSONObject("turn");
            if (!turn.equals(result.getString("id"))) return;
            String state = result.getString("status");
            String text = "completed".equals(state) ? "已完成" : "interrupted".equals(state) ? "已停止" : "本轮失败";
            JSONObject err = result.optJSONObject("error");
            if (err != null) text += " · " + Wire.category(err.optString("message"));
            if (sample != null && "completed".equals(state))
                text = sample.verified() ? "读文件验证通过" : "读文件验证未通过";
            log("turn/completed · " + text); finish(text); return;
        }
        if (!turn.equals(params.optString("turnId"))) return;
        if (sample != null && method.equals("item/completed")) sample.observe(params.optJSONObject("item"));
        if (method.equals("error")) {
            status = params.optBoolean("willRetry") ? "服务正在重试…" : "本轮发生错误";
        } else items.apply(method, params);
        changed();
    }
    private void readSample(Object id, JSONObject params) throws IOException {
        SampleRead current = sample;
        if (current == null || !loggedIn || phase != Phase.RUNNING || !current.accept(params, thread, turn)) {
            send(SampleRead.response(id, null));
            return;
        }
        rpc("fs/readFile", current.readParams(), (r, e) -> {
            boolean active = current == sample && phase == Phase.RUNNING && loggedIn;
            String read = active && e == null ? current.validate(r) : null;
            send(SampleRead.response(id, read));
            if (!active) return;
            log(read != null ? "✓ pocket_read_sample · fs/readFile" : "! pocket_read_sample · 文件读取或校验失败");
            items.put("local:sample", read != null ? "[本机文件] " + read + "\n" : "[本机文件读取失败]\n");
            changed();
        });
    }
    private void clearSample() {
        if (sample != null) sample.close();
        sample = null;
    }
    private void readAccount() throws IOException {
        rpc("account/read", obj("refreshToken", false), (r, e) -> {
            if (e != null) { fail("account/read · " + e); return; }
            if(api()){
                if(r.optBoolean("requiresOpenaiAuth",true)||r.optJSONObject("account")!=null){fail("提供商与当前认证方式不一致，未发送任务");return;}
                loggedIn=true;accountScope=apiScope;projectGrants.clear();nativeGrants.clear();resetThread();return;
            }
            loggedIn = r.optJSONObject("account") != null;
            projectGrants.clear();nativeGrants.clear();accountScope=CodexTurn.scope(r); models=new org.json.JSONArray();
            log("✓ account/read · " + (loggedIn ? "已授权" : "未登录"));
            resetThread();
        });
    }
    private void resetThread() throws IOException {
        history.setLength(0); items.clear(); finished.clear(); model = "";
        step(Phase.STARTING, "创建临时只读线程…");
        if (!thread.isEmpty()) {
            String old = thread; thread = "";
            rpc("thread/unsubscribe", obj("threadId", old), (r,e) -> {
                if (e != null) fail("关闭旧线程失败 · " + e); else createThread();
            });
        } else createThread();
    }
    private void createThread() throws IOException {
        String cwd = files.cwd.getCanonicalPath();
        JSONObject params = Wire.start(cwd, shell);
        try{bindProvider(params,"");}catch(Exception e){throw new IOException("接口配置无效");}
        if (!hostReady) params.remove("dynamicTools");
        rpc("thread/start", params, (r, e) -> {
            if (e != null) { fail("thread/start · " + e); return; }
            try { thread = Wire.checkedThread(r,cwd,true,expectedProvider());if(api()&&!defaultModel.equals(r.optString("model")))throw new IOException(); }
            catch (Exception ex) { fail("线程目录、权限或服务提供方检查失败"); return; }
            if(api()){
                model=defaultModel;verifiedProvider=provider;log("✓ 自定义 Responses 提供商 · 本地线程已核对");
                step(Phase.READY,apiLabel+" · 配置已加载，服务状态以实际请求为准");return;
            }
            model = Wire.clip(r.optString("model"), 48);
            log("✓ thread/start · 临时只读 / 不自动批准");
            step(Phase.READY, loggedIn ? "已连接，可以发送" : "已连接，请登录 ChatGPT");
            if (browserAfterRestart) {
                browserAfterRestart=false;
                if (!loggedIn) login(LoginMethod.BROWSER);
            }
            if(relay!=null && loggedIn) {
                final String scope=accountScope;
                rpc("model/list",obj("limit",100), (reply,error)->{
                    if(error!=null||!scope.equals(accountScope))return;
                    org.json.JSONArray list=reply.optJSONArray("data");
                    if(list==null)return;
                    for (int n=0;n<list.length();n++) {
                        JSONObject m=list.optJSONObject(n);if(m==null||m.optBoolean("hidden"))continue;
                        String id=m.optString("model",m.optString("id"));
                        org.json.JSONArray efforts=new org.json.JSONArray(), choices=m.optJSONArray("supportedReasoningEfforts");
                        for(int idx=0;choices!=null && idx<choices.length();idx++){
                            JSONObject choice=choices.optJSONObject(idx);
                            String name=choice==null?"":choice.optString("reasoningEffort");
                            if(!name.isEmpty())efforts.put(name);
                        }
                        if(!id.isEmpty())models.put(obj("id",id,"name",m.optString("displayName",id),"efforts",efforts));
                    }
                    signal();
                });
            }
        });
    }
    void newThread() { action(() -> { if (phase == Phase.READY) resetThread(); }); }
    private void loginFailed(String raw, boolean starting, String rpcCode) {
        LoginFailure failure = LoginFailure.analyze(raw, loginMode == LoginMethod.BROWSER, starting);
        log("! " + loginMode.label + " · account/login/" + (starting ? "start" : "completed")
                + " · " + failure.summary() + rpcCode);
        if (tunnel!=null) log("本机 DNS · " + tunnel.status());
        log("诊断时间 · " + java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        clearLogin();
        loginHelp = failure.help;
        if (tunnel != null) loginHelp += "\n本机 DNS · " + tunnel.status();
        step(Phase.READY, failure.summary());
    }
    void login(LoginMethod mode) {
        action(() -> {
            if (api() || phase != Phase.READY || loggedIn) return;
            loginHelp = ""; loginMode = mode;
            boolean browser = mode == LoginMethod.BROWSER;
            step(Phase.STARTING, browser ? "准备本机浏览器登录…" : "申请设备授权码…");
            loginStartId = rpc("account/login/start", obj("type", mode.type), (r, e) -> {
                if (!(browser ? Wire.validBrowserLogin(r) : Wire.validLogin(r))) {
                    fail(mode.label + "登录响应不符合安全要求，已终止"); return;
                }
                login = r.getString("loginId");
                if (browser) authUrl = r.getString("authUrl");
                else code = r.getString("userCode");
                log("✓ " + mode.label + " · account/login/start · 等待用户授权");
                step(Phase.AUTH, browser ? "请在本机浏览器完成登录" : "等待设备码授权");
                // Codex times out browser logins in 10 min and device codes in 15 min.
                // A short grace allows it to report its own timeout before our local cleanup.
                authTimer = loop.schedule(this::cancelLogin, browser ? 615 : 915, TimeUnit.SECONDS);
            });
        });
    }
    private void clearLogin() {
        if (authTimer != null) authTimer.cancel(false);
        authTimer = null;
        loginMode = null; loginStartId = -1;
        login = code = authUrl = loginHelp = "";
    }
    void cancelLogin() {
        action(() -> {
            if (phase != Phase.AUTH) return;
            String cancel = login;
            clearLogin();
            step(Phase.STARTING, "取消登录…");
            rpc("account/login/cancel", obj("loginId", cancel), (r,e) -> {
                if (e != null) { fail("取消登录失败，已断开"); return; }
                log("已取消登录，正在确认账号状态"); readAccount();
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
    private boolean inTurn() { return phase == Phase.SENDING || phase == Phase.RUNNING || phase == Phase.STOPPING; }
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
        SampleRead check;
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
        final Map<String,ProjectReview.Ui> basicRequests=new HashMap<>();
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
            basicRequests.put(key,ui);
            ui.ask("设备工具 · "+name,prompt+(args.length()==0?"":"\n\n"+args),yes->action(()->{
                if(!live()||basicRequests.get(key)!=ui)return;
                if(!yes||!accepts(p)||!nativeAllowed()||!basic.enabled(name)){
                    basicRequests.remove(key);send(WorkspaceFiles.reply(id,false,"Declined or expired"));return;
                }
                basic.execute(name,args,run.cwd,()->!privilegedClosed,r->action(()->{
                    if(!live()||!basicRequests.remove(key,ui))return;
                    boolean allowed=accepts(p)&&nativeAllowed()&&basic.enabled(name);
                    send(WorkspaceFiles.reply(id,allowed&&r.optBoolean("ok"),allowed?r.toString():"Authorization expired"));
                }));
            }));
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
        private record PendingApproval(ProjectReview.Ui dialog,OfficialApproval.Prompt prompt,Object request){}
        final Map<String,PendingApproval> approvals=new HashMap<>();
        final Map<String,JSONObject> fileItems=new HashMap<>();
        String approvalKey(Object id){return (id instanceof Number?"n:":"s:")+id;}
        void discardApproval(Object id){
            PendingApproval a=approvals.remove(approvalKey(id));if(a!=null)a.dialog.cancel();
        }
        void clearApprovals(boolean reply)throws IOException{
            for(PendingApproval a:approvals.values()){a.dialog.cancel();if(reply)send(a.prompt.no());}
            approvals.clear();fileItems.clear();
        }
        void requestApproval(String method,Object id,JSONObject p)throws Exception{
            String key=approvalKey(id);
            if(approvals.containsKey(key))return;
            if(!run.fullAccess()||!nativeAllowed()||approvals.size()>=6||reviewFactory==null){send(Wire.refuse(method,id));return;}
            OfficialApproval.Prompt prompt=OfficialApproval.parse(method,id,p,fileItems.get(p.optString("itemId")));
            if(prompt==null){send(Wire.refuse(method,id));run.notice("授权范围不完整或不可展示，已拒绝此次请求");return;}
            ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);
            PendingApproval token=new PendingApproval(ui,prompt,id);approvals.put(key,token);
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
            String detail="起始目录："+run.cwd+(run.serverNames.isEmpty()?"":"\n已启用 MCP："+run.serverNames)+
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
            for(ProjectReview.Ui u:basicRequests.values())u.cancel();basicRequests.clear();
            if(nativeConsent!=null){nativeConsent.cancel();nativeConsent=null;}
            if(commandConsent!=null){commandConsent.cancel();commandConsent=null;}
        }
        java.util.concurrent.FutureTask<Void> attachmentJob;
        void prepareInputs(java.nio.file.Path root)throws Exception{
            if(!run.hasAttachments()){prepare();return;}
            Object directory=directoryIdentity();
            if(directory==null){end("项目目录不可用",false);return;}
            step(Phase.SENDING,"准备所选附件…");
            attachmentJob=new java.util.concurrent.FutureTask<>(()->{
                try{
                    run.prepareAttachments(root);
                    action(()->{
                        if(!live()||run.cancelled)return;
                        if(!loggedIn||!accountScope.equals(run.scope)||!directory.equals(directoryIdentity())){end("账号或目录变化，附件未发送",true);return;}
                        attachmentJob=null;prepare();
                    });
                }catch(Exception|OutOfMemoryError bad){action(()->{if(live())end("附件未发送。仅支持图片、UTF-8 文本（单个 256 KiB）及未加密 PDF（合计最多 8 页、转图后 3 MiB）",false);});}
                return null;
            });
            new Thread(attachmentJob,"codex-input").start();
        }
        boolean opening,sawModelOutput;
        boolean live(){return running.get(run.id)==this&&!ending;}
        void open()throws Exception{
            if(run.cancelled){end("",true);return;}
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
            bindProvider(params,run.model);
            rpc(resume?"thread/resume":"thread/start",params,(r,e)->{
                if(!live())return;
                if(e!=null){end((resume?"无法恢复原线程：":"无法新建线程：")+e,false);return;}
                String actual;
                try{actual=run.fullAccess()?Wire.checkedNativeThread(r,control,expectedProvider()):Wire.checkedThread(r,control,false,expectedProvider());
                    if(api()&&!(run.model.isEmpty()?defaultModel:run.model).equals(r.optString("model")))throw new IOException();}
                catch(Exception mismatch){fail("官方线程权限、目录或环境核对不通过，未提交任务");return;}
                if((resume&&!actual.equals(run.thread))||subscribed.containsKey(actual)){
                    fail("线程返回了错误的会话标识");return;
                }
                tid=actual;subscribed.put(tid,this);
                run.bound(tid,run.model.isEmpty()?r.optString("model",model):run.model);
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
                    if(!planning&&run.text.contains(SampleRead.NAME))check=new SampleRead(files.cwd);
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
                if(run.fullAccess())prompt.put("sandboxPolicy",obj("type","dangerFullAccess")).put("approvalPolicy","never");
                rpc("turn/start",prompt,(reply,error)->{
                    if(!live())return;
                    if(error!=null){end("发送失败 · "+error,false);return;}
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
            }else if(tool&&check!=null&&check.accept(p,tid,turnId)){
                SampleRead current=check;
                rpc("fs/readFile",check.readParams(),(r,e)->{
                    String data=accepts(p)&&check==current&&e==null?current.validate(r):null;
                    send(SampleRead.response(id,data));
                });
            }else{
                send(tool?WorkspaceFiles.reply(id,false,"Not available"):Wire.refuse(method,id));
                if(method.endsWith("requestApproval"))run.notice("已拒绝额外权限，未改变沙箱策略");
            }
        }
        void answer(String token,JSONObject answers)throws Exception{
            TurnQuestion q=questions.remove(token);if(q==null||!live())return;
            send(q.response(answers));relay.accept(obj("op","resolved","id",run.id,"token",token,"accepted",answers!=null));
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
            if(method.equals("serverRequest/resolved")){discardApproval(p.opt("requestId"));resolveDevice(p.opt("requestId"));return;}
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
                end(stopped||state.equals("completed")?"":"本轮失败 · "+(error==null?"未完成":Wire.category(error.optString("message"))),stopped);
            }else if(turnId.equals(p.optString("turnId"))){
                JSONObject item=p.optJSONObject("item");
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
                if(run.fullAccess()&&item!=null&&"fileChange".equals(item.optString("type"))){
                    String k=item.optString("id");
                    if(method.equals("item/started")&&fileItems.size()<12&&item.toString().length()<=20000)fileItems.put(k,item);
                    if(method.equals("item/completed"))fileItems.remove(k);
                }
                if(method.equals("item/completed")&&item!=null&&"mcpToolCall".equals(item.optString("type"))&&mcpLoaded.has(item.optString("server"))){
                    boolean success="completed".equals(item.optString("status"))&&item.isNull("error");
                    mcpReport(item.optString("server"),obj("call",success?"completed":"failed"));
                }
                if(check!=null&&method.equals("item/completed"))check.observe(p.optJSONObject("item"));
                run.event(method,p);
            }
        }
        void stopRun()throws Exception{
            if(!live()||run.cancelled)return;
            run.cancelled=true;
            if(!opening){end("",true);return;}
            for(DeviceCall c:deviceQueue)send(WorkspaceFiles.reply(c.id(),false,"Cancelled"));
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
            String note=check==null?"":"[验证] "+check.outcome();
            if(check!=null)check.close();
            if(!turnId.isEmpty()){
                finished.add(tid+":"+turnId);if(finished.size()>128)finished.remove(finished.iterator().next());
            }
            releaseThread(error,note,stopped);
        }
        boolean unsubscribed(JSONObject result,String error){
            return error==null&&result!=null&&java.util.Set.of("unsubscribed","notLoaded","notSubscribed").contains(result.optString("status"));
        }
        void releaseThread(String error,String note,boolean stopped)throws IOException{
            if(tid.isEmpty()){release(error,note,stopped);return;}
            rpc("thread/unsubscribe",obj("threadId",tid),(r,e)->{
                if(!unsubscribed(r,e)){releaseUncertain.add(tid);log("! 官方线程取消订阅未确认");}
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
            cancelConsent();ending=true;if(review!=null)review.close(false,false);if(check!=null)check.close();questions.clear();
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
    void workspaceTurn(JSONObject m,java.io.File root){
        action(()->{
            CodexTurn next=new CodexTurn(m,relay);
            if(!loggedIn||phase!=Phase.READY&&running.isEmpty()||next.id.isEmpty()||running.size()>=4||running.containsKey(next.id)
                 ||next.text.isBlank()||next.text.length()>12000||!accountScope.equals(next.scope)){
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
    void sendText(String text) {
        action(()->{if(phase==Phase.READY && loggedIn && !text.trim().isEmpty() && text.length()<=12000)dispatch(text);});
    }
    private void dispatch(String text) throws Exception {
            if (text.contains(SampleRead.NAME)) {
                if (!hostReady) {
                    step(Phase.READY,"Code Mode Host 不可用，未发送测试请求"); return;
                }
                try { sample = new SampleRead(files.cwd); }
                catch (IOException unavailable) { step(Phase.READY,"无法创建测试文件，未发送消息"); return; }
            }
            items.clear(); history.append("用户\n").append(text).append("\n\nCodex\n");
            turn = ""; stopPending = false; final long serial = ++turnSerial;
            step(Phase.SENDING, "正在发送…");
            rpc("turn/start", Wire.prompt(thread, text), (r, e) -> {
                if (serial != turnSerial || !inTurn()) return;
                if (e != null) { log("! turn/start · " + e); finish("发送失败 · " + e); return; }
                adopt(r.getJSONObject("turn").getString("id"));
            });
    }
    private void adopt(String id) throws IOException {
        if (!turn.isEmpty() || id.isEmpty() || finished.contains(id)) return;
        turn = id;
        if (stopPending) interrupt(); else step(Phase.RUNNING, "正在生成…");
    }
    void stop() {
        action(() -> {
            if (!inTurn() || stopPending) return;
            if(!running.isEmpty())return;
            stopPending = true; step(Phase.STOPPING, "正在停止…");
            if (!turn.isEmpty()) interrupt();
        });
    }
    private void interrupt() throws IOException {
        long serial = turnSerial;
        rpc("turn/interrupt", obj("threadId", thread, "turnId", turn), (r, e) -> {
            if (serial == turnSerial && inTurn() && e != null) fail("中断失败，已关闭连接 · " + e);
        });
        loop.schedule(() -> { if (serial == turnSerial && phase == Phase.STOPPING) fail("中断超时，已关闭进程"); }, 12, TimeUnit.SECONDS);
    }
    private void finish(String state) {
        if (sample != null) {
            if (state.startsWith("读文件验证")) {
                String outcome = sample.outcome();
                log("读文件验证 · " + outcome);
                items.put("local:verification", "\n[验证] " + outcome);
            }
            clearSample();
        }
        if (!turn.isEmpty()) finished.add(turn);
        if (finished.size() > 128) finished.remove(finished.iterator().next());
        history.append(items.render()).append("\n· ").append(state).append("\n\n");
        if (history.length() > 48000) history.delete(0, StreamRevealText.safeCutIndex(history.toString(), history.length()-36000));
        items.clear(); turn = ""; stopPending = false;
        step(Phase.READY, state);
    }
    private void fail(String reason) {
        browserAfterRestart=false;
        log("× " + status + " / " + reason);
        shutdown(); loggedIn = false; step(Phase.FAILED, reason);
    }
    private void shutdown() {
        for(Lane lane:running.values())lane.shutdownLane();
        running.clear();subscribed.clear();releaseUncertain.clear();projectGrants.clear();nativeGrants.clear();
        accountScope="";models=new org.json.JSONArray();
        ++generation; ++turnSerial; hostReady = false; clearLogin(); clearSample(); thread = turn = "";
        for (ScheduledFuture<?> timer : timers.values()) timer.cancel(false);
        timers.clear(); pending.clear();
        Process p = proc; proc = null;
        if (p != null) {
            try { input.close(); } catch (IOException ignored) { /* peer may be gone */ }
            try { if (!p.waitFor(1300, TimeUnit.MILLISECONDS)) p.destroyForcibly(); }
            catch (InterruptedException ex) { p.destroyForcibly(); Thread.currentThread().interrupt(); }
        }
        if (tunnel != null) { tunnel.close(); tunnel = null; }
    }
    void disconnect() { action(() -> { shutdown(); loggedIn = shell = false; model = ""; history.setLength(0); items.clear(); step(Phase.IDLE, "已断开"); }); }
    public void close() {
        if (closed) return;
        closed = true;
        loop.execute(() -> { shutdown(); loop.shutdownNow(); });
    }
}
