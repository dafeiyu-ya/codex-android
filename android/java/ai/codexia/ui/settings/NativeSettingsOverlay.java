package ai.codexia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ai.codexia.ui.net.SettingsOpsClient;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinPageMetrics;
import ai.codexia.ui.theme.SkinRules;
import ai.codexia.ui.theme.ThemeIcons;
import ai.codexia.ui.widgets.PageShellKit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 全屏原生设置：紧凑屏逐级导航，宽屏固定分类栏，设置详情使用同一内容栈。
 * 单调 visitToken 取消过时异步响应；可插拔 PaneFactory 注册表支持各分类懒加载。
 */
public final class NativeSettingsOverlay extends FrameLayout {
    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT, WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    @FunctionalInterface
    public interface PaneFactory { SettingsCatPane create(Context ctx, NativeTheme theme, SettingsHost host); }

    private record CatSpec(String id, String labelKey, String icon) {}
    private static final List<CatSpec> CATS = List.of(
        new CatSpec("general", "通用", "ic_set_general"), new CatSpec("provider", "接口与型号", "ic_star"), new CatSpec("codex", "Codex 行为", "ic_spark"),
        new CatSpec("run", "后台与并行", "ic_set_run"), new CatSpec("storage", "存储", "ic_storage"), new CatSpec("device", "设备与权限", "ic_device"),
        new CatSpec("update", "更新", "ic_refresh"), new CatSpec("usage", "用量与耗电", "ic_gauge"), new CatSpec("trouble", "排障", "ic_wrench")
    );

    private static final class NavRow {
        final CatSpec spec; final LinearLayout root; final View divider; final ImageView icon, chev; final TextView label, badge; TextView description;
        final GradientDrawable rowBg = new GradientDrawable(), badgeBg = new GradientDrawable();
        String badgeText = ""; boolean badgeHighlight;
        NavRow(CatSpec s, LinearLayout r, View dv, ImageView ic, TextView lb, TextView bg, ImageView ch) {
            spec = s; root = r; divider = dv; icon = ic; label = lb; badge = bg; chev = ch;
        }
    }

    private final Context appCtx;
    private final SettingsHost outerHost, paneHost;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService probeIo = Executors.newSingleThreadExecutor(r -> { Thread th = new Thread(r, "hachimia-set-probe"); th.setDaemon(true); return th; });
    private final AtomicInteger visitToken = new AtomicInteger(0), discoverGen = new AtomicInteger(0);
    private final Map<String, PaneFactory> factories = new LinkedHashMap<>();
    private final Map<String, SettingsCatPane> panes = new LinkedHashMap<>();
    private final Map<String, NavRow> navRows = new LinkedHashMap<>();
    private final LinearLayout sheet, headerBar, bodyRow, navList;
    private final ScrollView navScroll;
    private final FrameLayout paneHostView;
    private final View headerDivider, railDivider;
    private final ImageView backBtn;
    private final TextView notice;
    private final java.util.ArrayDeque<SettingsPage> pages=new java.util.ArrayDeque<>();
    private final Runnable clearNotice=()->hideNotice();
    private final java.util.List<LinearLayout> groups=new java.util.ArrayList<>();
    private final java.util.List<TextView> headings=new java.util.ArrayList<>();
    private static final String[] GROUP_NAMES={"偏好设置","工作环境","维护与支持"};
    private static final String[] DETAILS={"外观、字体与输入习惯","账户、API 接口与默认模型","权限模式与上下文压缩","后台常驻与并行任务","文件占用与清理","设备工具、Shizuku 与 Root","应用、引擎与开发工具包","模型用量与电量统计","运行状态与诊断"};
    private final TextView titleView;
    private NativeTheme theme;
    private PageShellKit.EmptyState placeholderView;
    private SettingsCatPane activePane;
    private String activeCat, lastWideCat = "general";
    private boolean opened, wideMode;
    private volatile boolean destroyed, paused;
    private int insetL, insetT, insetR, insetB;
    private final Runnable deferredLayoutSync = () -> { if (!destroyed && getWidth() > 0 && getHeight() > 0) syncResponsiveMode(getWidth(), getHeight(), true); };

