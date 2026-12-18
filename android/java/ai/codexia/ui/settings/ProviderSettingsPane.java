package ai.codexia.ui.settings;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import ai.codexia.NativeHostBridge;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinPageMetrics;
import ai.codexia.ui.widgets.PageShellKit;

/** Native settings slot for the single Codex account owner. */
public final class ProviderSettingsPane extends FrameLayout implements SettingsCatPane {
    public ProviderSettingsPane(Context ctx, NativeTheme t, SettingsHost host) {
        super(ctx); applyTheme(t);
    }
    @Override public String catId() { return "provider"; }
    @Override public View asView() { return this; }
    @Override public void applyTheme(NativeTheme t) {
        removeAllViews();
        Context ctx=getContext();
        ScrollView scroll=new ScrollView(ctx);
        PageShellKit.PageWrap wrap=new PageShellKit.PageWrap(ctx,t,SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        scroll.addView(wrap,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT));
        addView(scroll,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        wrap.content().addView(new PageShellKit.SectionHeader(ctx,t,"ic_plug",0,"Codex CLI","ChatGPT · 官方客户端授权"));
        wrap.content().addView(PageShellKit.StyledButton.makeButton(ctx,t,"账号与运行诊断","primary",false,()->NativeHostBridge.openCodex(ctx)));
    }
}
