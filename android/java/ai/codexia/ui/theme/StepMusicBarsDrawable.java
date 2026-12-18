package ai.codexia.ui.theme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/**
 * 零 GC 四柱圆角音乐律动图标（用于运行中步骤卡右侧状态区，背景音乐播放时替代旋转圆环）。
 * 仅在可见、背景音乐播放且系统动效开启时以 ~30fps 自调度重绘，离屏或暂停时零回调。
 */
public final class StepMusicBarsDrawable extends Drawable implements Animatable, Runnable {
    private static final float WIDTH_DP = 14f;
    private static final float HEIGHT_DP = 12.5f;
    private static final long FRAME_MS = 33L;
    private static final long OVERLAY_POLL_MS = 500L;
    private static final long STALE_WATCHDOG_MS = 150L;
    private static final float[] SPEEDS = { 0.0054f, 0.0078f, 0.0093f, 0.0064f };
    private static final float[] PHASES = { 0.0f, 1.35f, 2.65f, 4.10f };

    private static volatile boolean bgmPlaying;
    private static volatile boolean overlayPaused;

    public static void setBgmPlaying(boolean playing) { bgmPlaying = playing; }
    public static boolean isBgmPlaying() { return bgmPlaying; }
    public static void setOverlayPaused(boolean paused) { overlayPaused = paused; }
    public static boolean isOverlayPaused() { return overlayPaused; }

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();
    private final int widthPx;
    private final int heightPx;

    private int color;
    private boolean running;
    private boolean scheduledFromDraw;
    private long nextTickAtMs;
    private long startMs;

    public StepMusicBarsDrawable(NativeTheme theme, int color) {
        float d = theme != null ? Math.max(1f, theme.density) : 1f;
        this.widthPx = Math.max(12, Math.round(WIDTH_DP * d));
        this.heightPx = Math.max(11, Math.round(HEIGHT_DP * d));
        barPaint.setStyle(Paint.Style.FILL);
        setBounds(0, 0, widthPx, heightPx);
        setColor(color);
    }

    public void setColor(int nextColor) {
        if (this.color == nextColor) return;
        this.color = nextColor;
        barPaint.setColor(nextColor);
        invalidateSelf();
    }

    @Override public int getIntrinsicWidth() { return widthPx; }
    @Override public int getIntrinsicHeight() { return heightPx; }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        boolean motion = UiMotion.enabled();
        boolean animate = running && motion && bgmPlaying;
        long now = animate ? SystemClock.uptimeMillis() : 0L;
        long elapsed = animate ? Math.max(0L, now - startMs) : 0L;

        float gap = w * 0.11f;
        float barW = (w - gap * 3f) / 4f;
        float rx = barW * 0.5f;
        float minH = Math.max(barW, h * 0.24f);

        for (int i = 0; i < 4; i++) {
            float ratio;
            if (animate) {
                float a = (float) Math.sin(elapsed * SPEEDS[i] + PHASES[i]);
                float c = (float) Math.sin(elapsed * (SPEEDS[i] * 0.57f) + PHASES[i] * 1.7f);
                ratio = 0.28f + 0.72f * (0.5f + 0.34f * a + 0.16f * c);
            } else {
                ratio = (i == 1 || i == 2) ? 0.72f : 0.42f;
            }
            float bh = Math.max(minH, h * Math.max(0.22f, Math.min(1f, ratio)));
            float left = b.left + i * (barW + gap);
            barRect.set(left, b.bottom - bh, left + barW, b.bottom);
            canvas.drawRoundRect(barRect, rx, rx, barPaint);
        }

        if (animate) {
            Callback cb = getCallback();
            boolean attached = !(cb instanceof View v) || v.isAttachedToWindow();
            if (attached && SpinRingDrawable.shouldScheduleOnDraw(
                running, motion, isVisible(), scheduledFromDraw, overlayPaused, now, nextTickAtMs)) {
                long delay = overlayPaused ? OVERLAY_POLL_MS : FRAME_MS;
                scheduledFromDraw = true;
                nextTickAtMs = now + delay;
                unscheduleSelf(this);
                scheduleSelf(this, nextTickAtMs);
            }
        }
    }

    @Override
    public void start() {
        long now = SystemClock.uptimeMillis();
        if (running) {
            if (UiMotion.enabled() && bgmPlaying && isVisible() && !scheduledFromDraw) {
                unscheduleSelf(this);
                scheduleSelf(this, now + (overlayPaused ? OVERLAY_POLL_MS : FRAME_MS));
                invalidateSelf();
            }
            return;
        }
        running = true;
        startMs = now;
        scheduledFromDraw = false;
        nextTickAtMs = 0L;
        if (UiMotion.enabled() && bgmPlaying && isVisible()) {
            long delay = overlayPaused ? OVERLAY_POLL_MS : FRAME_MS;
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
        if (!running || !UiMotion.enabled() || !bgmPlaying || !isVisible()) return;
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
        } else if (running && UiMotion.enabled() && bgmPlaying) {
            long now = SystemClock.uptimeMillis();
            nextTickAtMs = now + (overlayPaused ? OVERLAY_POLL_MS : FRAME_MS);
            unscheduleSelf(this);
            scheduleSelf(this, nextTickAtMs);
            invalidateSelf();
        }
        return changed;
    }

    @Override public void setAlpha(int alpha) { barPaint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter colorFilter) { barPaint.setColorFilter(colorFilter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
