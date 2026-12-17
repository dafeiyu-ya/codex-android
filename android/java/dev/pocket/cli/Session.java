package dev.pocket.cli;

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
import static dev.pocket.cli.Wire.obj;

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
        final String status, diagnostics, code, authUrl, history, model, loginHelp;
        final boolean loggedIn, shell, hostReady;
        View(Session s) {
            phase = s.phase; status = s.status; code = s.code; authUrl = s.authUrl; model = s.model;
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
    private SampleRead sample;
    private Process proc;
    private BufferedWriter input;
    private LocalDnsTunnel tunnel;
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
    private void step(Phase state, String text) { phase = state; status = text; publish(); }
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
                pb.environment().put("HTTPS_PROXY", tunnel.endpoint());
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
                        log("! 只读探针未通过 · " + why);
                        log("已请求关闭 Shell 和统一执行，不放宽沙箱");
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
            if ("item/tool/call".equals(method)) {
                readSample(msg.get("id"), msg.optJSONObject("params"));
                return;
            }
            send(Wire.refuse(method, msg.get("id")));
            log("! 已拒绝额外授权或不支持的工具请求");
            JSONObject p = msg.optJSONObject("params");
            if (inTurn() && p != null && thread.equals(p.optString("threadId")) && turn.equals(p.optString("turnId")))
                items.put("denied", "\n[未授予额外权限]\n");
            changed(); return;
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
        if (method.equals("account/updated") && loggedIn && params.isNull("authMode") && phase != Phase.STARTING) {
            loggedIn = false; fail("授权已失效，请重新连接"); return;
        }
        if (!inTurn() || !thread.equals(params.optString("threadId"))) return;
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
        });
    }
    void newThread() { action(() -> { if (phase == Phase.READY) resetThread(); }); }
    private void loginFailed(String raw, boolean starting, String rpcCode) {
        LoginFailure failure = LoginFailure.analyze(raw, loginMode == LoginMethod.BROWSER, starting);
        log("! " + loginMode.label + " · account/login/" + (starting ? "start" : "completed")
                + " · " + failure.summary() + rpcCode);
        log("诊断时间 · " + java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        clearLogin();
        loginHelp = failure.help;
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
    void sendText(String text) {
        action(() -> {
            if (phase != Phase.READY || !loggedIn || text.trim().isEmpty() || text.length() > 12000) return;
            if (text.contains(SampleRead.NAME)) {
                if (!hostReady) {
                    step(Phase.READY, "Code Mode Host 不可用，未发送测试请求"); return;
                }
                try { sample = new SampleRead(files.cwd); }
                catch (IOException unavailable) { step(Phase.READY, "无法创建测试文件，未发送消息"); return; }
            }
            items.clear(); history.append("你\n").append(text).append("\n\nCodex\n");
            turn = ""; stopPending = false; final long serial = ++turnSerial;
            step(Phase.SENDING, "正在发送…");
            rpc("turn/start", Wire.prompt(thread, text), (r, e) -> {
                if (serial != turnSerial || !inTurn()) return;
                if (e != null) { log("! turn/start · " + e); finish("发送失败 · " + e); return; }
                adopt(r.getJSONObject("turn").getString("id"));
            });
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
        log("× " + status + " / " + reason);
        shutdown(); loggedIn = false; step(Phase.FAILED, reason);
    }
    private void shutdown() {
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
