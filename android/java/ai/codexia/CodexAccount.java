package ai.codexia;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Codex account flow kept outside the web gateway. No credentials or URLs on the event bus. */
final class CodexAccount {
    private final MainActivity act;
    private final Session session;
    private final Runnable closed;
    private AlertDialog dialog;
    private Session.View view;
    private final TextView status,code,detail;
    private final Button login,device,open,cancel,logout,network,keep;
    private final LinearLayout body;
    private boolean signingIn;
    CodexAccount(MainActivity a, Session s, Runnable onClose){
        act=a;session=s;closed=onClose;
        body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);
        int px=(int)(20*a.getResources().getDisplayMetrics().density);body.setPadding(px,0,px,px);
        status=label(16);code=label(22);
        login=button("浏览器登录",()->{signingIn=true;s.login(Session.LoginMethod.BROWSER);});
        device=button("设备码登录",()->{signingIn=true;s.login(Session.LoginMethod.DEVICE);});
        open=button("打开 auth.openai.com",this::openBrowser);
        cancel=button("取消授权",s::cancelLogin);
        logout=button("退出账号",()->new AlertDialog.Builder(act).setMessage("退出当前 Codex 账号？")
                .setNegativeButton("取消",null).setPositiveButton("退出",(d,w)->s.logout()).show());
        network=button("网络设置",this::networkSettings);
        keep=button(GatewayService.active?"停止后台常驻":"开启后台常驻",()->{
            try {GatewayService.toggle(act);close();}
            catch(RuntimeException denied){Toast.makeText(act,"无法启动后台工作台",Toast.LENGTH_LONG).show();}
        });
        detail=label(13);button("复制诊断",()->{
            act.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Pocket CLI",report()));
            Toast.makeText(act,"已复制诊断",Toast.LENGTH_SHORT).show();});
    }
    private TextView label(float size){TextView t=new TextView(act);t.setTextSize(size);t.setPadding(0,12,0,12);body.addView(t);return t;}
    private Button button(String title,Runnable click){Button b=new Button(act);b.setText(title);b.setAllCaps(false);b.setOnClickListener(v->click.run());body.addView(b);return b;}
    private String report(){return "Android API "+Build.VERSION.SDK_INT+" / "+Build.SUPPORTED_ABIS[0]+"\n"+(view==null?"":view.diagnostics);}
    void show(Session.View state){
        ScrollView scroll=new ScrollView(act);scroll.addView(body);
        dialog=new AlertDialog.Builder(act).setTitle("Codex CLI · "+Pins.VERSION).setView(scroll).setNegativeButton("关闭",null).create();
        dialog.setOnDismissListener(d->closed.run());dialog.show();update(state);
    }
    void update(Session.View state){
        if(state==null)return;
        view=state;
        boolean auth=state.phase==Session.Phase.AUTH,ready=state.phase==Session.Phase.READY;
        status.setText((state.loggedIn&&!state.api?"ChatGPT · 已登录\n":"")+state.status+(state.loginHelp.isEmpty()?"":"\n"+state.loginHelp));
        code.setVisibility(auth&&!state.code.isEmpty()?View.VISIBLE:View.GONE);code.setText(state.code);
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
        catch(RuntimeException ex){Toast.makeText(act,"无法打开浏览器",Toast.LENGTH_LONG).show();}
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
        new AlertDialog.Builder(act).setMessage(question+"会立即重启 Codex，不删除凭据和会话。"+
                (fresh?"重新申请登录后请打开新授权页，不会重放旧授权码。":""))
            .setNegativeButton("取消",null).setPositiveButton(fresh?"切换并重新授权":"切换并重连",(d,w)->{
                if(view.phase!=Session.Phase.READY && view.phase!=Session.Phase.FAILED)return;
                act.getSharedPreferences("codex",0).edit().putBoolean("dns",!dns).apply();
                signingIn=fresh;network.setVisibility(View.GONE);session.changeNetwork(!dns,fresh);
            }).show();
    }
    void close(){if(dialog!=null)dialog.dismiss();}
}
