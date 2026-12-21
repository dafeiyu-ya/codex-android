package ai.codexia.ui.shell;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import ai.codexia.ui.chat.contract.BlockHostCallbacks;
import ai.codexia.ui.chat.core.ChatAdapter;
import ai.codexia.ui.model.ChatState;
import ai.codexia.ui.model.DrawerLogic;
import ai.codexia.ui.model.DrawerModels;
import ai.codexia.ui.model.ImageBlock;
import ai.codexia.ui.model.LiveStatusModels;
import ai.codexia.ui.model.LiveStatusQueries;
import ai.codexia.ui.model.MiniJson;
import ai.codexia.ui.model.NativeStreamEvent;
import ai.codexia.ui.model.ToolGroupBlock;
import ai.codexia.ui.model.ToolStepRowBlock;
import ai.codexia.ui.model.UiBlock;
import ai.codexia.ui.net.NativeActionClient;
import ai.codexia.ui.net.NativeChatClient;
import ai.codexia.ui.net.NativeDrawerClient;
import ai.codexia.ui.net.NativeSseClient;
import ai.codexia.ui.store.Store;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.UiMotion;
import ai.codexia.ui.widgets.RichTextFormatter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * 聊天控制器流式增量派发、SSE 生命周期、子代理/书签异步拉取与历史跳转辅助（抽离自 NativeChatController）。
 */
public final class NativeChatStreamHelper {
    interface Host {
        long viewGenCounter();
        boolean isDestroyed();
        NativeTheme theme();
        NativeChatController.GlobalListener globalListener();
        void notifyLivenessChanged();
        void refreshCurrentSilent(long gen, String sid);
    }

    private final Context appCtx;
    private final Handler ui;
    private final ExecutorService io;
    private final Store<ChatState> store;
    private final SessionAuxCache aux;
    private final SessionPageCache pageCache;
    private final ChatLivenessTracker liveness;
    private final ChatFrameBatcher batcher;
    private final Host host;
    private final int pageBlockBudget, maxJumpPages;
    private volatile long subscription;
    private NativeSseClient sseClient;
    private boolean foreground=true;
    boolean foreground(boolean visible){
        synchronized(streamOrderLock){
            foreground=visible;
            if(sseClient==null)return false;
            sseClient.foreground(visible);return sseClient.recent();
        }
    }
    boolean hasClient(){synchronized(streamOrderLock){return sseClient!=null;}}
    private volatile long lastReconnectRefreshMs;

    NativeChatStreamHelper(Context appCtx, Handler ui, ExecutorService io, Store<ChatState> store,
                           SessionAuxCache aux, SessionPageCache pageCache, ChatLivenessTracker liveness,
                           ChatFrameBatcher batcher, Host host, int pageBlockBudget, int maxJumpPages) {
        this.appCtx = appCtx; this.ui = ui; this.io = io; this.store = store; this.aux = aux;
        this.pageCache = pageCache; this.liveness = liveness; this.batcher = batcher;
        this.host = host; this.pageBlockBudget = pageBlockBudget; this.maxJumpPages = maxJumpPages;
    }

    void locateAndJumpAsync(long gen, String sid, ChatState cur, String query) {
        ChatState st = cur;
        for (int step = 0; step < maxJumpPages; step++) {
            if (host.isDestroyed() || gen != host.viewGenCounter()) return;
            int idx = DrawerLogic.findSearchHitBlockIndex(st.blocks(), query);
            if (idx >= 0) {
                final int hitIdx = idx;
                String msg = ("已定位到「" + query + "」");
                postJumpLanded(gen, hitIdx, msg);
                return;
            }
            if (!st.hasMoreOlder()) break;
            NativeChatClient.PageResult older = NativeChatClient.fetchSessionPage(appCtx, sid, st.oldestCursor(), pageBlockBudget);
            if (host.isDestroyed() || gen != host.viewGenCounter() || !older.ok() || older.page() == null) break;
            NativeTheme t = host.theme();
            if (t != null) RichTextFormatter.prewarmBlocks(older.page().blocks(), t);
            st = store.dispatch(s -> s.viewGen() == gen ? s.withOlderPage(older.page()) : s);
        }
        postJumpLanded(gen, -1, ("未在最近历史中找到「" + query + "」"));
    }

