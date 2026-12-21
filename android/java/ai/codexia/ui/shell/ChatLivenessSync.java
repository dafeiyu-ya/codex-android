package ai.codexia.ui.shell;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import ai.codexia.ui.theme.UiToast;

import ai.codexia.ui.chat.core.ChatAdapter;
import ai.codexia.ui.chat.core.ChatLightboxDialog;
import ai.codexia.ui.chat.core.ChatLiveFooterHelper;
import ai.codexia.ui.chat.core.ChatPaginationController;
import ai.codexia.ui.model.ChatState;
import ai.codexia.ui.model.ToolHandoff;
import ai.codexia.ui.widgets.ToolGroupHeadHelper;
import ai.codexia.ui.widgets.ToolStepContentFormatter;
import ai.codexia.ui.model.ImageBlock;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.LivenessDotsView;

/**
 * v0.2.13 聊天尾项活跃态与 run_start 即时贴底同步协调器（抽离自 NativeChatView，保持 ≤ 450 行）。
 */
final class ChatLivenessSync {
    private static final long WAIT_TICK_MS = 1000L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final NativeChatController controller;
    private final NativeChatChrome chrome;
    private final ChatAdapter adapter;
    private final ChatPaginationController pagination;

    private boolean lastFooterVisible, bridgingTool;
    private boolean lastLive;
    private boolean destroyed,paused;
    void pause(boolean value){paused=value;if(value)ui.removeCallbacks(waitTick);}

    private final Runnable waitTick;

    ChatLivenessSync(
        NativeChatController controller,
        NativeChatChrome chrome,
        ChatAdapter adapter,
        ChatPaginationController pagination
    ) {
        this.controller = controller;
        this.chrome = chrome;
        this.adapter = adapter;
        this.pagination = pagination;
        this.waitTick = () -> {
            if (!destroyed) sync(this.controller.store().getState(), false);
        };
    }

    /** 纯 JVM 可测：run_start（含 blocksSeq 未变）或尾项从无到有时若贴底则立即滚底露出生存指示。 */
    public static boolean shouldScrollForLivenessChange(
        boolean prevFooterVisible,
        boolean nextFooterVisible,
        boolean prevLive,
        boolean nextLive,
        boolean stickToBottom
    ) {
        return stickToBottom && ((nextFooterVisible && !prevFooterVisible) || (nextLive && !prevLive));
    }

    void onStateOrLivenessChanged(ChatState state) {
        sync(state, true);
    }

    void reset() {
        ui.removeCallbacks(waitTick);
        bridgingTool=false;lastFooterVisible = false;
        lastLive = false;
    }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
    }

    /** End the handoff on the winning list commit, even if no further SSE packet arrives. */
    void onListCommitted(ChatState s){if(bridgingTool)sync(s,false);}

    private ChatLiveFooterHelper.FooterState handoff(ChatState s,ChatLiveFooterHelper.FooterState base){
        bridgingTool=false;
        if((!s.liveStreaming()&&!adapter.isStreamRevealActive())||s.canLoadNewerOrJumpLatest()||s.loadingInitial()||s.contextUsage().compacting())return base;
        ToolHandoff.Hint hint=ToolHandoff.hint(s.blocks(),adapter.currentBlocks());
        String text=switch(hint.activity()){
            case "image"->NativeTheme.t("正在生成图片…");
            case "imageRead"->NativeTheme.t("正在读取图片…");
            case "retrying"->NativeTheme.t("Codex 正在重试连接…");
            case "finishing"->NativeTheme.t("正在整理结果…");
            default->"";
        };
        if(text.isEmpty()&&hint.pending()!=null){
            var group=hint.pending();bridgingTool=true;
            String status=ToolGroupHeadHelper.effectiveGroupStatus(group);
            String detail=ToolGroupHeadHelper.formatGroupSummary(group,false,s.cwd());
            if(detail.length()>32)detail=detail.substring(0,ai.codexia.ui.model.StreamRevealText.safeCutIndex(detail,31))+"…";
            String label=ToolStepContentFormatter.statusLabel(status);
            text=detail.isBlank()?label:detail+(label.isEmpty()?"":" · "+label);
        }
        if(text.isEmpty())return base;
        return new ChatLiveFooterHelper.FooterState(LivenessDotsView.Mode.TAIL,text,false);
    }

    private void sync(ChatState s, boolean syncTopbar) {
        if (destroyed || paused || s == null) return;
        ui.removeCallbacks(waitTick);

        boolean trackerLive = controller.liveness().isLive();
        if (syncTopbar && trackerLive && !s.liveStreaming()) {
            chrome.renderChrome(s.withDocument(s.toDocument(), true));
        }

        ChatLiveFooterHelper.FooterState next =
            handoff(s,controller.liveness().resolveFooterState(s, System.currentTimeMillis()));
        boolean nextLive = s.liveStreaming() || trackerLive;
        boolean needScroll = shouldScrollForLivenessChange(
            lastFooterVisible, next.showFooter(), lastLive, nextLive, pagination.isStickingToBottom()
        );
        lastFooterVisible = next.showFooter();
        lastLive = nextLive;

        adapter.setLiveFooter(next);
        if (needScroll) {
            pagination.requestLiveFollow();
        }
        if (next.mode() == LivenessDotsView.Mode.DOTS
                || (next.mode() == LivenessDotsView.Mode.TAIL && !next.label().isEmpty())) {
            ui.postDelayed(waitTick, WAIT_TICK_MS);
        }
    }

    static void copyText(Context ctx, String text, String label) {
        if (ctx == null || text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label == null ? "hachimia" : label, text));
            UiToast.show(ctx, "已复制" + (label == null ? "" : label));
        }
    }

    static void openLink(Activity act, String url, NativeImageLoader imageLoader, NativeTheme theme) {
        if (act == null || url == null || url.isEmpty()) return;
        NativeChatView.LinkAction action = NativeChatView.classifyLinkTarget(url);
        switch (action.kind()) {
            case EXTERNAL -> {
                try {
                    act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(action.target())));
                } catch (Exception e) {
                    UiToast.show(act, theme, "无法打开链接：" + action.target());
                }
            }
            case LOCAL_IMAGE -> ChatLightboxDialog.show(
                act,
                new ImageBlock("link:" + action.target().hashCode(), "", "assistant",
                    action.target(), "", action.target(), 0, 0, false),
                imageLoader, theme, NativePathRouteHelper.LIGHTBOX_SHARE
            );
            case LOCAL_FILE -> NativePathRouteHelper.openLocalFallback(act, action, imageLoader, theme);
            case UNSUPPORTED -> UiToast.show(act, theme, "暂不支持打开链接：" + url);
        }
    }
}
