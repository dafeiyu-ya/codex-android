package ai.codexia.ui.model;

/**
 * 纯 JVM 欢迎页与「尚未配置模型或登录」引导卡防闪烁策略（零 Android 依赖）：
 * - 活跃运行 / 排队 / 待确认期间严禁闪出欢迎问候或配置引导卡；
 * - 活跃运行期间若偶发探测返回 false（如探活超时/切换瞬态），不覆写既有状态，防卡片闪现；
 * - 探测返回 null（网络异常 / unknown / stale）时维持先前已知状态。
 */
public final class WelcomeSetupPolicy {
    public record ProbeState(boolean known, boolean ready) {
        public static final ProbeState INITIAL = new ProbeState(false, true);
    }

    private WelcomeSetupPolicy() {}

    public static ProbeState mergeProbe(ProbeState prev, Boolean nextReady, boolean liveActive) {
        ProbeState base = prev == null ? ProbeState.INITIAL : prev;
        if (nextReady == null) return base;
        if (nextReady) return new ProbeState(true, true);
        if (liveActive) return base;
        return new ProbeState(true, false);
    }

    public static boolean isLiveActive(
        ChatState state, boolean hasPendingPerm, LiveStatusModels.LiveSnapshot snap, String trackedRunId
    ) {
        if (hasPendingPerm) return true;
        if (state != null && state.liveStreaming()) return true;
        if (snap == null) return false;
        String sid = state == null ? "" : state.sessionId();
        if (LiveStatusQueries.runForSession(snap, sid, trackedRunId) != null) return true;
        return !LiveStatusQueries.queueForSession(snap, sid, trackedRunId).isEmpty();
    }

    public static boolean shouldShowGreeting(
        ChatState state, boolean liveActive, boolean hasPendingPerm, boolean minimalLight
    ) {
        return state != null && state.isBlankNewConversation() && !liveActive && !hasPendingPerm && minimalLight;
    }

    public static boolean shouldShowSetupCard(
        ChatState state, boolean liveActive, boolean hasPendingPerm, ProbeState probe
    ) {
        return state != null && state.isBlankNewConversation() && !liveActive && !hasPendingPerm
            && probe != null && probe.known() && !probe.ready();
    }
}