    private void postJumpLanded(long gen, int idx, String msg) {
        ui.post(() -> {
            NativeChatController.GlobalListener gl = host.globalListener();
            if (!host.isDestroyed() && gen == host.viewGenCounter() && gl != null) gl.onJumpLanded(idx, msg);
        });
    }

    void fetchSessionAgentsAsync(long gen, String sid) {
        io.execute(() -> {
            NativeActionClient.AgentsResult r = NativeActionClient.fetchAgentsLedger(appCtx, sid);
            if (host.isDestroyed() || gen != host.viewGenCounter() || !r.ok()) return;
            ui.post(() -> {
                if (host.isDestroyed() || gen != host.viewGenCounter()) return;
                aux.replaceAgents(r.agents());
                if (host.globalListener() != null) host.globalListener().onAgentsUpdated();
            });
        });
    }

    public static boolean shouldRefreshOnHelloReconnect(boolean resumed, boolean sentSinceCursor) {
        return !resumed && sentSinceCursor;
    }

    void updateSseFocus(String nextSessionId) {
        NativeSseClient c;
        synchronized (streamOrderLock) { c = sseClient; }
        if (c != null) c.updateFocusSessionId(nextSessionId);
    }

    void startSse(long gen, String sid, String initialSince, String skipRunId) {
        NativeSseClient toClose, client;
        synchronized (streamOrderLock) {
            if (host.isDestroyed() || gen != host.viewGenCounter()) return;
            final long ticket = ++subscription;
            toClose = sseClient;
            client = new NativeSseClient(appCtx, sid, initialSince, skipRunId, new NativeSseClient.Listener() {
                @Override public void onConnected(boolean resumed) { onConnected(resumed, false); }
                @Override public void onConnected(boolean resumed, boolean sentSinceCursor) {
                    if (ticket != subscription || host.isDestroyed() || gen != host.viewGenCounter()) return;
                    store.dispatch(s -> ticket == subscription && s.viewGen() == gen ? s.withConnection(true) : s);
                    if (shouldRefreshOnHelloReconnect(resumed, sentSinceCursor)) {
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (lastReconnectRefreshMs==0||now - lastReconnectRefreshMs >= 1500L) {
                            lastReconnectRefreshMs = now;
                            String curSid = store.getState().sessionId();
                            if (!curSid.isEmpty()) host.refreshCurrentSilent(gen, curSid);
                            ui.post(() -> {
                                NativeChatController.GlobalListener gl = host.globalListener();
                                if (ticket == subscription && !host.isDestroyed() && gen == host.viewGenCounter() && gl != null) {
                                    gl.onSseReconnectFullSync();
                                }
                            });
                        }
                    }
                }
                @Override public void onDisconnected(String reason) { store.dispatch(s -> ticket == subscription && s.viewGen() == gen ? s.withConnection(false) : s); }
                @Override public void onEvent(NativeStreamEvent ev) { handleStreamEvent(ticket, gen, ev); }
            });
            client.foreground(foreground);sseClient = client;
        }
        if (toClose != null) toClose.close();
        client.start();
    }

    private final Object streamOrderLock = new Object();

    void setTrackedRunId(long gen, String runId, boolean started) {
        synchronized (streamOrderLock) {
            if (host.isDestroyed() || gen != host.viewGenCounter()) return;
            java.util.List<NativeStreamEvent> replay = liveness.setTrackedRunId(runId, started);
            if (!replay.isEmpty()) {
                for (NativeStreamEvent ev : replay) dispatchLocalStreamEventLocked(gen, ev);
            }
        }
    }

