package ai.codexia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ai.codexia.NativeHostBridge;
import ai.codexia.ui.net.NativeActionClient;
import ai.codexia.ui.net.SettingsCoreClient;
import ai.codexia.ui.model.ComposerModels.ModelsCatalog;
import ai.codexia.ui.model.ComposerModels.ModelItem;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinPageMetrics;
import ai.codexia.ui.theme.ThemeDialogHelper;
import ai.codexia.ui.theme.ThemeIcons;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The original account and model controls, fed exclusively by the active Codex process. */
public final class ProviderSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP=ViewGroup.LayoutParams.MATCH_PARENT,WC=ViewGroup.LayoutParams.WRAP_CONTENT;
    private final SettingsHost host;
    private final ScrollView scrollView;
    private final PageShellKit.PageWrap pageWrap;
    private final PageShellKit.SectionHeader sectionHeader;
    private final PageShellKit.CardList providerHeadCard,modelCard;
    private final FormControlsKit.SettingRow providerRow,interfaceRow,modelRow,effortRow;
    private final PickerButton modelBtn;
    private final TextView account,manage;
    private final FormControlsKit.SegmentedBar effortBar;
    private final AutoCompactSliderView acSlider;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private NativeTheme theme;
    private PopupWindow activePopup;
    private ModelsCatalog modelsCatalog;
    private int generation;
    private boolean destroyed,shown;
    private record PickOpt(String value,String label) {}
    public ProviderSettingsPane(Context ctx,NativeTheme t, SettingsHost host){
        super(ctx); this.theme = t; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, t, SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        LinearLayout body = pageWrap.content();
        sectionHeader = new PageShellKit.SectionHeader(ctx, t, "ic_plug", 0, "", null); body.addView(sectionHeader);

        providerHeadCard=new PageShellKit.CardList(ctx,t);
        account=PageShellKit.StyledButton.makeButton(ctx,t,NativeTheme.t("账户"),"primary",true,()->NativeHostBridge.openCodex(ctx));
        providerRow=new FormControlsKit.SettingRow(ctx,t,"Codex CLI","ChatGPT",account);
        manage=PageShellKit.StyledButton.makeButton(ctx,t,NativeTheme.t("管理"),"primary",true,
            ()->ai.codexia.ProviderKeyCard.show(ctx,theme,()->{if(!destroyed&&shown)refresh();}));
        interfaceRow=new FormControlsKit.SettingRow(ctx,t,NativeTheme.t("模型提供商"),"OpenAI · ChatGPT",manage);
        providerHeadCard.addRow(interfaceRow);providerHeadCard.addRow(providerRow);
        body.addView(providerHeadCard,ProviderLoginCard.mlp(MP,WC,0,0,0,t.dp(12)));
        modelCard = new PageShellKit.CardList(ctx, t);
        modelBtn = new PickerButton(ctx, t, v -> openModelPicker());
        modelRow = new FormControlsKit.SettingRow(ctx, t, "", "", modelBtn); modelRow.setClampDescription(true); modelCard.addRow(modelRow);
        effortBar=new FormControlsKit.SegmentedBar(ctx,t);
        effortBar.setOnSelect(lv->save(Map.of("effort",lv)));
        effortRow = new FormControlsKit.SettingRow(ctx, t, "", "", effortBar); effortRow.setClampDescription(true); modelCard.addRow(effortRow);
        acSlider=new AutoCompactSliderView(ctx,t);
        acSlider.setCallbacks(v->save(Map.of("autoCompactWindow",v==null?0:v)),host::toast);
        modelCard.addRow(acSlider); body.addView(modelCard,new LinearLayout.LayoutParams(MP,WC));
        applyTheme(t);onLanguageChanged();
    }
    public String catId(){return "provider";}
    public View asView(){return this;}
    public void applyTheme(NativeTheme next){
        theme=next;pageWrap.applyTheme(next);sectionHeader.applyTheme(next);
        providerHeadCard.applyTheme(next);modelCard.applyTheme(next);providerRow.applyTheme(next);interfaceRow.applyTheme(next);PageShellKit.StyledButton.styleButton(manage,next,"primary",true);
        modelBtn.applyTheme(next);modelRow.applyTheme(next);effortBar.applyTheme(next);effortRow.applyTheme(next);
        acSlider.applyTheme(next);PageShellKit.StyledButton.styleButton(account,next,"primary",true);
    }
    public void onLanguageChanged(){
        sectionHeader.setTitle(NativeTheme.t("接口与型号"));
        modelRow.setTitle(NativeTheme.t("默认型号"));modelRow.setDescription(NativeTheme.t("新会话使用，已有会话仍可独立选择。"));
        effortRow.setTitle(NativeTheme.t("思考强度"));effortRow.setDescription(NativeTheme.t("显示该型号支持的档位。"));
        acSlider.syncCopy();
    }
    public void onEnter(int visit,boolean login,boolean focus){
        shown=true;scrollView.scrollTo(0,0);refresh();if(login)ai.codexia.ProviderKeyCard.show(getContext(),theme,this::refresh);
    }
    public void onResume(int visit){shown=true;refresh();}
    public void onLeave(){shown=false;++generation;dismissPopup();}
    public void onPause(){dismissPopup();}
    public boolean onBackPressed(){if(activePopup==null)return false;dismissPopup();return true;}
    public void destroy(){destroyed=true;onLeave();io.shutdownNow();}
    private void save(Map<String,Object> patch){
        if(destroyed)return;
        io.execute(()->{
            var result=SettingsCoreClient.saveSettings(getContext(),patch);
            post(()->{
                if(!shown||destroyed)return;
                if(result.ok())host.onDataMutated("/api/settings");else host.toast(result.error());
                refresh();
            });
        });
    }
    private void refresh(){
        if(destroyed)return;
        int g=++generation;
        io.execute(()->{
            ModelsCatalog catalog=NativeActionClient.fetchModelsCatalog(getContext(),"","");
            var result=SettingsCoreClient.fetchSettings(getContext());
            post(()->{
                if(destroyed||!shown||g!=generation)return;
                modelsCatalog=catalog;
                boolean signedIn=catalog!=null&&!catalog.providers().isEmpty()&&catalog.providers().get(0).usable();
                boolean api=catalog!=null&&catalog.provider().startsWith("p_");
                interfaceRow.setDescription(catalog==null||catalog.providers().isEmpty()?"管理登录与 API 配置":catalog.providers().get(0).label());
                providerRow.setDescription(api?(signedIn?"Responses API · 本地配置已加载":"Responses API · 未就绪"):signedIn?"ChatGPT · 已登录":"ChatGPT · 官方客户端授权");
                account.setText(api?"诊断":signedIn?NativeTheme.t("管理账户"):NativeTheme.t("登录账户"));
                modelBtn.setEnabled(catalog!=null&&signedIn);
                modelBtn.setLabel(catalog==null||catalog.current().isEmpty()?NativeTheme.t("默认"):catalog.current());
                if(catalog==null)return;
                List<FormControlsKit.SegmentedBar.Option> opts=new ArrayList<>();
                opts.add(new FormControlsKit.SegmentedBar.Option("",NativeTheme.t("默认")));
                for(String lv:catalog.effortLevels())opts.add(new FormControlsKit.SegmentedBar.Option(lv,lv));
                effortBar.setOptions(opts);effortBar.setSelected(catalog.effort());
                if(result.ok()&&result.settings()!=null)acSlider.bind(catalog.contextWindow(),result.settings().autoCompactWindow(),catalog.compactLine(),false,true);
            });
        });
    }
    private void openModelPicker(){
        if(modelsCatalog==null)return;
        List<PickOpt> opts=new ArrayList<>();
        opts.add(new PickOpt("",modelsCatalog.provider().startsWith("p_")?NativeTheme.t("默认")+" · "+modelsCatalog.defaultModel():NativeTheme.t("（默认，由 Codex 决定）")));
        for(ModelItem m:modelsCatalog.models())opts.add(new PickOpt(m.id(),m.id()+(!m.name().isEmpty()&&!m.name().equals(m.id())?" · "+m.name():"")));
        showPicker(modelBtn,opts,modelsCatalog.current(),m->save(Map.of("model",m,"effort","")));
    }
    private void showPicker(View anchor, List<PickOpt> opts, String selected, Consumer<String> onPick) {
        if (anchor == null || !anchor.isAttachedToWindow() || opts.isEmpty()) return;
        dismissPopup(); Context c = anchor.getContext();
        LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(theme.dp(6), theme.dp(6), theme.dp(6), theme.dp(6));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(SkinPageMetrics.panelBgColor(theme.tokens, theme.dark));
        bg.setCornerRadius(theme.dpF(12f)); bg.setStroke(theme.borderPx(1f), theme.border);
        card.setBackground(bg);
        ScrollView sv = new ScrollView(c); sv.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(c); list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(MP, WC)); card.addView(sv, new LinearLayout.LayoutParams(MP, WC));
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int popW = Math.min(theme.dp(290), dm.widthPixels - theme.dp(16)), maxH = Math.min(theme.dp(360), dm.heightPixels - theme.dp(32));
        PopupWindow pop = new PopupWindow(card, popW, WC, true); ThemeDialogHelper.preparePopupWindow(pop, c, null, 0f);
        String sel = selected == null ? "" : selected;
        for (PickOpt opt : opts) {
            if (opt.value() == null) {
                boolean hdr = opts.size() > 1; TextView tv = ProviderLoginCard.makeTv(c, theme, hdr ? 11.5f : 13f, hdr, theme.fgMuted, false, opt.label());
                tv.setPadding(theme.dp(10), theme.dp(hdr ? 6 : 9), theme.dp(10), theme.dp(hdr ? 4 : 9)); list.addView(tv, new LinearLayout.LayoutParams(MP, WC)); continue;
            }
            boolean on = sel.equals(opt.value());
            LinearLayout row = ProviderLoginCard.hBox(c); row.setClickable(true); row.setFocusable(true); row.setStateListAnimator(null);
            row.setPadding(theme.dp(10), theme.dp(9), theme.dp(10), theme.dp(9));
            TextView lbl = ProviderLoginCard.makeTv(c, theme, 13.5f, on, on ? theme.accent : theme.fg, false, opt.label());
            lbl.setSingleLine(true); lbl.setEllipsize(TextUtils.TruncateAt.END); row.addView(lbl, new LinearLayout.LayoutParams(0, WC, 1f));
            if (on) { ImageView ck = new ImageView(c); ThemeIcons.applyTo(ck, "ic_check", theme.accent); row.addView(ck, ProviderLoginCard.mlp(theme.dp(15), theme.dp(15), theme.dp(8), 0, 0, 0)); }
            row.setOnClickListener(v -> { dismissPopup(); onPick.accept(opt.value()); }); list.addView(row, new LinearLayout.LayoutParams(MP, WC));
        }
        card.measure(MeasureSpec.makeMeasureSpec(popW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
        int h = Math.min(maxH, card.getMeasuredHeight()); pop.setHeight(h);
        int[] loc = new int[2]; anchor.getLocationInWindow(loc);
        int x = Math.max(theme.dp(8), Math.min(loc[0] + anchor.getWidth() - popW, dm.widthPixels - popW - theme.dp(8)));
        int y = loc[1] + anchor.getHeight() + theme.dp(2);
        if (y + h > dm.heightPixels - theme.dp(8)) y = Math.max(theme.dp(8), loc[1] - h - theme.dp(2));
        activePopup = pop; pop.setOnDismissListener(() -> { if (activePopup == pop) activePopup = null; });
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }
    private void dismissPopup() { PopupWindow p = activePopup; activePopup = null; if (p != null) try { if (p.isShowing()) p.dismiss(); } catch (IllegalArgumentException ignored) { /* 窗口已销毁 */ } }
    private static final class PickerButton extends LinearLayout {
        private final TextView labelTv; private final ImageView chevIv; private final GradientDrawable bg = new GradientDrawable();
        PickerButton(Context ctx, NativeTheme t, OnClickListener onClick) {
            super(ctx); setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); setBaselineAligned(false);
            setClickable(true); setFocusable(true); setStateListAnimator(null); setBackground(bg); setOnClickListener(onClick);
            labelTv = ProviderLoginCard.makeTv(ctx, t, 13f, false, t.fg, false, "—"); labelTv.setSingleLine(true); labelTv.setEllipsize(TextUtils.TruncateAt.END);
            addView(labelTv, new LayoutParams(WC, WC, 1f));
            chevIv = new ImageView(ctx); chevIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            addView(chevIv, ProviderLoginCard.mlp(t.dp(14), t.dp(14), t.dp(6), 0, 0, 0)); applyTheme(t);
        }
        void setLabel(String s) { labelTv.setText(s == null || s.isEmpty() ? "—" : s); }
        @Override public void setEnabled(boolean en) { super.setEnabled(en); setAlpha(en ? 1f : 0.45f); }
        void applyTheme(NativeTheme t) {
            setPadding(t.dp(10), t.dp(7), t.dp(8), t.dp(7));
            bg.setColor(SkinPageMetrics.inputBgColor(t.tokens, t.dark)); bg.setCornerRadius(t.dpF(8f));
            bg.setStroke(t.borderPx(1f), t.border);
            ProviderLoginCard.styleTv(labelTv, t, 13f, false, t.fg, false); ThemeIcons.applyTo(chevIv, "ic_chev_down", t.tokens.fg3Decor);
        }
    }
}
