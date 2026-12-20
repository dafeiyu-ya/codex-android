package ai.codexia;

import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.TextView;
import ai.codexia.ui.settings.SettingsHost;
import ai.codexia.ui.settings.SettingsPage;
import ai.codexia.ui.theme.NativeTheme;

/** The official browser URL exists only for the live login, never in a view or persistent state. */
public final class CodexAccount {
    public static void open(SettingsHost host,NativeTheme theme){WorkspaceGateway.accountPage(host,theme);}
    private final MainActivity activity;
    private final Session session;
    private final SettingsHost host;
    private final SettingsPage page;
    private final TextView status,description,primary,secondary;
    private Session.View state;
    private boolean launchPending;

    CodexAccount(MainActivity a,Session s,SettingsHost h,NativeTheme t,Runnable closed){
        activity=a;session=s;host=h;
        page=new SettingsPage(h,a,t,"ChatGPT");page.setOnClose(()->{state=null;launchPending=false;closed.run();});
        page.caption(NativeTheme.t("订阅账户"));
        status=SettingsPage.text(page.body(),t,"",21,true,t.fg,3,2);
        description=page.hint("");
        secondary=page.addFooterButton("","ghost",()->{
            if(state==null)return;
            if(state.phase==Session.Phase.AUTH){launchPending=false;session.cancelLogin();}
            else if(state.loggedIn&&!state.api&&state.phase==Session.Phase.READY)
                SettingsPage.confirm(h,a,t,NativeTheme.t("退出 ChatGPT？"),NativeTheme.t("本机历史将保留。"),NativeTheme.t("退出登录"),true,s::logout);
        });
        primary=page.addFooterButton("","primary",()->{
            if(state==null)return;
            if(state.phase==Session.Phase.FAILED){session.retryConnection();return;}
            if(state.phase==Session.Phase.AUTH){openBrowser();return;}
            if(!state.api&&!state.loggedIn&&state.phase==Session.Phase.READY){if(!launchPending){launchPending=true;s.login();}}
        });
    }
    void show(Session.View v){page.open();update(v);}
    void update(Session.View v){
        if(v==null||!page.isOpen())return;state=v;
        boolean waiting=v.phase==Session.Phase.AUTH,ready=v.phase==Session.Phase.READY,failed=v.phase==Session.Phase.FAILED;
        boolean authorized=v.loggedIn&&!v.api;
        primary.setVisibility(failed||!v.api&&(waiting||ready&&!authorized)?View.VISIBLE:View.GONE);
        primary.setEnabled(true);primary.setText(NativeTheme.t(failed?"重新连接":waiting?"重新打开浏览器":v.loginHelp.isEmpty()?"登录 ChatGPT":"重新登录"));
        secondary.setVisibility(waiting||authorized&&ready?View.VISIBLE:View.GONE);
        secondary.setText(NativeTheme.t(waiting?"取消登录":"退出登录"));
        String heading=failed?"连接失败":v.api?"当前使用 API 接口":authorized?"已登录":waiting?"等待授权":ready?(v.loginHelp.isEmpty()?"未登录":"登录未完成"):"正在连接…";
        status.setText(NativeTheme.t(heading)+(authorized&&!v.plan.isEmpty()?"  ·  "+v.plan:""));
        if(failed)description.setText(v.status);
        else if(v.api)description.setText(NativeTheme.t("请先在接口与型号中切换到 ChatGPT。"));
        else if(authorized)description.setText(NativeTheme.t(ready?"可使用当前账户的 Codex 权益。":"任务结束后可退出登录。"));
        else if(waiting)description.setText(NativeTheme.t("在本机浏览器完成授权后，返回应用。"));
        else if(!v.loginHelp.isEmpty())description.setText(v.status+"\n"+v.loginHelp);
        else description.setText(NativeTheme.t(ready?"使用浏览器登录，无需填写 API Key。":"请稍候。"));
        if(waiting&&launchPending){launchPending=false;openBrowser();}
        if(failed||ready)launchPending=false;
    }
    private void openBrowser(){
        if(!page.current()||WorkspaceGateway.visibleActivity()!=activity||state==null||state.phase!=Session.Phase.AUTH||state.authUrl.isEmpty())return;
        try{activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(state.authUrl)).addCategory(Intent.CATEGORY_BROWSABLE));}
        catch(RuntimeException ex){host.toast(NativeTheme.t("无法打开浏览器"));}
    }
    void close(){page.close();}
}