    private void handleStreamEvent(long ticket, long gen, NativeStreamEvent ev) {
        if (ticket != subscription || host.isDestroyed() || gen != host.viewGenCounter() || ev == null) return;
        if (host.globalListener() != null && needsGlobalDispatch(ev)) {
            ui.post(() -> {
                if (ticket == subscription && !host.isDestroyed() && gen == host.viewGenCounter() && host.globalListener() != null) {
                    host.globalListener().onGlobalStreamEvent(ev);
                }
            });
        }
        synchronized (streamOrderLock) {
            if (ticket != subscription || host.isDestroyed() || gen != host.viewGenCounter()) return;
            String sid = store.getState().sessionId();
            if (liveness.bufferIfAwaitingRun(sid, ev)) return;
            dispatchLocalStreamEventLocked(gen, ev);
        }
    }

    private void dispatchLocalStreamEventLocked(long gen, NativeStreamEvent ev) {
        if (host.isDestroyed() || gen != host.viewGenCounter() || ev == null) return;
        String sid = store.getState().sessionId();
        if (ev instanceof NativeStreamEvent.SessionSwitched sw && liveness.matchesSessionSwitch(sid, sw)) {
            liveness.adoptSwitchedRunId(sw.runId());
            updateSseFocus(sw.sessionId());
            batcher.enqueue(gen, sw);
        } else if (ev instanceof NativeStreamEvent.ResetLive) batcher.enqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.PatchBlocks pb && liveness.matchesCurrentView(sid, pb.sessionId(), pb.runId())) acceptAndEnqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.UpdateBlock ub && liveness.matchesCurrentView(sid, ub.sessionId(), ub.runId())) acceptAndEnqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.ResetMsg rm && liveness.matchesCurrentView(sid, rm.sessionId(), rm.runId())) acceptAndEnqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.RunLifecycle rl && liveness.matchesCurrentView(sid, rl.sessionId(), rl.runId())) { acceptAndEnqueue(gen, ev); host.notifyLivenessChanged(); }
        else if (ev instanceof NativeStreamEvent.Usage u && liveness.matchesCurrentView(sid, u.sessionId(), u.runId())) acceptAndEnqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.Compacted c && liveness.matchesCurrentView(sid, c.sessionId(), c.runId())) acceptAndEnqueue(gen, ev);
        else if (ev instanceof NativeStreamEvent.Compacting cp && liveness.matchesCurrentView(sid, cp.sessionId(), cp.runId())) { acceptAndEnqueue(gen, ev); host.notifyLivenessChanged(); }
        else if (ev instanceof NativeStreamEvent.SessionMeta sm && !sid.isEmpty() && sid.equals(sm.sessionId()) && !sm.title().isEmpty()) batcher.enqueue(gen, sm);
        else if (ev instanceof NativeStreamEvent.SessionGone sg) {
            if (!sg.sessionId().isEmpty()) pageCache.invalidate(sg.sessionId());
            if (!sid.isEmpty() && sid.equals(sg.sessionId())) batcher.enqueue(gen, sg);
        }
    }

    static boolean needsGlobalDispatch(NativeStreamEvent ev) {
        return !(ev instanceof NativeStreamEvent.PatchBlocks
            || ev instanceof NativeStreamEvent.UpdateBlock
            || ev instanceof NativeStreamEvent.ResetMsg
            || ev instanceof NativeStreamEvent.ResetLive
            || ev instanceof NativeStreamEvent.Usage
            || ev instanceof NativeStreamEvent.Compacted
            || ev instanceof NativeStreamEvent.Compacting
            || ev instanceof NativeStreamEvent.SessionSwitched);
    }

    private void acceptAndEnqueue(long gen, NativeStreamEvent ev) { liveness.onAcceptedEvent(ev); batcher.enqueue(gen, ev); }

    void adoptSessionIfBlank(long gen, String evSid) {
        if (evSid == null || evSid.isEmpty() || !store.getState().sessionId().isEmpty()) return;
        store.dispatch(s -> s.viewGen() == gen && s.sessionId().isEmpty() ? ChatFrameBatcher.adoptSessionId(s, evSid) : s);
        ui.post(() -> {
            if (!host.isDestroyed() && gen == host.viewGenCounter() && host.globalListener() != null) {
                host.globalListener().onSessionAdopted(evSid);
            }
        });
    }

    void closeSseOnly() {
        NativeSseClient c;
        synchronized (streamOrderLock) { ++subscription; c = sseClient; sseClient = null; }
        if (c != null) c.close();
    }

    static Runnable scrollAndHighlightBlock(
        RecyclerView rv, ChatAdapter adapter, NativeTheme theme, int blockIndex,
        IntConsumer scrollToBlock, BooleanSupplier isDestroyed, Runnable prevCleanup
    ) {
        if (prevCleanup != null) prevCleanup.run();
        if (rv == null || adapter == null || theme == null || blockIndex < 0) return null;
        final boolean[] cleared = { false };
        final View[] highlightedView = new View[1];
        final Drawable[] prevForeground = new Drawable[1];
        final GradientDrawable[] highlightDrawable = new GradientDrawable[1];
        final View.OnAttachStateChangeListener[] detachListenerRef = new View.OnAttachStateChangeListener[1];
        final ValueAnimator[] animRef = new ValueAnimator[1];
        final Runnable[] pendingTask = new Runnable[1];
        Runnable clear = () -> {
            if (cleared[0]) return;
            cleared[0] = true;
            if (pendingTask[0] != null) { rv.removeCallbacks(pendingTask[0]); pendingTask[0] = null; }
            ValueAnimator anim = animRef[0];
            animRef[0] = null;
            if (anim != null) anim.cancel();
            View v = highlightedView[0];
            highlightedView[0] = null;
            View.OnAttachStateChangeListener listener = detachListenerRef[0];
            detachListenerRef[0] = null;
            Drawable prevFg = prevForeground[0];
            prevForeground[0] = null;
            GradientDrawable gd = highlightDrawable[0];
            highlightDrawable[0] = null;
            if (v != null) {
                if (listener != null) v.removeOnAttachStateChangeListener(listener);
                if (v.getForeground() == gd) v.setForeground(prevFg);
            }
        };
        final int[] attempts = new int[1];
        pendingTask[0] = new Runnable() {
            @Override public void run() {
                if (cleared[0] || isDestroyed.getAsBoolean()) return;
                if (blockIndex >= adapter.getBlockCount()) {
                    if (++attempts[0] <= 8) rv.postDelayed(this, 45L);
                    return;
                }
                scrollToBlock.accept(blockIndex);
                Runnable applyHighlight = () -> {
                    pendingTask[0] = null;
                    if (cleared[0] || isDestroyed.getAsBoolean()) return;
                    int pos = adapter.adapterPositionForBlock(blockIndex);
                    RecyclerView.ViewHolder vh = pos >= 0 ? rv.findViewHolderForAdapterPosition(pos) : null;
                    if (vh == null || vh.itemView == null || !vh.itemView.isAttachedToWindow()) return;
                    View target = vh.itemView;
                    final Drawable prevFg = target.getForeground();
                    GradientDrawable gd = new GradientDrawable();
                    gd.setCornerRadius(theme.dpF(8f));
                    gd.setColor(Color.argb(38, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)));
                    gd.setStroke(theme.borderPx(1.5f), theme.accent);
                    highlightedView[0] = target;
                    prevForeground[0] = prevFg;
                    highlightDrawable[0] = gd;
                    View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View v) {}
                        @Override public void onViewDetachedFromWindow(View v) { clear.run(); }
                    };
                    detachListenerRef[0] = attachListener;
                    target.addOnAttachStateChangeListener(attachListener);
                    target.setForeground(gd);
                    if (UiMotion.enabled()) {
                        ValueAnimator va = ValueAnimator.ofInt(255, 0);
                        va.setDuration(900L);
                        va.setStartDelay(250L);
                        va.addUpdateListener(a -> {
                            if (!cleared[0]) gd.setAlpha((int) a.getAnimatedValue());
                        });
                        va.addListener(new AnimatorListenerAdapter() {
                            @Override public void onAnimationEnd(Animator animation) { clear.run(); }
                            @Override public void onAnimationCancel(Animator animation) { clear.run(); }
                        });
                        animRef[0] = va;
                        va.start();
                    } else {
                        pendingTask[0] = clear;
                        rv.postDelayed(clear, 750L);
                    }
                };
                pendingTask[0] = applyHighlight;
                rv.post(applyHighlight);
            }
        };
        rv.post(pendingTask[0]);
        return clear;
    }

    static int parseMsgActsMask(Object rawVal, boolean isUser) {
        Map<?, ?> m = rawVal instanceof Map<?, ?> map ? map : null;
        if (m == null && rawVal instanceof String s && !s.trim().isEmpty()) {
            try { m = MiniJson.asObj(MiniJson.parse(s)); }
            catch (RuntimeException ignored) { return 0; }
        }
        if (m == null || m.isEmpty()) return 0;
        int mask = 0;
        for (Object o : MiniJson.asArr(m.get(isUser ? "user" : "bot"))) {
            String k = o == null ? "" : String.valueOf(o);
            if ("copy".equals(k)) mask |= BlockHostCallbacks.HIDE_COPY;
            else if ("select".equals(k)) mask |= BlockHostCallbacks.HIDE_SELECT;
            else if ("resend".equals(k)) mask |= BlockHostCallbacks.HIDE_RESEND;
            else if ("share".equals(k)) mask |= BlockHostCallbacks.HIDE_SHARE;
            else if ("del".equals(k)) mask |= BlockHostCallbacks.HIDE_DEL;
        }
        return mask;
    }

    static void notifyExternalImages(ChatAdapter adapter, String targetUrl) {
        List<UiBlock> blocks = adapter.currentBlocks();
        for (int i = 0, n = blocks.size(); i < n; i++) {
            if (blocks.get(i) instanceof ImageBlock ib && ib.path().isEmpty()
                    && (targetUrl == null ? !ib.url().isEmpty() : targetUrl.equals(ib.url()))) {
                adapter.notifyBlockPositionUpdated(i);
            }
        }
    }

    /** 背景音乐播放态切换时，局部刷新所有运行中/后台运行中的工具组与步骤行，立即切换声波与音柱动效。 */
    static void notifyRunningToolBlocks(ChatAdapter adapter) {
        List<UiBlock> blocks = adapter.currentBlocks();
        for (int i = 0, n = blocks.size(); i < n; i++) {
            UiBlock b = blocks.get(i);
            if (b instanceof ToolGroupBlock tg
                && ("running".equals(tg.status()) || "background".equals(tg.status()))) {
                adapter.notifyBlockPositionUpdated(i);
            } else if (b instanceof ToolStepRowBlock step && !step.entries().isEmpty()) {
                for (var e : step.entries()) {
                    if ("running".equals(e.status()) || "background".equals(e.status())) {
                        adapter.notifyBlockPositionUpdated(i);
                        break;
                    }
                }
            }
        }
    }

    /** 判定当前聊天会话是否处于 AI 活跃运行中（与顶栏绿点状态严格一致；等待权限确认时暂停伴奏）。 */
    static boolean isSessionRunning(
        ChatState s, boolean hasPendingPerm, LiveStatusModels.LiveSnapshot snap, String trackedRunId
    ) {
        if (s == null || hasPendingPerm) return false;
        boolean closed = s.sessionId().isEmpty() && s.title().isEmpty();
        if (closed) return false;
        if (s.liveStreaming() || s.contextUsage().compacting()) return true;
        LiveStatusQueries.ChatSubtitleStatus st = LiveStatusQueries.resolveChatSubtitle(
            false, s.loadingInitial(), !s.error().isEmpty(), false,
            false, s.sseConnected(), snap != null ? snap : LiveStatusModels.LiveSnapshot.EMPTY,
            s.sessionId(), trackedRunId != null ? trackedRunId : "");
        return st.kind() == LiveStatusQueries.SubtitleKind.GENERATING;
    }
}