    public NativeSettingsOverlay(Context ctx, NativeTheme theme, SettingsHost host) {
        super(ctx);
        Context app = ctx.getApplicationContext();
        this.appCtx = app != null ? app : ctx; this.theme = theme; this.outerHost = host; this.paneHost = new HostProxy();
        setVisibility(GONE); setClickable(true); setFocusable(true); setClipChildren(false); setClipToPadding(false);


        sheet = new LinearLayout(ctx); sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true); sheet.setFocusable(true); sheet.setClipChildren(false); sheet.setClipToPadding(false);
        headerBar = new LinearLayout(ctx); headerBar.setOrientation(LinearLayout.HORIZONTAL); headerBar.setGravity(Gravity.CENTER_VERTICAL);
        backBtn=makeIconBtn(ctx,"返回",this::onBackPressed);
        titleView=makeTv(ctx,theme,20f,true,theme.fg);titleView.setSingleLine();titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setAccessibilityHeading(true);
        headerBar.addView(backBtn,lp(theme.dp(48),theme.dp(48),0,0,theme.dp(6),0));
        headerBar.addView(titleView,new LinearLayout.LayoutParams(0,WC,1));
        sheet.addView(headerBar,new LinearLayout.LayoutParams(MP,WC));
        notice=makeTv(ctx,theme,13f,false,theme.fgSub);notice.setVisibility(GONE);
        notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);notice.setOnClickListener(v->hideNotice());
        notice.setPadding(theme.dp(18),theme.dp(10),theme.dp(18),theme.dp(10));
        sheet.addView(notice,new LinearLayout.LayoutParams(MP,WC));
        headerDivider = new View(ctx); sheet.addView(headerDivider, new LinearLayout.LayoutParams(MP, theme.borderPx(1f)));

        bodyRow = new LinearLayout(ctx); bodyRow.setOrientation(LinearLayout.HORIZONTAL);
        bodyRow.setClipChildren(false); bodyRow.setClipToPadding(false);
        navScroll = new ScrollView(ctx); navScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        navScroll.setClipChildren(false); navScroll.setClipToPadding(false);
        navList = new LinearLayout(ctx); navList.setOrientation(LinearLayout.VERTICAL);
        navList.setClipChildren(false); navList.setClipToPadding(false);
        buildNavRows(ctx);
        navScroll.addView(navList, new ViewGroup.LayoutParams(MP, WC));
        bodyRow.addView(navScroll, new LinearLayout.LayoutParams(theme.dp(SkinPageMetrics.SETTINGS_RAIL_W_DP), MP));
        railDivider = new View(ctx); bodyRow.addView(railDivider, new LinearLayout.LayoutParams(theme.borderPx(1f), MP));
        paneHostView = new FrameLayout(ctx); paneHostView.setClipChildren(false); paneHostView.setClipToPadding(false);
        bodyRow.addView(paneHostView, new LinearLayout.LayoutParams(0, MP, 1f));
        sheet.addView(bodyRow, new LinearLayout.LayoutParams(MP, 0, 1f));
        addView(sheet, new LayoutParams(MP, MP));

        registerPaneFactory("general", GeneralSettingsPane::new);
        registerPaneFactory("provider", ProviderSettingsPane::new);
        registerPaneFactory("codex", BehaviorSettingsPane::new);
        registerPaneFactory("run", RunSettingsPane::new);
        registerPaneFactory("storage", StorageSettingsPane::new);
        registerPaneFactory("device", DeviceSettingsPane::new);
        registerPaneFactory("update", UpdateSettingsPane::new);
        registerPaneFactory("usage", UsageSettingsPane::new);
        registerPaneFactory("trouble", TroubleSettingsPane::new);
        applyTheme(theme);
    }

    private void buildNavRows(Context ctx) {
        navScroll.setVerticalScrollBarEnabled(false);
        LinearLayout group=null;
        for(int i=0;i<CATS.size();i++){
            CatSpec spec=CATS.get(i);
            if(i%3==0){
                TextView head=makeTv(ctx,theme,12.5f,true,theme.fgMuted);
                head.setAccessibilityHeading(true);headings.add(head);
                navList.addView(head,new LinearLayout.LayoutParams(MP,WC));
                group=new LinearLayout(ctx);group.setOrientation(LinearLayout.VERTICAL);groups.add(group);
                navList.addView(group,new LinearLayout.LayoutParams(MP,WC));
            }
            LinearLayout row=new LinearLayout(ctx);row.setGravity(Gravity.CENTER_VERTICAL);row.setFocusable(true);
            ImageView icon=new ImageView(ctx);icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            row.addView(icon,lp(theme.dp(36),theme.dp(36),0,0,theme.dp(13),0));
            LinearLayout labels=new LinearLayout(ctx);labels.setOrientation(LinearLayout.VERTICAL);
            row.addView(labels,new LinearLayout.LayoutParams(0,WC,1));
            TextView name=makeTv(ctx,theme,15,true,theme.fg),desc=makeTv(ctx,theme,12,false,theme.fgMuted);
            desc.setPadding(0,theme.dp(3),0,0);labels.addView(name);labels.addView(desc);
            TextView badge=makeTv(ctx,theme,11,true,theme.tokens.onAccent);badge.setGravity(Gravity.CENTER);
            row.addView(badge,lp(WC,WC,theme.dp(5),0,0,0));
            ImageView arrow=new ImageView(ctx);row.addView(arrow,lp(theme.dp(16),theme.dp(16),theme.dp(6),0,0,0));
            View div=i%3==2?null:new View(ctx);NavRow item=new NavRow(spec,row,div,icon,name,badge,arrow);
            item.description=desc;badge.setBackground(item.badgeBg);row.setOnClickListener(v->{
                while(!pages.isEmpty()){
                    int before=pages.size();pages.peek().navigateBack();
                    // A draft can request its own discard page or block while saving.
                    if(pages.size()>=before)return;
                }
                selectCategory(spec.id(),false,false);
            });
            group.addView(row,new LinearLayout.LayoutParams(MP,WC));
            if(div!=null)group.addView(div,lp(MP,theme.borderPx(1),theme.dp(62),0,theme.dp(12),0));
            navRows.put(spec.id(),item);
        }
    }
    private void showNotice(String message){
        if(!opened||destroyed||message==null||message.isEmpty())return;
        if(Looper.myLooper()!=Looper.getMainLooper()){post(()->showNotice(message));return;}
        removeCallbacks(clearNotice);notice.setText(message);notice.setVisibility(VISIBLE);postDelayed(clearNotice,5000);
    }
    private void hideNotice(){removeCallbacks(clearNotice);notice.setVisibility(GONE);notice.setText("");}
    private void hideKeyboard(){
        View focus=findFocus();if(focus!=null)focus.clearFocus();
        android.view.inputmethod.InputMethodManager im=getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
        if(im!=null)im.hideSoftInputFromWindow(getWindowToken(),0);
    }
    private void pushPage(SettingsPage p){
        if(!opened||destroyed||activePane==null||pages.contains(p))return;
        hideKeyboard();hideNotice();
        View previous=pages.isEmpty()?activePane.asView():pages.peek().view;
        previous.setVisibility(GONE);pages.push(p);p.enter();
        paneHostView.addView(p.view,new FrameLayout.LayoutParams(MP,MP));
        if(android.animation.ValueAnimator.areAnimatorsEnabled()){
            p.view.setTranslationX(theme.dp(14));p.view.animate().translationX(0).setDuration(155).start();
        }
        syncHeaderTitle();syncModeVisibility();p.view.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
    }
    private void popPage(SettingsPage p){
        if(pages.peek()!=p)return;
        hideKeyboard();hideNotice();pages.pop();paneHostView.removeView(p.view);
        if(!pages.isEmpty())pages.peek().view.setVisibility(VISIBLE);
        else if(activePane!=null)activePane.asView().setVisibility(VISIBLE);
        p.leave();syncHeaderTitle();syncModeVisibility();
    }
    private void clearPages(){
        while(!pages.isEmpty())popPage(pages.peek());hideNotice();
    }
    public void showConfirmation(String title,String detail,String label,boolean danger,Runnable action){
        if(opened&&activePane!=null)SettingsPage.confirm(paneHost,getContext(),theme,title,detail,label,danger,action);
    }
    public void feedback(String message){showNotice(message);}
    public void chooseProvider(String id){
        if(opened&&activePane instanceof ProviderSettingsPane provider&&pages.isEmpty())provider.choose(id);
    }
    public void registerPaneFactory(String catId, PaneFactory factory) {
        if (catId == null || catId.isEmpty() || factory == null) return;
        factories.put(catId, factory);
        SettingsCatPane old = panes.remove(catId);
        if (old != null) { if (old == activePane) { old.onLeave(); paneHostView.removeAllViews(); activePane = null; } old.destroy(); }
    }
    public boolean isOpen() { return opened; }
    public boolean showingProviders(){return opened&&"provider".equals(activeCat);}

    public static String resolveInitialCategory(String cat, boolean wideMode, String lastWideCat) {
        return isKnownCat(cat) ? cat : (wideMode ? (lastWideCat != null && isKnownCat(lastWideCat) ? lastWideCat : "general") : null);
    }
    public static boolean shouldProbeUpdateBadge(String activeCat) { return !"update".equals(activeCat); }
    public static int invalidateUpdateProbe(String catId, AtomicInteger gen) { return gen == null ? 0 : ("update".equals(catId) ? gen.incrementAndGet() : gen.get()); }
    public static boolean canApplyUpdateProbe(int probeGen, AtomicInteger gen) { return gen != null && gen.get() == probeGen; }

    public void open(String cat, boolean triggerIssue, boolean focusProfile) {
        if (destroyed) return;
        if(opened&&!pages.isEmpty())return;
        boolean wasOpen = opened; opened = true; paused = false; setVisibility(VISIBLE);
        int w = resolveWidth(getWidth()), h = resolveHeight(getHeight());
        wideMode = computeWide(w);
        String target = resolveInitialCategory(cat, wideMode, lastWideCat);
        if (!wasOpen) {
            activeCat = null; activePane = null;
            if (target == null) navScroll.scrollTo(0, 0);
        }
        syncLayoutChrome(w, h); selectCategory(target, triggerIssue, focusProfile); if (shouldProbeUpdateBadge(activeCat)) probeUpdateBadge();
    }
    public void close() { if (opened) closeInternal(true); }
    private void closeInternal(boolean notifyHost) {
        if (!opened) return;
        clearPages();hideKeyboard();
        opened = false; visitToken.incrementAndGet(); discoverGen.incrementAndGet();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        activeCat = null; paneHostView.removeAllViews(); setVisibility(GONE);
        if (notifyHost && outerHost != null) outerHost.closeSettings();
    }
    public void onPause() {
        if (!opened || destroyed) return;
        paused = true; visitToken.incrementAndGet(); discoverGen.incrementAndGet(); if (activePane != null) activePane.onPause();
    }
    public void onResume() {
        if (!opened || destroyed || !paused) return;
        paused = false; int visit = visitToken.incrementAndGet();
        if (activePane != null && activeCat != null) activePane.onResume(visit);
    }
    public void onQuotaSignal() { if (!destroyed && opened && !paused && activePane != null) activePane.onQuotaSignal(); }
    public boolean onBackPressed() {
        if (!opened || destroyed) return false;
        if(!pages.isEmpty()){pages.peek().navigateBack();return true;}
        if (activePane != null && activePane.onBackPressed()) return true;
        if (!wideMode && activeCat != null) { selectCategory(null, false, false); return true; }
        close(); return true;
    }
    public void setInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == insetL && nt == insetT && nr == insetR && nb == insetB) return;
        insetL = nl; insetT = nt; insetR = nr; insetB = nb; syncResponsiveMode(getWidth(), getHeight(), false);
    }
    public void applyTheme(NativeTheme next) {
        if (next == null) return;
        theme = next; styleTv(titleView,next,20,true,next.fg);
        styleTv(notice,next,13,false,next.fg);notice.setBackgroundColor(next.accentSoft);
        ThemeIcons.applyTo(backBtn, "ic_chev_left", next.fgSub);
        headerDivider.setBackgroundColor(next.divider); railDivider.setBackgroundColor(next.divider);
        setDividerDim(headerDivider, false); setDividerDim(railDivider, true);
        if (placeholderView != null) placeholderView.applyTheme(next);
        for (SettingsCatPane p : panes.values()) p.applyTheme(next);
        syncResponsiveMode(getWidth(), getHeight(), false); syncNavRows();
    }
    public void onLanguageChanged() {
        backBtn.setContentDescription(NativeTheme.t("返回"));
        for (SettingsCatPane p : panes.values()) p.onLanguageChanged();
        syncHeaderTitle(); syncNavRows();
    }
    public void updateCategoryBadge(String catId, String badgeText, boolean highlight) {
        NavRow nr = navRows.get(catId);
        if (nr != null) { nr.badgeText = badgeText == null ? "" : badgeText.trim(); nr.badgeHighlight = highlight; syncNavRow(nr); }
    }
    public void destroy() {
        clearPages();destroyed = true; opened = false; visitToken.incrementAndGet(); discoverGen.incrementAndGet();
        removeCallbacks(deferredLayoutSync); mainHandler.removeCallbacksAndMessages(null); probeIo.shutdownNow();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        for (SettingsCatPane p : panes.values()) p.destroy();
        panes.clear(); paneHostView.removeAllViews();
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        if (isInLayout()) { removeCallbacks(deferredLayoutSync); post(deferredLayoutSync); }
        else syncResponsiveMode(w, h, true);
    }

    private void selectCategory(String catId, boolean triggerAction, boolean focusTarget) {
        if (destroyed) return;
        String nextCat = isKnownCat(catId) ? catId : (wideMode ? "general" : null);
        if (nextCat != null) lastWideCat = nextCat;
        invalidateUpdateProbe(nextCat, discoverGen);
        boolean sameCat = (nextCat == null && activeCat == null) || (nextCat != null && nextCat.equals(activeCat));
        if (sameCat && !triggerAction && !focusTarget && (nextCat == null || activePane != null || paneHostView.getChildCount() > 0)) {
            syncModeVisibility(); syncHeaderTitle(); syncNavRows(); return;
        }
        clearPages();
        int visit = visitToken.incrementAndGet();
        if (activePane != null) { activePane.onLeave(); activePane = null; }
        activeCat = nextCat; paneHostView.removeAllViews();
        if (activeCat != null) {
            SettingsCatPane pane = getOrCreatePane(activeCat);
            if (pane != null) {
                activePane = pane; View v = pane.asView();
                if (v.getParent() instanceof ViewGroup vg) vg.removeView(v);
                paneHostView.addView(v, new FrameLayout.LayoutParams(MP, MP));
                pane.onEnter(visit, triggerAction, focusTarget);
            } else {
                CatSpec sp = findSpec(activeCat);
                if (placeholderView == null) placeholderView = new PageShellKit.EmptyState(getContext(), theme, "", "", "");
                placeholderView.setContent(sp != null ? sp.icon() : "ic_settings", sp != null ? NativeTheme.t(sp.labelKey()) : activeCat, NativeTheme.t("暂不可用"));
                placeholderView.applyTheme(theme); paneHostView.addView(placeholderView, new FrameLayout.LayoutParams(MP, MP));
            }
        }
        syncModeVisibility(); syncHeaderTitle(); syncNavRows();
    }

    private SettingsCatPane getOrCreatePane(String catId) {
        SettingsCatPane cached = panes.get(catId);
        if (cached != null) return cached;
        PaneFactory fac = factories.get(catId);
        SettingsCatPane created = fac != null ? fac.create(getContext(), theme, paneHost) : null;
        if (created != null) { created.applyTheme(theme); panes.put(catId, created); }
        return created;
    }

    private void probeUpdateBadge() {
        if (destroyed || !opened || paused || !shouldProbeUpdateBadge(activeCat)) return;
        int myGen = discoverGen.incrementAndGet();
        try {
            probeIo.execute(() -> {
                SettingsOpsClient.UpdateStatusResult res = SettingsOpsClient.fetchUpdateStatus(appCtx);
                if (destroyed || paused || !canApplyUpdateProbe(myGen, discoverGen) || !res.ok() || res.status() == null) return;
                int n = res.status().availableCount();
                mainHandler.post(() -> { if (!destroyed && opened && !paused && canApplyUpdateProbe(myGen, discoverGen))
                    updateCategoryBadge("update", n > 0 ? String.valueOf(n) : "", n > 0); });
            });
        } catch (RejectedExecutionException ignored) { /* 销毁过程中忽略更新徽标探测 */ }
    }

    private void syncResponsiveMode(int totalW, int totalH, boolean fromLayout) {
        if (destroyed) return;
        if (fromLayout && isInLayout()) { removeCallbacks(deferredLayoutSync); post(deferredLayoutSync); return; }
        int w = resolveWidth(totalW), h = resolveHeight(totalH);
        boolean nextWide = computeWide(w), modeChanged = nextWide != wideMode;
        wideMode = nextWide;
        if (!fromLayout || modeChanged || wideMode) syncLayoutChrome(w, h);
        if (opened && wideMode && activeCat == null) selectCategory(lastWideCat != null ? lastWideCat : "general", false, false);
        else if (modeChanged) { syncNavRows(); syncHeaderTitle(); }
    }

    private void syncLayoutChrome(int totalW, int totalH) {
        setBackgroundColor(theme.bg);setPadding(insetL,insetT,insetR,insetB);
        sheet.setBackgroundColor(theme.bg);headerBar.setPadding(theme.dp(4),theme.dp(4),theme.dp(16),theme.dp(4));
        applyNavScrollLp(wideMode?theme.dp(242):MP);
        navScroll.setPadding(theme.dp(wideMode?10:16),0,theme.dp(wideMode?10:16),theme.dp(28));
        syncModeVisibility();syncHeaderTitle();syncNavRows();
    }
    private void syncModeVisibility(){
        navScroll.setVisibility(wideMode||activeCat==null?VISIBLE:GONE);
        railDivider.setVisibility(wideMode?VISIBLE:GONE);
        paneHostView.setVisibility(wideMode||activeCat!=null?VISIBLE:GONE);
    }
    private void syncHeaderTitle(){
        CatSpec sp=activeCat!=null?findSpec(activeCat):null;
        titleView.setText(!pages.isEmpty()?pages.peek().title:sp==null?NativeTheme.t("设置"):NativeTheme.t(sp.labelKey()));
    }
    private void syncNavRows(){
        for(int i=0;i<groups.size();i++){
            LinearLayout g=groups.get(i);g.setBackground(wideMode?null:SettingsPage.surface(theme,theme.surface,theme.divider));
            int pad=theme.dp(wideMode?0:4);g.setPadding(pad,pad,pad,pad);
            TextView h=headings.get(i);styleTv(h,theme,12.5f,true,theme.fgMuted);h.setText(NativeTheme.t(GROUP_NAMES[i]));
            h.setPadding(theme.dp(10),theme.dp(i==0?14:21),0,theme.dp(9));
        }
        for(NavRow row:navRows.values())syncNavRow(row);
    }
    private void syncNavRow(NavRow nr) {
        SkinRules r = theme.tokens.rules; boolean active = wideMode && nr.spec.id().equals(activeCat);
        int fg = wideMode ? r.navItemTextColor(theme.tokens, active) : theme.fg;
        nr.rowBg.setColor(active?theme.accentSoft:0);nr.rowBg.setCornerRadius(theme.dpF(12));
        nr.root.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(theme.accentSoft),nr.rowBg,null));
        int pad=theme.dp(wideMode?7:12);nr.root.setPadding(theme.dp(10),pad,theme.dp(12),pad);nr.root.setMinimumHeight(theme.dp(wideMode?51:70));nr.root.setSelected(active);
        ThemeIcons.applyTo(nr.icon,nr.spec.icon(),theme.accent);nr.icon.setBackground(SettingsPage.surface(theme,wideMode?0:theme.accentSoft,0));
        int iconPad=theme.dp(8);nr.icon.setPadding(iconPad,iconPad,iconPad,iconPad);
        nr.label.setText(NativeTheme.t(nr.spec.labelKey()));styleTv(nr.label,theme,wideMode?14f:15.5f,active||!wideMode,active?theme.accent:fg);
        nr.description.setVisibility(wideMode?GONE:VISIBLE);nr.description.setText(NativeTheme.t(DETAILS[CATS.indexOf(nr.spec)]));
        styleTv(nr.description,theme,12.5f,false,theme.fgMuted);
        if (nr.badgeText.isEmpty()) nr.badge.setVisibility(GONE);
        else {
            nr.badge.setVisibility(VISIBLE); nr.badge.setText(nr.badgeText);
            nr.badgeBg.setColor(nr.badgeHighlight ? theme.accent : theme.tokens.bg3);
            nr.badgeBg.setCornerRadius(theme.dpF(999f));
            nr.badge.setPadding(theme.dp(6), theme.dp(2), theme.dp(6), theme.dp(2));
            styleTv(nr.badge, theme, 11f, nr.badgeHighlight, nr.badgeHighlight ? theme.tokens.onAccent : theme.fgSub);
        }
        nr.chev.setVisibility(wideMode ? GONE : VISIBLE);
        if (!wideMode) ThemeIcons.applyTo(nr.chev, "ic_chev_right", theme.tokens.fg3Decor);
        if (nr.divider != null) { nr.divider.setVisibility(wideMode ? GONE : VISIBLE); nr.divider.setBackgroundColor(theme.divider); setDividerDim(nr.divider, false); }
    }

    private void setDividerDim(View d, boolean vertical) {
        ViewGroup.LayoutParams p = d.getLayoutParams();
        if (p != null) { if (vertical) p.width = theme.borderPx(1f); else p.height = theme.borderPx(1f); }
    }
    private void applyNavScrollLp(int w) {
        ViewGroup.LayoutParams cur = navScroll.getLayoutParams();
        if (cur == null || cur.width != w || cur.height != MP) navScroll.setLayoutParams(new LinearLayout.LayoutParams(w, MP));
    }
    private int resolveWidth(int wPx) {
        if (wPx > 0) return wPx;
        if (getWidth() > 0) return getWidth();
        for (ViewParent p = getParent(); p instanceof View pv; p = pv.getParent()) {
            if (pv.getWidth() > 0) return pv.getWidth();
        }
        return getResources().getDisplayMetrics().widthPixels;
    }
    private int resolveHeight(int hPx) {
        if (hPx > 0) return hPx;
        if (getHeight() > 0) return getHeight();
        for (ViewParent p = getParent(); p instanceof View pv; p = pv.getParent()) {
            if (pv.getHeight() > 0) return pv.getHeight();
        }
        return getResources().getDisplayMetrics().heightPixels;
    }
    private boolean computeWide(int wPx) {
        return resolveWidth(wPx) / Math.max(1f, theme.density) >= SkinPageMetrics.SETTINGS_BREAKPOINT_DP;
    }
    public static boolean isKnownCat(String id) { return id != null && findSpec(id) != null; }
    private static CatSpec findSpec(String id) { for (CatSpec s : CATS) if (s.id().equals(id)) return s; return null; }
    private ImageView makeIconBtn(Context ctx, String descKey, Runnable onClick) {
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(NativeTheme.t(descKey)); iv.setClickable(true); iv.setFocusable(true);
        iv.setStateListAnimator(null); int p = theme.dp(8); iv.setPadding(p, p, p, p); iv.setOnClickListener(v -> onClick.run()); return iv;
    }
    private static TextView makeTv(Context ctx, NativeTheme t, float sp, boolean bold, int col) { TextView tv = new TextView(ctx); tv.setIncludeFontPadding(false); styleTv(tv, t, sp, bold, col); return tv; }
    private static void styleTv(TextView tv, NativeTheme t, float sp, boolean bold, int col) { tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(sp)); tv.setTypeface(bold ? t.uiBoldTypeface : t.uiTypeface); tv.setTextColor(col); }
    private static LinearLayout.LayoutParams lp(int w, int h, int ms, int mt, int me, int mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMarginStart(ms); p.topMargin = mt; p.setMarginEnd(me); p.bottomMargin = mb; return p;
    }

    private final class HostProxy implements SettingsHost {
        @Override public void push(SettingsPage page){pushPage(page);}
        @Override public void pop(SettingsPage page){popPage(page);}
        @Override public void closeSettings() { NativeSettingsOverlay.this.close(); }
        @Override public void openPage(String page, String sub) { closeInternal(false); if (outerHost != null) outerHost.openPage(page, sub); }
        @Override public void openSession(String sid, String q) { closeInternal(false); if (outerHost != null) outerHost.openSession(sid, q); }
        @Override public void openTerminal(String cwd, String login) { closeInternal(false); if (outerHost != null) outerHost.openTerminal(cwd, login); }
        @Override public void openBrowser(String url) { closeInternal(false); if (outerHost != null) outerHost.openBrowser(url); }
        @Override public void openExternalUrl(String url) { if (outerHost != null) outerHost.openExternalUrl(url); }
        @Override public void editNavPins() { closeInternal(false); if (outerHost != null) outerHost.editNavPins(); }
        @Override public void onThemePreferenceChanged() { if (outerHost != null) outerHost.onThemePreferenceChanged(); }
        @Override public void onUiPrefChanged(String key, Object value) { if (outerHost != null) outerHost.onUiPrefChanged(key, value); }
        @Override public void onProfileChanged(String profileJson) { if (outerHost != null) outerHost.onProfileChanged(profileJson); }
        @Override public void onLanguageChanged(String lang) { if (outerHost != null) outerHost.onLanguageChanged(lang); }
        @Override public void onDataMutated(String apiPath) { if (outerHost != null) outerHost.onDataMutated(apiPath); }
        @Override public void pickFiles(String mime, boolean mult, Consumer<Uri[]> cb) { if (outerHost != null) outerHost.pickFiles(mime, mult, cb); }
        @Override public void requestPickDevkit() { if (outerHost != null) outerHost.requestPickDevkit(); }
        @Override public void requestUninstall(String item) { if (outerHost != null) outerHost.requestUninstall(item); }
        @Override public void saveAsBytes(byte[] data, String name, String mime) { if (outerHost != null) outerHost.saveAsBytes(data, name, mime); }
        @Override public void toast(String message) { showNotice(message); }
        @Override public void copyText(String label, String text) { if (outerHost != null) outerHost.copyText(label, text); }
        @Override public int currentVisitToken() { return visitToken.get(); }
        @Override public boolean isCatVisible(String catId, int visit) { return !destroyed && opened && !paused && catId != null && catId.equals(activeCat) && visit == visitToken.get(); }
        @Override public void updateCategoryBadge(String catId, String text, boolean hl) {
            invalidateUpdateProbe(catId, discoverGen); NativeSettingsOverlay.this.updateCategoryBadge(catId, text, hl);
            if (outerHost != null) outerHost.updateCategoryBadge(catId, text, hl);
        }
        @Override public void switchCategory(String catId) { selectCategory(catId, false, false); }
    }
}
