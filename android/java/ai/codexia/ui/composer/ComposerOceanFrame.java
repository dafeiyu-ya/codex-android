package ai.codexia.ui.composer;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;

import ai.codexia.ui.model.SurfaceOpacityModels;
import ai.codexia.ui.theme.NativeTheme;

/**
 * 呆飞鱼海洋二次元输入框原生渲染器（1:1 复刻 DaifeiyuInputFrame V3 分层几何与无缝平铺）：
 * - 背景层（文字与按钮之下）：适配深浅色的圆角底面 + 内侧渐隐海浪 + 蝴蝶结内侧部分；
 * - 前景层（边框与外凸精灵，不拦截触摸）：4 角固定圆角 + 4 边无缝平铺 + 趴框少女 & 小蓝鲸 + 蝴蝶结外凸部分 + 粉/金星 + 双气泡；
 * - 全程零每帧对象分配，切回默认样式立即释放引用。
 */
public final class ComposerOceanFrame {
    public record Geometry(
        int width, int height, int corner, int edge,
        int characterWidth, int characterLeft,
        int whaleWidth, int whaleLeft,
        int bowWidth, int starWidth, int bubbleWidth, int overhang
    ) {}

    public record Anchors(
        float lineInset,
        float bowKnotX, float bowKnotY,
        float pinkStarX, float pinkStarY,
        float goldStarX, float goldStarY,
        float topBubbleX, float topBubbleY,
        float sideBubbleX, float sideBubbleY
    ) {}

    /** 纯 JVM 可测几何计算（与 DaifeiyuInputFrame.oceanFrameGeometry 完全一致）。 */
    public static Geometry computeGeometry(int width, int height, float density) {
        if (!Float.isFinite(density) || density <= 0f || width < 2 || height < 2) return null;
        int corner = Math.min(Math.max(1, Math.round(32f * density)), Math.min(width / 2, height / 2));
        int edge = Math.max(1, Math.round(corner / 4f));
        float spriteScale = Math.max(0.35f, Math.min(1f, width / (300f * density)));
        return new Geometry(
            width, height, corner, edge,
            spritePx(96f, density, spriteScale), spritePx(40f, density, spriteScale),
            spritePx(56f, density, spriteScale), spritePx(4f, density, spriteScale),
            spritePx(68f, density, spriteScale), spritePx(20f, density, spriteScale),
            spritePx(14f, density, spriteScale), spritePx(5f, density, spriteScale)
        );
    }

    /** 纯 JVM 可测锚点计算（采样自 V3 边条与圆角中心线）。 */
    public static Anchors computeAnchors(Geometry g) {
        if (g == null) return null;
        float w = g.width;
        float h = g.height;
        float c = g.corner;
        float lineInset = g.edge * 11.5f / 32f;
        int sideMax = Math.max(g.corner, g.height - g.corner);
        int sideY = Math.max(g.corner, Math.min(sideMax, g.height - g.bubbleWidth * 2));
        return new Anchors(
            lineInset,
            w - c, lineInset,
            c * 14f / 128f, c * 70f / 128f,
            w - c + c * 95f / 128f, h - c + c * 88f / 128f,
            w * 0.7f, lineInset,
            lineInset, (float) sideY
        );
    }

    private static int spritePx(float dp, float density, float scale) {
        return Math.max(1, Math.round(dp * density * scale));
    }

    private static final class AssetPack {
        final Bitmap cornerTl, cornerTr, cornerBl, cornerBr;
        final Bitmap edgeTop, edgeBottom, edgeLeft, edgeRight;
        final Bitmap wave, character, whale, bow, pinkStar, goldStar, bubble;

        AssetPack(Context ctx) {
            cornerTl = load(ctx, "ocean_corner_tl");
            cornerTr = load(ctx, "ocean_corner_tr");
            cornerBl = load(ctx, "ocean_corner_bl");
            cornerBr = load(ctx, "ocean_corner_br");
            edgeTop = load(ctx, "ocean_edge_top");
            edgeBottom = load(ctx, "ocean_edge_bottom");
            edgeLeft = load(ctx, "ocean_edge_left");
            edgeRight = load(ctx, "ocean_edge_right");
            wave = load(ctx, "ocean_wave_tile");
            character = load(ctx, "ocean_character");
            whale = load(ctx, "ocean_whale");
            bow = load(ctx, "ocean_bow_tail");
            pinkStar = load(ctx, "ocean_star_pink");
            goldStar = load(ctx, "ocean_star_gold");
            bubble = load(ctx, "ocean_bubble");
        }

        boolean ready() {
            return cornerTl != null && edgeTop != null && character != null && bow != null;
        }

