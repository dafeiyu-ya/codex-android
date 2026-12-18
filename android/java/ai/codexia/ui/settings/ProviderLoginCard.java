package ai.codexia.ui.settings;
import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import static android.widget.LinearLayout.HORIZONTAL;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.NativeFontLoader;
final class ProviderLoginCard {
    static LinearLayout hBox(Context ctx) { LinearLayout l = new LinearLayout(ctx); l.setOrientation(HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setBaselineAligned(false); return l; }
    static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col, boolean mono, String txt) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col, mono); tv.setText(txt); return tv; }
    static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col, boolean mono) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface);
        tv.setFontFeatureSettings(mono ? NativeFontLoader.MONO_FONT_FEATURE_SETTINGS : null); tv.setTextColor(col);
    }
    static LayoutParams mlp(int w, int h, int ms, int mt, int me, int mb) { LayoutParams lp = new LayoutParams(w, h); lp.setMarginStart(ms); lp.topMargin = mt; lp.setMarginEnd(me); lp.bottomMargin = mb; return lp; }
}
