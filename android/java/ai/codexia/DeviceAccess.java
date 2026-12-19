package ai.codexia;

import android.app.Activity;
import android.app.AlertDialog;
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
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private record Source(String label,String su,int uid,String lease){}
    private static volatile Source selected;
    private static final java.util.ArrayDeque<org.json.JSONObject> audit=new java.util.ArrayDeque<>();
    private static volatile long lastSuccess;
    private static synchronized void record(Source s, String cmd, int rc, long began){
        // Only category/identity/result; never command arguments, output, paths or model content.
        String category=cmd.startsWith("settings put ")?"修改显示设置":cmd.startsWith("settings get ")?"读取显示设置":
            cmd.startsWith("dumpsys ")?"系统状态":cmd.startsWith("pm ")?"软件包信息":cmd.startsWith("getprop ")?"设备属性":"系统查询";
        if(audit.size()>=30)audit.removeFirst();
        audit.addLast(Wire.obj("t",System.currentTimeMillis(),"by",s.label,"cmd",category,"rc",rc,"ms",android.os.SystemClock.elapsedRealtime()-began));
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
    private static void showAudit(Activity a){
        StringBuilder text=new StringBuilder();org.json.JSONArray rows=auditInfo().optJSONArray("items");
        for(int i=0;i<rows.length();i++){
            org.json.JSONObject x=rows.optJSONObject(i);
            text.append(android.text.format.DateFormat.format("HH:mm:ss",x.optLong("t"))).append("  ").append(x.optString("by")).append("\n").append(x.optString("cmd")).append(" · exit ").append(x.optInt("rc")).append(" · ").append(x.optLong("ms")).append(" ms\n\n");
        }
        new AlertDialog.Builder(a).setTitle("本次启动 · 最近 30 次特权调用").setMessage(text.length()==0?"暂无设备操作":text.toString()).setPositiveButton("关闭",null).show();
    }
    private static volatile int serial;
    private static final int REQUEST=1301;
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
    private static void message(Context c,String msg){Toast.makeText(c,msg,Toast.LENGTH_LONG).show();}
    private static void choose(Activity a,Source source,Runnable ok){
        if(a.isDestroyed()||a.isFinishing())return;
        if(selected!=null)WorkspaceGateway.revokeDevices();
        selected=source;lastSuccess=System.currentTimeMillis();message(a,"已连接 · "+source.label);ok.run();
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
                    try{Session.ExecResult r=run(src,"id -u",8000);match=r.code()==0&&Integer.toString(uid).equals(r.text().trim());}catch(Exception ignored){}
                    boolean ready=match;UI.post(()->{if(seq!=serial||a.isDestroyed()||a.isFinishing())return;
                        if(ready)choose(a,src,ok);else message(a,"Shizuku 命令身份核验失败，未切换权限");});
                });return;
            }
            Shizuku.OnRequestPermissionResultListener listener=new Shizuku.OnRequestPermissionResultListener(){
                public void onRequestPermissionResult(int code,int result){
                    if(code!=REQUEST)return;Shizuku.removeRequestPermissionResultListener(this);
                    UI.post(()->{if(seq!=serial||a.isDestroyed())return;
                        if(result==PackageManager.PERMISSION_GRANTED)shizuku(a,ok);else message(a,"Shizuku 未授权");});
                }
            };
            Shizuku.addRequestPermissionResultListener(listener);
            UI.postDelayed(()->Shizuku.removeRequestPermissionResultListener(listener),90000);
            Shizuku.requestPermission(REQUEST);
        }catch(Throwable e){message(a,"Shizuku 服务不可用，请检查授权");}
    }
    private static void root(Activity a,Runnable ok){
        int seq=++serial;message(a,"请在 Root 管理器中确认 Pocket CLI 授权");
        IO.execute(()->{
            for(String bin:new String[]{"/system/bin/su","/system/xbin/su","/sbin/su","su"}){
                if(bin.startsWith("/")&&!new File(bin).canExecute())continue;
                Source s=new Source("Root",bin,0,UUID.randomUUID().toString());
                try{
                    Session.ExecResult r=run(s,"id -u",30000);
                    if(r.code()==0&&r.text().trim().equals("0")){UI.post(()->{if(seq==serial)choose(a,s,ok);});return;}
                    break;
                }catch(FileNotFoundException e){continue;}catch(Exception e){break;}
            }
            UI.post(()->{if(seq==serial)message(a,"Root 不可用或授权被拒绝，未切换权限");});
        });
    }
    public static void select(Activity a,Runnable ok){
        IO.execute(()->{Source choice=selected;boolean ready=valid(choice);UI.post(()->{
            if(a.isFinishing()||a.isDestroyed())return;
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
            else if(n==3)showAudit(a);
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
    public void execute(String lease,String command,java.util.function.BooleanSupplier live,Consumer<Session.ExecResult> done){
        IO.execute(()->{
            Source s=selected;
            if(!valid(s)||!s.lease.equals(lease)||!live.getAsBoolean()||!AndroidCommand.allowed(command)){
                done.accept(new Session.ExecResult(-1,"授权已失效或命令不受支持"));return;
            }
            long began=android.os.SystemClock.elapsedRealtime();
            try{
                Session.ExecResult r=run(s,command,14000,()->live.getAsBoolean()&&selected==s);
                record(s,command,r.code(),began);
                if(command.equals("id -u")&&(r.code()!=0||!r.text().trim().equals(Integer.toString(s.uid)))){
                    UI.post(()->{if(selected==s)disconnect();});done.accept(new Session.ExecResult(-1,"命令身份核验不一致，已断开"));return;
                }
                // A command denied by Android is not proof that the entire channel was revoked.
                if(!s.su.isEmpty()&&r.code()!=0&&r.text().toLowerCase(java.util.Locale.ROOT).matches("(?s).*(permission denied|access denied|not allowed|unauthorized).*"))lastSuccess=0;
                if(!valid(s)||!live.getAsBoolean())done.accept(new Session.ExecResult(-1,"授权已失效"));
                else done.accept(r);
            }catch(CancellationException e){done.accept(new Session.ExecResult(-2,"命令已取消"));}
            catch(TimeoutException e){record(s,command,-2,began);done.accept(new Session.ExecResult(-2,"命令超时，已请求停止"));}
            catch(Exception e){record(s,command,-1,began);done.accept(new Session.ExecResult(-1,"执行通道不可用，请重新选择身份"));UI.post(()->{if(selected==s)disconnect();});}
        });
    }
    private static Session.ExecResult run(Source s,String command,long timeout)throws Exception{
        return run(s,command,timeout,()->true);
    }
    private static Session.ExecResult run(Source s,String command,long timeout,java.util.function.BooleanSupplier live)throws Exception{
        if(!AndroidCommand.allowed(command))throw new SecurityException();
        if(!live.getAsBoolean())throw new CancellationException();
        String[] argv=command.split(" ");argv[0]="/system/bin/"+argv[0];
        final Process p;
        if(s.su.isEmpty()){
            if(!Shizuku.pingBinder()||Shizuku.getUid()!=s.uid||Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)throw new SecurityException();
            Method m=Shizuku.class.getDeclaredMethod("newProcess",String[].class,String[].class,String.class);m.setAccessible(true);
            p=(Process)m.invoke(null,argv,null,"/");
        }else{
            ProcessBuilder pb=new ProcessBuilder(s.su,"-c",String.join(" ",argv));pb.directory(new File("/"));
            pb.environment().clear();pb.environment().put("PATH","/system/bin:/system/xbin:/sbin");p=pb.start();
        }
        try{
            p.getOutputStream().close();FutureTask<String> out=drain(p.getInputStream()),err=drain(p.getErrorStream());
            FutureTask<Integer> wait=new FutureTask<>(()->p.waitFor());new Thread(wait,"priv-wait").start();
            long until=android.os.SystemClock.elapsedRealtime()+timeout;
            int code;
            while(true){
                if(!live.getAsBoolean())throw new CancellationException();
                long left=until-android.os.SystemClock.elapsedRealtime();if(left<=0)throw new TimeoutException();
                try{code=wait.get(Math.min(200L,left),TimeUnit.MILLISECONDS);break;}catch(TimeoutException slice){/* check grant */}
            }
            return new Session.ExecResult(code,(out.get(2,TimeUnit.SECONDS)+"\n"+err.get(2,TimeUnit.SECONDS)).trim());
        }finally{try{p.destroy();}catch(Throwable ignored){}}
    }
    private static FutureTask<String> drain(InputStream in){
        FutureTask<String> task=new FutureTask<>(()->{try(in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[2048];int n,total=0;while((n=in.read(b))>0){out.write(b,0,Math.min(n,16384-out.size()));total+=n;}
            return out.toString(StandardCharsets.UTF_8.name())+(total>16384?"\n[已截断]":"");
        }});new Thread(task,"priv-output").start();return task;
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
