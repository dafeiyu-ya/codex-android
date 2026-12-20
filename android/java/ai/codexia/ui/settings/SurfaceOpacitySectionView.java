package ai.codexia.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import ai.codexia.ui.model.SurfaceOpacityModels;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.PageShellKit;

import java.util.function.IntConsumer;

/**
 * 原生「设置 → 通用 → 外观」界面透明度区块：
 * 四组独立不透明度滑块（顶栏与上下文条 / 底栏背景 / 聊天输入框 / 运行·排队·权限条），拖动实时热生效。
 */
final class SurfaceOpacitySectionView extends LinearLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    interface Host {
        void onOpacityChanged(SurfaceOpacityModels.OpacityConfig next);
    }

    private final Host host;
    private final SliderRow topRow, botRow, inpRow, stripRow;
    private final TextView resetBtn;
    private NativeTheme theme;
    private SurfaceOpacityModels.OpacityConfig cur = SurfaceOpacityModels.OpacityConfig.DEFAULT;
    private boolean syncing;

    SurfaceOpacitySectionView(Context ctx, NativeTheme theme, Host host) {
        super(ctx);
        this.theme = theme;
        this.host = host;
        setOrientation(VERTICAL);

        topRow = new SliderRow(ctx, theme, NativeTheme.t("顶栏与上下文条"),
            v -> emit(cur.withTopBar(v)));
        addView(topRow.root, new LayoutParams(MP, WC));

        botRow = new SliderRow(ctx, theme, NativeTheme.t("底栏背景"),
            v -> emit(cur.withBottomBar(v)));
        addView(botRow.root, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        inpRow = new SliderRow(ctx, theme, NativeTheme.t("聊天输入框"),
            v -> emit(cur.withInputBox(v)));
        addView(inpRow.root, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        stripRow = new SliderRow(ctx, theme, NativeTheme.t("运行 / 排队 / 权限条"),
            v -> emit(cur.withStatusStrips(v)));
        addView(stripRow.root, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(8), 0, 0));

        resetBtn = PageShellKit.StyledButton.makeButton(ctx, theme, NativeTheme.t("全部恢复不透明"), "ghost", true, () -> {
            cur = SurfaceOpacityModels.OpacityConfig.DEFAULT;
            syncUi();
            if (this.host != null) this.host.onOpacityChanged(cur);
        });
        LinearLayout resetWrap = new LinearLayout(ctx);
        resetWrap.setOrientation(HORIZONTAL);
        resetWrap.setGravity(Gravity.START);
        resetWrap.addView(resetBtn, new LayoutParams(WC, WC));
        addView(resetWrap, GeneralSettingsPages.llp(MP, WC, 0, theme.dp(10), 0, 0));

        applyTheme(theme);
        syncUi();
    }

    void setConfig(SurfaceOpacityModels.OpacityConfig cfg) {
        cur = cfg == null ? SurfaceOpacityModels.OpacityConfig.DEFAULT : cfg;
        syncUi();
    }

    void syncLabels() {
        topRow.titleTv.setText(NativeTheme.t("顶栏与上下文条"));
        botRow.titleTv.setText(NativeTheme.t("底栏背景"));
        inpRow.titleTv.setText(NativeTheme.t("聊天输入框"));
        stripRow.titleTv.setText(NativeTheme.t("运行 / 排队 / 权限条"));
        resetBtn.setText(NativeTheme.t("全部恢复不透明"));
    }

    void applyTheme(NativeTheme t) {
        this.theme = t;
        topRow.applyTheme(t);
        botRow.applyTheme(t);
        inpRow.applyTheme(t);
        stripRow.applyTheme(t);
        PageShellKit.StyledButton.styleButton(resetBtn, t, "ghost", true);
    }

    private void emit(SurfaceOpacityModels.OpacityConfig next) {
        if (syncing || next.equals(cur)) return;
        cur = next;
        updateResetVisibility();
        if (host != null) host.onOpacityChanged(cur);
    }

    private void syncUi() {
        syncing = true;
        topRow.setValue(cur.topBar());
        botRow.setValue(cur.bottomBar());
        inpRow.setValue(cur.inputBox());
        stripRow.setValue(cur.statusStrips());
        syncing = false;
        updateResetVisibility();
    }

    private void updateResetVisibility() {
        resetBtn.setVisibility(cur.isAllOpaque() ? GONE : VISIBLE);
    }

    private static final class SliderRow {
        final LinearLayout root;
        final TextView titleTv, valTv;
        final SeekBar seek;

        SliderRow(Context ctx, NativeTheme t, String title, IntConsumer onChanged) {
            root = new LinearLayout(ctx);
            root.setOrientation(VERTICAL);
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            titleTv = new TextView(ctx);
            titleTv.setIncludeFontPadding(false);
            titleTv.setText(title);
            valTv = new TextView(ctx);
            valTv.setIncludeFontPadding(false);
            head.addView(titleTv, new LayoutParams(0, WC, 1f));
            head.addView(valTv, new LayoutParams(WC, WC));
            root.addView(head, new LayoutParams(MP, WC));

            seek = new SeekBar(ctx);
            seek.setMax(SurfaceOpacityModels.MAX_PCT);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                    valTv.setText(p + "%");
                    if (fromUser && onChanged != null) onChanged.accept(p);
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {}
            });
            root.addView(seek, GeneralSettingsPages.llp(MP, WC, 0, t.dp(4), 0, 0));
        }

        void setValue(int v) {
            int c = SurfaceOpacityModels.clampPct(v);
            if (seek.getProgress() != c) seek.setProgress(c);
            valTv.setText(c + "%");
        }

        void applyTheme(NativeTheme t) {
            titleTv.setTypeface(t.uiTypeface);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12.5f));
            titleTv.setTextColor(t.fg);
            valTv.setTypeface(t.monoTypeface);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12f));
            valTv.setTextColor(t.tokens.fg3Decor);
            if (Build.VERSION.SDK_INT >= 21) {
                ColorStateList tint = ColorStateList.valueOf(t.accent);
                seek.setProgressTintList(tint);
                seek.setThumbTintList(tint);
            }
        }
    }
}
