package dev.pocket.cli;

import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

// Compiled in a separate test classpath. No real binary, user profile, network or credentials.
final class RuntimeFiles {
    final File cwd = new File("/tmp/pocket-test");
    final String shell = "/bin/sh";
    void prepare() { /* fixture */ }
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
            // Check all emitted states, not just the final one: chat, streaming and errors should be capturable.
            if (v.protectCapture() != (v.phase == Session.Phase.AUTH)) throw new AssertionError("unexpected screenshot policy " + v.phase);
            if ((!v.code.isEmpty() || !v.authUrl.isEmpty()) && !v.protectCapture()) throw new AssertionError("unprotected login");
            if (condition.test(v)) return v;
        }
    }
    static Session.View ready() throws Exception { return until(v -> v.phase == Session.Phase.READY); }
    public static void main(String[] args) throws Exception {
        try (Session s = new Session(new RuntimeFiles(), false, updates::add)) {
            if (new Session.View(s).protectCapture()) throw new AssertionError("idle screenshot blocked");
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
            System.out.println("PASS: screenshot policy transitions, offline login flows including device, callback and token exchange 403, callback timeout, cancellation, stale ID, OAuth successful completion, redaction, stream, refusal, interrupt and logout");
        }
    }
}
