package ai.codexia.ui.settings;

import android.content.Context;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import ai.codexia.NativeHostBridge;
import ai.codexia.ui.model.SettingsDeviceModels;
import ai.codexia.ui.net.SettingsCoreClient;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Only the actual Android service, queue limit and read-only runtime information are presented. */
public final class RunSettingsPane extends FrameLayout implements SettingsCatPane {
    private static final Map<String, String> BG_GUIDE_KEYS = Map.of(
        "nubia", "红魔 / 努比亚：应用信息 → 应用的电池用量 → 电池优化 → <b>后台运行：允许</b>",
        "zte", "中兴：应用信息 → 应用的电池用量 → 电池优化 → <b>后台运行：允许</b>，<b>自启动：允许</b>",
        "xiaomi", "小米 / 红米：应用信息 → <b>省电策略：无限制</b>，<b>自启动</b>打开（常见路径，可能因系统版本不同）",
        "oppo", "OPPO / 一加 / 真我：应用信息 → 耗电管理 → <b>允许后台行为</b>、<b>允许自启动</b>（常见路径）",
        "vivo", "vivo / iQOO：设置 → 电池 → 后台耗电管理 → Pocket CLI <b>允许后台高耗电</b>；i管家里允许<b>自启动</b>（常见路径）",
        "huawei", "华为 / 荣耀：设置 → 应用启动管理 → Pocket CLI 关闭「自动管理」，手动允许<b>自启动</b>和<b>后台活动</b>（常见路径）");


