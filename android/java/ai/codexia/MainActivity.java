package ai.codexia;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.CountDownLatch;

public class MainActivity extends Activity {
    private MainBridgeShareHelper bridgeShare;
    private Intent incoming;
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(!Intent.ACTION_SEND.equals(intent.getAction())&&!Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))return;
        if(bridgeShare!=null)bridgeShare.onNewIntent(intent);else incoming=intent;
    }
    private boolean guardShare(android.app.AlertDialog d,int... buttons){
        d.setOnShowListener(v->{
            for(int id:buttons){android.widget.Button b=d.getButton(id);if(b!=null)b.setFilterTouchesWhenObscured(true);}
        });
        try{d.show();return true;}catch(RuntimeException e){return false;}
    }
    private Env env;
    private ai.codexia.ui.shell.NativeWorkspaceShell p0Shell;
    private Bundle savedShellState;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private TextView log;
    private ScrollView logScroll;
    private ProgressBar bar;
    private TextView stat;
    /** 平时启动（工具包已装好）：只有居中的标识和一行小字，安装页的日志藏在 setupCol 里，出错 / 要下载 / 要选东西时才展开 */
    private View splash;
    private Mark splashMark;
    private TextView splashStat;
    private LinearLayout setupCol;
    /** 安装失败时露出来；点了从头再走 boot（每一步都会跳过已经完成的部分） */
    private android.widget.Button retry, stuck;
    /** 首装时「工具包从哪装」的选择面板（安装页上，平时藏着） */
    private LinearLayout chooser, chooserFoot;
    private ScrollView chooserScroll;
    @Override protected void onCreate(Bundle b) {
        Tr.init(this);
        // 安装页、对话框按界面里选的外观（浅 / 深 / 跟随系统）上色，别再"界面浅色、启动页深色"
        setTheme(uiDark() ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(b);
        savedShellState = b;
        if(b==null)incoming=getIntent();
        // 启动画面结束就直接拿掉，不做淡出：淡出那半秒它压在安装页上，深浅不一致时就是一块颜色不对的区域
        env = new Env(this);
        buildSetupUi(env.devkitReady());
        boot();
    }
    private static final int REQ_DEVKIT=10;
    private volatile CountDownLatch pickWait;
    private volatile Uri picked;
    private volatile Uri replaceFile;
    private volatile String operation="";
    private void boot() {
        WorkspaceGateway.connect(this, this::say, () -> {
            if (!isDestroyed() && !isFinishing()) showNative();
        }, reason -> {
            if (isDestroyed()) return;
            expandSetup(); say("✗ " + reason); retry.setVisibility(View.VISIBLE); stuck.setVisibility(View.VISIBLE);
        });
    }
    private void teardownNativeShell() {
        if(bridgeShare!=null){bridgeShare.destroy();bridgeShare=null;}
        if (p0Shell != null) { p0Shell.destroy(); p0Shell=null; }
    }
    @Override protected void onDestroy() {
        teardownNativeShell(); WorkspaceGateway.detach(this);
        ui.removeCallbacksAndMessages(null); super.onDestroy();
    }
    private boolean resumed;
    @Override protected void onResume() {
        super.onResume(); resumed=true; WorkspaceGateway.foreground(this,true); applyLandBars(); FrameRate.apply(this);
        if (p0Shell != null) p0Shell.onHostResume();
    }
    @Override protected void onStop() { resumed=false; WorkspaceGateway.foreground(this,false);if(p0Shell!=null) p0Shell.onHostStop(); super.onStop(); }
    boolean hasDirtyViewer(){return p0Shell==null||p0Shell.hasDirtyViewer();}
    void refreshDocuments(){if(p0Shell!=null)p0Shell.refreshDocuments();}
    void refreshAccount() {
        if (p0Shell == null || isDestroyed()) return;
        // Account changes must discard the previous drawer, page cache and live subscriptions.
        savedShellState=null;
        ui.post(() -> {
            if(p0Shell==null||isDestroyed()||isFinishing())return;
            boolean providers=p0Shell.showingProviders();showNative();
            if(providers&&p0Shell!=null)p0Shell.restoreProviderPage();
        });
    }
    void gatewayLost() {
        if(p0Shell==null)return;
        teardownNativeShell();buildSetupUi(false);say("✗ 网关连接断开，请重新启动");retry.setVisibility(View.VISIBLE);
    }
    void showCodex() { if(p0Shell!=null)p0Shell.showAccountPage(); }
    void chooseProvider(String id){if(p0Shell!=null)p0Shell.showProviderPage(id);}
    boolean settingsMessage(String msg){return p0Shell!=null&&p0Shell.settingsMessage(msg);}
    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (p0Shell != null) p0Shell.onSaveInstanceState(outState);
    }

    private void installFirstDevkit(Installer ins) throws Exception {
        org.json.JSONObject pin = DevkitCatalog.pin(this);
        if (pin == null || pin.optJSONObject("gz") == null) throw new java.io.IOException(Tr.t("APK 里的工具包清单坏了"));
        String file = pin.getJSONObject("gz").getString("file"), base = pin.getString("base");
        String gh = base + file;
        while (true) {
            String c = chooseDevkitSource(pin);
            if ("github".equals(c)) {
                // 模块化工具包（钉子里有 modules.json）：取清单、按钉子核 sha256，让用户勾模块，再按块装
                org.json.JSONObject pm = pin.optJSONObject("modules");
                if (pm != null) {
                    byte[] bytes=DevkitCatalog.download(this,ins,pin);
                    java.util.List<String> want = chooseModules(new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
                    keepInstallAlive();
                    ins.installModules(bytes, want, base, pin.getJSONObject("gz").getString("sha256"), false);
                    return;
                }
                File gz = ins.downloadDevkit(pin, gh, null);
                ins.installDevkit(gz.getPath());
                gz.delete();      // 解完就删，腾出 650 MB
                return;
            }
            Uri uri = pickDevkitBlocking();
            if (uri == null) { say(Tr.t("没选文件")); continue; }
            if (installLocal(ins, uri, false)) return;
        }
    }

    /** 在安装页上摆出来源选择，等用户点一个。返回 github / local */
    private String chooseDevkitSource(org.json.JSONObject pin) throws InterruptedException {
        final String[] pick = {null};
        CountDownLatch done = new CountDownLatch(1);
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        String last = sp.getString("devkitSrc", "");
        org.json.JSONObject gz = pin.optJSONObject("gz"), tar = pin.optJSONObject("tar");
        File part = new File(env.files, gz.optString("file") + ".part");
        ui.post(() -> {
            boolean dark = uiDark();
            int fg = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "fg"), dim = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "dim");
            int line = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "line"), accent = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "accent");
            chooser.removeAllViews();
            chooserFoot.removeAllViews();
            TextView q = new TextView(this);
            q.setTextColor(fg);
            q.setTextSize(14);
            q.setPadding(0, dp(4), 0, dp(8));
            String txt = Tr.f("开发工具整包约 {0} MB（解开后约 {1} GB）。在线安装可按需选择模块。",
                String.valueOf(gz.optLong("bytes") >> 20), String.format(java.util.Locale.ROOT, "%.1f", (tar != null ? tar.optLong("bytes") : 0) / 1073741824.0));
            if (part.length() > 0) txt += "\n" + Tr.f("已经下了 {0} MB，会接着续传。", String.valueOf(part.length() >> 20));
            q.setText(txt);
            chooser.addView(q);
            String[][] opts = {
                {"github", Tr.t("从 GitHub 下载"), Tr.t("下载基础工具包，按需选择其他模块及其依赖")},
                {"local", Tr.t("选择本地文件…"), Tr.t("已经下好的 devkit-ai.geminia.tar.gz（或 .tar）；装之前核对是不是发布版")},
            };
            for (String[] o : opts) {
                if (o == null) continue;
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(14), dp(10), dp(14), dp(10));
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(dp(10));
                bg.setStroke(dp(1), o[0].equals(last) ? accent : line);
                card.setBackground(bg);
                TextView t1 = new TextView(this);
                t1.setText(o[1] + (o[0].equals(last) ? "  · " + Tr.t("上次选的") : ""));
                t1.setTextColor(fg);
                t1.setTextSize(15);
                TextView t2 = new TextView(this);
                t2.setText(o[2]);
                t2.setTextColor(dim);
                t2.setTextSize(12);
                card.addView(t1);
                card.addView(t2);
                card.setClickable(true);
                card.setOnClickListener(v -> {
                    if (pick[0] != null) return;
                    pick[0] = o[0];
                    sp.edit().putString("devkitSrc", o[0]).apply();
                    showChooser(false);
                    done.countDown();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = dp(8);
                chooser.addView(card, lp);
            }
            showChooser(true);
        });
        awaitAlive(done);
        return pick[0];
    }

    /** 选项和日志区二选一占剩余高度；选完回到日志 */
    private void showChooser(boolean on) {
        if (on) expandSetup();
        chooser.setVisibility(on ? View.VISIBLE : View.GONE);
        chooserScroll.setVisibility(on ? View.VISIBLE : View.GONE);
        chooserFoot.setVisibility(on && chooserFoot.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        logScroll.setVisibility(on ? View.GONE : View.VISIBLE);
        if (on) chooserScroll.scrollTo(0, 0);
    }

    /** 首装默认勾上的模块：Claude 写代码最常用的两样。其余按需在扩展页加装 */
    static final java.util.Set<String> DEFAULT_MODULES = new java.util.HashSet<>(java.util.Arrays.asList("cli", "build"));

    /** 首装勾选表：基础必装（灰着），共享运行库按勾选自动带上；底下实时算合计下载 / 占用。返回勾上的模块 id */
    private java.util.List<String> chooseModules(org.json.JSONObject mj) throws Exception {
        final java.util.List<String> out = new java.util.ArrayList<>();
        final java.util.Set<String> on = new java.util.LinkedHashSet<>(DEFAULT_MODULES);
        if(env.devkitReady()) {
            on.clear();
            org.json.JSONArray known=mj.getJSONArray("modules");
            for(int i=0;i<known.length();i++) {
                org.json.JSONObject mod=known.getJSONObject(i);
                if(!"shared".equals(mod.optString("kind"))&&new File(env.usr,mod.getString("dir")+"/.ok").isFile())on.add(mod.getString("id"));
            }
        }
        CountDownLatch done = new CountDownLatch(1);
        org.json.JSONArray all = mj.getJSONArray("modules");
        ui.post(() -> {
            boolean dark = uiDark();
            int fg = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "fg"), dim = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "dim");
            int line = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "line"), accent = ai.codexia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "accent");
            chooser.removeAllViews();
            chooserFoot.removeAllViews();
            TextView q = new TextView(this);
            q.setTextColor(fg); q.setTextSize(14); q.setPadding(0, dp(4), 0, dp(8));
            q.setText(Tr.t("基础模块必装，共享运行库随勾选的模块自动安装。以后可在「扩展」中加装或卸载。"));
            chooser.addView(q);
            TextView sum = new TextView(this);
            Runnable recalc = () -> {
                long dl = 0, inst = 0;
                java.util.List<String> shared=new java.util.ArrayList<>();
                try {
                    for (org.json.JSONObject b : Installer.moduleOrder(mj, on)) {
                        dl+=b.getJSONObject("gz").getLong("bytes");inst+=b.optLong("installed");
                        if("shared".equals(b.optString("kind")))shared.add(b.optString("id").replaceFirst("^lib-",""));
                    }
                } catch (Exception bad) {sum.setText("模块依赖清单无效");return;}
                sum.setText(Tr.f("合计下载约 {0} MB，装好后约 {1} GB", String.valueOf(dl >> 20), String.format(java.util.Locale.ROOT, "%.1f", inst / 1073741824.0))+(shared.isEmpty()?"":"\n共享运行库："+String.join("、",shared)));
            };
            for (int i = 0; i < all.length(); i++) {
                org.json.JSONObject m = all.optJSONObject(i);
                if (m == null || "shared".equals(m.optString("kind"))) continue;
                String id = m.optString("id");
                boolean req = m.optBoolean("required");
                android.widget.CheckBox cb = new android.widget.CheckBox(this);
                String desc=DevkitCatalog.displayDescription(m);
                cb.setText(Installer.moduleName(m) + (req ? "  · " + Tr.t("必装") : "") + "  · " + Tr.f("约 {0} MB", String.valueOf(m.optLong("installed") >> 20)) + "\n" + desc);
                cb.setTextColor(req ? dim : fg);
                cb.setTextSize(13);
                cb.setChecked(req || on.contains(id));
                cb.setEnabled(!req);
                cb.setPadding(dp(6), dp(6), 0, dp(6));
                cb.setOnCheckedChangeListener((v, c2) -> { if (c2) on.add(id); else on.remove(id); recalc.run(); });
                chooser.addView(cb, new LinearLayout.LayoutParams(-1, -2));
            }
            sum.setTextColor(dim); sum.setTextSize(12); sum.setPadding(0, dp(8), 0, dp(8));
            chooserFoot.addView(sum);
            recalc.run();
            TextView go = new TextView(this);
            go.setText(Tr.t("开始安装"));
            go.setTextColor(accent); go.setTextSize(15); go.setGravity(Gravity.CENTER);
            go.setPadding(dp(14), dp(10), dp(14), dp(10));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(10)); bg.setStroke(dp(1), accent);
            go.setBackground(bg);
            go.setOnClickListener(v -> {
                if (done.getCount() == 0) return;
                out.addAll(on);
                showChooser(false);
                done.countDown();
            });
            chooserFoot.addView(go, new LinearLayout.LayoutParams(-1, -2));
            showChooser(true);
        });
        awaitAlive(done);
        return out;
    }

    private static Intent devkitPickIntent() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
    }

    /** 首装：弹系统文件选择器并等它回来；没选返回 null */
    private Uri pickDevkitBlocking() throws InterruptedException {
        CountDownLatch l = new CountDownLatch(1);
        picked = null;
        pickWait = l;
        ui.post(() -> {
            try { startActivityForResult(devkitPickIntent(), REQ_DEVKIT); }
            catch (Exception e) { say("✗ " + e.getMessage()); l.countDown(); }
        });
        try { awaitAlive(l); } finally { pickWait = null; }
        return picked;
    }

    private InputStream openUri(Uri u) throws java.io.IOException {
        if ("file".equals(u.getScheme())) return new java.io.FileInputStream(u.getPath());
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new java.io.IOException(Tr.t("读不了这个文件"));
        return in;
    }

    private long sizeOf(Uri u) {
        if (u == null) return -1;
        if ("file".equals(u.getScheme())) return new File(u.getPath()).length();
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {}
        return -1;
    }
    private void awaitAlive(CountDownLatch l) throws InterruptedException {
        while (!l.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) if (isDestroyed()) throw new InterruptedException("界面已关闭");
    }
    // 下载 / 解包进度：已完成 / 总量 · 百分比 · 速度 · 剩余时间。几百 MB 走十分钟，光一根条看不出是不是卡住了
    private long lastD = -1, lastT;
    private double speed;                     // 字节/秒，指数平滑
    private void progress(long d, long t) {
        long now = System.currentTimeMillis();
        if (d < lastD || lastD < 0) { speed = 0; lastD = d; lastT = now; }      // 新的一段（换了阶段）
        else if (now - lastT >= 1000) {
            double v = (d - lastD) * 1000.0 / (now - lastT);
            speed = speed == 0 ? v : speed * 0.7 + v * 0.3;
            lastD = d; lastT = now;
        }
        String txt;
        if (t <= 0) txt = mb(d);
        else {
            txt = mb(d) + " / " + mb(t) + " · " + (d * 100 / t) + "%";
            if (speed > 0 && d < t) {
                long eta = (long) ((t - d) / speed);
                txt += " · " + mb((long) speed) + "/s · " + (eta >= 60 ? Tr.f("剩约 {0} 分", eta / 60) : Tr.f("剩约 {0} 秒", eta));
            }
        }
        final String line = txt;
        ui.post(() -> {
            expandSetup();
            if (bar != null) {
                if (t <= 0) bar.setIndeterminate(true);
                else { bar.setIndeterminate(false); bar.setProgress((int) (d * 100 / t)); }
            }
            if (stat != null) stat.setText(line);
        });
    }
    private static String mb(long b) { return String.format(java.util.Locale.ROOT, b >= 100 << 20 ? "%.0f MB" : "%.1f MB", b / 1048576.0); }
    private boolean installService;
    private void keepInstallAlive(){
        if(GatewayService.active||installService)return;
        try { startForegroundService(new Intent(this,GatewayService.class));installService=true; }
        catch(RuntimeException denied){say("系统未允许后台安装，请保持应用在前台");}
    }
    private boolean installLocal(Installer ins, Uri uri, boolean replacing) throws Exception {
        if(!"content".equals(uri.getScheme())||getPackageName().concat(".share").equals(uri.getAuthority()))
            throw new java.io.IOException("请选择文件管理器中的开发工具包");
        long size=sizeOf(uri);
        Installer.Source src=()->openUri(uri);
        String[] scan=ins.scanLocal(src,size);
        org.json.JSONObject pin=DevkitCatalog.pin(this);
        String sha=pin.getJSONObject("gz").getString("sha256"),tar=pin.getJSONObject("tar").getString("sha256");
        boolean gzip="gz".equals(scan[1]);
        if(gzip&&DevkitCatalog.BASE_SHA.equals(scan[0])) {
            byte[] bytes=DevkitCatalog.localIndex(this,pin);
            keepInstallAlive();
            ins.installLocalBase(bytes,pin.getString("base"),sha,src);
            return true;
        }
        if(!(gzip?sha:tar).equals(scan[0]))throw new java.io.IOException("文件校验不匹配，请选 "+pin.getString("tag")+" 的整包 tar.gz / tar 或基础包 tar.gz");
        say(Tr.f("✓ 是已发布的 {0}",pin.getString("tag")));
        keepInstallAlive();
        ins.installDevkit(src.open(),size,gzip,pin.getString("base"),sha,tar);
        return true;
    }
    void prepareDevkit() throws Exception {
        Installer ins=new Installer(env,new Installer.Progress(){
            public void step(String m){say(m);}
            public void bytes(long d,long t){progress(d,t);}
        });
        try {
            ins.prepare(this);
            if("remove".equals(operation)){
                operation="";
                ins.uninstallDevkit();ins.dropTrash();
            }
            if(replaceFile!=null){
                Uri source=replaceFile;replaceFile=null;
                installLocal(ins,source,true);
            } else if("modules".equals(operation)) {
                operation="";
                org.json.JSONObject pin=DevkitCatalog.pin(this);
                byte[] bytes=DevkitCatalog.download(this,ins,pin);
                java.util.List<String> selected=chooseModules(new org.json.JSONObject(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)));
                keepInstallAlive();
                ins.installModules(bytes,selected,pin.getString("base"),pin.getJSONObject("gz").getString("sha256"),false);
            } else if(!env.devkitReady()||!env.ldsoMatches()){
                if(env.devkitReady()&&!env.ldsoMatches())say(Tr.t("开发工具包与当前应用加载器不匹配，需要重新安装"));
                installFirstDevkit(ins);
            }
            if(!env.devkitReady()||!env.ldsoMatches())throw new java.io.IOException("工具包尚未就绪，请重新安装");
            ins.ensureGateway();
            String key=Long.toString(env.devkitInfo().optLong("at"));
            SharedPreferences sp=getSharedPreferences("devkit",MODE_PRIVATE);
            if(!key.equals(sp.getString("at",""))){
                Ledger.add(env,"install",true,"开发工具包首次配置已完成",null);
                sp.edit().putString("at",key).apply();
            }
            say(Tr.t("✓ 开发工具包就绪"));
            if(isDestroyed())throw new InterruptedException("界面已关闭");
        }finally {
            if(installService){stopService(new Intent(this,GatewayService.class));installService=false;}
        }
    }
    void requestPickDevkitFromUi(){
        try { startActivityForResult(devkitPickIntent(),REQ_DEVKIT); }
        catch(RuntimeException e){toast("无法打开文件选择器");}
    }
    void requestUninstallFromUi(String item){
        if("devkit".equals(item))manageTools("remove",null);
    }
    void manageTools(String op,Uri file){
        String title="remove".equals(op)?"卸载开发工具包":"安装开发工具包";
        String detail="remove".equals(op)?"将删除工具包、模块、组件和工具目录中自装的包，返回安装页。":"将进入工具包安装页。请在扩展页单独增减模块；重新安装会替换现有工具目录。";
        if(p0Shell==null)return;
        p0Shell.confirmTools(title,detail+"项目、会话和账号不删除。当前终端会关闭。",true,()->
            WorkspaceGateway.maintenance(this,()->{
                operation=op;replaceFile=file;teardownNativeShell();buildSetupUi(false);boot();
            },this::toast));
    }
    private void toast(String m){ui.post(()->{if(!settingsMessage(m))android.widget.Toast.makeText(this,m,android.widget.Toast.LENGTH_LONG).show();});}

    private boolean uiDark() { return ai.codexia.ui.theme.UiPaletteCompat.night(this); }
    /** 安卓 13+：下一次启动的启动画面按界面里选的外观上色（选「跟随系统」就交还系统）。系统记住这个选择，进程没起来时也生效 */
    private void syncSplash() {
        if (Build.VERSION.SDK_INT < 33) return;
        String p = getSharedPreferences("ui", MODE_PRIVATE).getString("theme", "auto");
        int id = "auto".equals(p) ? 0 : getResources().getIdentifier("dark".equals(p) ? "LaunchDark" : "LaunchLight", "style", getPackageName());
        try { getSplashScreen().setSplashScreenTheme(id); } catch (Exception ignored) {}
    }
    /** 状态栏 / 导航栏跟着界面换色；浅色时图标改深色 */
    void applyBars(boolean dark) {
        android.view.Window w = getWindow();
        int bg = ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "bg");
        // 状态栏保持透明（见 edgeToEdge），只换图标深浅；安卓 11+ 导航栏也透明，页面底色透上来
        if (android.os.Build.VERSION.SDK_INT < 30) w.setNavigationBarColor(bg);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            int m = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                  | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c != null) c.setSystemBarsAppearance(dark ? 0 : m, m);
        } else {
            View d = w.getDecorView();
            int f = d.getSystemUiVisibility();
            int m = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            d.setSystemUiVisibility(dark ? f & ~m : f | m);
        }
    }
    /** 手机横屏（高不到 500dp、不在分屏里）藏掉状态栏：370 来高的屏，状态栏要占掉近一成；从顶上下拉可以临时唤出。
     *  其余情况照常显示。藏起来以后系统报的顶部占位变 0，--safe-t 跟着归零，顶栏自己顶上去 */
    private void applyLandBars() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        android.content.res.Configuration c = getResources().getConfiguration();
        boolean hide = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && c.screenHeightDp < 500 && !isInMultiWindowMode();
        android.view.WindowInsetsController ic = getWindow().getInsetsController();
        if (ic == null) return;
        if (hide) {
            ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ic.hide(android.view.WindowInsets.Type.statusBars());
        } else ic.show(android.view.WindowInsets.Type.statusBars());
    }
    @Override public void onMultiWindowModeChanged(boolean on, android.content.res.Configuration cfg) {
        super.onMultiWindowModeChanged(on, cfg);
        applyLandBars();
        FrameRate.apply(this);
        if (p0Shell != null) p0Shell.onHostConfigChanged();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        applyLandBars();
        FrameRate.apply(this);
        if (p0Shell != null) p0Shell.onHostConfigChanged();
    }

    static boolean isOwnAuthority(String authority, String host, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        if (matchesOwnHost(host, p)) return true;
        if (authority == null || authority.isEmpty()) return false;
        int at = authority.lastIndexOf('@');
        String stripped = at >= 0 ? authority.substring(at + 1) : authority;
        int colon = stripped.indexOf(':');
        if (colon >= 0) stripped = stripped.substring(0, colon);
        return matchesOwnHost(stripped, p);
    }

    private static boolean matchesOwnHost(String h, String pLower) {
        if (h == null || h.isEmpty()) return false;
        String s = h.toLowerCase(java.util.Locale.ROOT);
        return s.equals(pLower) || s.startsWith(pLower + ".");
    }

    void syncThemePrefs() {
        Runnable task = () -> {
            if (isFinishing() || isDestroyed()) return;
            syncSplash();
            boolean dark = uiDark();
            setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
            applyBars(dark);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else ui.post(task);
    }
    static int[] computeEdgeInsets(int sdkInt, int sysL, int sysT, int sysR, int sysB,
                                   int cutL, int cutT, int cutR, int cutB,
                                   int imeB, boolean hasWeb) {
        int padLeft = sysL, insetTop = sysT, padRight = sysR, padBot = sysB, insetBot = 0;
        if (sdkInt >= 30) {
            if (hasWeb) {
                if (imeB > 0) padBot = Math.max(imeB, sysB);
                else { padBot = 0; insetBot = sysB; }
            }
        } else if (sdkInt >= 28) {
            padLeft = Math.max(padLeft, cutL);
            insetTop = Math.max(insetTop, cutT);
            padRight = Math.max(padRight, cutR);
            padBot = Math.max(padBot, cutB);
        }
        return new int[] { padLeft, insetTop, padRight, padBot, insetBot };
    }

    private void edgeToEdge() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        View d = getWindow().getDecorView();
        int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        // 安卓 11+ 连导航栏底下也画（只是「画到底下」，导航栏照常显示）；导航栏底色透明，三键导航也不另加半透明遮罩
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            f |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        d.setSystemUiVisibility(d.getSystemUiVisibility() | f);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int sysL, sysT, sysR, sysB, cutL = 0, cutT = 0, cutR = 0, cutB = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = in.getInsets(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                sysL = sys.left; sysT = sys.top; sysR = sys.right; sysB = sys.bottom;
            } else {
                sysL = in.getSystemWindowInsetLeft();
                sysT = in.getSystemWindowInsetTop();
                sysR = in.getSystemWindowInsetRight();
                sysB = in.getSystemWindowInsetBottom();
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    android.view.DisplayCutout dc = in.getDisplayCutout();
                    if (dc != null) {
                        cutL = dc.getSafeInsetLeft();
                        cutT = dc.getSafeInsetTop();
                        cutR = dc.getSafeInsetRight();
                        cutB = dc.getSafeInsetBottom();
                    }
                }
            }
            int[] res = computeEdgeInsets(android.os.Build.VERSION.SDK_INT, sysL, sysT, sysR, sysB,
                cutL, cutT, cutR, cutB, 0, false);
            v.setPadding(res[0], res[1], res[2], res[3]);
            return in.consumeSystemWindowInsets();
        });
    }

    // ── 界面 ───────────────────────────────────────────────────────────
    private void buildSetupUi() { buildSetupUi(false); }
    /** quick = 平时启动：先只露出居中的标识，安装页整套控件照样建好、藏着，需要时 expandSetup() 换上来 */
    private void buildSetupUi(boolean quick) {
        boolean dark = uiDark();
        int accent = ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "accent");
        root = new FrameLayout(this);
        root.setBackgroundColor(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "bg"));
        LinearLayout col = new LinearLayout(this);
        setupCol = col;
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(40), dp(20), dp(20));
        // 标题行：标识（一直在扫，表示还在忙）+ hachimia
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, dp(12));
        head.addView(new Mark(this, ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"), Mark.dotColor(this, dark)), new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = new TextView(this);
        title.setText(AppConfig.APP_LABEL);
        title.setTextSize(24);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setPaddingRelative(dp(12), 0, 0, 0);
        title.setTextColor(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"));
        head.addView(title);
        col.addView(head);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "line")));
        col.addView(bar, new LinearLayout.LayoutParams(-1, dp(8)));
        stat = new TextView(this);
        stat.setTextColor(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"));
        stat.setTextSize(12.5f);
        stat.setPadding(0, dp(6), 0, dp(10));
        stat.setTypeface(android.graphics.Typeface.MONOSPACE);
        col.addView(stat);
        log = new TextView(this);
        log.setTextColor(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "dim"));   // 原始输出压暗一档，进度和结论靠上面那行
        log.setTextSize(11.5f);
        log.setLineSpacing(0, 1.15f);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        logScroll = new ScrollView(this);
        logScroll.addView(log);
        col.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        retry = new android.widget.Button(this);
        retry.setText(Tr.t("重试"));
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> { retry.setVisibility(View.GONE); stuck.setVisibility(View.GONE); say(Tr.t("— 重试 —")); boot(); });
        // 「我卡住了」：界面还没起来时（安装就失败了）也能把诊断包发出去
        stuck = new android.widget.Button(this);
        stuck.setVisibility(View.GONE);
        stuck.setText(Tr.t("复制安装错误"));
        stuck.setOnClickListener(v -> {
            String last="";
            for(String line:log.getText().toString().split("\n"))if(line.startsWith("✗"))last=line;
            if(!last.isEmpty()){
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("Pocket CLI",last));
                toast(Tr.t("已复制"));
            }
        });
        chooser = new LinearLayout(this);
        chooser.setOrientation(LinearLayout.VERTICAL);
        chooser.setVisibility(View.GONE);
        // 选项放 ScrollView 并占满剩余高度（权重 1，选的时候日志区收起）；「开始安装」钉在下面的 chooserFoot，不进滚动区。
        // 0.3.10 那版给 ScrollView 用 wrap_content：前面的日志区带权重时，竖排 LinearLayout 量它不扣已用高度，
        // 它就有整屏高、底边落在屏幕外，按钮看不见也划不到（手机竖屏，群友真机）
        chooserScroll = new ScrollView(this);
        chooserScroll.addView(chooser);
        chooserScroll.setVisibility(View.GONE);
        col.addView(chooserScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        chooserFoot = new LinearLayout(this);
        chooserFoot.setOrientation(LinearLayout.VERTICAL);
        chooserFoot.setPadding(0, dp(8), 0, 0);
        chooserFoot.setVisibility(View.GONE);
        col.addView(chooserFoot, new LinearLayout.LayoutParams(-1, -2));
        // 两个按钮竖排、各自占满一行：长译文（德俄语等）横排时会把「我卡住了」挤出屏幕
        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.VERTICAL);
        acts.addView(retry, new LinearLayout.LayoutParams(-1, -2));
        acts.addView(stuck, new LinearLayout.LayoutParams(-1, -2));
        col.addView(acts, new LinearLayout.LayoutParams(-1, -2));
        root.addView(col);
        splash = null; splashMark = null; splashStat = null;
        if (quick) {
            col.setVisibility(View.GONE);
            LinearLayout sp = new LinearLayout(this);
            sp.setOrientation(LinearLayout.VERTICAL);
            sp.setGravity(android.view.Gravity.CENTER);
            splashMark = new Mark(this, ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"), Mark.dotColor(this, dark));
            sp.addView(splashMark, new LinearLayout.LayoutParams(dp(88), dp(88)));
            splashStat = new TextView(this);
            splashStat.setTextColor(ai.codexia.ui.theme.UiPaletteCompat.pal(this, dark, "hint"));
            splashStat.setTextSize(12.5f);
            splashStat.setGravity(android.view.Gravity.CENTER);
            splashStat.setSingleLine(false);
            splashStat.setMaxLines(2);       // 下载地址 / 长路径给两行，超出再省略
            splashStat.setEllipsize(android.text.TextUtils.TruncateAt.END);
            splashStat.setPadding(dp(24), dp(22), dp(24), 0);
            splashStat.setOnClickListener(v -> expandSetup());   // 点一下直接看完整安装页和日志
            sp.addView(splashStat, new LinearLayout.LayoutParams(-1, -2));
            splash = sp;
            root.addView(sp, new FrameLayout.LayoutParams(-1, -1));
        }
        setContentView(root);
        applyBars(dark);
        // 每次重建 root 都要重新挂系统栏监听：以前只在 onCreate 挂，重试 / 换工具包重建后安全区就不跟着变了（11-04 报告 A4）
        edgeToEdge();
        root.requestApplyInsets();
    }

    /** 平时启动途中碰上要看细节的事（出错、要下载、要选来源）：收起居中标识，换回完整的安装页 */
    private void expandSetup() {
        if (splash == null || splash.getVisibility() != View.VISIBLE) return;
        splash.setVisibility(View.GONE);
        if (setupCol != null) setupCol.setVisibility(View.VISIBLE);
    }

    private void say(String m) {
        ui.post(() -> {
            if (splashStat != null) splashStat.setText(m);
            if (m.startsWith("✗")) expandSetup();
            if (log != null) {
                log.append(m + "\n");
                if (log.getLineCount() > 400) log.setText(log.getText().subSequence(log.getText().length() / 2, log.getText().length()));
            }
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }
    private void showNative() {
        if (isDestroyed()) return;
        teardownNativeShell();
        p0Shell = new ai.codexia.ui.shell.NativeWorkspaceShell(this);
        if (savedShellState != null) {
            p0Shell.onRestoreInstanceState(savedShellState);
            savedShellState = null;
        }
        setContentView(p0Shell);
        applyBars(uiDark());
        getWindow().setBackgroundDrawable(null);
        root = null; splash = null; splashMark = null; splashStat = null;
        bridgeShare=new MainBridgeShareHelper(this,ui,i->false,this::guardShare);
        NativeHostBridge.notifyGatewayReady();
        p0Shell.onHostResume();
        WorkspaceGateway.foreground(this,resumed);
        WorkspaceGateway.onShown(this);
        Intent share=incoming;incoming=null;
        if(share!=null)bridgeShare.onNewIntent(share);
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        if(req==SignedUpdates.SAVE_APK){
            SignedUpdates.saved(this,res==RESULT_OK&&data!=null?data.getData():null);return;
        }
        if (p0Shell != null && p0Shell.onActivityResult(req, res, data)) return;
        if (ai.codexia.ui.shell.NativeSaveAsHelper.onActivityResult(this, req, res, data)) return;
        if(req==REQ_DEVKIT){
            Uri u=res==RESULT_OK&&data!=null?data.getData():null;
            CountDownLatch l=pickWait;
            if(l!=null){picked=u;l.countDown();}else if(u!=null)manageTools("local",u);
            return;
        }
        super.onActivityResult(req,res,data);
    }
    /** 浏览器认作回环 / 0.0.0.0 的 IPv4 写法：127.0.0.1、127.1、2130706433、0x7f000001、0177.0.0.1……（按 inet_aton 的规矩解析） */
    static boolean loopbackV4(String h) {
        long ip = ipv4(h);
        return ip >= 0 && ((ip >>> 24) == 127 || ip == 0);
    }
    /** 兼容入口：统一委托给 ToolPanel.ensureWebViewHardened()，避免覆盖工具面板的完整 ServiceWorker 守卫。 */
    static void guardServiceWorkers() {
        ai.codexia.ui.web.ToolPanel.ensureWebViewHardened();
    }
    /** 匹配指定 IPv4（支持 inet_aton 多种写法）或任意全写/缩写/带区号 IPv4-mapped/compatible IPv6（不触发 DNS） */
    private static boolean isMappedOrIpv4(String h, long targetIp) {
        if (h == null) return false;
        String s = h.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return false;
        boolean bracketed = s.startsWith("[") || s.endsWith("]");
        String inner = s;
        if (bracketed) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return false;
            inner = s.substring(1, s.length() - 1);
            if (inner.isEmpty()) return false;
        }
        int pct = inner.indexOf('%');
        if (pct >= 0) inner = inner.substring(0, pct);
        if (inner.endsWith(".")) inner = inner.substring(0, inner.length() - 1);
        if (inner.isEmpty()) return false;
        int[] v6 = parseIpv6(inner);
        if (v6 != null) {
            int hi = (int) ((targetIp >>> 16) & 0xffffL);
            int lo = (int) (targetIp & 0xffffL);
            return v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0
                && (v6[5] == 0xffff || v6[5] == 0)
                && v6[6] == hi && v6[7] == lo;
        }
        int lastColon = inner.lastIndexOf(':');
        if (lastColon >= 0) {
            long tailIp = ipv4(inner.substring(lastColon + 1));
            if (tailIp == targetIp) {
                int[] pv6 = parseIpv6(inner.substring(0, lastColon + 1) + "0.0.0.0");
                if (pv6 != null && pv6[0] == 0 && pv6[1] == 0 && pv6[2] == 0 && pv6[3] == 0 && pv6[4] == 0
                    && (pv6[5] == 0xffff || pv6[5] == 0)) {
                    return true;
                }
            }
        }
        return !bracketed && ipv4(inner) == targetIp;
    }
    /** 是不是界面专用地址（Env.HOST：默认 127.0.0.2，个别设备回退 127.0.0.1，见 Env.checkHost）：
     *  各种写法（2130706434、0x7f000002、127.2、[0:0:0:0:0:ffff:127.0.0.2] …）浏览器都会规范成它，一并认 */
    static boolean isUiHost(String h) {
        boolean one = "127.0.0.1".equals(Env.host());
        return isMappedOrIpv4(h, one ? 0x7f000001L : 0x7f000002L);
    }
    /** 老界面专用地址 127.0.0.2（各种写法，含 IPv4-mapped IPv6 全写/缩写）。保留历史拦截地址判定，不跟 Env.HOST 的回退走：
     *  回退设备上界面地址是 127.0.0.1，内置浏览器还要能开本机 127.0.0.1 别的端口上的服务（本地开发服务器之类）。
     *  代价：回退设备上会话 Cookie 种在 127.0.0.1，用户自己去开那个地址时会带上它（11-14 交接 2.6 明示的安全代价，只在回退设备上存在） */
    static boolean isUiHostDot2(String h) {
        return isMappedOrIpv4(h, 0x7f000002L);
    }
    private static String stripLeadingZeros(String digits) {
        int i = 0;
        while (i + 1 < digits.length() && digits.charAt(i) == '0') i++;
        return digits.substring(i);
    }
    /** 按 inet_aton 的规矩解析 IPv4 写法，不是 IPv4 返回 -1 */
    static long ipv4(String h) {
        if (h == null) return -1;
        String lower = h.toLowerCase(java.util.Locale.ROOT);
        if (!lower.matches("[0-9a-fx.]+")) return -1;
        String[] p = lower.split("\\.", -1);
        if (p.length < 1 || p.length > 4) return -1;
        long[] v = new long[p.length];
        try {
            for (int i = 0; i < p.length; i++) {
                String x = p[i];
                if (x.isEmpty()) return -1;
                if (x.startsWith("0x")) {
                    if (x.length() == 2) v[i] = 0;
                    else {
                        String d = stripLeadingZeros(x.substring(2));
                        if (d.length() > 9) return -1;
                        v[i] = Long.parseLong(d, 16);
                    }
                } else if (x.length() > 1 && x.startsWith("0")) {
                    String d = stripLeadingZeros(x.substring(1));
                    if (d.length() > 12) return -1;
                    v[i] = Long.parseLong(d, 8);
                } else {
                    String d = stripLeadingZeros(x);
                    if (d.length() > 11) return -1;
                    v[i] = Long.parseLong(d);
                }
            }
        } catch (NumberFormatException e) { return -1; }
        long ip = 0;
        for (int i = 0; i < p.length - 1; i++) { if (v[i] > 255) return -1; ip |= v[i] << (24 - 8 * i); }
        long last = v[p.length - 1];
        if (last >= (1L << (8 * (5 - p.length)))) return -1;
        return ip | last;
    }

    /** 解析 IPv6 字面量（可带方括号）为 8 组 16-bit 整数，不触发 DNS；非法格式返回 null */
    static int[] parseIpv6(String host) {
        if (host == null || host.isEmpty()) return null;
        String s = host.trim();
        if (s.startsWith("[") || s.endsWith("]")) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return null;
            s = s.substring(1, s.length() - 1);
        }
        if (s.isEmpty() || s.indexOf('%') >= 0) return null;
        int dc = s.indexOf("::");
        if (dc >= 0 && s.indexOf("::", dc + 2) >= 0) return null;
        if (dc < 0 && (s.startsWith(":") || s.endsWith(":"))) return null;
        String leftStr = dc >= 0 ? s.substring(0, dc) : s;
        String rightStr = dc >= 0 ? s.substring(dc + 2) : "";
        if ((dc >= 0 && leftStr.startsWith(":")) || (dc >= 0 && rightStr.endsWith(":"))) return null;
        String[] left = leftStr.isEmpty() ? new String[0] : leftStr.split(":", -1);
        String[] right = rightStr.isEmpty() ? new String[0] : rightStr.split(":", -1);
        int[] out = new int[8];
        int lCount = 0;
        for (int i = 0; i < left.length; i++) {
            String seg = left[i];
            if (seg.indexOf('.') >= 0) {
                if (dc >= 0 || i != left.length - 1 || lCount + 2 != 8) return null;
                int[] v4 = parseStrictIpv4(seg);
                if (v4 == null) return null;
                out[lCount++] = (v4[0] << 8) | v4[1];
                out[lCount++] = (v4[2] << 8) | v4[3];
            } else {
                int val = parseHex16(seg);
                if (val < 0 || lCount >= 8) return null;
                out[lCount++] = val;
            }
        }
        int[] rVals = new int[8];
        int rCount = 0;
        for (int i = 0; i < right.length; i++) {
            String seg = right[i];
            if (seg.indexOf('.') >= 0) {
                if (i != right.length - 1 || rCount + 2 > 8) return null;
                int[] v4 = parseStrictIpv4(seg);
                if (v4 == null) return null;
                rVals[rCount++] = (v4[0] << 8) | v4[1];
                rVals[rCount++] = (v4[2] << 8) | v4[3];
            } else {
                int val = parseHex16(seg);
                if (val < 0 || rCount >= 8) return null;
                rVals[rCount++] = val;
            }
        }
        if (dc < 0) return lCount == 8 ? out : null;
        if (lCount + rCount >= 8) return null;
        for (int i = 0; i < rCount; i++) out[8 - rCount + i] = rVals[i];
        return out;
    }

    private static int parseHex16(String seg) {
        if (seg == null || seg.isEmpty() || seg.length() > 4) return -1;
        int v = 0;
        for (int i = 0; i < seg.length(); i++) {
            int d = Character.digit(seg.charAt(i), 16);
            if (d < 0) return -1;
            v = (v << 4) | d;
        }
        return v;
    }

    private static int[] parseStrictIpv4(String s) {
        String[] p = s.split("\\.", -1);
        if (p.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            if (p[i].isEmpty() || p[i].length() > 3) return null;
            if (p[i].length() > 1 && p[i].charAt(0) == '0') return null;
            for (int j = 0; j < p[i].length(); j++) if (p[i].charAt(j) < '0' || p[i].charAt(j) > '9') return null;
            int v = Integer.parseInt(p[i]);
            if (v < 0 || v > 255) return null;
            out[i] = v;
        }
        return out;
    }

    /** 纯 Java 回环主机判断（不触发 DNS）：支持 127.0.0.1、localhost/localhost.（忽略大小写）、全写/缩写 ::1、::ffff:127.0.0.1 */
    static boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return false;
        if ("localhost".equals(h) || "localhost.".equals(h) || "127.0.0.1".equals(h)) return true;
        int[] v6 = parseIpv6(h);
        if (v6 == null) return false;
        if (v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0 && v6[5] == 0 && v6[6] == 0 && v6[7] == 1) {
            return true;
        }
        return v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0 && v6[5] == 0xffff
            && v6[6] == 0x7f00 && v6[7] == 0x0001;
    }

    record SecurityUrl(String scheme, String host, int port, boolean malformed) {}

    /** 纯 Java 安全 URL 解析（零 android.net.Uri 依赖，消除 WHATWG 控制字符/缺斜杠/反斜杠/前导零端口解析差异）。 */
    static SecurityUrl parseSecurityUrl(String rawUrl) {
        if (rawUrl == null) return new SecurityUrl("", null, -1, true);
        String s = rawUrl.trim();
        if (s.isEmpty()) return new SecurityUrl("", null, -1, true);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f) return new SecurityUrl("", null, -1, true);
        }
        if (s.startsWith("//")) return new SecurityUrl("", null, -1, true);
        int colon = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ':') { colon = i; break; }
            if (c == '/' || c == '?' || c == '#') break;
        }
        if (colon == 0) return new SecurityUrl("", null, -1, true);
        if (colon < 0) return new SecurityUrl("", null, -1, false);
        String scheme = s.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
        char s0 = scheme.charAt(0);
        if (s0 < 'a' || s0 > 'z') return new SecurityUrl("", null, -1, true);
        for (int i = 1; i < scheme.length(); i++) {
            char c = scheme.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.')) {
                return new SecurityUrl("", null, -1, true);
            }
        }
        boolean special = "http".equals(scheme) || "https".equals(scheme)
            || "ws".equals(scheme) || "wss".equals(scheme) || "ftp".equals(scheme);
        if (!s.regionMatches(colon, "://", 0, 3)) {
            return new SecurityUrl(scheme, null, -1, special);
        }
        int authStart = colon + 3;
        int authEnd = s.length();
        for (int i = authStart; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') return new SecurityUrl(scheme, null, -1, true);
            if (c == '/' || c == '?' || c == '#') { authEnd = i; break; }
        }
        String auth = s.substring(authStart, authEnd);
        int at = auth.lastIndexOf('@');
        if (at >= 0) auth = auth.substring(at + 1);
        if (auth.isEmpty() || auth.indexOf(' ') >= 0) return new SecurityUrl(scheme, null, -1, true);
        String host;
        int port = -1;
        if (auth.startsWith("[")) {
            int close = auth.indexOf(']');
            if (close < 0) return new SecurityUrl(scheme, null, -1, true);
            host = auth.substring(0, close + 1);
            if (close + 1 < auth.length()) {
                if (auth.charAt(close + 1) != ':') return new SecurityUrl(scheme, null, -1, true);
                String ps = auth.substring(close + 2);
                if (!ps.isEmpty()) {
                    port = parseSecurityPort(ps);
                    if (port <= 0) return new SecurityUrl(scheme, null, -1, true);
                }
            }
        } else {
            if (auth.indexOf('[') >= 0 || auth.indexOf(']') >= 0) return new SecurityUrl(scheme, null, -1, true);
            int pColon = auth.lastIndexOf(':');
            if (pColon >= 0) {
                host = auth.substring(0, pColon);
                if (host.isEmpty() || host.indexOf(':') >= 0) return new SecurityUrl(scheme, null, -1, true);
                String ps = auth.substring(pColon + 1);
                if (!ps.isEmpty()) {
                    port = parseSecurityPort(ps);
                    if (port <= 0) return new SecurityUrl(scheme, null, -1, true);
                }
            } else {
                host = auth;
            }
            if (host.indexOf('%') >= 0) return new SecurityUrl(scheme, null, -1, true);
            boolean nonAscii = false;
            for (int i = 0; i < host.length(); i++) {
                if (host.charAt(i) > 0x7e) { nonAscii = true; break; }
            }
            if (nonAscii) {
                try {
                    host = java.net.IDN.toASCII(host, java.net.IDN.ALLOW_UNASSIGNED);
                } catch (IllegalArgumentException badIdn) {
                    return new SecurityUrl(scheme, null, -1, true);
                }
                if (host.isEmpty() || host.indexOf('%') >= 0 || host.indexOf('\\') >= 0 || host.indexOf(' ') >= 0) {
                    return new SecurityUrl(scheme, null, -1, true);
                }
            }
        }
        return new SecurityUrl(scheme, host, port, false);
    }

    private static int parseSecurityPort(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        String d = stripLeadingZeros(raw);
        if (d.length() > 5) return -1;
        int p = Integer.parseInt(d);
        return p >= 1 && p <= 65535 ? p : -1;
    }

    private static boolean isLocalIpv6OrMapped(String h) {
        if (h == null || h.isEmpty()) return false;
        String s = h;
        if (s.startsWith("[") || s.endsWith("]")) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return false;
            s = s.substring(1, s.length() - 1);
        }
        int pct = s.indexOf('%');
        if (pct >= 0) s = s.substring(0, pct);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        int[] v6 = parseIpv6(s);
        if (v6 != null) {
            boolean z5 = v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0;
            if (z5 && v6[5] == 0 && v6[6] == 0 && (v6[7] == 0 || v6[7] == 1)) return true;
            return z5 && (v6[5] == 0xffff || v6[5] == 0) && ((v6[6] >>> 8) == 127 || (v6[6] == 0 && v6[7] == 0));
        }
        int lastColon = s.lastIndexOf(':');
        if (lastColon >= 0 && loopbackV4(s.substring(lastColon + 1))) {
            int[] pv6 = parseIpv6(s.substring(0, lastColon + 1) + "0.0.0.0");
            return pv6 != null && pv6[0] == 0 && pv6[1] == 0 && pv6[2] == 0 && pv6[3] == 0 && pv6[4] == 0
                && (pv6[5] == 0xffff || pv6[5] == 0);
        }
        return false;
    }

    static boolean isGatewayUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        SecurityUrl u = parseSecurityUrl(url);
        if (u.malformed()) return true;
        if (u.host() == null || u.host().isEmpty()) return false;
        String h = u.host().toLowerCase(java.util.Locale.ROOT);
        String hNoDot = h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
        boolean local = isLoopbackHost(h) || hNoDot.endsWith(".localhost") || isLocalIpv6OrMapped(h) || loopbackV4(hNoDot);
        int port = u.port();
        return local && (port == Env.port() || port == 9797 || port == 9797);
    }

    /** P2-1：将 WebView FileChooser accept 中的扩展名（如 .png/.jpg）转为合法 MIME 列表，避免无效 type 导致系统选择器无响应或全灰。 */
    static String[] normalizeAcceptMimeTypes(String[] acceptTypes, java.util.function.Function<String, String> extToMime) {
        if (acceptTypes == null || acceptTypes.length == 0) return new String[0];
        java.util.LinkedHashSet<String> mimes = new java.util.LinkedHashSet<>();
        for (String entry : acceptTypes) {
            if (entry == null) continue;
            for (String raw : entry.split(",")) {
                String tok = raw.trim().toLowerCase(java.util.Locale.ROOT);
                if (tok.isEmpty()) continue;
                int semi = tok.indexOf(';');
                if (semi >= 0) tok = tok.substring(0, semi).trim();
                if (tok.isEmpty()) continue;
                if ("*/*".equals(tok) || "*".equals(tok)) return new String[0];
                if (tok.startsWith(".")) {
                    String ext = tok.substring(1);
                    String mapped = ext.isEmpty() || extToMime == null ? null : extToMime.apply(ext);
                    if (mapped != null && mapped.indexOf('/') > 0) mimes.add(mapped.trim().toLowerCase(java.util.Locale.ROOT));
                    else return new String[0];
                } else if (tok.matches("[a-z0-9.+-]+/(?:\\*|[a-z0-9.+-]+)")) {
                    mimes.add(tok);
                } else {
                    String mapped = extToMime == null ? null : extToMime.apply(tok);
                    if (mapped != null && mapped.indexOf('/') > 0) mimes.add(mapped.trim().toLowerCase(java.util.Locale.ROOT));
                    else return new String[0];
                }
            }
        }
        return mimes.toArray(new String[0]);
    }

    static Intent chooserIntent(WebChromeClient.FileChooserParams p) {
        boolean multi = p != null && p.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        try {
            Intent i = p != null ? p.createIntent() : null;
            if (i == null) i = NativeHostBridge.pickFilesIntent(multi);
            i.setType("*/*");
            String[] mimes = p == null ? new String[0]
                : normalizeAcceptMimeTypes(p.getAcceptTypes(), ext -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext));
            if (mimes.length > 0) i.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
            else i.removeExtra(Intent.EXTRA_MIME_TYPES);
            if (multi) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            return i;
        } catch (RuntimeException e) {
            return NativeHostBridge.pickFilesIntent(multi);
        }
    }
    /** 本应用自己的 content URI、或指向应用私有目录的 file URI：系统选择器回来的结果里出现这两种一律不认
     *  （0.6.10 审计 199-1-02）。恶意 ACTION_GET_CONTENT 应用可以塞回 content://ai.codexia.docs/workspace/…，
     *  界面会以本应用身份把工作区里任意文件读出来交给页面（再随对话送去模型）。正常应用给的云盘 / 共享存储 URI 不受影响。 */
    private static boolean ownUri(android.content.Context c, Uri u) {
        if (u == null) return true;
        if (!"content".equalsIgnoreCase(u.getScheme())) return true;
        return isOwnAuthority(u.getAuthority(), u.getHost(), c.getPackageName())
            || isOwnAuthority(u.getAuthority(), u.getHost(), AppConfig.MAIN_PKG);
    }

    /** 系统的 parseResult() 只读 getData()：一次选了多个时文件在 ClipData 里，它会返回空，结果一个都附加不上 */
    static Uri[] chooserResult(android.content.Context c, int res, Intent data) {
        if (res != RESULT_OK || data == null) return null;
        android.content.ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            java.util.ArrayList<Uri> out = new java.util.ArrayList<>();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null && !ownUri(c, u)) out.add(u);
            }
            if (!out.isEmpty()) return out.toArray(new Uri[0]);
        }
        Uri one = data.getData();
        return one != null && !ownUri(c, one) ? new Uri[] { one } : null;
    }

    @Override public void onBackPressed() {
        if (p0Shell != null && p0Shell.onBackPressed()) return;
        moveTaskToBack(true);   // 返回键不结束界面，网关本来也不靠界面活着
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (p0Shell != null) p0Shell.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) ai.codexia.ui.shell.NativeWorkspaceShell.trimUiCaches();
    }

    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }
}
