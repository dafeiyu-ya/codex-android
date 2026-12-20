package ai.codexia;

import ai.codexia.ui.settings.SettingsPage;
import ai.codexia.ui.settings.SettingsHost;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.PageShellKit;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Codex account flow kept outside the web gateway. No credentials or URLs on the event bus. */
public final class CodexAccount {
    public static void open(SettingsHost host,NativeTheme theme){WorkspaceGateway.accountPage(host,theme);}
    private final MainActivity act;
    private final Session session;
    private final Runnable closed;
    private final SettingsPage page;
    private final SettingsHost host;
    private final NativeTheme theme;
    private Session.View view;
    private final TextView status,code,detail;
    private final TextView login,device,open,cancel,logout,network,keep;
    private final LinearLayout body;
    private boolean signingIn;
    CodexAccount(MainActivity a,Session s,SettingsHost host,NativeTheme t,Runnable onClose){
        act=a;session=s;closed=onClose;this.host=host;theme=t;
        page=new SettingsPage(host,a,t,"Codex · 账户与诊断");page.setOnClose(closed);body=page.body();
        page.caption("Codex CLI  ·  "+Pins.VERSION);status=page.paragraph("");code=page.paragraph("");code.setTextSize(22);code.setTextIsSelectable(true);
        login=button("浏览器登录",()->{signingIn=true;s.login(Session.LoginMethod.BROWSER);});
        device=button("设备码登录",()->{signingIn=true;s.login(Session.LoginMethod.DEVICE);});
        open=button("打开 auth.openai.com",this::openBrowser);
        cancel=button("取消授权",s::cancelLogin);
        logout=button("退出账号",()->SettingsPage.confirm(host,act,theme,"退出账号？","结束当前 ChatGPT 登录，保留本机历史。","退出",true,s::logout));
        network=button("网络设置",this::networkSettings);
        keep=button(GatewayService.active?"停止后台常驻":"开启后台常驻",()->{
            try {GatewayService.toggle(act);close();}
            catch(RuntimeException denied){host.toast("无法启动后台工作台");}
        });
        page.caption("运行诊断");detail=page.hint("");detail.setTextIsSelectable(true);
        button("复制诊断",()->host.copyText("Pocket CLI",report()));
    }
    private TextView button(String title,Runnable click){
        TextView b=PageShellKit.StyledButton.makeButton(act,theme,title,"subtle",false,click);b.setMinHeight(theme.dp(46));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=theme.dp(8);body.addView(b,p);return b;
    }
    private String report(){return "Android API "+Build.VERSION.SDK_INT+" / "+Build.SUPPORTED_ABIS[0]+"\n"+(view==null?"":view.diagnostics);}
    void show(Session.View state){page.open();update(state);}
    void update(Session.View state){
        if(state==null)return;
        view=state;
        boolean auth=state.phase==Session.Phase.AUTH,ready=state.phase==Session.Phase.READY;
        status.setText((state.loggedIn&&!state.api?"ChatGPT · 已登录\n":"")+state.status+(state.loginHelp.isEmpty()?"":"\n"+state.loginHelp));
        code.setSaveEnabled(false);code.setVisibility(auth&&!state.code.isEmpty()?View.VISIBLE:View.GONE);code.setText(state.code);
        login.setVisibility(ready&&!state.api&&!state.loggedIn?View.VISIBLE:View.GONE);device.setVisibility(login.getVisibility());
        open.setVisibility(auth?View.VISIBLE:View.GONE);cancel.setVisibility(open.getVisibility());
        logout.setVisibility(ready&&!state.api&&state.loggedIn?View.VISIBLE:View.GONE);
        network.setVisibility(!state.api&&(ready||state.phase==Session.Phase.FAILED)?View.VISIBLE:View.GONE);
        boolean dns=act.getSharedPreferences("codex",0).getBoolean("dns",false);
        network.setText(freshNetworkLogin(state,dns)?(dns?"恢复直连并重新登录":"使用系统 DNS 登录"):(dns?"网络：系统 DNS · 切换":"网络：直连 · 切换"));
        detail.setText(report());
        if(signingIn && ready && state.loggedIn)close();
    }
    private void openBrowser(){
        if(view==null||view.phase!=Session.Phase.AUTH)return;
        String url=view.authUrl.isEmpty()?"https://auth.openai.com/codex/device":view.authUrl;
        try{act.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}
        catch(RuntimeException ex){host.toast("无法打开浏览器");}
    }
    private static boolean freshNetworkLogin(Session.View s,boolean dns) {
        if(!dns && !s.loggedIn && s.phase==Session.Phase.READY && s.loginHelp.isEmpty())return true;
        return !s.loggedIn && s.phase==Session.Phase.READY && !s.loginHelp.isEmpty() &&
            (s.status.contains("请求发送失败") || s.status.contains("域名解析失败") || s.status.contains("连接超时"));
    }
    private void networkSettings(){
        boolean dns=act.getSharedPreferences("codex",0).getBoolean("dns",false);
        boolean fresh=freshNetworkLogin(view,dns);
        String question=dns?"恢复直连。":"仅在本机开设带随机口令的 CONNECT 端口，由 Android 解析 auth.openai.com、chatgpt.com 和 api.openai.com，不解密 TLS。";
        SettingsPage.confirm(host,act,theme,"切换连接方式",question+"会立即重启 Codex，不删除凭据和会话。"+
            (fresh?"重新申请登录后请打开新授权页，不会重放旧授权码。":""),fresh?"切换并重新授权":"切换并重连",false,()->{
                if(view.phase!=Session.Phase.READY&&view.phase!=Session.Phase.FAILED)return;
                act.getSharedPreferences("codex",0).edit().putBoolean("dns",!dns).apply();
                signingIn=fresh;network.setVisibility(View.GONE);session.changeNetwork(!dns,fresh);
            });
    }
    void close(){page.close();}
}
