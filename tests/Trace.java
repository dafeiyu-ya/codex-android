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
            if (v.diagnostics.contains("TEST-1234") || v.diagnostics.contains("PRIVATE")) throw new AssertionError("sensitive diagnostic");
            if (condition.test(v)) return v;
        }
    }
    static Session.View ready() throws Exception { return until(v -> v.phase == Session.Phase.READY); }
    public static void main(String[] args) throws Exception {
        try (Session s = new Session(new RuntimeFiles(), false, updates::add)) {
            s.start(false);
            if (ready().loggedIn) throw new AssertionError();
            s.login(); until(v -> v.code.equals("TEST-1234"));
            s.cancelLogin(); if (ready().loggedIn) throw new AssertionError();
            s.login(); until(v -> v.phase == Session.Phase.AUTH);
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
            System.out.println("PASS: synthetic device flow, cancellation, login ID matching, streams, refusal, interrupt, logout and redaction");
        }
    }
}
