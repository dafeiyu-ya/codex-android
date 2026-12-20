package ai.codexia;

import android.app.Activity;
import android.app.AlertDialog;
import ai.codexia.ui.settings.SettingsPage;
import ai.codexia.ui.settings.SettingsHost;
import ai.codexia.ui.theme.NativeTheme;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.widget.Toast;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javax.crypto.KeyGenerator;
import rikka.shizuku.Shizuku;

/** Direct Shizuku / su integration. Never run the gateway or model process as root. */
public final class DeviceAccess implements Session.Access {
    private static final String PREFIX="pocket.project.13.";
    private static final ExecutorService IO=Executors.newFixedThreadPool(2);
    private static final AndroidCommand ID=AndroidCommand.parse("id -u");
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private record Source(String label,String su,int uid,String lease){}
    private static volatile Source selected;
    private static final java.util.ArrayDeque<org.json.JSONObject> audit=new java.util.ArrayDeque<>();
    private static volatile long lastSuccess;
    private static synchronized void record(Source s, AndroidCommand command, int rc, long began){
        // No argv, output, or paths in diagnostics. A failed command is not necessarily a revoked grant.
        String category=command.needsApproval()?"单次确认命令":"基础查询";
        if(audit.size()>=30)audit.removeFirst();
        audit.addLast(Wire.obj("t",System.currentTimeMillis(),"by",s.label+" · UID "+s.uid,"cmd",category,"rc",rc,"ms",android.os.SystemClock.elapsedRealtime()-began));
        if(rc==0&&s==selected)lastSuccess=System.currentTimeMillis();
    }
    static synchronized org.json.JSONObject auditInfo(){
        org.json.JSONArray a=new org.json.JSONArray();audit.descendingIterator().forEachRemaining(a::put);
        return Wire.obj("ok",true,"supported",true,"items",a);
    }
    public static org.json.JSONObject info(Context app){
        Source s=selected;boolean root=s!=null&&!s.su.isEmpty(),installed=false,binder=false,permitted=false;
        try{app.getPackageManager().getPackageInfo("moe.shizuku.privileged.api",0);installed=true;}catch(Exception ignored){}
        try{binder=Shizuku.pingBinder();permitted=binder&&!Shizuku.isPreV11()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;}catch(Throwable ignored){}
        boolean ready=valid(s);
        String label=s==null?"尚未选择设备权限":!ready?"授权已失效，请重新连接":s.label+" · UID "+s.uid+(root?"（上次确认）":"");
        return Wire.obj("ok",true,"supported",true,"state",ready?"ok":s!=null?"denied":binder?"running":installed?"stopped":"missing",
            "mode",root?"root":"shizuku","rootEnabled",root&&ready,"installed",installed,"running",binder,"granted",permitted,"uid",ready?s.uid:-1,
            "message",label,"lastSuccess",ready?lastSuccess:0,"selected",ready?s.label:"");
    }
    private static void disconnect(){serial++;selected=null;lastSuccess=0;WorkspaceGateway.revokeDevices();}
    private static String auditText(){
        StringBuilder text=new StringBuilder();org.json.JSONArray rows=auditInfo().optJSONArray("items");
        for(int i=0;i<rows.length();i++){
            org.json.JSONObject x=rows.optJSONObject(i);
            int rc=x.optInt("rc");
            String state=switch(rc){case -1->"授权失效";case -2->"超时";case -3->"未授权";case -5->"已取消";case -6->"启动失败";default->"exit "+rc;};
            text.append(android.text.format.DateFormat.format("HH:mm:ss",x.optLong("t"))).append("  ").append(x.optString("by")).append("\n").append(x.optString("cmd")).append(" · ").append(state).append(" · ").append(x.optLong("ms")).append(" ms\n\n");
        }
        return text.length()==0?"暂无设备操作":text.toString();
    }
    private static volatile int serial;
    private static int nextRequest=1301;
    private static final java.util.concurrent.atomic.AtomicBoolean listening=new java.util.concurrent.atomic.AtomicBoolean();
    DeviceAccess(Context c){
        if(listening.compareAndSet(false,true))try{
            Shizuku.addBinderDeadListener(()->{
                Source lost=selected;
                if(lost!=null&&lost.su.isEmpty())UI.post(()->{
                    if(selected==lost){disconnect();message(c.getApplicationContext(),"Shizuku 已断开，已撤销本次特权授权");}
                });
            });
        }catch(Throwable unavailable){listening.set(false);}
    }
    private static boolean valid(Source s){
        if(s==null||s!=selected)return false;
        if(!s.su.isEmpty())return true;
        try{return Shizuku.pingBinder()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED&&Shizuku.getUid()==s.uid;}
        catch(Throwable t){return false;}
    }
    private static void message(Context c,String msg){
        MainActivity a=WorkspaceGateway.visibleActivity();if(a!=null&&a.settingsMessage(msg))return;
        Toast.makeText(c,msg,Toast.LENGTH_LONG).show();
    }
    private static void choose(Activity a,Source source,Runnable ok){
        if(a.isDestroyed()||a.isFinishing())return;
        Source prior=selected;selected=source;
        if(prior!=null)WorkspaceGateway.revokeDevices();
        lastSuccess=System.currentTimeMillis();message(a,"已连接 · "+source.label);ok.run();
    }
    private static void shizuku(Activity a,Runnable ok){
        int seq=++serial;
        try{
            if(!Shizuku.pingBinder()||Shizuku.isPreV11()){message(a,"请先在 Shizuku 中启动服务，再点击疯狂模式。");return;}
            if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){
                int uid=Shizuku.getUid();if(uid!=0&&uid!=2000){message(a,"不支持当前 Shizuku 身份");return;}
                Source src=new Source(uid==0?"Shizuku · Root":"Shizuku · ADB","",uid,UUID.randomUUID().toString());
                IO.execute(()->{
                    boolean match=false;
                    try{Session.ExecResult r=run(src,ID,8000,()->seq==serial);match=r.code()==0&&Integer.toString(uid).equals(r.text().trim());}catch(Exception ignored){}
                    boolean ready=match;UI.post(()->{if(seq!=serial||a.isDestroyed()||a.isFinishing())return;
                        if(ready)choose(a,src,ok);else message(a,"Shizuku 命令身份核验失败，未切换权限");});
                });return;
            }
            final int request=nextRequest++;if(nextRequest>60000)nextRequest=1301;
            Shizuku.OnRequestPermissionResultListener listener=new Shizuku.OnRequestPermissionResultListener(){
                public void onRequestPermissionResult(int code,int result){
                    if(code!=request)return;Shizuku.removeRequestPermissionResultListener(this);
                    UI.post(()->{if(seq!=serial||a.isDestroyed())return;
                        if(result==PackageManager.PERMISSION_GRANTED)shizuku(a,ok);else message(a,"Shizuku 未授权");});
                }
            };
            Shizuku.addRequestPermissionResultListener(listener);
            UI.postDelayed(()->{
                if(Shizuku.removeRequestPermissionResultListener(listener)&&seq==serial&&!a.isDestroyed()){
                    serial++;message(a,"Shizuku 授权等待超时，未切换身份");
                }
            },90000);
            try{Shizuku.requestPermission(request);}catch(Throwable e){Shizuku.removeRequestPermissionResultListener(listener);throw e;}
        }catch(Throwable e){message(a,"Shizuku 服务不可用，请检查授权");}
    }
    private static void root(Activity a,Runnable ok){
        int seq=++serial;message(a,"请在 Root 管理器中确认 Pocket CLI 授权");
        IO.execute(()->{
            for(String bin:new String[]{"/system/bin/su","/system/xbin/su","/sbin/su","/debug_ramdisk/su","su"}){
                if(seq!=serial)return;
                if(bin.startsWith("/")&&!new File(bin).canExecute())continue;
                Source s=new Source("Root",bin,0,UUID.randomUUID().toString());
                try{
                    Session.ExecResult r=run(s,ID,30000,()->seq==serial);
                    if(r.code()==0&&r.text().trim().equals("0")){UI.post(()->{if(seq==serial)choose(a,s,ok);});return;}
                    break;
                }catch(FileNotFoundException e){continue;}catch(Exception e){break;}
            }
            UI.post(()->{if(seq==serial)message(a,"Root 不可用或授权被拒绝，未切换权限");});
        });
    }
    public static void select(Activity a,Runnable ok){
        int ticket=serial;Source choice=selected;
        IO.execute(()->{boolean ready=valid(choice);UI.post(()->{
            if(a.isFinishing()||a.isDestroyed()||ticket!=serial||choice!=selected)return;
            if(ready&&selected==choice){ok.run();return;}
            if(choice!=null&&selected==choice)disconnect();
            dialog(a,ok,false);
        });});
    }
    private static void dialog(Activity a,Runnable ok,boolean manage){
        String current=selected==null?"未选择":selected.label+" · UID "+selected.uid;
        String[] choices=manage?new String[]{"连接 Shizuku","连接 Root","断开特权通道","最近特权命令","断开并清除全部项目信任"}:new String[]{"Shizuku","Root"};
        new AlertDialog.Builder(a).setTitle("命令执行身份 · "+current).setItems(choices,(d,n)->{
            if(n==0)shizuku(a,ok);
            else if(n==1)new AlertDialog.Builder(a).setTitle("直接使用 Root？").setMessage("系统将向 Pocket CLI 授权。Root 管理器可能按整个应用 UID 记住授权，其他终端和脚本也可能使用它。建议优先使用 Shizuku，或只允许本次。")
                .setNegativeButton("取消",null).setPositiveButton("请求 Root",(x,y)->root(a,ok)).show();
            else if(n==2){disconnect();message(a,"已断开应用内通道，不清除项目信任。系统授权请在对应管理器中撤销。");}
            else if(n==3)new AlertDialog.Builder(a).setTitle("本次启动 · 最近 30 次特权调用").setMessage(auditText()).setPositiveButton("关闭",null).show();
            else new AlertDialog.Builder(a).setTitle("清除全部会话和项目授权？").setMessage("会停止当前交互任务。撤销系统授权请前往 Shizuku 或 Root 管理器。")
                .setNegativeButton("取消",null).setPositiveButton("清除",(x,y)->{
                    disconnect();WorkspaceGateway.revokeAll();IO.execute(()->{
                        boolean done;try{projects(true);done=projects(false)==0;}catch(Exception e){done=false;}
                        String note=done?"已清除应用内授权":"部分项目信任未能清除";
                        WorkspaceGateway.revokeAll();UI.post(()->message(a,note));
                    });
                }).show();
        }).setNegativeButton("取消",null).show();
    }
    public static void settings(SettingsHost host,NativeTheme theme){
        MainActivity a=WorkspaceGateway.visibleActivity();if(a==null)return;
        SettingsPage page=new SettingsPage(host,a,theme,"特权身份与项目信任");
        android.widget.TextView state=page.paragraph(info(a).optString("message"));
        Runnable update=()->{if(page.isOpen())state.setText(info(a).optString("message"));};
        page.link("连接 Shizuku","通过系统服务申请授权",false,()->shizuku(a,update));
        page.link("连接 Root","通过现有 Root 管理器申请授权",false,()->SettingsPage.confirm(host,a,theme,"使用 Root？",
            "Root 管理器可能按整个应用 UID 记住授权，其他终端或脚本也可能使用。建议优先选择 Shizuku 或仅允许本次。","请求 Root",true,()->root(a,update)));
        page.link("断开特权通道","保留项目信任，不撤销系统授权",false,()->{disconnect();update.run();});
        page.link("最近特权命令","仅本次启动的最近 30 次调用",false,()->{
            SettingsPage audit=new SettingsPage(host,a,theme,"最近特权命令");audit.paragraph(auditText());audit.open();
        });
        page.caption("授权管理");
        page.link("断开并清除全部项目信任","停止当前交互任务",false,()->SettingsPage.confirm(host,a,theme,"清除全部会话和项目授权？",
            "会停止当前交互任务。系统授权须在 Shizuku 或 Root 管理器中撤销。","清除",true,()->{
                disconnect();update.run();WorkspaceGateway.revokeAll();IO.execute(()->{
                    boolean done;try{projects(true);done=projects(false)==0;}catch(Exception e){done=false;}
                    String note=done?"已清除应用内授权":"部分项目信任未能清除";
                    WorkspaceGateway.revokeAll();UI.post(()->{if(page.current())host.toast(note);});
                });
            }));page.open();
    }
    public static void manage(Context ctx){
        Context c=ctx;while(c instanceof ContextWrapper w&&!(c instanceof Activity))c=w.getBaseContext();
        if(c instanceof Activity a)dialog(a,()->{},true);
    }
    public void device(String expected,Consumer<Session.DeviceInfo> done){
        IO.execute(()->{Source s=selected;
            if(s!=null&&!valid(s)){UI.post(()->{if(selected==s)disconnect();});done.accept(null);return;}
            done.accept(valid(s)&&(expected.isEmpty()||s.lease.equals(expected))?new Session.DeviceInfo(s.lease,s.label+" · UID "+s.uid,""):null);
        });
    }
    public void execute(String lease,AndroidCommand command,boolean confirmed,
                        java.util.function.BooleanSupplier live,Consumer<Session.ExecResult> done){
        Source s=selected;
        if(command==null||command.needsApproval()&&!confirmed){done.accept(new Session.ExecResult(-3,"未获命令授权"));return;}
        IO.execute(()->{
            if(!valid(s)||!s.lease.equals(lease)||!live.getAsBoolean()){
                done.accept(new Session.ExecResult(-1,"执行身份已失效，命令未启动"));return;
            }
            long began=android.os.SystemClock.elapsedRealtime();
            Session.ExecResult result;
            try{
                if(confirmed&&WorkspaceGateway.visibleActivity()==null)result=new Session.ExecResult(-3,"应用已离开前台，命令未启动");
                else result=run(s,command,16000,()->live.getAsBoolean()&&selected==s);
                if(!valid(s)||!live.getAsBoolean())result=new Session.ExecResult(-1,"授权已撤销，丢弃执行结果");
                else if(result.code()>=0&&command.label().equals("id -u")&&(result.code()!=0||!result.text().trim().equals(Integer.toString(s.uid))))
                    result=new Session.ExecResult(-1,"身份核验失败，请重新授权");
            }catch(CancellationException stopped){result=new Session.ExecResult(-5,"命令已取消");}
            catch(TimeoutException timeout){result=new Session.ExecResult(-2,"命令超时，已请求停止");}
            catch(SecurityException denied){result=new Session.ExecResult(-1,"所选执行身份不可用，请重新授权");}
            catch(Exception failure){result=valid(s)?new Session.ExecResult(-6,"程序不存在、无法启动或读取结果失败")
                :new Session.ExecResult(-1,"授权已失效");}
            record(s,command,result.code(),began);
            done.accept(result);
            if(result.code()==-1)UI.post(()->{if(selected==s)disconnect();});
        });
    }
    private static Session.ExecResult run(Source s,AndroidCommand command,long timeout,
                                         java.util.function.BooleanSupplier live)throws Exception{
        long until=android.os.SystemClock.elapsedRealtime()+timeout;
        if(!live.getAsBoolean())throw new CancellationException();
        final Process p;
        String stamp="";
        if(s.su.isEmpty()){
            if(!Shizuku.pingBinder()||Shizuku.getUid()!=s.uid||Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)throw new SecurityException();
            Method m=Shizuku.class.getDeclaredMethod("newProcess",String[].class,String[].class,String.class);m.setAccessible(true);
            if(!live.getAsBoolean())throw new CancellationException();
            p=(Process)m.invoke(null,command.argv(),null,"/");
        }else{
            // Test the effective UID in this very invocation, before the reviewed executable runs.
            // su failures have no marker; a real program returning nonzero retains its own exit code.
            stamp="POCKET_UID_"+UUID.randomUUID();
            String script="cd / || exit 126; [ \"$(/system/bin/id -u)\" = 0 ] || exit 126; "
                +"echo "+stamp+" >&2; "+command.rootExec();
            ProcessBuilder pb=new ProcessBuilder(s.su,"-c",script).directory(new File("/"));
            pb.environment().clear();pb.environment().put("PATH","/system/bin:/system/xbin:/sbin");
            if(!live.getAsBoolean())throw new CancellationException();
            p=pb.start();
        }
        try{
            p.getOutputStream().close();FutureTask<String> out=drain(p.getInputStream()),err=drain(p.getErrorStream());
            FutureTask<Integer> wait=new FutureTask<>(p::waitFor);Thread waiter=new Thread(wait,"priv-wait");waiter.setDaemon(true);waiter.start();
            int code;
            while(true){
                if(!live.getAsBoolean())throw new CancellationException();
                long left=until-android.os.SystemClock.elapsedRealtime();if(left<=0)throw new TimeoutException();
                try{code=wait.get(Math.min(200L,left),TimeUnit.MILLISECONDS);break;}catch(TimeoutException slice){/* re-check lease */}
            }
            if(!live.getAsBoolean())throw new CancellationException();
            String stdout=out.get(2,TimeUnit.SECONDS),stderr=err.get(2,TimeUnit.SECONDS);
            if(!stamp.isEmpty()){
                int marker=stderr.indexOf(stamp+"\n");
                if(marker<0)throw new SecurityException();
                stderr=stderr.substring(marker+stamp.length()+1);
            }
            return new Session.ExecResult(code,AndroidCommand.output(stdout,stderr));
        }finally{
            try{p.destroy();}catch(Throwable ignored){}
            try{p.getInputStream().close();}catch(Exception ignored){}
            try{p.getErrorStream().close();}catch(Exception ignored){}
        }
    }
    private static FutureTask<String> drain(InputStream in){
        FutureTask<String> task=new FutureTask<>(()->{try(in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[2048];int n;long total=0;while((n=in.read(b))>0){out.write(b,0,Math.min(n,16384-out.size()));total+=n;}
            return out.toString(StandardCharsets.UTF_8.name())+(total>16384?"\n[已截断]":"");
        }});Thread reader=new Thread(task,"priv-output");reader.setDaemon(true);reader.start();return task;
    }
    private static KeyStore keys()throws Exception{KeyStore s=KeyStore.getInstance("AndroidKeyStore");s.load(null);return s;}
    public boolean trusted(String id){try{return keys().containsAlias(PREFIX+id);}catch(Exception e){return false;}}
    public boolean remember(String id){
        try{
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(PREFIX+id,KeyProperties.PURPOSE_SIGN).build());generator.generateKey();return true;
        }catch(Exception e){return false;}
    }
    private static int projects(boolean clear)throws Exception{
        KeyStore store=keys();int n=0;
        for(String name:Collections.list(store.aliases()))if(name.startsWith(PREFIX)){n++;if(clear)store.deleteEntry(name);}return n;
    }
}
