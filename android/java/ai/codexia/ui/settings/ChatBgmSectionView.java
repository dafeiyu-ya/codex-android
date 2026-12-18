package ai.codexia.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.ChatBgmModels;
import ai.codexia.ui.net.ChatBgmClient;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinPageMetrics;
import ai.codexia.ui.theme.ThemeIcons;
import ai.codexia.ui.theme.ThemeTokens;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 原生「设置 → 通用 → 外观」背景音乐区块：
 * 导入/删除本地音频（MP3/M4A/OGG/WAV/FLAC，≤ 30 MB，最多 20 首）、曲目试听、播放顺序与音量调节。
 */
final class ChatBgmSectionView extends LinearLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    interface Host {
        void onCommitConfig(ChatBgmModels.ChatBgmConfig next);
        void onRequestPickAudio(Consumer<Uri[]> cb);
        void onConfirmDelete(ChatBgmModels.BgmItem item, Runnable onConfirm);
        void onToast(String msg);
    }

    static ChatBgmSectionView create(
        Context ctx, NativeTheme theme,
        Consumer<ChatBgmModels.ChatBgmConfig> onCommit,
        Consumer<Consumer<Uri[]>> onPick,
        java.util.function.BiConsumer<ChatBgmModels.BgmItem, Runnable> onDel,
        Consumer<String> onToast
    ) {
        return new ChatBgmSectionView(ctx, theme, new Host() {
            @Override public void onCommitConfig(ChatBgmModels.ChatBgmConfig next) { onCommit.accept(next); }
            @Override public void onRequestPickAudio(Consumer<Uri[]> cb) { onPick.accept(cb); }
            @Override public void onConfirmDelete(ChatBgmModels.BgmItem item, Runnable ok) { onDel.accept(item, ok); }
            @Override public void onToast(String msg) { onToast.accept(msg); }
        });
    }

    private final Context appCtx;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "codex-bgm-settings"); th.setDaemon(true); return th;
    });

    private final FormControlsKit.ToggleSwitch enableSwitch;
    private final TextView importBtn, hintTv, emptyTv, modeLabelTv, volLabelTv, volValTv;
    private final LinearLayout listBox, controlsBox;
    private final FormControlsKit.SegmentedBar modeSeg;
    private final SeekBar volSeek;

    private NativeTheme theme;
    private ChatBgmModels.ChatBgmConfig config = ChatBgmModels.ChatBgmConfig.OFF;
    private List<ChatBgmModels.BgmItem> items = List.of();
    private boolean uploading, syncingSwitch, syncingVol;
    private volatile boolean destroyed;

    private MediaPlayer previewMp;
    private String previewId = "";

    ChatBgmSectionView(Context ctx, NativeTheme theme, Host host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx;
        this.theme = theme;
        this.host = host;
        setOrientation(VERTICAL);

        enableSwitch = new FormControlsKit.ToggleSwitch(ctx, theme);
        enableSwitch.setOnCheckedChange(on -> {
            if (syncingSwitch) return;
            if (on && !config.hasTrack() && !items.isEmpty()) {
                commitConfig(config.withItem(items.get(0)).withEnabled(true));
            } else if (on && !config.hasTrack()) {
                syncSwitch(false);
                host.onToast("请先导入一首音乐");
            } else {
                commitConfig(config.withEnabled(on));
            }
        });

        LinearLayout topRow = new LinearLayout(ctx); topRow.setOrientation(HORIZONTAL); topRow.setGravity(Gravity.CENTER_VERTICAL);
        importBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "导入音乐…", "ghost", true, this::startPick);
        topRow.addView(importBtn, new LayoutParams(WC, WC));
        hintTv = makeTv(ctx, 11.5f, false, theme.fgMuted); hintTv.setText("MP3 / M4A / OGG / WAV / FLAC（≤ 30 MB）");
        hintTv.setSingleLine(true); hintTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(hintTv, lp(0, WC, 1f, theme.dp(10), 0, 0, 0));
        addView(topRow, new LayoutParams(MP, WC));

        emptyTv = makeTv(ctx, 12.5f, false, theme.fgMuted); emptyTv.setText("还没有导入音乐，点上方导入本地音频");
        addView(emptyTv, lp(MP, WC, 0f, 0, theme.dp(8), 0, 0));

        listBox = new LinearLayout(ctx); listBox.setOrientation(VERTICAL); listBox.setVisibility(GONE);
        addView(listBox, lp(MP, WC, 0f, 0, theme.dp(8), 0, 0));

        controlsBox = new LinearLayout(ctx); controlsBox.setOrientation(VERTICAL); controlsBox.setVisibility(GONE);
        modeLabelTv = makeTv(ctx, 12.5f, false, theme.fgSub); modeLabelTv.setText("播放顺序");
        controlsBox.addView(modeLabelTv, lp(MP, WC, 0f, 0, theme.dp(10), 0, theme.dp(6)));

        modeSeg = new FormControlsKit.SegmentedBar(ctx, theme);
        modeSeg.setOptions(List.of(
            new FormControlsKit.SegmentedBar.Option(ChatBgmModels.MODE_SINGLE, "单曲循环"),
            new FormControlsKit.SegmentedBar.Option(ChatBgmModels.MODE_LIST, "列表顺序"),
            new FormControlsKit.SegmentedBar.Option(ChatBgmModels.MODE_SHUFFLE, "随机播放")
        ));
        modeSeg.setOnSelect(m -> commitConfig(config.withMode(m)));
        controlsBox.addView(modeSeg, new LayoutParams(MP, WC));

        LinearLayout volHead = new LinearLayout(ctx); volHead.setOrientation(HORIZONTAL); volHead.setGravity(Gravity.CENTER_VERTICAL);
        volLabelTv = makeTv(ctx, 12.5f, false, theme.fgSub); volLabelTv.setText("音量");
        volValTv = makeTv(ctx, 12f, false, theme.fgMuted); volValTv.setText(ChatBgmModels.VOLUME_DEFAULT + "%");
        volHead.addView(volLabelTv, new LayoutParams(0, WC, 1f)); volHead.addView(volValTv, new LayoutParams(WC, WC));
        controlsBox.addView(volHead, lp(MP, WC, 0f, 0, theme.dp(10), 0, theme.dp(2)));

        volSeek = new SeekBar(ctx); volSeek.setMax(ChatBgmModels.VOLUME_MAX); volSeek.setProgress(ChatBgmModels.VOLUME_DEFAULT);
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                volValTv.setText(p + "%");
                if (fromUser && !syncingVol) updatePreviewVolume(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                if (!syncingVol) commitConfig(config.withVolume(sb.getProgress()));
            }
        });
        controlsBox.addView(volSeek, new LayoutParams(MP, WC));
        addView(controlsBox, new LayoutParams(MP, WC));
        applyTheme(theme);
    }

    FormControlsKit.ToggleSwitch headerSwitch() { return enableSwitch; }

    void setConfig(ChatBgmModels.ChatBgmConfig next) {
        this.config = next == null ? ChatBgmModels.ChatBgmConfig.OFF : next;
        syncControlsFromConfig();
        renderTrackList();
    }

    void refreshListAsync() {
        runIo(() -> {
            ChatBgmClient.ListResult r = ChatBgmClient.fetchList(appCtx);
            mainHandler.post(() -> {
                if (destroyed || !r.ok() || r.data() == null) return;
                items = r.data().items();
                renderTrackList();
                syncControlsFromConfig();
            });
        });
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || destroyed) return;
        this.theme = nextTheme;
        enableSwitch.applyTheme(theme);
        PageShellKit.StyledButton.styleButton(importBtn, theme, "ghost", true);
        hintTv.setTextColor(theme.fgMuted);
        emptyTv.setTextColor(theme.fgMuted);
        modeLabelTv.setTextColor(theme.fgSub);
        modeSeg.applyTheme(theme);
        volLabelTv.setTextColor(theme.fgSub);
        volValTv.setTextColor(theme.fgMuted);
        volSeek.setProgressTintList(ColorStateList.valueOf(theme.accent));
        volSeek.setThumbTintList(ColorStateList.valueOf(theme.accent));
        volSeek.setProgressBackgroundTintList(ColorStateList.valueOf(ThemeTokens.withAlpha(theme.fg, 36)));
        renderTrackList();
    }

    void stopPreview() {
        previewId = "";
        MediaPlayer mp = previewMp;
        previewMp = null;
        if (mp != null) {
            try { if (mp.isPlaying()) mp.stop(); } catch (Exception ignored) { /* ignore */ }
            try { mp.release(); } catch (Exception ignored) { /* ignore */ }
        }
        if (!destroyed) renderTrackList();
    }

    void destroy() {
        destroyed = true;
        stopPreview();
        mainHandler.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    private void syncControlsFromConfig() {
        syncSwitch(config.enabled());
        controlsBox.setVisibility(items.isEmpty() ? GONE : VISIBLE);
        modeSeg.setSelected(ChatBgmModels.normalizeMode(config.mode()));
        syncingVol = true;
        volSeek.setProgress(ChatBgmModels.clamp(config.volume(), ChatBgmModels.VOLUME_MIN, ChatBgmModels.VOLUME_MAX));
        volValTv.setText(config.volume() + "%");
        syncingVol = false;
        updatePreviewVolume(config.volume());
    }

    private void syncSwitch(boolean on) {
        syncingSwitch = true;
        enableSwitch.setChecked(on, false);
        syncingSwitch = false;
    }

    private void renderTrackList() {
        listBox.removeAllViews();
        boolean empty = items == null || items.isEmpty();
        emptyTv.setVisibility(empty ? VISIBLE : GONE);
        listBox.setVisibility(empty ? GONE : VISIBLE);
        controlsBox.setVisibility(empty ? GONE : VISIBLE);
        if (empty) return;

        Context ctx = getContext();
        float cr = theme.dpF(10f);
        for (int i = 0; i < items.size(); i++) {
            ChatBgmModels.BgmItem item = items.get(i);
            boolean selected = config.hasTrack() && item.id().equals(config.id());
            boolean playingPreview = item.id().equals(previewId);

            LinearLayout row = new LinearLayout(ctx); row.setOrientation(HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(theme.dp(10), theme.dp(8), theme.dp(6), theme.dp(8));
            row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);

            GradientDrawable bg = new GradientDrawable(); bg.setCornerRadius(cr);
            bg.setColor(selected ? ThemeTokens.withAlpha(theme.accent, theme.dark ? 42 : 24)
                : SkinPageMetrics.panelBgColor(theme.tokens, theme.dark));
            bg.setStroke(theme.borderPx(1f), selected ? ThemeTokens.withAlpha(theme.accent, 140) : theme.tokens.borderSubtle);
            row.setBackground(bg);

            ImageView checkIv = new ImageView(ctx); checkIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            ThemeIcons.applyTo(checkIv, selected ? "ic_check" : "ic_play", selected ? theme.accent : theme.fgMuted);
            row.addView(checkIv, lp(theme.dp(15), theme.dp(15), 0f, 0, 0, theme.dp(8), 0));

            LinearLayout textCol = new LinearLayout(ctx); textCol.setOrientation(VERTICAL);
            TextView nameTv = makeTv(ctx, 13.5f, selected, selected ? theme.accent : theme.fg);
            nameTv.setText(item.name()); nameTv.setSingleLine(true); nameTv.setEllipsize(TextUtils.TruncateAt.END);
            TextView metaTv = makeTv(ctx, 11.5f, false, theme.fgMuted);
            metaTv.setText(item.fmt().toUpperCase(Locale.ROOT) + " · " + GeneralDialogsHelper.formatFileSize(item.size()));
            textCol.addView(nameTv, new LayoutParams(MP, WC)); textCol.addView(metaTv, lp(MP, WC, 0f, 0, theme.dp(1), 0, 0));
            row.addView(textCol, new LayoutParams(0, WC, 1f));

            TextView prevBtn = PageShellKit.StyledButton.makeButton(ctx, theme,
                playingPreview ? "停止" : "试听", "ghost", true, () -> togglePreview(item));
            row.addView(prevBtn, lp(WC, WC, 0f, theme.dp(6), 0, 0, 0));

            ImageView delBtn = GeneralDialogsHelper.iconBtn(ctx, "ic_trash", theme.errColor,
                NativeTheme.t("删除"), theme.dp(7), () -> confirmDelete(item));
            row.addView(delBtn, lp(theme.dp(30), theme.dp(30), 0f, theme.dp(2), 0, 0, 0));

            row.setOnClickListener(v -> selectTrack(item));
            listBox.addView(row, lp(MP, WC, 0f, 0, i == 0 ? 0 : theme.dp(6), 0, 0));
        }
    }

    private void selectTrack(ChatBgmModels.BgmItem item) {
        if (item == null) return;
        commitConfig(config.withItem(item).withEnabled(true));
    }

    private void togglePreview(ChatBgmModels.BgmItem item) {
        if (item == null) return;
        if (item.id().equals(previewId)) {
            stopPreview();
            return;
        }
        stopPreview();
        final String targetId = item.id();
        previewId = targetId;
        renderTrackList();
        runIo(() -> {
            File f = ChatBgmClient.resolveLocalFile(appCtx, item.id(), item.fmt());
            String path = (f != null && f.isFile()) ? f.getAbsolutePath() : null;
            mainHandler.post(() -> {
                if (destroyed || !targetId.equals(previewId)) return;
                if (path == null) {
                    stopPreview();
                    host.onToast("找不到本地音频文件");
                    return;
                }
                startPreviewPlayer(path, targetId);
            });
        });
    }

    private void startPreviewPlayer(String path, String targetId) {
        MediaPlayer old = previewMp;
        previewMp = null;
        if (old != null) {
            try { if (old.isPlaying()) old.stop(); } catch (Exception ignored) { /* ignore */ }
            try { old.release(); } catch (Exception ignored) { /* ignore */ }
        }
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
            mp.setLooping(true);
            mp.setDataSource(path);
            mp.setOnPreparedListener(p -> {
                if (destroyed || previewMp != p || !targetId.equals(previewId)) return;
                float v = Math.max(0f, Math.min(1f, volSeek.getProgress() / 100f));
                try {
                    p.setVolume(v, v);
                    p.start();
                } catch (IllegalStateException ignored) { /* ignore */ }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (previewMp == p) stopPreview();
                return true;
            });
            previewMp = mp;
            mp.prepareAsync();
        } catch (Exception ignored) {
            try { mp.release(); } catch (Exception ignored2) { /* ignore */ }
            stopPreview();
            host.onToast("无法试听这个音频文件");
        }
    }

    private void updatePreviewVolume(int pct) {
        MediaPlayer mp = previewMp;
        if (mp == null) return;
        float v = Math.max(0f, Math.min(1f, pct / 100f));
        try { mp.setVolume(v, v); } catch (IllegalStateException ignored) { /* ignore */ }
    }

    private void startPick() {
        if (uploading) return;
        host.onRequestPickAudio(uris -> {
            if (destroyed || uris == null || uris.length == 0 || uris[0] == null) return;
            Uri uri = uris[0];
            String name = NativeHostBridge.readContentDisplayName(appCtx, uri);
            uploading = true;
            importBtn.setEnabled(false);
            host.onToast("正在导入音频…");
            runIo(() -> {
                ChatBgmClient.UploadResult up = ChatBgmClient.upload(appCtx, uri, name);
                ChatBgmClient.ListResult list = up.ok() ? ChatBgmClient.fetchList(appCtx) : null;
                mainHandler.post(() -> {
                    uploading = false;
                    if (destroyed) return;
                    importBtn.setEnabled(true);
                    if (!up.ok() || up.item() == null) {
                        host.onToast("导入失败：" + up.error());
                        return;
                    }
                    if (list != null && list.ok() && list.data() != null) items = list.data().items();
                    commitConfig(config.withItem(up.item()).withEnabled(true));
                    host.onToast(up.duplicate() ? ("这首音乐已在曲库中：" + up.item().name()) : ("已导入并启用：" + up.item().name()));
                });
            });
        });
    }

    private void confirmDelete(ChatBgmModels.BgmItem item) {
        host.onConfirmDelete(item, () -> {
            if (item.id().equals(previewId)) stopPreview();
            runIo(() -> {
                ChatBgmClient.OpResult del = ChatBgmClient.delete(appCtx, item.id());
                ChatBgmClient.ListResult list = del.ok() ? ChatBgmClient.fetchList(appCtx) : null;
                mainHandler.post(() -> {
                    if (destroyed) return;
                    if (!del.ok()) {
                        host.onToast("删除失败：" + del.message());
                        return;
                    }
                    if (list != null && list.ok() && list.data() != null) items = list.data().items();
                    if (item.id().equals(config.id())) {
                        if (!items.isEmpty()) commitConfig(config.withItem(items.get(0)));
                        else commitConfig(config.withItem(null).withEnabled(false));
                    } else {
                        renderTrackList();
                    }
                    host.onToast(NativeTheme.t("已删除"));
                });
            });
        });
    }

    private void commitConfig(ChatBgmModels.ChatBgmConfig next) {
        this.config = next == null ? ChatBgmModels.ChatBgmConfig.OFF : next;
        syncControlsFromConfig();
        renderTrackList();
        host.onCommitConfig(this.config);
    }

    private TextView makeTv(Context ctx, float sp, boolean bold, int color) {
        TextView tv = new TextView(ctx);
        tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        tv.setTypeface(bold ? theme.uiBoldTypeface : theme.uiTypeface);
        tv.setTextColor(color);
        return tv;
    }

    private static LayoutParams lp(int w, int h, float weight, int ms, int mt, int me, int mb) {
        LayoutParams p = weight > 0f ? new LayoutParams(w, h, weight) : new LayoutParams(w, h);
        p.setMarginStart(ms);
        p.topMargin = mt;
        p.setMarginEnd(me);
        p.bottomMargin = mb;
        return p;
    }

    private void runIo(Runnable task) {
        if (destroyed) return;
        try { io.execute(task); } catch (RejectedExecutionException ignored) { /* ignore */ }
    }
}
