package ai.codexia.ui.settings;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.FormControlsKit;

/** Shared update-page styling only. Codex is pinned in the APK. */
final class CliVersionsDialog {
    static boolean canShowInContext(Context c) {
        while (c instanceof ContextWrapper cw && !(c instanceof Activity)) c = cw.getBaseContext();
        return !(c instanceof Activity act) ? c != null : (!act.isFinishing() && !act.isDestroyed());
    }
    static boolean safeShow(FormControlsKit.GoldenDialog dlg) {
        if (dlg == null) return false;
        try { dlg.show(); return dlg.isShowing(); } catch (IllegalArgumentException | WindowManager.BadTokenException ignored) { /* 宿主窗口已销毁时安全忽略 */ return false; }
    }
    static void safeDismiss(FormControlsKit.GoldenDialog dlg) {
        if (dlg == null) return;
        try { if (dlg.isShowing()) dlg.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口已脱离视图树时安全忽略 */ }
    }
    static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) {
        TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv;
    }
    static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col);
    }
    static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p;
    }

    /** 窄屏自动折行容器（RTL 感知，供操作栏与徽标条防止 360dp 裁剪）。 */
    static final class FlowWrapBar extends ViewGroup {
        private final int hGap, vGap;
        FlowWrapBar(Context ctx, int hGap, int vGap) { super(ctx); this.hGap = hGap; this.vGap = vGap; setClipChildren(false); setClipToPadding(false); }
        @Override protected void onMeasure(int ws, int hs) {
            int pl = getPaddingLeft(), pr = getPaddingRight(), pt = getPaddingTop(), pb = getPaddingBottom();
            int maxW = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, MeasureSpec.getSize(ws) - pl - pr);
            int cwSpec = maxW == Integer.MAX_VALUE ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) : MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST);
            int chSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), x = 0, y = 0, rowH = 0, usedW = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                c.measure(cwSpec, chSpec); int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + hGap + cw > maxW) { y += rowH + vGap; x = 0; rowH = 0; }
                x = (x > 0 ? x + hGap : 0) + cw; rowH = Math.max(rowH, ch); usedW = Math.max(usedW, x);
            }
            setMeasuredDimension(resolveSize(usedW + pl + pr, ws), resolveSize((rowH > 0 ? y + rowH : 0) + pt + pb, hs));
        }
        @Override protected void onLayout(boolean chg, int l, int t, int r, int b) {
            int pl = getPaddingLeft(), pr = getPaddingRight(), avail = Math.max(0, (r - l) - pl - pr), x = 0, y = getPaddingTop(), rowH = 0;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i); if (c.getVisibility() == GONE) continue;
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + hGap + cw > avail) { y += rowH + vGap; x = 0; rowH = 0; }
                int st = x > 0 ? x + hGap : 0, cl = rtl ? ((r - l) - pr - st - cw) : (pl + st);
                c.layout(cl, y, cl + cw, y + ch); x = st + cw; rowH = Math.max(rowH, ch);
            }
        }
    }
}
