package ai.codexia.ui.settings;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ai.codexia.ui.net.NativeActionClient;
import ai.codexia.ui.net.SettingsCoreClient;
import ai.codexia.ui.model.ComposerModels.ModelsCatalog;
import ai.codexia.ui.model.ComposerModels.ModelItem;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinPageMetrics;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The original account and model controls, fed exclusively by the active Codex process. */
public final class ProviderSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final int MP=ViewGroup.LayoutParams.MATCH_PARENT,WC=ViewGroup.LayoutParams.WRAP_CONTENT;
    private final SettingsHost host;
    private final ScrollView scrollView;
    private final PageShellKit.PageWrap pageWrap;
    private final PageShellKit.SectionHeader sectionHeader;
    private final PageShellKit.CardList providerHeadCard,modelCard;
    private final FormControlsKit.SettingRow providerRow,modelRow,effortRow;
    private final TextView account,modelBtn;
    private final LinearLayout endpoints;
    private final ai.codexia.ProviderKeyCard profiles;
    private final FormControlsKit.SegmentedBar effortBar;
    private final AutoCompactSliderView acSlider;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private NativeTheme theme;
    private ModelsCatalog modelsCatalog;
    private int generation;
    private boolean destroyed,shown;
    public ProviderSettingsPane(Context ctx,NativeTheme t, SettingsHost host){
        super(ctx); this.theme = t; this.host = host;
        scrollView = new ScrollView(ctx); scrollView.setOverScrollMode(OVER_SCROLL_NEVER); scrollView.setClipToPadding(false);
        pageWrap = new PageShellKit.PageWrap(ctx, t, SkinPageMetrics.PAGE_MAX_W_NARROW_DP);
        scrollView.addView(pageWrap, new FrameLayout.LayoutParams(MP, WC)); addView(scrollView, new LayoutParams(MP, MP));
        LinearLayout body = pageWrap.content();
        sectionHeader = new PageShellKit.SectionHeader(ctx, t, "ic_plug", 0, "", null); body.addView(sectionHeader);

        endpoints=new LinearLayout(ctx);endpoints.setOrientation(LinearLayout.VERTICAL);body.addView(endpoints,new LinearLayout.LayoutParams(MP,WC));
        profiles=new ai.codexia.ProviderKeyCard(ctx,t,host,endpoints,this::refresh);
        providerHeadCard=new PageShellKit.CardList(ctx,t).asPreferences();
        account=PageShellKit.StyledButton.makeButton(ctx,t,NativeTheme.t("账户"),"ghost",true,()->ai.codexia.CodexAccount.open(host,theme));
        providerRow=new FormControlsKit.SettingRow(ctx,t,"Codex CLI","ChatGPT",account).asPreference();
        providerRow.setCompactControl(true);providerHeadCard.addRow(providerRow);
        body.addView(providerHeadCard,ProviderLoginCard.mlp(MP,WC,0,0,0,t.dp(12)));
        modelCard=new PageShellKit.CardList(ctx,t).asPreferences();
        modelBtn=PageShellKit.StyledButton.makeButton(ctx,t,"","subtle",true,this::openModelPicker);
        modelBtn.setMaxWidth(t.dp(160));
        modelRow = new FormControlsKit.SettingRow(ctx, t, "", "", modelBtn).asPreference(); modelRow.setCompactControl(true);modelRow.setClampDescription(true); modelCard.addRow(modelRow);
        effortBar=new FormControlsKit.SegmentedBar(ctx,t);
        effortBar.setOnSelect(lv->save(Map.of("effort",lv)));
        effortRow = new FormControlsKit.SettingRow(ctx, t, "", "", effortBar).asPreference(); effortRow.setClampDescription(true); modelCard.addRow(effortRow);
        acSlider=new AutoCompactSliderView(ctx,t);
        acSlider.setCallbacks(v->save(Map.of("autoCompactWindow",v==null?0:v)),host::toast);
        modelCard.addRow(acSlider); body.addView(modelCard,new LinearLayout.LayoutParams(MP,WC));
        applyTheme(t);onLanguageChanged();
    }
    public String catId(){return "provider";}
    public View asView(){return this;}
    public void applyTheme(NativeTheme next){
        theme=next;pageWrap.applyTheme(next);sectionHeader.applyTheme(next);
        providerHeadCard.applyTheme(next);modelCard.applyTheme(next);providerRow.applyTheme(next);
        PageShellKit.StyledButton.styleButton(modelBtn,next,"subtle",true);modelRow.applyTheme(next);effortRow.applyTheme(next);
        profiles.applyTheme(next);
        effortBar.applyTheme(next);
        acSlider.applyTheme(next);PageShellKit.StyledButton.styleButton(account,next,"ghost",true);
    }
    public void onLanguageChanged(){
        sectionHeader.setTitle(NativeTheme.t("模型提供商"));
        modelRow.setTitle(NativeTheme.t("默认型号"));modelRow.setDescription(NativeTheme.t("新会话使用，已有会话仍可独立选择。"));
        effortRow.setTitle(NativeTheme.t("思考强度"));effortRow.setDescription(NativeTheme.t("显示该型号支持的档位。"));
        acSlider.syncCopy();
    }
    public void onEnter(int visit,boolean login,boolean focus){
        shown=true;scrollView.scrollTo(0,0);refresh();profiles.load("");if(login)ai.codexia.CodexAccount.open(host,theme);
    }
    public void choose(String id){profiles.load(id);}
    public void onResume(int visit){shown=true;refresh();}
    public void onLeave(){shown=false;++generation;profiles.detach();}
    public void onPause(){}
    public boolean onBackPressed(){return false;}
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
                providerRow.setDescription(api?(signedIn?"Responses API · 本地配置已加载":"Responses API · 未就绪"):signedIn?"ChatGPT · 已登录":"ChatGPT · 官方客户端授权");
                account.setText(api?"诊断":signedIn?NativeTheme.t("管理账户"):NativeTheme.t("登录账户"));
                modelBtn.setEnabled(catalog!=null&&signedIn);
                modelBtn.setText(catalog==null||catalog.current().isEmpty()?NativeTheme.t("默认"):catalog.current());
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
        ModelsCatalog catalog=modelsCatalog;
        SettingsPage page=new SettingsPage(host,getContext(),theme,NativeTheme.t("默认型号"));
        page.hint("新会话使用，已有会话仍可独立选择。");
        page.link(NativeTheme.t("跟随默认"),catalog.defaultModel(),false,()->{page.close();save(Map.of("model","","effort",""));});
        for(ModelItem m:catalog.models())page.link(m.id(),m.name().equals(m.id())?"":m.name(),m.id().equals(catalog.current()),()->{
            page.close();save(Map.of("model",m.id(),"effort",""));
        });page.open();
    }
}
