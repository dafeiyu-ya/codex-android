package ai.codexia.ui.theme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/**
 * 零 GC 步骤卡圆角胶囊背景 + 底层柔和流动声波（方案 A）：
 * - 未激活或背景音乐未播时，等价于标准圆角填充+描边背景，零动画调度；
 * - 激活且播放音乐时，沿卡片圆角内裁切绘制两层极淡主题强调色流动正弦波，不遮挡文字。
 */
public final class StepMusicWaveDrawable extends Drawable implements Animatable, Runnable {
    private static final long FRAME_MS = 33L;
    private static final long OVERLAY_POLL_MS = 500L;
    private static final int WAVE_STEPS = 20;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wavePaintBack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wavePaintFront = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();
    private final Path clipPath = new Path();
    private final Path wavePath = new Path();

    private int fillColor;
    private int strokeColor;
    private int strokeWidthPx;
    private float cornerRadiusPx;
    private int accentColor;
    private boolean waveActive;

    private int clipW = -1;
    private int clipH = -1;
    private float clipR = -1f;

    private boolean running;
    private boolean scheduledFromDraw;
    private long nextTickAtMs;
    private long startMs;

    public StepMusicWaveDrawable() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        wavePaintBack.setStyle(Paint.Style.FILL);
        wavePaintFront.setStyle(Paint.Style.FILL);
    }

    public void configureCard(int fill, float radiusPx, int strokeW, int strokeCol) {
        if (fillColor == fill && Float.compare(cornerRadiusPx, radiusPx) == 0
            && strokeWidthPx == strokeW && strokeColor == strokeCol) {
            return;
        }
        fillColor = fill;
        cornerRadiusPx = Math.max(0f, radiusPx);
        strokeWidthPx = Math.max(0, strokeW);
        strokeColor = strokeCol;
        fillPaint.setColor(fillColor);
        strokePaint.setColor(strokeColor);
        strokePaint.setStrokeWidth(strokeWidthPx);
        clipR = -1f;
        invalidateSelf();
    }

    public void setWaveState(boolean active, int accent) {
        boolean colorDiff = accentColor != accent;
        if (colorDiff) {
            accentColor = accent;
            wavePaintBack.setColor(ThemeTokens.withAlpha(accent, 24));
            wavePaintFront.setColor(ThemeTokens.withAlpha(accent, 38));
        }
        boolean activeDiff = waveActive != active;
        waveActive = active;
        if (active) {
            if (!running) start();
            else if (colorDiff || activeDiff) invalidateSelf();
        } else {
            if (running) stop();
            if (activeDiff || colorDiff) invalidateSelf();
        }
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        float halfS = strokeWidthPx * 0.5f;
        cardRect.set(b.left + halfS, b.top + halfS, b.right - halfS, b.bottom - halfS);
        float r = Math.min(cornerRadiusPx, Math.min(cardRect.width(), cardRect.height()) * 0.5f);

        if (fillColor != 0) canvas.drawRoundRect(cardRect, r, r, fillPaint);

        boolean motion = UiMotion.enabled();
        boolean drawWave = waveActive && StepMusicBarsDrawable.isBgmPlaying();
        if (drawWave) {
            ensureClipPath(w, h, r, b.left, b.top);
            long now = motion ? SystemClock.uptimeMillis() : 0L;
            long elapsed = motion ? Math.max(0L, now - startMs) : 0L;
            int saved = canvas.save();
            canvas.clipPath(clipPath);
            drawSineWave(canvas, b, w, h, elapsed * 0.0024f, 0.34f, 0.09f, 1.5f, wavePaintBack);
            drawSineWave(canvas, b, w, h, -elapsed * 0.0033f + 1.8f, 0.25f, 0.08f, 2.2f, wavePaintFront);
            canvas.restoreToCount(saved);

            if (running && motion) {
                Callback cb = getCallback();
                boolean attached = !(cb instanceof View v) || v.isAttachedToWindow();
                boolean paused = StepMusicBarsDrawable.isOverlayPaused();
                if (attached && SpinRingDrawable.shouldScheduleOnDraw(
                    running, motion, isVisible(), scheduledFromDraw, paused, now, nextTickAtMs)) {
                    long delay = paused ? OVERLAY_POLL_MS : FRAME_MS;
                    scheduledFromDraw = true;
                    nextTickAtMs = now + delay;
                    unscheduleSelf(this);
                    scheduleSelf(this, nextTickAtMs);
                }
            }
        }

        if (strokeWidthPx > 0 && strokeColor != 0) {
            canvas.drawRoundRect(cardRect, r, r, strokePaint);
        }
    }

    private void ensureClipPath(int w, int h, float r, int left, int top) {
        if (clipW == w && clipH == h && Float.compare(clipR, r) == 0) return;
        clipW = w;
        clipH = h;
        clipR = r;
        clipPath.reset();
        clipPath.addRoundRect(left, top, left + w, top + h, r, r, Path.Direction.CW);
    }

    private void drawSineWave(
        Canvas canvas, Rect b, int w, int h, float phase,
        float baseFrac, float ampFrac, float cycles, Paint paint
    ) {
        float baseY = b.bottom - h * baseFrac;
        float amp = h * ampFrac;
        wavePath.reset();
        wavePath.moveTo(b.left, b.bottom);
        for (int i = 0; i <= WAVE_STEPS; i++) {
            float u = i / (float) WAVE_STEPS;
            float x = b.left + w * u;
            float y = baseY - (float) Math.sin(u * cycles * (Math.PI * 2.0) + phase) * amp;
            wavePath.lineTo(x, y);
        }
        wavePath.lineTo(b.right, b.bottom);
        wavePath.close();
        canvas.drawPath(wavePath, paint);
    }

    @Override
    public void start() {
        long now = SystemClock.uptimeMillis();
        if (running) {
            if (waveActive && UiMotion.enabled() && StepMusicBarsDrawable.isBgmPlaying() && isVisible() && !scheduledFromDraw) {
                unscheduleSelf(this);
                scheduleSelf(this, now + (StepMusicBarsDrawable.isOverlayPaused() ? OVERLAY_POLL_MS : FRAME_MS));
                invalidateSelf();
            }
            return;
        }
        running = true;
        startMs = now;
        scheduledFromDraw = false;
        nextTickAtMs = 0L;
        if (waveActive && UiMotion.enabled() && StepMusicBarsDrawable.isBgmPlaying() && isVisible()) {
            long delay = StepMusicBarsDrawable.isOverlayPaused() ? OVERLAY_POLL_MS : FRAME_MS;
            nextTickAtMs = now + delay;
            scheduleSelf(this, nextTickAtMs);
        }
        invalidateSelf();
    }

    @Override
    public void stop() {
        running = false;
        scheduledFromDraw = false;
        nextTickAtMs = 0L;
        unscheduleSelf(this);
    }

    @Override public boolean isRunning() { return running; }

    @Override
    public void run() {
        scheduledFromDraw = false;
        if (!running || !waveActive || !UiMotion.enabled() || !StepMusicBarsDrawable.isBgmPlaying() || !isVisible()) return;
        Callback cb = getCallback();
        if (cb instanceof View v && !v.isAttachedToWindow()) return;
        invalidateSelf();
    }

    @Override
    public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        if (!visible) {
            scheduledFromDraw = false;
            nextTickAtMs = 0L;
            unscheduleSelf(this);
        } else if (running && waveActive && UiMotion.enabled() && StepMusicBarsDrawable.isBgmPlaying()) {
            long now = SystemClock.uptimeMillis();
            nextTickAtMs = now + (StepMusicBarsDrawable.isOverlayPaused() ? OVERLAY_POLL_MS : FRAME_MS);
            unscheduleSelf(this);
            scheduleSelf(this, nextTickAtMs);
            invalidateSelf();
        }
        return changed;
    }

    @Override public void setAlpha(int alpha) { fillPaint.setAlpha(alpha); strokePaint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter colorFilter) { fillPaint.setColorFilter(colorFilter); strokePaint.setColorFilter(colorFilter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
