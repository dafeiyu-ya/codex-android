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
        final boolean loggedIn, shell, hostReady;
        View(Session s) {
            scope=s.accountScope;phase = s.phase; status = s.status; code = s.code; authUrl = s.authUrl; model = s.model;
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
    private LinuxVm.Factory vmFactory;
    private boolean registeredVm;
    void vmFactory(LinuxVm.Factory value){this.vmFactory=value;}
    interface ReviewFactory { ProjectReview.Ui create(String sid,String id,String cwd); }
    private ReviewFactory reviewFactory;
    void reviewWith(ProjectReview.Ui ui){reviewFactory=ui::scope;}
    void reviewFactory(ReviewFactory factory){reviewFactory=factory;}
    private SampleRead sample;
    private String accountScope="";
    private org.json.JSONArray models=new org.json.JSONArray();
    private Consumer<JSONObject> relay;
    void attach(Consumer<JSONObject> sink) { relay=sink; }
    private void signal() {
        if(relay!=null) relay.accept(obj("op","identity","loggedIn",loggedIn,"ready",phase==Phase.READY||!running.isEmpty(),"documents",hostReady&&reviewFactory!=null,"shell",shell,
            "scope",loggedIn?accountScope:"","model",model,"models",models));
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
            if (localDns) {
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
                step(Phase.STARTING, "检查只读沙箱…");
                rpc("command/exec", Wire.probe(files), (probe, error) -> {
                    shell = Wire.probePassed(probe);
                    if (shell) log("✓ 探针执行成功，测试目录写入被拒绝");
                    else {
                        String why = error != null ? error : Wire.category(probe.optString("stderr")) + " / rc=" + probe.optInt("exitCode", -1);
                        log("! Android 直连沙箱不可用 · " + why);
                        log("直连 Shell 已关闭。可在项目会话中选择 Linux 沙箱，单独自检。");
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
            if ("model/list".equals(method)) {
                timers.remove(id); pending.remove(id);log("模型列表等待超时，保留当前模型");return;
            }
            if (pending.containsKey(id)) fail(method + " · 等待超时");
        }, 45, TimeUnit.SECONDS));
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
        if (method.equals("account/rateLimits/updated") && loggedIn && relay!=null) {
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
        if (method.equals("account/updated") && loggedIn && params.isNull("authMode") && phase != Phase.STARTING) {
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
            loggedIn = r.optJSONObject("account") != null;
            projectGrants.clear();accountScope=CodexTurn.scope(r); models=new org.json.JSONArray();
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
        if (!hostReady) params.remove("dynamicTools");
        rpc("thread/start", params, (r, e) -> {
            if (e != null) { fail("thread/start · " + e); return; }
            try { thread = Wire.checkedThread(r, cwd); }
            catch (Exception ex) { fail("线程目录、权限或服务提供方检查失败"); return; }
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
            if (phase != Phase.READY || loggedIn) return;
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
            if (phase != Phase.READY || !loggedIn) return;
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
    void revokeReads(String sid){
        action(()->{
            if(sid.isEmpty())projectGrants.clear();else projectGrants.remove(sid);
            for(Lane lane:java.util.List.copyOf(running.values()))if(sid.isEmpty()||lane.run.session.equals(sid)){
                if(lane.review!=null)lane.review.revoke();
                if(lane.run.development)lane.stopRun();
            }
        });
    }
    private final Map<String,Lane> running=new HashMap<>(),subscribed=new HashMap<>();
    private final class Lane {
        final CodexTurn run;
        String tid="",turnId="";
        boolean ending,interruptSent,finalizing;
        int toolBudget=60;
        String control;
        ProjectReview.Ui finalReview;
        ScheduledFuture<?> watchdog;
        ProjectReview review;
        SampleRead check;
        final Map<String,TurnQuestion> questions=new HashMap<>();
        final Map<String,String> toolCalls=new HashMap<>();
        LinuxVm guest;
        ProjectReview.Ui guestConsent;
        Lane(CodexTurn run){this.run=run;}
        void prepare()throws Exception{
            if((run.devThread&&!run.vmMode())||(run.development&&!run.thread.isEmpty()&&!run.devThread)){
                end("隔离开发与普通会话分开，请从项目新建对话",false);return;
            }
            if(!run.vmMode()){open();return;}
            if(run.scheduled||!run.projectScope||vmFactory==null||reviewFactory==null||!hostReady){
                end("Linux 沙箱需要在独立项目内手动发起，请在项目页打开会话",false);return;
            }
            guestConsent=reviewFactory.create(run.session,run.id,run.cwd);
            String detail="项目："+run.cwd+"\n\n本轮将复制该目录下符合规则的源码和文本到手机内的临时 Linux，允许 Codex 在只读快照内运行命令。文件和输出可能发送给模型；源码中可能含有密钥，只允许可信项目。\n\n不复制隐藏目录、链接、常见凭据或二进制。单文件最多 1 MiB，共 24 MiB / 3000 个文件。无外网，不挂载手机目录。\n\n临时内存约 448 MiB，首次准备需约 500 MiB 存储。保存修改后需下一轮再验证。";
            if(run.development)detail="项目："+run.cwd+"\n\n仅本轮：将过滤后的项目文本复制到离线 Linux，允许 Codex 在临时副本中编辑、运行代码和测试。文件及命令输出可能发送给模型，源码也可能含密钥，请只选可信项目。\n\n结束后冻结副本，并在只读沙箱中自动运行最多 12 个 test_*.py 检查。仅支持新增和修改，不支持删除或重命名。\n\n真实项目不会直接挂载。必须等你审核差异并点确认保存后才写回。最多 3000 个文本文件、24 MiB，单文件 1 MiB。";
            guestConsent.ask(run.development?"允许本轮隔离开发？":"启动本机 Linux 沙箱？",detail,allowed->action(()->{
                if(!live()||run.cancelled)return;
                guestConsent=null;
                if(!allowed){end("未授权项目快照，本轮没有发送给模型",true);return;}
                run.notice(run.development?"正在创建临时开发副本并检查写入边界…":"正在准备项目只读快照，启动本机 Linux 并验证官方沙箱…");
                guest=vmFactory.create();
                if(run.development){
                    guest.enableWorkCopy();
                    watchdog=loop.schedule(()->action(()->{if(live()){run.notice("达到隔离开发时间上限，未写回");stopRun();}}),20,TimeUnit.MINUTES);
                }
                guest.start(java.nio.file.Paths.get(run.cwd),error->action(()->{
                    if(!live()||run.cancelled)return;
                    if(!error.isEmpty()||!guest.alive()){end(error.isEmpty()?"Linux 执行器连接失败":error,false);return;}
                    registeredVm=true;
                    rpc("environment/add",guest.registration(),(response,e)->{
                        if(!live())return;
                        if(e!=null){end("Codex 未接受本机执行环境 · "+e,false);return;}
                        awaitGuest(0);
                    });
                }));
            }));
        }
        void awaitGuest(int attempt)throws Exception{
            if(!live()||run.cancelled)return;
            if(!guest.alive()||attempt>55){end("Linux 执行器不可用，没有回退到手机终端",false);return;}
            rpc("environment/status",obj("environmentId",LinuxVm.ENV),(r,e)->{
                if(!live()||run.cancelled)return;
                if(e!=null||!"ready".equals(r.optString("status"))){
                    loop.schedule(()->action(()->awaitGuest(attempt+1)),300,TimeUnit.MILLISECONDS);return;
                }
                rpc("environment/info",obj("environmentId",LinuxVm.ENV),(info,why)->{
                    if(!live()||run.cancelled)return;
                    if(why!=null||!"file:///workspace".equals(info.optString("cwd"))||info.optJSONObject("shell")==null
                            ||!"/bin/bash".equals(info.getJSONObject("shell").optString("path"))||!guest.alive()){
                        end("Linux 执行器目录或 Shell 不匹配",false);return;
                    }
                    log(run.development?"✓ 隔离开发 · 副本可写 / 外部拒写 / 禁网 / 普通用户":"✓ Linux 执行器 · 官方只读 / 写入拒绝 / 联网拒绝 / 普通用户");
                    run.notice(guest.summary());open();
                });
            });
        }
        void disposeGuest(){
            if(watchdog!=null)watchdog.cancel(false);
            if(guestConsent!=null){guestConsent.cancel();guestConsent=null;}
            if(guest!=null)guest.close();
        }
        private org.json.JSONArray localOnly(){return new org.json.JSONArray().put(obj("environmentId","local","cwd",run.cwd));}
        boolean opening;
        boolean live(){return running.get(run.id)==this&&!ending;}
        void open()throws Exception{
            if(run.cancelled){end("",true);return;}
            opening=true;
            boolean resume=!run.thread.isEmpty();
            boolean silent=run.mode.equals("dontAsk"),planning=run.mode.equals("plan");
            // The server persists tools at thread creation. Keep schemas available when a later turn switches modes.
            // A schema never grants access: accepts() and the document reviewer enforce the mode on every call.
            boolean register=!run.scheduled&&hostReady&&reviewFactory!=null;
            boolean interactive=register&&!silent;
            boolean dedicated=run.development||run.devThread;
            control=dedicated?guest.isolatedCwd():run.cwd;
            JSONObject params=Wire.start(control,(guest!=null||shell)&&!run.scheduled&&!planning&&!silent);
            if(registeredVm&&!resume)params.put("environments",localOnly());
            if(run.autoCompactWindow>=100000&&run.autoCompactWindow<=1000000)
                params.getJSONObject("config").put("model_auto_compact_token_limit",run.autoCompactWindow);
            if(resume){
                params.remove("ephemeral");params.remove("dynamicTools");
                params.put("threadId",run.thread).put("excludeTurns",true);
            }else{
                params.put("ephemeral",false);
                if(!register)params.remove("dynamicTools");
                else {
                    org.json.JSONArray tools=new org.json.JSONArray();
                    tools.put(SampleRead.spec());
                    WorkspaceFiles.register(tools);tools.put(TurnQuestion.spec());
                    params.put("dynamicTools",tools);
                }
            }
            if(!run.scheduled){
                if(planning)params.put("developerInstructions","Only analyze and propose a plan. Use available read-only pocket tools after user consent. Do not run commands, stage, submit, or write changes.");
                else if(silent)params.put("developerInstructions","Reply from the conversation and explicitly provided context only. Do not request project access, interactive questions or tool approvals. Never claim changes or execution.");
                else if(interactive)params.put("developerInstructions",WorkspaceFiles.GUIDE+(guest==null?"":LinuxVm.GUIDE));
            }
            if(run.development){
                params=Wire.workThread(control,run.thread);
                if(run.autoCompactWindow>=100000&&run.autoCompactWindow<=1000000)params.getJSONObject("config").put("model_auto_compact_token_limit",run.autoCompactWindow);
            }else if(run.devThread){
                params.put("developerInstructions","Use only a read-only filtered Linux /workspace snapshot. No writes, network or access to the Android project. Do not claim edits.");
            }
            rpc(resume?"thread/resume":"thread/start",params,(r,e)->{
                if(!live())return;
                if(e!=null){end((resume?"无法恢复原线程：":"无法新建线程：")+e,false);return;}
                String actual;
                try{actual=run.development?Wire.checkedWorkThread(r,control,run.thread):Wire.checkedThread(r,control,false);}
                catch(Exception mismatch){fail("官方线程权限、目录或环境核对不通过，未提交任务");return;}
                if((resume&&!actual.equals(run.thread))||subscribed.containsKey(actual)){
                    fail("线程返回了错误的会话标识");return;
                }
                tid=actual;subscribed.put(tid,this);
                run.bound(tid,run.model.isEmpty()?r.optString("model",model):run.model);
                if(run.cancelled){end("",true);return;}
                if(interactive&&!dedicated){
                    ProjectReview.Ui ui=reviewFactory.create(run.session,run.id,run.cwd);
                    review=new ProjectReview(run.cwd,ui,job->action(job::run),this::documentReply);
                    if(projectGrants.size()>=128&&!projectGrants.containsKey(run.session))projectGrants.remove(projectGrants.keySet().iterator().next());
                    review.configure(run.mode,run.projectScope,projectGrants.computeIfAbsent(run.session,key->new ProjectReview.Grant()));
                    if(!planning&&run.text.contains(SampleRead.NAME))check=new SampleRead(files.cwd);
                }
                JSONObject prompt=run.prompt(tid);
                if(guest!=null){
                    if(!guest.alive()){end("Linux 已退出，未提交本轮请求",false);return;}
                    prompt.put("environments",Wire.workEnvironment());
                    if(run.development)prompt.put("sandboxPolicy",Wire.workPolicy());
                }else if(registeredVm)prompt.put("environments",localOnly());
                rpc("turn/start",prompt,(reply,error)->{
                    if(!live())return;
                    if(error!=null){end("发送失败 · "+error,false);return;}
                    adoptTurn(reply.getJSONObject("turn").getString("id"));
                });
            });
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
            String name=p.optString("tool");
            if(ask||tool&&name.equals(TurnQuestion.ASK)){
                try{
                    if(questions.size()>=4||tool&&(!p.isNull("namespace")||p.optString("callId").isEmpty()||review==null))throw new IllegalArgumentException();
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
        void event(String method,JSONObject p)throws Exception{
            if(!live())return;
            if(run.development&&method.equals("item/started")&&turnId.equals(p.optString("turnId"))&&p.optJSONObject("item")!=null){
                String kind=p.getJSONObject("item").optString("type");
                if((kind.equals("commandExecution")||kind.equals("fileChange")||kind.equals("dynamicToolCall"))&&--toolBudget<0){
                    run.notice("工具调用超过 60 次，已停止，未写回");stopRun();return;
                }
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
                end(stopped||state.equals("completed")?"":"本轮失败 · "+(error==null?"未完成":Wire.category(error.optString("message"))),stopped);
            }else if(turnId.equals(p.optString("turnId"))){
                if(check!=null&&method.equals("item/completed"))check.observe(p.optJSONObject("item"));
                run.event(method,p);
            }
        }
        void stopRun()throws Exception{
            if(finalizing){
                if(finalReview!=null&&finalReview.committing()){run.notice("已收到保存确认，等待本组写入核对完成");return;}
                run.cancelled=true;
                if(finalReview!=null)finalReview.cancel();
                finishCandidate("","已取消副本审核",true);return;
            }
            if(!live()||run.cancelled)return;
            run.cancelled=true;
            if(!opening){end("",true);return;}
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
            cancelQuestions();ending=true;
            if(run.development&&!stopped&&error.isEmpty()&&!turnId.isEmpty()&&guest!=null){
                finalizing=true;
                step(Phase.RUNNING,"冻结副本并只读复测…");run.notice("命令阶段结束，正在冻结最终版本并独立复测。手机项目尚未改动。");
                if(watchdog!=null)watchdog.cancel(false);
                watchdog=loop.schedule(()->action(()->{if(finalizing&&finalReview==null)finishCandidate("副本回收超时，未写回","",false);}),105,TimeUnit.SECONDS);
                String user=accountScope;
                guest.finish(user+":"+run.session+":"+run.id+":"+tid+":"+turnId,(candidate,why)->action(()->{
                    if(!finalizing||running.get(run.id)!=this)return;
                    if(!loggedIn||!accountScope.equals(user)||run.cancelled){finishCandidate("","用户或会话已更换，未写回",true);return;}
                    if(candidate==null){finishCandidate("隔离副本未写回："+why,"",false);return;}
                    run.notice(candidate.evidence());
                    if(candidate.changes.isEmpty()){finishCandidate("","没有待保存变更",false);return;}
                    step(Phase.RUNNING,"等待审核隔离副本");
                    finalReview=reviewFactory.create(run.session,run.id,run.cwd);
                    run.notice("已关闭 Linux，等待审核 "+candidate.changes.size()+" 个文件。尚未写入手机。");
                    finalReview.reviewCandidate(candidate,user,status->action(()->{
                        if(!finalizing||running.get(run.id)!=this)return;
                        if(status.equals("saved"))finishCandidate("","已确认保存 "+candidate.changes.size()+" 个文件 · "+candidate.revision.substring(0,12)+" · /undo 可撤销",false);
                        else if(status.equals("declined"))finishCandidate("","已丢弃副本，手机项目未更改",false);
                        else finishCandidate("未完成保存："+Wire.clip(status,160),"",false);
                    }));
                }));return;
            }
            disposeGuest();
            if(review!=null)review.close(!stopped&&error.isEmpty(),false);
            String note=check==null?"":"[验证] "+check.outcome();
            if(check!=null)check.close();
            if(!turnId.isEmpty()){
                finished.add(tid+":"+turnId);if(finished.size()>128)finished.remove(finished.iterator().next());
            }
            releaseThread(error,note,stopped);
        }
        void finishCandidate(String error,String note,boolean stopped)throws IOException{
            if(!finalizing)return;
            finalizing=false;disposeGuest();releaseThread(error,note,stopped);
        }
        void releaseThread(String error,String note,boolean stopped)throws IOException{
            if(tid.isEmpty()){release(error,note,stopped);return;}
            rpc("thread/unsubscribe",obj("threadId",tid),(r,e)->{
                if(e!=null)log("! 官方线程取消订阅失败");
                release(error,note,stopped);
            });
        }
        void release(String error,String note,boolean stopped){
            subscribed.remove(tid,this);running.remove(run.id,this);
            run.complete(error,note,stopped);
            if(running.isEmpty())step(Phase.READY,stopped?"已停止":error.isEmpty()?"已完成":error);
            else step(Phase.RUNNING,"正在生成 · "+running.size()+" 个会话");
        }
        void shutdownLane(){
            if(finalReview!=null)finalReview.cancel();finalizing=false;disposeGuest();ending=true;if(review!=null)review.close(false,false);if(check!=null)check.close();questions.clear();
            run.disconnected();
        }
    }
    void workspaceTurn(JSONObject m,java.io.File root){
        action(()->{
            CodexTurn next=new CodexTurn(m,relay);
            if(!loggedIn||phase!=Phase.READY&&running.isEmpty()||next.id.isEmpty()||running.size()>=4||running.containsKey(next.id)
                 ||next.text.isBlank()||next.text.length()>12000||!next.scope.isEmpty()&&!accountScope.equals(next.scope)){
                next.complete("Codex 当前不可用，请检查登录和运行状态","",false);return;
            }
            for(Lane old:running.values())if(next.scheduled||old.run.scheduled||next.vmMode()||old.run.vmMode()||old.run.session.equals(next.session)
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
                if(next.development&&next.hasAttachments()){next.complete("隔离开发不接受独立附件，请从项目目录选择文件","",false);return;}
                next.prepareAttachments(root.getCanonicalFile().toPath());
            }catch(Exception bad){next.complete("无法读取工作区文件或附件，请检查路径、大小与类型","",false);return;}
            Lane lane=new Lane(next);running.put(next.id,lane);
            step(Phase.SENDING,next.vmMode()?"等待授权本机 Linux…":"正在发送…");lane.prepare();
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
            items.clear(); history.append("你\n").append(text).append("\n\nCodex\n");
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
        running.clear();subscribed.clear();projectGrants.clear();registeredVm=false;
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
