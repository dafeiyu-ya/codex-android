package ai.codexia.ui.shell;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import ai.codexia.ui.model.ChatBgmModels;
import ai.codexia.ui.model.ChatState;
import ai.codexia.ui.model.LiveStatusModels;
import ai.codexia.ui.net.ChatBgmClient;

import java.io.File;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 聊天背景音乐控制器（仅 AI 运行时自动伴奏淡入淡出，切后台立即暂停，下轮从上次暂停位置续播）。
 * - 零额外权限；直接读应用私有目录 files/home/bgm 下的本地音频文件；
 * - 播放状态变更时回调宿主，以同步步骤卡音乐动效与视频壁纸临时静音。
 */
final class ChatBgmController {
    private static final long FADE_IN_MS = 500L;
    private static final long FADE_OUT_MS = 700L;
    private static final long FADE_STEP_MS = 30L;

    private final Context appCtx;
    private final Consumer<Boolean> onPlayingChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "codex-bgm");
        th.setDaemon(true);
        return th;
    });
    private final Random rng = new Random();

    private ChatBgmModels.ChatBgmConfig config = ChatBgmModels.ChatBgmConfig.OFF;
    private List<ChatBgmModels.BgmItem> cachedTracks = List.of();
    private String activeTrackId = "";
    private String activeTrackFmt = "";
    private String loadedKey = "";
    private int loadGen;

    private MediaPlayer player;
    private boolean prepared;
    private boolean loadingInFlight;
    private boolean hostActive = true;
    private boolean overlayCovered;
    private boolean aiRunning;
    private boolean hasPendingPerm;
    private LiveStatusModels.LiveSnapshot liveSnap = LiveStatusModels.LiveSnapshot.EMPTY;
    private String trackedRunId = "";
    private boolean notifiedPlaying;
    private volatile boolean destroyed;

    private float currentVol;
    private float fadeFrom;
    private float fadeTo;
    private long fadeStartMs;
    private long fadeDurationMs;
    private boolean fadeActive;
    private boolean pauseAfterFade;

    private final Runnable fadeTick = new Runnable() {
        @Override public void run() {
            if (destroyed || !fadeActive) return;
            long elapsed = Math.max(0L, SystemClock.uptimeMillis() - fadeStartMs);
            float t = fadeDurationMs <= 0L ? 1f : Math.min(1f, elapsed / (float) fadeDurationMs);
            float next = fadeFrom + (fadeTo - fadeFrom) * t;
            applyPlayerVolume(next);
            if (t >= 1f) {
                fadeActive = false;
                if (pauseAfterFade) {
                    pauseAfterFade = false;
                    pauseKeepPosition();
                }
            } else {
                main.postDelayed(this, FADE_STEP_MS);
            }
        }
    };

    ChatBgmController(Context ctx, Consumer<Boolean> onPlayingChanged) {
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx;
        this.onPlayingChanged = onPlayingChanged;
    }

    void setConfig(ChatBgmModels.ChatBgmConfig next) {
        ChatBgmModels.ChatBgmConfig safe = next == null ? ChatBgmModels.ChatBgmConfig.OFF : next;
        boolean trackChanged = !Objects.equals(config.id(), safe.id())
            || !Objects.equals(config.fmt(), safe.fmt());
        boolean modeChanged = !Objects.equals(config.mode(), safe.mode());
        boolean volChanged = config.volume() != safe.volume();
        this.config = safe;
        if (!safe.isActive()) {
            stopImmediate();
            loadedKey = "";
            activeTrackId = "";
            activeTrackFmt = "";
            releasePlayer();
            return;
        }
        if (trackChanged || activeTrackId.isEmpty()) {
            activeTrackId = safe.id();
            activeTrackFmt = safe.fmt();
        }
        if (modeChanged && player != null && prepared) {
            try { player.setLooping(isSingleLoop()); } catch (IllegalStateException ignored) { /* ignore */ }
        }
        if (!ChatBgmModels.MODE_SINGLE.equals(safe.mode())) {
            refreshTracksAsync();
        }
        if (shouldPlayNow()) {
            ensureTrackAndFadeIn(volChanged && !trackChanged);
        } else {
            syncDesiredState(true);
        }
    }

    void setHostActive(boolean active) {
        if (this.hostActive == active) return;
        this.hostActive = active;
        syncDesiredState(!active);
    }

    void setOverlayCovered(boolean covered) {
        if (this.overlayCovered == covered) return;
        this.overlayCovered = covered;
        if (!covered && config.isActive() && !ChatBgmModels.MODE_SINGLE.equals(config.mode())) {
            refreshTracksAsync();
        }
        syncDesiredState(covered);
    }

    void setHasPendingPerm(boolean pending, ChatState state) {
        hasPendingPerm = pending;
        onChatState(state);
    }

    void setLiveStatus(boolean pending, LiveStatusModels.LiveSnapshot snap, String trackedId, ChatState state) {
        hasPendingPerm = pending;
        liveSnap = snap != null ? snap : LiveStatusModels.LiveSnapshot.EMPTY;
        trackedRunId = trackedId != null ? trackedId : "";
        onChatState(state);
    }

    void onChatState(ChatState state) {
        setAiRunning(NativeChatStreamHelper.isSessionRunning(state, hasPendingPerm, liveSnap, trackedRunId));
    }

    void setAiRunning(boolean running) {
        if (this.aiRunning == running) return;
        this.aiRunning = running;
        syncDesiredState(false);
    }

    void destroy() {
        destroyed = true;
        loadGen++;
        cancelFade();
        main.removeCallbacksAndMessages(null);
        releasePlayer();
        notifyPlaying(false);
        io.shutdownNow();
    }

    private boolean isSingleLoop() {
        return ChatBgmModels.MODE_SINGLE.equals(config.mode()) || cachedTracks.size() <= 1;
    }

    private boolean shouldPlayNow() {
        return !destroyed && config.isActive() && config.effectiveVolume() > 0f
            && hostActive && !overlayCovered && aiRunning;
    }

    private void syncDesiredState(boolean immediateStop) {
        if (shouldPlayNow()) {
            ensureTrackAndFadeIn(false);
            return;
        }
        notifyPlaying(false);
        if (immediateStop || !hostActive || overlayCovered || !config.isActive()) {
            stopImmediate();
        } else if (player != null && prepared && isPlayerPlayingSafe()) {
            startFade(currentVol, 0f, FADE_OUT_MS, true);
        } else {
            cancelFade();
        }
    }

    private void ensureTrackAndFadeIn(boolean onlyUpdateVolume) {
        if (activeTrackId.isEmpty()) {
            activeTrackId = config.id();
            activeTrackFmt = config.fmt();
        }
        String key = activeTrackId + ":" + activeTrackFmt;
        if (key.equals(loadedKey) && player != null && prepared) {
            try { player.setLooping(isSingleLoop()); } catch (IllegalStateException ignored) { /* ignore */ }
            if (onlyUpdateVolume && isPlayerPlayingSafe() && !fadeActive) {
                applyPlayerVolume(config.effectiveVolume());
                notifyPlaying(true);
                return;
            }
            resumeWithFadeIn();
            return;
        }
        if (key.equals(loadedKey) && (player != null || loadingInFlight)) {
            return;
        }
        loadAndPrepareTrack(activeTrackId, activeTrackFmt);
    }

    private void loadAndPrepareTrack(String trackId, String fmtHint) {
        final int gen = ++loadGen;
        final String key = trackId + ":" + fmtHint;
        loadedKey = key;
        releasePlayer();
        loadingInFlight = true;
        runIo(() -> {
            if (destroyed || gen != loadGen) return;
            File file = ChatBgmClient.resolveLocalFile(appCtx, trackId, fmtHint);
            List<ChatBgmModels.BgmItem> list = cachedTracks;
            if ((file == null || list.isEmpty()) && !destroyed) {
                ChatBgmClient.ListResult res = ChatBgmClient.fetchList(appCtx);
                if (res.ok() && res.data() != null) list = res.data().items();
            }
            ChatBgmModels.BgmItem fallback = file == null ? ChatBgmModels.resolveActiveTrack(config, list) : null;
            if (file == null && fallback != null) {
                file = ChatBgmClient.resolveLocalFile(appCtx, fallback.id(), fallback.fmt());
            }
            final File readyFile = file;
            final List<ChatBgmModels.BgmItem> finalList = list;
            final ChatBgmModels.BgmItem picked = fallback;
            main.post(() -> {
                if (destroyed || gen != loadGen) return;
                loadingInFlight = false;
                if (!finalList.isEmpty()) cachedTracks = finalList;
                if (picked != null) {
                    activeTrackId = picked.id();
                    activeTrackFmt = picked.fmt();
                    loadedKey = activeTrackId + ":" + activeTrackFmt;
                }
                if (readyFile == null || !readyFile.isFile()) {
                    loadedKey = "";
                    notifyPlaying(false);
                    return;
                }
                prepareMediaPlayer(readyFile.getAbsolutePath(), gen);
            });
        });
    }

    private void prepareMediaPlayer(String filePath, int gen) {
        releasePlayer();
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
            mp.setLooping(isSingleLoop());
            mp.setDataSource(filePath);
            mp.setOnPreparedListener(p -> {
                if (destroyed || gen != loadGen || player != p) return;
                prepared = true;
                applyPlayerVolume(0f);
                if (shouldPlayNow()) resumeWithFadeIn();
            });
            mp.setOnCompletionListener(p -> {
                if (destroyed || gen != loadGen || player != p) return;
                onTrackCompleted();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (player == p) {
                    releasePlayer();
                    loadedKey = "";
                    notifyPlaying(false);
                }
                return true;
            });
            player = mp;
            mp.prepareAsync();
        } catch (Exception ignored) {
            try { mp.release(); } catch (Exception ignored2) { /* ignore */ }
            if (player == mp) player = null;
            loadedKey = "";
            notifyPlaying(false);
        }
    }

    private void onTrackCompleted() {
        if (!shouldPlayNow()) {
            notifyPlaying(false);
            return;
        }
        if (ChatBgmModels.MODE_SINGLE.equals(config.mode()) || cachedTracks.size() <= 1) {
            try {
                if (player != null && prepared) {
                    player.seekTo(0);
                    player.start();
                    applyPlayerVolume(config.effectiveVolume());
                    notifyPlaying(true);
                }
            } catch (IllegalStateException ignored) { /* ignore */ }
            return;
        }
        ChatBgmModels.BgmItem next = ChatBgmModels.pickNextTrack(
            cachedTracks, activeTrackId, config.mode(), rng.nextInt());
        if (next == null) return;
        activeTrackId = next.id();
        activeTrackFmt = next.fmt();
        loadAndPrepareTrack(activeTrackId, activeTrackFmt);
    }

    private void resumeWithFadeIn() {
        MediaPlayer mp = player;
        if (mp == null || !prepared) return;
        try {
            if (!mp.isPlaying()) {
                applyPlayerVolume(0f);
                mp.start();
            }
            notifyPlaying(true);
            startFade(currentVol, config.effectiveVolume(), FADE_IN_MS, false);
        } catch (IllegalStateException ignored) {
            notifyPlaying(false);
        }
    }

    private void stopImmediate() {
        cancelFade();
        applyPlayerVolume(0f);
        pauseKeepPosition();
        notifyPlaying(false);
    }

    private void pauseKeepPosition() {
        MediaPlayer mp = player;
        if (mp == null || !prepared) return;
        try {
            if (mp.isPlaying()) mp.pause();
        } catch (IllegalStateException ignored) { /* ignore */ }
    }

    private void startFade(float from, float to, long durationMs, boolean pauseAtEnd) {
        cancelFade();
        fadeFrom = from;
        fadeTo = to;
        fadeDurationMs = durationMs;
        fadeStartMs = SystemClock.uptimeMillis();
        pauseAfterFade = pauseAtEnd;
        fadeActive = true;
        main.post(fadeTick);
    }

    private void cancelFade() {
        fadeActive = false;
        pauseAfterFade = false;
        main.removeCallbacks(fadeTick);
    }

    private void applyPlayerVolume(float vol) {
        float clamped = Math.max(0f, Math.min(1f, vol));
        currentVol = clamped;
        MediaPlayer mp = player;
        if (mp == null || !prepared) return;
        try { mp.setVolume(clamped, clamped); } catch (IllegalStateException ignored) { /* ignore */ }
    }

    private boolean isPlayerPlayingSafe() {
        try { return player != null && prepared && player.isPlaying(); }
        catch (IllegalStateException ignored) { return false; }
    }

    private void releasePlayer() {
        cancelFade();
        loadingInFlight = false;
        prepared = false;
        currentVol = 0f;
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try { mp.reset(); } catch (Exception ignored) { /* ignore */ }
            try { mp.release(); } catch (Exception ignored) { /* ignore */ }
        }
    }

    private void refreshTracksAsync() {
        runIo(() -> {
            ChatBgmClient.ListResult res = ChatBgmClient.fetchList(appCtx);
            if (destroyed || !res.ok() || res.data() == null) return;
            List<ChatBgmModels.BgmItem> items = res.data().items();
            main.post(() -> {
                if (destroyed) return;
                cachedTracks = items;
                if (player != null && prepared) {
                    try { player.setLooping(isSingleLoop()); } catch (IllegalStateException ignored) { /* ignore */ }
                }
            });
        });
    }

    private void notifyPlaying(boolean playing) {
        if (notifiedPlaying == playing) return;
        notifiedPlaying = playing;
        if (onPlayingChanged != null) onPlayingChanged.accept(playing);
    }

    private void runIo(Runnable task) {
        if (destroyed) return;
        try { io.execute(task); } catch (RejectedExecutionException ignored) { /* ignore */ }
    }
}