        private static Bitmap load(Context ctx, String name) {
            if (ctx == null) return null;
            Resources res = ctx.getResources();
            if (res == null) return null;
            int id = res.getIdentifier(name, "drawable", ctx.getPackageName());
            if (id == 0) return null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                return BitmapFactory.decodeResource(res, id, opts);
            } catch (Throwable ignored) {
                /* 宿主机桩环境或资源缺失时安全回退 */
                return null;
            }
        }
    }

    private final Context appCtx;
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect dstRect = new Rect();
    private final RectF surfaceRect = new RectF();
    private final Path surfaceClipPath = new Path();
    private final BackgroundDrawable bgDrawable = new BackgroundDrawable();

    private AssetPack assets;
    private NativeTheme theme;
    private int bgOpacityPct = SurfaceOpacityModels.DEFAULT_PCT;
    private Geometry cachedGeo;
    private Anchors cachedAnchors;
    private int cachedW = -1, cachedH = -1;
    private float cachedDensity = -1f;

    ComposerOceanFrame(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : null;
        this.appCtx = app != null ? app : ctx;
        fillPaint.setStyle(Paint.Style.FILL);
    }

    Drawable backgroundDrawable() { return bgDrawable; }

    void applyTheme(NativeTheme nextTheme, int opacityPct) {
        this.theme = nextTheme;
        this.bgOpacityPct = SurfaceOpacityModels.clampPct(opacityPct);
        if (nextTheme != null) {
            int base = nextTheme.dark ? 0xEB1B2330 : 0xF5FBFDFF;
            fillPaint.setColor(SurfaceOpacityModels.applyOpacity(base, bgOpacityPct));
        }
        bgDrawable.invalidateSelf();
    }

    void applyToPillBar(ComposerPillBar bar, NativeTheme nextTheme, int opacityPct) {
        applyTheme(nextTheme, opacityPct);
        ensureAssets();
        bar.setBackground(bgDrawable);
        bar.setElevation(0f);
        bar.setPadding(nextTheme.dp(13), nextTheme.dp(12), nextTheme.dp(11), nextTheme.dp(18));
        bar.setMinimumHeight(nextTheme.dp(70));
    }

    void release() {
        assets = null;
        cachedGeo = null;
        cachedAnchors = null;
        cachedW = -1;
        cachedH = -1;
    }

    private AssetPack ensureAssets() {
        if (assets == null && appCtx != null) {
            assets = new AssetPack(appCtx);
        }
        return assets;
    }

    private Geometry resolveGeometry(int w, int h) {
        float d = theme != null ? theme.density : 1f;
        if (cachedGeo != null && cachedW == w && cachedH == h && Float.compare(cachedDensity, d) == 0) {
            return cachedGeo;
        }
        cachedW = w;
        cachedH = h;
        cachedDensity = d;
        cachedGeo = computeGeometry(w, h, d);
        cachedAnchors = cachedGeo != null ? computeAnchors(cachedGeo) : null;
        return cachedGeo;
    }

    private void drawBackground(Canvas canvas, int w, int h) {
        Geometry g = resolveGeometry(w, h);
        if (g == null) return;
        float radius = g.corner * 0.78f;
        float inset = g.edge * 0.32f;
        surfaceRect.set(inset, inset, w - inset, h - inset);
        surfaceClipPath.rewind();
        surfaceClipPath.addRoundRect(surfaceRect, radius, radius, Path.Direction.CW);

        canvas.drawPath(surfaceClipPath, fillPaint);

        AssetPack a = ensureAssets();
        if (a == null || !a.ready()) return;
        canvas.save();
        canvas.clipPath(surfaceClipPath);
        drawWave(canvas, a.wave, g);
        drawBow(canvas, a.bow, g, false);
        canvas.restore();
    }

    void drawForeground(Canvas canvas, int w, int h) {
        Geometry g = resolveGeometry(w, h);
        AssetPack a = ensureAssets();
        if (g == null || a == null || !a.ready()) return;
        Anchors an = cachedAnchors;

        int c = g.corner;
        int e = g.edge;
        drawHorizontalTiles(canvas, a.edgeTop, c, w - c, 0, c, e);
        drawHorizontalTiles(canvas, a.edgeBottom, c, w - c, h - e, c, e);
        drawVerticalTiles(canvas, a.edgeLeft, 0, c, h - c, e, c);
        drawVerticalTiles(canvas, a.edgeRight, w - e, c, h - c, e, c);
        drawBitmapAt(canvas, a.cornerTl, 0, 0, c, c);
        drawBitmapAt(canvas, a.cornerTr, w - c, 0, c, c);
        drawBitmapAt(canvas, a.cornerBl, 0, h - c, c, c);
        drawBitmapAt(canvas, a.cornerBr, w - c, h - c, c, c);

        int charH = scaledHeight(a.character, g.characterWidth);
        int whaleH = scaledHeight(a.whale, g.whaleWidth);
        drawBitmapAt(canvas, a.character, g.characterLeft, g.overhang - charH, g.characterWidth, charH);
        drawBitmapAt(canvas, a.whale, g.whaleLeft, g.overhang - whaleH, g.whaleWidth, whaleH);
        drawBow(canvas, a.bow, g, true);

        if (an != null) {
            drawBitmapCentered(canvas, a.pinkStar, an.pinkStarX, an.pinkStarY, g.starWidth, g.starWidth, 68f / 128f);
            drawBitmapCentered(canvas, a.goldStar, an.goldStarX, an.goldStarY, g.starWidth, g.starWidth, 69.5f / 128f);
            drawBitmapCentered(canvas, a.bubble, an.topBubbleX, an.topBubbleY, g.bubbleWidth, g.bubbleWidth, 0.5f);
            drawBitmapCentered(canvas, a.bubble, an.sideBubbleX, an.sideBubbleY, g.bubbleWidth, g.bubbleWidth, 0.5f);
        }
    }

    private void drawWave(Canvas canvas, Bitmap wave, Geometry g) {
        if (wave == null) return;
        int waveH = Math.max(1, Math.min(g.height, Math.round(g.corner * 22f / 32f)));
        int waveW = g.width - 2 * g.corner;
        if (waveW > 0) drawBitmapAt(canvas, wave, g.corner, g.height - waveH, waveW, waveH);
    }

    private void drawBow(Canvas canvas, Bitmap bow, Geometry g, boolean foreground) {
        if (bow == null || cachedAnchors == null) return;
        int bowH = scaledHeight(bow, g.bowWidth);
        int bowLeft = Math.round(cachedAnchors.bowKnotX - g.bowWidth * 181.22f / 384f);
        int bowTop = Math.round(cachedAnchors.bowKnotY - bowH * 192.43f / 320f);
        float insetX = foreground ? g.corner * 0.5f : 0f;
        float insetTop = foreground ? g.corner * 13f / 32f : 0f;

        canvas.save();
        if (foreground) {
            if (Build.VERSION.SDK_INT >= 26) {
                canvas.clipOutRect(insetX, insetTop, g.width - insetX, g.height);
            }
        } else {
            canvas.clipRect(0f, 0f, g.width, g.height);
        }
        drawBitmapAt(canvas, bow, bowLeft, bowTop, g.bowWidth, bowH);
        canvas.restore();
    }

    private void drawHorizontalTiles(Canvas canvas, Bitmap bmp, int start, int end, int top, int tileW, int tileH) {
        if (bmp == null || end <= start || tileW <= 0 || tileH <= 0) return;
        canvas.save();
        canvas.clipRect(start, top, end, top + tileH);
        for (int x = start; x < end; x += tileW) {
            drawBitmapAt(canvas, bmp, x, top, tileW, tileH);
        }
        canvas.restore();
    }

    private void drawVerticalTiles(Canvas canvas, Bitmap bmp, int left, int start, int end, int tileW, int tileH) {
        if (bmp == null || end <= start || tileW <= 0 || tileH <= 0) return;
        canvas.save();
        canvas.clipRect(left, start, left + tileW, end);
        for (int y = start; y < end; y += tileH) {
            drawBitmapAt(canvas, bmp, left, y, tileW, tileH);
        }
        canvas.restore();
    }

    private void drawBitmapCentered(Canvas canvas, Bitmap bmp, float cx, float cy, int w, int h, float anchorY) {
        drawBitmapAt(canvas, bmp, Math.round(cx - w * 0.5f), Math.round(cy - h * anchorY), w, h);
    }

    private void drawBitmapAt(Canvas canvas, Bitmap bmp, int x, int y, int w, int h) {
        if (bmp == null || w <= 0 || h <= 0) return;
        dstRect.set(x, y, x + w, y + h);
        canvas.drawBitmap(bmp, null, dstRect, bmpPaint);
    }

    private static int scaledHeight(Bitmap bmp, int targetW) {
        if (bmp == null || bmp.getWidth() <= 0) return 1;
        return Math.max(1, Math.round(targetW * (float) bmp.getHeight() / bmp.getWidth()));
    }

    private final class BackgroundDrawable extends Drawable {
        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (!b.isEmpty()) drawBackground(canvas, b.width(), b.height());
        }

        @Override public void setAlpha(int alpha) { bmpPaint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter cf) { bmpPaint.setColorFilter(cf); invalidateSelf(); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
