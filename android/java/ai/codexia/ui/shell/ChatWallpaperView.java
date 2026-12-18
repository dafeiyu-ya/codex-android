package ai.codexia.ui.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import ai.codexia.ui.model.ChatWallpaperModels;
import ai.codexia.ui.net.ChatWallpaperClient;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.ThemeTokens;
import ai.codexia.ui.theme.UiMotion;

import java.io.File;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * 原生全屏聊天背景层（挂载于主聊天列最底层，铺满顶栏、上下文条、聊天列表与底栏区域）：
 * 固定满铺裁剪（CENTER_CROP）、按宽度锁定最大视口高度防键盘缩放跳动、支持动图与循环视频及可控声音。
 */
public final class ChatWallpaperView extends FrameLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;

    private final Context appCtx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "codex-wallpaper");
        th.setDaemon(true);
        return th;
    });

    private final FrameLayout mediaHost;
    private final ImageView imageView;
    private final View scrimView;

    private TextureView textureView;
    private Surface videoSurface;
    private MediaPlayer mediaPlayer;
    private boolean mpPrepared;
    private int videoW, videoH;

    private NativeTheme theme;
    private ChatWallpaperModels.ChatBgConfig config = ChatWallpaperModels.ChatBgConfig.OFF;
    private String loadedMediaKey = "";
    private int loadGen;
    private Drawable currentDrawable;

    private int lockW, lockH, lastTxW = -1, lastTxH = -1, lastTxVidW = -1, lastTxVidH = -1;
    private boolean playbackAllowed = true, windowVisible = true, attached, externalAudioMuted;
    private volatile boolean destroyed;

    public ChatWallpaperView(Context ctx, NativeTheme theme) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx;
        this.theme = theme;
        setClipChildren(true);
        setClipToPadding(true);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        mediaHost = new FrameLayout(ctx);
        mediaHost.setClipChildren(true);
        addView(mediaHost, new LayoutParams(MP, MP));

        imageView = new ImageView(ctx);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setVisibility(GONE);
        mediaHost.addView(imageView, new LayoutParams(MP, MP));

        scrimView = new View(ctx);
        addView(scrimView, new LayoutParams(MP, MP));
        setVisibility(GONE);
    }

    public boolean isWallpaperActive() { return config.isActive(); }

    public void setConfig(ChatWallpaperModels.ChatBgConfig next) {
        ChatWallpaperModels.ChatBgConfig safe = next == null ? ChatWallpaperModels.ChatBgConfig.OFF : next;
        ChatWallpaperModels.ChatBgConfig prev = this.config;
        this.config = safe;
        if (!safe.isActive()) { clearMedia(); setVisibility(GONE); return; }
        setVisibility(VISIBLE);
        applyScrim();
        String key = safe.id() + ":" + safe.kind() + ":" + safe.fmt() + ":" + (safe.isVideo() ? 0 : safe.blur());
        if (!Objects.equals(key, loadedMediaKey)) {
            loadedMediaKey = key;
            loadMedia(safe);
        } else if (safe.isVideo()) {
            if (prev.sound() != safe.sound() || prev.volume() != safe.volume()) applyVideoAudio();
            syncPlaybackState();
        } else {
            syncPlaybackState();
        }
    }

    public void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        if (config.isActive()) applyScrim();
    }

    public void setPlaybackAllowed(boolean allowed) {
        if (this.playbackAllowed == allowed) return;
        this.playbackAllowed = allowed;
        syncPlaybackState();
    }

    public void setExternalAudioMuted(boolean muted) {
        if (this.externalAudioMuted == muted) return;
        this.externalAudioMuted = muted;
        applyVideoAudio();
    }

    public void destroy() {
        destroyed = true;
        loadGen++;
        mainHandler.removeCallbacksAndMessages(null);
        clearMedia();
        io.shutdownNow();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec), h = MeasureSpec.getSize(heightMeasureSpec);
        setMeasuredDimension(w, h);
        ChatWallpaperModels.LockedSize next = ChatWallpaperModels.nextLockedSize(lockW, lockH, w, h);
        lockW = next.width();
        lockH = next.height();
        int mw = Math.max(0, lockW > 0 ? lockW : w), mh = Math.max(0, lockH > 0 ? lockH : h);
        mediaHost.measure(MeasureSpec.makeMeasureSpec(mw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(mh, MeasureSpec.EXACTLY));
        scrimView.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int w = right - left, h = bottom - top;
        int mw = Math.max(0, lockW > 0 ? lockW : w), mh = Math.max(0, lockH > 0 ? lockH : h);
        mediaHost.layout(0, 0, mw, mh);
        scrimView.layout(0, 0, Math.max(0, w), Math.max(0, h));
        if (mw != lastTxW || mh != lastTxH) applyVideoTransform();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; windowVisible = getWindowVisibility() == VISIBLE; syncPlaybackState(); }
    @Override protected void onDetachedFromWindow() { attached = false; pausePlayback(); super.onDetachedFromWindow(); }
    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); windowVisible = (v == VISIBLE); syncPlaybackState(); }

    private void loadMedia(ChatWallpaperModels.ChatBgConfig cfg) {
        final int gen = ++loadGen;
        if (cfg.isVideo()) {
            clearImageOnly();
            ensureTextureView();
            textureView.setVisibility(VISIBLE);
            releasePlayer();
            if (videoSurface != null && videoSurface.isValid()) prepareVideoAsync(cfg, gen);
            return;
        }
        releaseVideoAll();
        imageView.setVisibility(VISIBLE);
        runIo(() -> {
            File f = ChatWallpaperClient.resolveLocalFile(appCtx, cfg.id(), cfg.fmt());
            Drawable decoded = (f != null && !destroyed && gen == loadGen) ? decodeImageDrawable(f, cfg.blur()) : null;
            mainHandler.post(() -> {
                if (destroyed || gen != loadGen) { disposeDrawable(decoded); return; }
                setImageDrawableSafe(decoded);
                if (decoded == null) setVisibility(GONE); else syncPlaybackState();
            });
        });
    }

    private void ensureTextureView() {
        if (textureView != null) return;
        TextureView tv = new TextureView(getContext());
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                releaseSurface();
                videoSurface = new Surface(st);
                if (!destroyed && config.isActive() && config.isVideo()) prepareVideoAsync(config, loadGen);
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) { applyVideoTransform(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { releasePlayer(); releaseSurface(); return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
        mediaHost.addView(tv, new LayoutParams(MP, MP));
        textureView = tv;
    }

    private void prepareVideoAsync(ChatWallpaperModels.ChatBgConfig cfg, int gen) {
        runIo(() -> {
            File f = ChatWallpaperClient.resolveLocalFile(appCtx, cfg.id(), cfg.fmt());
            String path = (f != null && f.isFile()) ? f.getAbsolutePath() : null;
            mainHandler.post(() -> {
                if (destroyed || gen != loadGen || !cfg.isVideo() || videoSurface == null || !videoSurface.isValid()) return;
                if (path == null) { setVisibility(GONE); return; }
                startMediaPlayer(path, gen);
            });
        });
    }

    private void startMediaPlayer(String filePath, int gen) {
        releasePlayer();
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            mp.setLooping(true);
            mp.setSurface(videoSurface);
            mp.setDataSource(filePath);
            mp.setOnVideoSizeChangedListener((p, vw, vh) -> {
                if (destroyed || gen != loadGen) return;
                videoW = vw; videoH = vh; applyVideoTransform();
            });
            mp.setOnPreparedListener(p -> {
                if (destroyed || gen != loadGen || mediaPlayer != p) return;
                mpPrepared = true; videoW = p.getVideoWidth(); videoH = p.getVideoHeight();
                applyVideoTransform(); applyVideoAudio();
                if (!canPlay()) { try { p.seekTo(1); } catch (IllegalStateException ignored) { /* ignore */ } }
                syncPlaybackState();
            });
            mp.setOnErrorListener((p, what, extra) -> { if (mediaPlayer == p) releasePlayer(); return true; });
            mediaPlayer = mp;
            mp.prepareAsync();
        } catch (Exception ignored) {
            try { mp.release(); } catch (Exception ignored2) { /* ignore */ }
            if (mediaPlayer == mp) mediaPlayer = null;
        }
    }

    private void applyVideoTransform() {
        if (textureView == null || videoW <= 0 || videoH <= 0) return;
        int vw = lockW > 0 ? lockW : textureView.getWidth(), vh = lockH > 0 ? lockH : textureView.getHeight();
        if (vw <= 0 || vh <= 0) return;
        if (vw == lastTxW && vh == lastTxH && videoW == lastTxVidW && videoH == lastTxVidH) return;
        lastTxW = vw; lastTxH = vh; lastTxVidW = videoW; lastTxVidH = videoH;
        ChatWallpaperModels.CoverTransform ct = ChatWallpaperModels.computeCenterCrop(vw, vh, videoW, videoH);
        Matrix m = new Matrix();
        m.setScale(ct.scaleX(), ct.scaleY());
        m.postTranslate(ct.tx(), ct.ty());
        textureView.setTransform(m);
    }

    private void applyVideoAudio() {
        MediaPlayer mp = mediaPlayer;
        if (mp == null || !mpPrepared) return;
        float vol = externalAudioMuted ? 0f : config.effectiveAudioVolume();
        try { mp.setVolume(vol, vol); } catch (IllegalStateException ignored) { /* ignore */ }
    }

    private boolean canPlay() {
        return !destroyed && config.isActive() && playbackAllowed && windowVisible && attached && UiMotion.enabled();
    }

    private void syncPlaybackState() {
        boolean play = canPlay();
        if (mediaPlayer != null && mpPrepared) {
            try {
                if (play) { applyVideoAudio(); if (!mediaPlayer.isPlaying()) mediaPlayer.start(); }
                else if (mediaPlayer.isPlaying()) mediaPlayer.pause();
            } catch (IllegalStateException ignored) { /* ignore */ }
        }
        if (Build.VERSION.SDK_INT >= 28 && currentDrawable instanceof AnimatedImageDrawable aid) {
            if (play) { if (!aid.isRunning()) aid.start(); }
            else if (aid.isRunning()) aid.stop();
        }
    }

    private void pausePlayback() {
        if (mediaPlayer != null && mpPrepared) {
            try { if (mediaPlayer.isPlaying()) mediaPlayer.pause(); } catch (IllegalStateException ignored) { /* ignore */ }
        }
        if (Build.VERSION.SDK_INT >= 28 && currentDrawable instanceof AnimatedImageDrawable aid && aid.isRunning()) aid.stop();
    }

    private void applyScrim() {
        if (theme == null) return;
        int alpha = Math.max(0, Math.min(255, Math.round(config.dim() * 2.55f)));
        scrimView.setBackgroundColor(ThemeTokens.withAlpha(theme.bg, alpha));
    }

    private Drawable decodeImageDrawable(File file, int blurPx) {
        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int maxEdge = Math.max(1080, Math.max(dm.widthPixels, dm.heightPixels));
        if (blurPx <= 0 && Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(file);
                Drawable d = ImageDecoder.decodeDrawable(src, (decoder, info, s) -> {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight(), longest = Math.max(w, h);
                    if (longest > maxEdge && w > 0 && h > 0) {
                        float scale = (float) maxEdge / (float) longest;
                        decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                    }
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
                if (d instanceof AnimatedImageDrawable aid) aid.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                return d;
            } catch (Throwable ignored) { /* fallback to BitmapFactory */ }
        }
        try {
            int targetEdge = blurPx > 0 ? Math.min(maxEdge, 540) : maxEdge;
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), b);
            int sample = 1, longest = Math.max(b.outWidth, b.outHeight);
            while (longest / sample > targetEdge) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), o);
            if (bmp == null) return null;
            if (blurPx > 0) {
                Bitmap blurred = fastBoxBlur(bmp, Math.max(1, Math.min(18, blurPx)));
                if (blurred != bmp) bmp.recycle();
                bmp = blurred;
            }
            return new BitmapDrawable(appCtx.getResources(), bmp);
        } catch (Throwable ignored) { return null; }
    }

    /** 后台线程一次性快速分离盒状模糊（3 遍逼近高斯），零每帧 GPU 开销、保持 144Hz 流畅度。 */
    private static Bitmap fastBoxBlur(Bitmap src, int radius) {
        int w = src.getWidth(), h = src.getHeight();
        if (w < 4 || h < 4 || radius <= 0) return src;
        int scale = radius >= 8 ? 3 : 2;
        int sw = Math.max(4, w / scale), sh = Math.max(4, h / scale);
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        int[] pix = new int[sw * sh], tmp = new int[sw * sh];
        small.getPixels(pix, 0, sw, 0, 0, sw, sh);
        int r = Math.max(1, Math.min(radius, Math.min(sw, sh) / 2 - 1));
        int div = 2 * r + 1;
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < sh; y++) {
                int row = y * sw, rs = 0, gs = 0, bs = 0;
                for (int dx = -r; dx <= r; dx++) {
                    int c = pix[row + Math.max(0, Math.min(sw - 1, dx))];
                    rs += (c >> 16) & 0xff; gs += (c >> 8) & 0xff; bs += c & 0xff;
                }
                for (int x = 0; x < sw; x++) {
                    tmp[row + x] = 0xff000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
                    int cAdd = pix[row + Math.min(sw - 1, x + r + 1)];
                    int cSub = pix[row + Math.max(0, x - r)];
                    rs += ((cAdd >> 16) & 0xff) - ((cSub >> 16) & 0xff);
                    gs += ((cAdd >> 8) & 0xff) - ((cSub >> 8) & 0xff);
                    bs += (cAdd & 0xff) - (cSub & 0xff);
                }
            }
            for (int x = 0; x < sw; x++) {
                int rs = 0, gs = 0, bs = 0;
                for (int dy = -r; dy <= r; dy++) {
                    int c = tmp[Math.max(0, Math.min(sh - 1, dy)) * sw + x];
                    rs += (c >> 16) & 0xff; gs += (c >> 8) & 0xff; bs += c & 0xff;
                }
                for (int y = 0; y < sh; y++) {
                    pix[y * sw + x] = 0xff000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
                    int cAdd = tmp[Math.min(sh - 1, y + r + 1) * sw + x];
                    int cSub = tmp[Math.max(0, y - r) * sw + x];
                    rs += ((cAdd >> 16) & 0xff) - ((cSub >> 16) & 0xff);
                    gs += ((cAdd >> 8) & 0xff) - ((cSub >> 8) & 0xff);
                    bs += (cAdd & 0xff) - (cSub & 0xff);
                }
            }
        }
        Bitmap out = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        out.setPixels(pix, 0, sw, 0, 0, sw, sh);
        if (small != src) small.recycle();
        return out;
    }

    private void setImageDrawableSafe(Drawable next) {
        Drawable prev = currentDrawable;
        currentDrawable = next;
        imageView.setImageDrawable(next);
        if (prev != null && prev != next) disposeDrawable(prev);
    }

    private static void disposeDrawable(Drawable d) {
        if (d == null) return;
        if (Build.VERSION.SDK_INT >= 28 && d instanceof AnimatedImageDrawable aid) aid.stop();
        else if (d instanceof BitmapDrawable bd) { Bitmap bmp = bd.getBitmap(); if (bmp != null && !bmp.isRecycled()) bmp.recycle(); }
    }

    private void clearImageOnly() { setImageDrawableSafe(null); imageView.setVisibility(GONE); }

    private void releasePlayer() {
        mpPrepared = false; videoW = 0; videoH = 0; lastTxVidW = -1; lastTxVidH = -1;
        MediaPlayer mp = mediaPlayer; mediaPlayer = null;
        if (mp != null) {
            try { mp.stop(); } catch (Exception ignored) { /* ignore */ }
            try { mp.release(); } catch (Exception ignored) { /* ignore */ }
        }
    }

    private void releaseSurface() {
        Surface s = videoSurface; videoSurface = null;
        if (s != null) { try { s.release(); } catch (Exception ignored) { /* ignore */ } }
    }

    private void releaseVideoAll() {
        releasePlayer(); releaseSurface();
        if (textureView != null) { mediaHost.removeView(textureView); textureView = null; }
    }

    private void clearMedia() {
        loadedMediaKey = ""; clearImageOnly(); releaseVideoAll();
    }

    private void runIo(Runnable task) {
        if (destroyed) return;
        try { io.execute(task); } catch (RejectedExecutionException ignored) { /* ignore */ }
    }
}
