package ai.codexia.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.ChatWallpaperModels;
import ai.codexia.ui.net.ChatWallpaperClient;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.ThemeTokens;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 原生「设置 → 通用 → 外观」聊天背景区块：
 * 图片（≤ 20 MB）/ 动态视频（≤ 80 MB）、遮罩深度、模糊、视频声音开关与音量。
 */
final class ChatWallpaperSectionView extends LinearLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    interface Host {
        void onCommitConfig(ChatWallpaperModels.ChatBgConfig next);
        void onRequestPickMedia(Consumer<Uri[]> cb);
        void onConfirmDelete(ChatWallpaperModels.WallpaperItem item, Runnable onConfirm);
        void onToast(String msg);
    }

    static ChatWallpaperSectionView create(Context ctx, NativeTheme t, Consumer<ChatWallpaperModels.ChatBgConfig> onC,
        Consumer<Consumer<Uri[]>> onP, java.util.function.BiConsumer<ChatWallpaperModels.WallpaperItem, Runnable> onD, Consumer<String> onT) {
        return new ChatWallpaperSectionView(ctx, t, new Host() {
            @Override public void onCommitConfig(ChatWallpaperModels.ChatBgConfig n) { onC.accept(n); }
            @Override public void onRequestPickMedia(Consumer<Uri[]> cb) { onP.accept(cb); }
            @Override public void onConfirmDelete(ChatWallpaperModels.WallpaperItem it, Runnable ok) { onD.accept(it, ok); }
            @Override public void onToast(String msg) { onT.accept(msg); }
        });
    }

    private final Context appCtx;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "codex-wp-settings"); th.setDaemon(true); return th;
    });

    private final TextView pickBtn, clearBtn, emptyHintTv, soundLabelTv, soundSubTv;
    private final HorizontalScrollView stripScroll;
    private final LinearLayout stripRow, controlsBox, soundRow;
    private final SliderRow dimRow, blurRow, volumeRow;
    private final FormControlsKit.ToggleSwitch soundSwitch;
    private final Map<String, Bitmap> thumbCache = new HashMap<>();

    private NativeTheme theme;
    private ChatWallpaperModels.ChatBgConfig curConfig = ChatWallpaperModels.ChatBgConfig.OFF;
    private List<ChatWallpaperModels.WallpaperItem> items = List.of();
    private boolean syncingControls;
    private volatile boolean destroyed;

    ChatWallpaperSectionView(Context ctx, NativeTheme theme, Host host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx;
        this.theme = theme;
        this.host = host;
        setOrientation(VERTICAL);

        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(HORIZONTAL);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        pickBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "选择图片或视频…", "ghost", true, this::startUpload);
        clearBtn = PageShellKit.StyledButton.makeButton(ctx, theme, "关闭背景", "ghost", true, this::clearBackground);
        acts.addView(pickBtn, new LayoutParams(WC, WC));
        acts.addView(clearBtn, GeneralSettingsPages.llp(WC, WC, theme.dp(8), 0, 0, 0));
        addView(acts, new LayoutParams(MP, WC));

        stripScroll = new HorizontalScrollView(ctx);
        stripScroll.setHorizontalScrollBarEnabled(false);
        stripScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        stripRow = new LinearLayout(ctx);
        stripRow.setOrientation(HORIZONTAL);
        stripRow.setGravity(Gravity.CENTER_VERTICAL);
        stripScroll.addView(stripRow, new ViewGroup.LayoutParams(WC, WC));
        addView(stripScroll, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(10), 0, 0));

        emptyHintTv = new TextView(ctx);
        emptyHintTv.setIncludeFontPadding(false);
        emptyHintTv.setText("还没有保存的聊天背景，点击上方按钮添加图片或视频");
        addView(emptyHintTv, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        controlsBox = new LinearLayout(ctx);
        controlsBox.setOrientation(VERTICAL);
        addView(controlsBox, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(10), 0, 0));

        dimRow = new SliderRow(ctx, theme, "遮罩深度", ChatWallpaperModels.DIM_MAX, "%",
            v -> curConfig = curConfig.withDim(v), () -> host.onCommitConfig(curConfig));
        controlsBox.addView(dimRow.root, new LayoutParams(MP, WC));

        blurRow = new SliderRow(ctx, theme, "背景模糊",
            ChatWallpaperModels.BLUR_MAX, "px", v -> curConfig = curConfig.withBlur(v), () -> host.onCommitConfig(curConfig));
        controlsBox.addView(blurRow.root, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        soundRow = new LinearLayout(ctx);
        soundRow.setOrientation(HORIZONTAL);
        soundRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout soundText = new LinearLayout(ctx);
        soundText.setOrientation(VERTICAL);
        soundLabelTv = new TextView(ctx);
        soundLabelTv.setIncludeFontPadding(false);
        soundLabelTv.setText("视频声音");
        soundSubTv = new TextView(ctx);
        soundSubTv.setIncludeFontPadding(false);
        soundSubTv.setText("默认静音；开启后在聊天界面播放视频背景声音");
        soundText.addView(soundLabelTv, new LayoutParams(MP, WC));
        soundText.addView(soundSubTv, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(2), 0, 0));
        soundRow.addView(soundText, new LayoutParams(0, WC, 1f));
        soundSwitch = new FormControlsKit.ToggleSwitch(ctx, theme);
        soundSwitch.setOnCheckedChange(on -> {
            if (syncingControls) return;
            curConfig = curConfig.withSound(on);
            syncControlsVisibility();
            host.onCommitConfig(curConfig);
        });
        soundRow.addView(soundSwitch, GeneralSettingsPages.llp(WC, WC, theme.dp(10), 0, 0, 0));
        controlsBox.addView(soundRow, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(10), 0, 0));

        volumeRow = new SliderRow(ctx, theme, "视频音量", ChatWallpaperModels.VOLUME_MAX, "%",
            v -> curConfig = curConfig.withVolume(v), () -> host.onCommitConfig(curConfig));
        controlsBox.addView(volumeRow.root, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        applyTheme(theme);
        syncUi();
    }

    void setConfig(ChatWallpaperModels.ChatBgConfig cfg) {
        this.curConfig = cfg == null ? ChatWallpaperModels.ChatBgConfig.OFF : cfg;
        syncUi();
    }

    void refreshListAsync() {
        runIo(() -> {
            ChatWallpaperClient.ListResult r = ChatWallpaperClient.fetchList(appCtx);
            mainHandler.post(() -> {
                if (destroyed || !r.ok() || r.data() == null) return;
                items = r.data().items();
                reconcileMissingActive();
                renderStrip();
            });
        });
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null || destroyed) return;
        theme = nextTheme;
        PageShellKit.StyledButton.styleButton(pickBtn, theme, "ghost", true);
        PageShellKit.StyledButton.styleButton(clearBtn, theme, "ghost", true);
        styleText(emptyHintTv, 12f, theme.fgSub);
        styleText(soundLabelTv, 13.5f, theme.fg);
        styleText(soundSubTv, 11.5f, theme.fgSub);
        dimRow.applyTheme(theme); blurRow.applyTheme(theme); volumeRow.applyTheme(theme);
        soundSwitch.applyTheme(theme);
        renderStrip();
    }

    void destroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        for (Bitmap b : thumbCache.values()) { if (b != null && !b.isRecycled()) b.recycle(); }
        thumbCache.clear();
    }

    private void startUpload() {
        host.onRequestPickMedia(uris -> {
            if (destroyed || uris == null || uris.length == 0 || uris[0] == null) return;
            Uri uri = uris[0];
            String name = NativeHostBridge.readContentDisplayName(appCtx, uri);
            host.onToast("正在导入背景 " + name + "…");
            runIo(() -> {
                ChatWallpaperClient.UploadResult up = ChatWallpaperClient.upload(appCtx, uri, name);
                ChatWallpaperClient.ListResult list = up.ok() ? ChatWallpaperClient.fetchList(appCtx) : null;
                mainHandler.post(() -> {
                    if (destroyed) return;
                    if (!up.ok() || up.item() == null) { host.onToast("导入失败：" + up.error()); return; }
                    if (list != null && list.ok() && list.data() != null) items = list.data().items();
                    curConfig = ChatWallpaperModels.ChatBgConfig.fromItem(up.item(), curConfig);
                    host.onCommitConfig(curConfig);
                    host.onToast(up.duplicate() ? "已选中已有背景：" + up.item().name() : "已应用聊天背景：" + up.item().name());
                    syncUi();
                });
            });
        });
    }

    private void clearBackground() {
        if (!curConfig.isActive()) return;
        curConfig = ChatWallpaperModels.ChatBgConfig.OFF;
        host.onCommitConfig(curConfig);
        host.onToast("已关闭聊天背景");
        syncUi();
    }

    private void selectItem(ChatWallpaperModels.WallpaperItem item) {
        if (item == null) return;
        curConfig = ChatWallpaperModels.ChatBgConfig.fromItem(item, curConfig);
        host.onCommitConfig(curConfig);
        syncUi();
    }

    private void performDelete(ChatWallpaperModels.WallpaperItem item) {
        runIo(() -> {
            ChatWallpaperClient.OpResult del = ChatWallpaperClient.delete(appCtx, item.id());
            ChatWallpaperClient.ListResult list = del.ok() ? ChatWallpaperClient.fetchList(appCtx) : null;
            mainHandler.post(() -> {
                if (destroyed) return;
                if (!del.ok()) { host.onToast("删除失败：" + del.message()); return; }
                Bitmap removed = thumbCache.remove(item.id());
                if (removed != null && !removed.isRecycled()) removed.recycle();
                if (list != null && list.ok() && list.data() != null) items = list.data().items();
                if (curConfig.isActive() && curConfig.id().equals(item.id())) {
                    curConfig = ChatWallpaperModels.ChatBgConfig.OFF;
                    host.onCommitConfig(curConfig);
                }
                host.onToast(NativeTheme.t("已删除"));
                syncUi();
            });
        });
    }

    private void reconcileMissingActive() {
        if (!curConfig.isActive()) return;
        for (ChatWallpaperModels.WallpaperItem item : items) if (item.id().equals(curConfig.id())) return;
        curConfig = ChatWallpaperModels.ChatBgConfig.OFF;
        host.onCommitConfig(curConfig);
        syncUi();
    }

    private void syncUi() {
        syncingControls = true;
        try {
            clearBtn.setVisibility(curConfig.isActive() ? VISIBLE : GONE);
            dimRow.setValue(curConfig.dim());
            blurRow.setValue(curConfig.blur());
            soundSwitch.setChecked(curConfig.sound());
            volumeRow.setValue(curConfig.volume());
            syncControlsVisibility();
        } finally { syncingControls = false; }
        renderStrip();
    }

    private void syncControlsVisibility() {
        boolean active = curConfig.isActive(), vid = active && curConfig.isVideo();
        controlsBox.setVisibility(active ? VISIBLE : GONE);
        soundRow.setVisibility(vid ? VISIBLE : GONE);
        volumeRow.root.setVisibility((vid && curConfig.sound()) ? VISIBLE : GONE);
    }

    private void renderStrip() {
        stripRow.removeAllViews();
        boolean empty = items.isEmpty();
        stripScroll.setVisibility(empty ? GONE : VISIBLE);
        emptyHintTv.setVisibility(empty ? VISIBLE : GONE);
        if (empty) return;
        int tileW = theme.dp(72), tileH = theme.dp(100), gap = theme.dp(8);
        for (int i = 0; i < items.size(); i++) {
            LayoutParams lp = new LayoutParams(tileW, tileH);
            if (i > 0) lp.leftMargin = gap;
            stripRow.addView(buildTile(items.get(i), tileW, tileH), lp);
        }
    }

    private View buildTile(ChatWallpaperModels.WallpaperItem item, int tileW, int tileH) {
        Context ctx = getContext();
        boolean selected = curConfig.isActive() && curConfig.id().equals(item.id());
        FrameLayout card = new FrameLayout(ctx);
        float radius = theme.dpF(10f);
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setCornerRadius(radius);
        frameBg.setColor(theme.tokens.bg3);
        frameBg.setStroke(selected ? theme.dp(2) : Math.max(1, theme.dp(1)), selected ? theme.accent : theme.border);
        card.setBackground(frameBg);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius); }
        });
        card.setClickable(true); card.setFocusable(true);
        card.setOnClickListener(v -> selectItem(item));

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int inset = selected ? theme.dp(2) : Math.max(1, theme.dp(1));
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(MP, MP);
        ivLp.setMargins(inset, inset, inset, inset);
        card.addView(iv, ivLp);
        bindThumb(item, iv, tileW, tileH);

        if (item.isVideo()) {
            TextView badge = new TextView(ctx);
            badge.setText("视频"); badge.setIncludeFontPadding(false); badge.setTextColor(Color.WHITE);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            badge.setPadding(theme.dp(5), theme.dp(2), theme.dp(5), theme.dp(2));
            GradientDrawable bBg = new GradientDrawable(); bBg.setCornerRadius(theme.dpF(6f)); bBg.setColor(0xA6000000);
            badge.setBackground(bBg);
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(WC, WC, Gravity.BOTTOM | Gravity.START);
            bLp.setMargins(theme.dp(5), 0, 0, theme.dp(5));
            card.addView(badge, bLp);
        }

        TextView delBtn = new TextView(ctx);
        delBtn.setText("×"); delBtn.setIncludeFontPadding(false); delBtn.setGravity(Gravity.CENTER);
        delBtn.setTextColor(Color.WHITE); delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        GradientDrawable dBg = new GradientDrawable(); dBg.setShape(GradientDrawable.OVAL); dBg.setColor(0x99000000);
        delBtn.setBackground(dBg);
        delBtn.setOnClickListener(v -> host.onConfirmDelete(item, () -> performDelete(item)));
        int delSz = theme.dp(22);
        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(delSz, delSz, Gravity.TOP | Gravity.END);
        dLp.setMargins(0, theme.dp(4), theme.dp(4), 0);
        card.addView(delBtn, dLp);
        return card;
    }

    private void bindThumb(ChatWallpaperModels.WallpaperItem item, ImageView iv, int reqW, int reqH) {
        String id = item.id();
        iv.setTag(id);
        Bitmap cached = thumbCache.get(id);
        if (cached != null && !cached.isRecycled()) { iv.setImageBitmap(cached); return; }
        runIo(() -> {
            File f = ChatWallpaperClient.resolveLocalFile(appCtx, id, item.fmt());
            Bitmap bmp = (f == null) ? null : decodeThumb(f, item.isVideo(), Math.max(reqW, 144), Math.max(reqH, 200));
            mainHandler.post(() -> {
                if (destroyed || bmp == null) return;
                Bitmap existing = thumbCache.get(id);
                Bitmap use = (existing != null && !existing.isRecycled()) ? existing : bmp;
                if (use == bmp) thumbCache.put(id, bmp);
                if (id.equals(iv.getTag())) iv.setImageBitmap(use);
            });
        });
    }

    private static Bitmap decodeThumb(File file, boolean video, int reqW, int reqH) {
        if (video) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(file.getAbsolutePath());
                Bitmap frame = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (frame == null) return null;
                int maxEdge = Math.max(reqW, reqH), longest = Math.max(frame.getWidth(), frame.getHeight());
                if (longest <= maxEdge) return frame;
                float s = (float) maxEdge / (float) longest;
                Bitmap scaled = Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(frame.getWidth() * s)), Math.max(1, Math.round(frame.getHeight() * s)), true);
                if (scaled != frame) frame.recycle();
                return scaled;
            } catch (Throwable ignored) { return null; }
            finally { try { mmr.release(); } catch (Exception ignored) { /* ignore */ } }
        }
        try {
            BitmapFactory.Options b = new BitmapFactory.Options(); b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), b);
            int sample = 1;
            while (b.outWidth / sample > reqW * 2 || b.outHeight / sample > reqH * 2) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        } catch (Throwable ignored) { return null; }
    }

    private void styleText(TextView tv, float sp, int color) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(sp));
        tv.setTypeface(theme.uiTypeface);
        tv.setTextColor(color);
    }

    private void runIo(Runnable task) {
        if (destroyed) return;
        try { io.execute(task); } catch (RejectedExecutionException ignored) { /* ignore */ }
    }

    private static final class SliderRow {
        final LinearLayout root;
        final TextView titleTv, valueTv;
        final SeekBar bar;
        final String unit;
        private boolean updating;

        SliderRow(Context ctx, NativeTheme theme, String label, int max, String unit, Consumer<Integer> onChange, Runnable onCommit) {
            this.unit = unit;
            root = new LinearLayout(ctx); root.setOrientation(VERTICAL);
            LinearLayout head = new LinearLayout(ctx); head.setOrientation(HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
            titleTv = new TextView(ctx); titleTv.setIncludeFontPadding(false); titleTv.setText(label);
            valueTv = new TextView(ctx); valueTv.setIncludeFontPadding(false);
            head.addView(titleTv, new LayoutParams(0, WC, 1f)); head.addView(valueTv, new LayoutParams(WC, WC));
            root.addView(head, new LayoutParams(MP, WC));
            bar = new SeekBar(ctx); bar.setMax(max);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                    valueTv.setText(p + unit);
                    if (fromUser && !updating && onChange != null) onChange.accept(p);
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) { if (!updating && onCommit != null) onCommit.run(); }
            });
            root.addView(bar, new LayoutParams(MP, WC));
            applyTheme(theme);
        }

        void setValue(int v) {
            updating = true;
            try { bar.setProgress(Math.max(0, Math.min(bar.getMax(), v))); valueTv.setText(bar.getProgress() + unit); }
            finally { updating = false; }
        }

        void applyTheme(NativeTheme theme) {
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f)); titleTv.setTypeface(theme.uiTypeface); titleTv.setTextColor(theme.fg);
            valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f)); valueTv.setTypeface(theme.uiTypeface); valueTv.setTextColor(theme.fgSub);
            ColorStateList accent = ColorStateList.valueOf(theme.accent);
            bar.setProgressTintList(accent); bar.setThumbTintList(accent);
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(ThemeTokens.withAlpha(theme.fg, 0x33)));
        }
    }
}
