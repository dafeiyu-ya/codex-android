package dev.pocket.cli;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.function.Consumer;

/** Native view. The retained session owns the CLI, not the screen or a web service. */
public final class MainActivity extends Activity {
    private static final int BG = 0xff0c151b, PANEL = 0xff15232c, LINE = 0xff2b404b;
    private static final int INK = 0xfff2f6f8, MUTED = 0xffa1b7c2, MINT = 0xff78f0c7, WARN = 0xffffc184;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String URL = "https://auth.openai.com/codex/device";
    private static final class Holder {
        final Handler main = new Handler(Looper.getMainLooper());
        Session session;
        Session.View current;
        Consumer<Session.View> observer;
        boolean dns;
        String draft = "";
        void update(Session.View data) {
            main.post(() -> { current = data; if (observer != null) observer.accept(data); });
        }
    }
    private Holder holder;
    private boolean showingAuth;
    private int captureEpoch;
    private LinearLayout intro, auth, composer;
    private ScrollView scroll;
    private TextView status, detail, chat, code, engine, authHeading, authHelp;
    private EditText input;
    private Button start, account, send, fresh, network, device;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Hiding Recents thumbnails must not disable user-initiated chat screenshots.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        holder = (Holder)getLastNonConfigurationInstance();
        if (holder == null) {
            holder = new Holder();
            RuntimeFiles files = new RuntimeFiles(new File(getApplicationInfo().nativeLibraryDir),
                    getNoBackupFilesDir(), "/system/bin/sh", "/system/bin:/system/xbin");
            holder.session = new Session(files, true, holder::update);
        }
        LinearLayout root = box(false); root.setBackgroundColor(BG);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, win) -> {
                android.graphics.Insets pad = win.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(pad.left,pad.top,pad.right,pad.bottom); return win;
            });
        } else root.setFitsSystemWindows(true);
        LinearLayout bar = box(true); inset(bar,16,10);
        TextView title = label("›_   Pocket CLI", 22, INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, flex());
        fresh = button("新对话", false, () -> confirm("清空当前临时对话并重新创建线程？", holder.session::newThread));
        bar.addView(fresh); bar.addView(button("诊断", false, this::report)); root.addView(bar);
        LinearLayout badge = box(false); badge.setBackground(tile(PANEL,16,LINE)); inset(badge,14,12);
        engine = mono("CODEX   /   " + Pins.VERSION, 12, MINT); badge.addView(engine);
        status = label("尚未启动", 17, INK); status.setPadding(0,dp(6),0,0); badge.addView(status);
        detail = label("ARM64 · 原版自检 · 临时只读会话", 13, MUTED);
        detail.setPadding(0,dp(3),0,0); badge.addView(detail);
        root.addView(badge, outer(16,4));
        scroll = new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout body = box(false); inset(body,20,14);
        intro = box(false);
        TextView heading = label("从一次本机自检开始", 22, INK); heading.setTypeface(Typeface.DEFAULT_BOLD);
        inset(heading,0,8); intro.addView(heading);
        intro.addView(label("先核对文件摘要，再运行 OpenAI 原版 Linux CLI，测试握手、沙箱和只读线程。不会自动发消息。",15,MUTED));
        intro.addView(label("\n这是第三方实验客户端，不是官方 Android 版。启动 CLI 可能联网；登录和模型请求由 CLI 处理。仅用测试内容，不要发送密钥。",14,MUTED));
        network = button("网络：直连", false, this::networkSettings);
        intro.addView(network, outer(0,10)); body.addView(intro);
        auth = box(false); auth.setGravity(Gravity.CENTER_HORIZONTAL);
        authHeading = label("",17,INK); auth.addView(authHeading,outer(0,10));
        code = mono("",29,MINT); inset(code,0,12); auth.addView(code);
        auth.addView(button("打开 auth.openai.com",true,this::openBrowser), outer(0,6));
        authHelp = label("",14,MUTED); auth.addView(authHelp,outer(0,8));
        body.addView(auth);
        chat = label("",16,INK); chat.setLineSpacing(dp(3),1.04f);
        chat.setOnLongClickListener(v -> { if (!chat.getText().toString().isEmpty()) showText(); return true; });
        body.addView(chat);
        scroll.addView(body); root.addView(scroll,new LinearLayout.LayoutParams(MATCH,0,1));
        LinearLayout dock = box(false); inset(dock,16,8);
        composer = box(true); composer.setBackground(tile(PANEL,16,LINE)); inset(composer,8,6);
        input = new EditText(this); input.setHint("给 Codex 发消息…"); input.setHintTextColor(MUTED);
        input.setTextColor(INK); input.setBackground(null); input.setTextSize(16); inset(input,8,8);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12000)}); input.setMaxLines(5);
        input.setText(holder.draft); input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        composer.addView(input, flex()); send = button("发送",true,this::sendOrStop); composer.addView(send);
        dock.addView(composer, outer(0,4));
        device = button("改用设备码登录", false, () -> holder.session.login(Session.LoginMethod.DEVICE));
        dock.addView(device, outer(0,4));
        LinearLayout actions = box(true);
        start = button("启动并自检", true, this::connect);
        account = button("浏览器登录",true,this::account);
        actions.addView(start,flex()); actions.addView(account,flex()); dock.addView(actions);
        root.addView(dock); setContentView(root);
        holder.observer = this::render;
        if (holder.current == null) holder.current = new Session.View(holder.session);
        render(holder.current);
    }
    private void render(Session.View v) {
        boolean protect = v.protectCapture();
        if (protect && !showingAuth) {
            ++captureEpoch;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        boolean idle = v.phase == Session.Phase.IDLE || v.phase == Session.Phase.FAILED;
        boolean ready = v.phase == Session.Phase.READY, login = v.phase == Session.Phase.AUTH;
        boolean busy = v.phase == Session.Phase.RUNNING || v.phase == Session.Phase.SENDING || v.phase == Session.Phase.STOPPING;
        engine.setText("CODEX  " + Pins.VERSION + (v.model.isEmpty() ? "   /   ARM64" : "   /   " + v.model));
        status.setText(v.status); status.setTextColor(v.phase == Session.Phase.FAILED || !v.loginHelp.isEmpty() ? WARN : INK);
        String hint = idle ? "第三方测试版  ·  仅支持 ARM64" : v.shell ? "只读探针通过  ·  不授予额外权限" : "只读 · Shell 未通过验证";
        if (!idle && v.diagnostics.contains("探针未通过")) hint = "沙箱探针失败 · 已请求禁用 Shell · 查看诊断";
        detail.setText(hint); detail.setTextColor(hint.contains("失败") ? WARN : MUTED);
        visible(intro,idle); visible(auth,login); visible(fresh,ready && v.loggedIn);
        if (!v.loggedIn && input.length() != 0) { input.setText(""); holder.draft = ""; }
        visible(composer,(ready && v.loggedIn) || busy); visible(account,ready || login);
        network.setText(holder.dns ? "网络：本机 DNS 辅助" : "网络：直连（默认）");
        visible(device,ready && !v.loggedIn);
        boolean browser = login && !v.authUrl.isEmpty();
        visible(code,login && !browser);
        code.setText(v.code);
        authHeading.setText(browser ? "使用这部手机的浏览器登录 ChatGPT" : "仅在自己的浏览器输入此授权码");
        authHelp.setText("授权期间，本应用暂时禁止截图。\n" + (browser
                ? "无需设备码。完成后浏览器会访问本机 127.0.0.1，由 Codex 接收回调。请在 10 分钟内完成，保持应用运行，再切回这里。不要分享授权或回调链接。"
                : "请勿分享设备码。浏览器授权后回到这里，等待 CLI 确认。"));
        start.setText(idle ? "启动并自检" : "断开");
        start.setBackground(tile(idle ? MINT : PANEL,12,0)); start.setTextColor(idle ? BG : MUTED);
        account.setText(login ? "取消授权" : v.loggedIn ? "退出账号" : "浏览器登录");
        account.setBackground(tile(v.loggedIn || login ? PANEL : MINT,12,0));
        account.setTextColor(v.loggedIn || login ? MUTED : BG);
        send.setText(busy ? "停止" : "发送"); send.setEnabled(v.phase != Session.Phase.STOPPING);
        send.setBackground(tile(busy ? WARN : MINT,12,0));
        String text = v.history;
        if (text.isEmpty() && !idle && !login) {
            if (ready && v.loggedIn) text = "工作区  /  demo\n\n试着发送「只回复 OK，不要调用工具」。\n\n这是临时会话，断开后不保留聊天视图。长按对话可选中文字。";
            else if (ready && !v.loginHelp.isEmpty()) text = "登录未完成\n\n" + v.loginHelp
                    + "\n\n点击右上角「诊断」查看失败阶段。只分享脱敏诊断，不要分享浏览器页面或地址。";
            else if (ready) text = "登录 ChatGPT\n\n优先使用「浏览器登录」，由原版 Codex 创建本机回调。只在官方登录页输入账号信息。\n\n如果设备码申请返回 403，无需反复申请。浏览器登录不依赖设备码。";
            else text = v.diagnostics;
        }
        if (!text.contentEquals(chat.getText())) {
            boolean follow = !scroll.canScrollVertically(1) || chat.getText().length() == 0;
            chat.setText(text);
            if (ready && !v.loggedIn) scroll.post(() -> scroll.scrollTo(0,0));
            else if (follow) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        }
        if (showingAuth && !protect) releaseAfterRedraw();
        showingAuth = protect;
    }
    @Override protected void onResume() {
        super.onResume();
        // OAuth can finish while an external browser covers this activity.
        if (!holder.current.protectCapture() && (getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0)
            releaseAfterRedraw();
    }
    private void releaseAfterRedraw() {
        // The last displayed frame can still hold a device code. Wait for its replacement.
        final int epoch = captureEpoch;
        View decor = getWindow().getDecorView();
        Runnable release = () -> {
            if (!isDestroyed() && epoch == captureEpoch && !holder.current.protectCapture())
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        };
        if (Build.VERSION.SDK_INT >= 29 && decor.isHardwareAccelerated()) {
            decor.getViewTreeObserver().registerFrameCommitCallback(release);
            decor.invalidate();
        } else {
            decor.postOnAnimation(() -> decor.postOnAnimation(release));
        }
    }
    private void connect() {
        Session.Phase state = holder.current.phase;
        if (state == Session.Phase.IDLE || state == Session.Phase.FAILED) {
            holder.session.start(holder.dns);
        } else confirm("断开会结束本地 CLI 和临时对话，不会退出账号。", holder.session::disconnect);
    }
    private void account() {
        if (holder.current.phase == Session.Phase.AUTH) holder.session.cancelLogin();
        else if (holder.current.loggedIn) confirm("通过 Codex 退出当前账号？", holder.session::logout);
        else holder.session.login(Session.LoginMethod.BROWSER);
    }
    private void sendOrStop() {
        if (holder.current.phase != Session.Phase.READY) { holder.session.stop(); return; }
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        send.setEnabled(false); holder.session.sendText(text); input.setText("");
    }
    private void openBrowser() {
        if (holder.current.phase != Session.Phase.AUTH) return;
        String url = holder.current.authUrl.isEmpty() ? URL : holder.current.authUrl;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (ActivityNotFoundException | SecurityException e) {
            toast("无法打开系统浏览器，请检查默认浏览器设置");
        }
    }
    private void networkSettings() {
        if (holder.dns) { holder.dns = false; render(holder.current); return; }
        confirm("仅在直连出现 DNS 问题时试用。启用后，通过 HTTPS_PROXY 指向本应用临时开启、随机口令保护的本机 CONNECT 端口。仅允许 auth.openai.com、chatgpt.com、api.openai.com 的 443 端口。由 Android 解析域名，CLI 自行验证 TLS，不解密流量。断开时关闭。是否启用？", () -> { holder.dns = true; render(holder.current); });
    }
    private void report() {
        String report = "Android API " + Build.VERSION.SDK_INT + " / " + Build.SUPPORTED_ABIS[0] + "\n" + holder.current.diagnostics;
        new AlertDialog.Builder(this).setTitle("运行诊断").setMessage(report)
            .setPositiveButton("完成",null).setNegativeButton("复制诊断",(d,i) -> {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Pocket CLI",report)); toast("已复制，不含设备码与对话");
            }).show();
    }
    private void showText() {
        TextView text = label(chat.getText().toString(),16,INK); text.setTextIsSelectable(true); inset(text,20,14);
        ScrollView container = new ScrollView(this); container.addView(text);
        new AlertDialog.Builder(this).setView(container).setPositiveButton("完成",null).show();
    }
    private void confirm(String message, Runnable yes) {
        new AlertDialog.Builder(this).setTitle("Pocket CLI").setMessage(message)
                .setPositiveButton("确认", (d,i) -> yes.run()).setNegativeButton("取消",null).show();
    }
    private void toast(String msg) { Toast.makeText(this,msg,Toast.LENGTH_LONG).show(); }
    private void visible(View v, boolean yes) { v.setVisibility(yes ? View.VISIBLE : View.GONE); }
    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    private void inset(View v,int h,int y) { v.setPadding(dp(h),dp(y),dp(h),dp(y)); }
    private LinearLayout.LayoutParams flex() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,WRAP,1); p.setMarginEnd(dp(4)); return p;
    }
    private LinearLayout.LayoutParams outer(int margin, int y) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH,WRAP);
        p.setMargins(dp(margin),dp(y),dp(margin),dp(y)); return p;
    }
    private LinearLayout box(boolean row) {
        LinearLayout l = new LinearLayout(this); l.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (row) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private TextView label(String s,int size,int color) {
        TextView l = new TextView(this); l.setText(s); l.setTextSize(size); l.setTextColor(color); l.setLineSpacing(dp(2),1.05f); return l;
    }
    private TextView mono(String s,int size,int color) { TextView t=label(s,size,color); t.setTypeface(Typeface.MONOSPACE); return t; }
    private Button button(String s, boolean solid, Runnable click) {
        Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(14); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48)); b.setTextColor(solid ? BG : MINT);
        b.setBackground(tile(solid ? MINT : BG,12,0)); inset(b,12,7);
        b.setOnClickListener(v -> click.run()); return b;
    }
    private GradientDrawable tile(int fill,int r,int stroke) {
        GradientDrawable d=new GradientDrawable(); d.setColor(fill); d.setCornerRadius(dp(r));
        if (stroke != 0) d.setStroke(dp(1),stroke); return d;
    }
    @Override public Object onRetainNonConfigurationInstance() { holder.draft = input.getText().toString(); return holder; }
    @Override protected void onDestroy() {
        holder.observer = null;
        if (!isChangingConfigurations()) holder.session.close();
        super.onDestroy();
    }
}