    private final Context app;
    private final SettingsHost host;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final PageShellKit.PageWrap wrap;
    private final PageShellKit.CardList background,queue,runtime;
    private final FormControlsKit.SettingRow service,battery,parallel,execution,memory;
    private final FormControlsKit.ToggleSwitch toggle;
    private final FormControlsKit.SegmentedBar limit;
    private final TextView system,read,guide,ack;
    private final ScrollView scroll;
    private NativeTheme theme;
    private int visit,revision,confirmed=1;
    private boolean destroyed,visible;
    private final Runnable serviceChanged=this::syncService;
    public RunSettingsPane(Context c,NativeTheme t,SettingsHost host){
        super(c);this.host=host;theme=t;app=c.getApplicationContext();
        scroll=new ScrollView(c);scroll.setOverScrollMode(OVER_SCROLL_NEVER);wrap=new PageShellKit.PageWrap(c,t);
        scroll.addView(wrap,new ScrollView.LayoutParams(-1,-2));addView(scroll,new LayoutParams(-1,-1));
        background=card();queue=card();runtime=card();
        toggle=new FormControlsKit.ToggleSwitch(c,t);
        toggle.setOnCheckedChange(on->{
            if(!visible||destroyed)return;
            NativeHostBridge.setBackground(getContext(),on);syncService();
        });
        service=row(background,toggle,true);
        system=button(this::openSystem);battery=row(background,system,true);
        guide=SettingsPage.text(background,t,"",13,false,t.warnColor,8,6);guide.setVisibility(GONE);
        ack=button(this::acknowledge);background.addView(ack);ack.setVisibility(GONE);
        limit=new FormControlsKit.SegmentedBar(c,t);limit.setOptions(new String[]{"1","2","3","4"},new String[]{"1","2","3","4"});
        limit.setOnSelect(value->save(Integer.parseInt(value)));parallel=row(queue,limit,false);
        execution=row(runtime,null,true);read=button(this::readMemory);memory=row(runtime,read,true);
        syncText();syncService();limit.setSelected("1");
    }
    private PageShellKit.CardList card(){
        PageShellKit.CardList card=new PageShellKit.CardList(getContext(),theme).asPreferences();
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=theme.dp(14);wrap.content().addView(card,lp);return card;
    }
    private FormControlsKit.SettingRow row(PageShellKit.CardList card,View control,boolean compact){
        var row=new FormControlsKit.SettingRow(getContext(),theme,"","",control).asPreference();
        row.setCompactControl(compact);card.addRow(row);return row;
    }
    private TextView button(Runnable task){return PageShellKit.StyledButton.makeButton(getContext(),theme,"","ghost",true,task);}
    private void syncText(){
        service.setTitle(NativeTheme.t("后台运行"));service.setDescription(NativeTheme.t("保留工作台和终端，系统休眠仍可能暂停任务。"));
        battery.setTitle(NativeTheme.t("电池与后台限制"));system.setText(NativeTheme.t("系统设置"));ack.setText(NativeTheme.t("清除提示"));
        parallel.setTitle(NativeTheme.t("并行会话上限"));parallel.setDescription(NativeTheme.t("同一会话依次执行。完全访问和疯狂模式独占运行。"));
        execution.setTitle(NativeTheme.t("执行方式"));execution.setDescription(NativeTheme.t("Codex 原生运行 · 开发工具使用加载器"));
        memory.setTitle(NativeTheme.t("系统内存"));read.setText(NativeTheme.t("查看"));
    }
    private void syncService(){
        if(destroyed)return;
        boolean starting=NativeHostBridge.backgroundStarting();
        toggle.setChecked(starting||NativeHostBridge.backgroundActive(),false);toggle.setEnabled(!starting);
        service.setDescription(NativeTheme.t(starting?"正在启动…":NativeHostBridge.backgroundDenied()?"后台服务启动失败":
            "保留工作台和终端，系统休眠仍可能暂停任务。"));
    }
    private void stopObserving(){visible=false;NativeHostBridge.observeBackground(serviceChanged,false);}
    private boolean current(int token){return !destroyed&&visible&&token==visit&&host.isCatVisible("run",token);}
    private void refresh(int token){
        if(destroyed)return;visible=true;visit=token;NativeHostBridge.observeBackground(serviceChanged,true);syncService();int rev=revision;
        read.setEnabled(true);system.setEnabled(true);ack.setEnabled(true);
        io.execute(()->{
            var bundle=SettingsCoreClient.fetchRunPaneBundle(app);
            post(()->{
                if(!current(token))return;
                var sr=bundle.settings();var er=bundle.execMode();var pr=bundle.privStatus();
                if(rev==revision&&sr.ok()&&sr.settings()!=null){confirmed=sr.settings().maxParallel();limit.setSelected(String.valueOf(confirmed));}
                if(er.ok()&&er.status()!=null){
                    var st=er.status();
                    execution.setDescription(NativeTheme.t(st.ldsoMismatch()?"加载器版本不匹配，请更新工具包。":"loader".equals(st.active())?"Codex 原生运行 · 开发工具使用加载器":"Codex 与开发工具直接运行"));
                }
                if(pr.ok()&&pr.status()!=null){
                    var f=pr.status().frozen();boolean show=f!=null&&f.isFrozen();
                    guide.setVisibility(show?VISIBLE:GONE);ack.setVisibility(show?VISIBLE:GONE);
                    if(show)guide.setText(FormControlsKit.RichInlineText.parse(theme,NativeTheme.f("上次后台调度延迟约 {0} 秒。",f.durationSec())+vendorGuideMarkup(resolveVendorKey(f))));
                }
            });
        });
    }
    private void save(int value){
        if(destroyed||value<1||value>4)return;
        int rev=++revision;
        io.execute(()->{
            var r=SettingsCoreClient.saveSettings(app,Map.of("maxParallel",value));
            post(()->{
                if(destroyed)return;
                if(r.ok()&&r.settings()!=null){confirmed=r.settings().maxParallel();host.onDataMutated("/api/settings");}
                else if(rev==revision&&current(visit))host.toast(NativeTheme.t("保存失败"));
                if(rev==revision)limit.setSelected(String.valueOf(confirmed));
            });
        });
    }
    private void openSystem(){
        int token=visit;system.setEnabled(false);
        io.execute(()->{var r=SettingsCoreClient.openAppSettings(app);post(()->{
            if(!current(token))return;system.setEnabled(true);if(!r.ok())host.toast(NativeTheme.t("无法打开系统设置"));
        });});
    }
    private void acknowledge(){
        int token=visit;ack.setEnabled(false);
        io.execute(()->{var r=SettingsCoreClient.ackFreeze(app);post(()->{
            if(!current(token))return;ack.setEnabled(true);
            if(r.ok()){guide.setVisibility(GONE);ack.setVisibility(GONE);}else host.toast(r.error());
        });});
    }
    private void readMemory(){
        int token=visit;read.setEnabled(false);
        io.execute(()->{var r=SettingsCoreClient.fetchMemStatus(app);post(()->{
            if(!current(token))return;read.setEnabled(true);
            if(!r.ok()||r.status()==null){host.toast(NativeTheme.t("无法获取内存信息"));return;}
            memory.setDescription(NativeTheme.f("可用 {0} / 共 {1}",SettingsDeviceModels.formatGb(r.status().availableBytes()),SettingsDeviceModels.formatGb(r.status().totalBytes())));
            read.setText(NativeTheme.t("刷新"));
        });});
    }
    public String catId(){return "run";}
    public View asView(){return this;}
    public void onEnter(int v,boolean trigger,boolean focus){scroll.scrollTo(0,0);refresh(v);}
    public void onPause(){stopObserving();}
    public void onLeave(){stopObserving();}
    public void onResume(int token){refresh(token);}
    public void onLanguageChanged(){syncText();syncService();}
    public boolean onBackPressed(){return false;}
    public void destroy(){stopObserving();destroyed=true;io.shutdownNow();}
    public void applyTheme(NativeTheme t){
        theme=t;wrap.applyTheme(t);toggle.applyTheme(t);limit.applyTheme(t);guide.setTextColor(t.warnColor);
        for(var c:new PageShellKit.CardList[]{background,queue,runtime})c.applyTheme(t);
        for(var r:new FormControlsKit.SettingRow[]{service,battery,parallel,execution,memory})r.applyTheme(t);
        for(var b:new TextView[]{read,ack,system})PageShellKit.StyledButton.styleButton(b,t,"ghost",true);
    }
    private static String resolveVendorKey(SettingsDeviceModels.BgFreezeGuide fz) {
        if (fz != null && fz.vendorKey() != null && !"default".equals(fz.vendorKey())) return fz.vendorKey();
        String k = SettingsDeviceModels.detectVendorKey(Build.MANUFACTURER); return !"default".equals(k) ? k : SettingsDeviceModels.detectVendorKey(Build.BRAND);
    }
    private static String vendorGuideMarkup(String vk) {
        String k = BG_GUIDE_KEYS.get(vk); if (k != null) return NativeTheme.t(k);
        String lang = NativeHostBridge.lang();
        if (("samsung".equals(vk) || "meizu".equals(vk)) && lang != null && lang.startsWith("zh")) return SettingsDeviceModels.bgFreezeGuideText(vk);
        return NativeTheme.t("在系统设置里给 Pocket CLI 允许后台运行、关闭电池优化、允许自启动（各家叫法不同）。");
    }
}
