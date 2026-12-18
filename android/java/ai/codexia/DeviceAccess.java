package ai.codexia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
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
    private static int serial;
    private static final int REQUEST=1301;
    DeviceAccess(Context c){}
    private static boolean valid(Source s){
        if(s==null||s!=selected)return false;
        if(!s.su.isEmpty())return true;
        try{return Shizuku.pingBinder()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED&&Shizuku.getUid()==s.uid;}
        catch(Throwable t){return false;}
    }
    private static void message(Context c,String msg){Toast.makeText(c,msg,Toast.LENGTH_LONG).show();}
    private static void choose(Activity a,Source source,Runnable ok){
        if(a.isDestroyed()||a.isFinishing())return;
        selected=source;message(a,"已连接 · "+source.label);ok.run();
    }
    private static void shizuku(Activity a,Runnable ok){
        int seq=++serial;
        try{
            if(!Shizuku.pingBinder()||Shizuku.isPreV11()){message(a,"请先在 Shizuku 中启动服务，再点击疯狂模式。");return;}
            if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){
                int uid=Shizuku.getUid();if(uid!=0&&uid!=2000){message(a,"不支持当前 Shizuku 身份");return;}
                choose(a,new Source(uid==0?"Shizuku · Root":"Shizuku · ADB","",uid,UUID.randomUUID().toString()),ok);return;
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
        IO.execute(()->{boolean ready=valid(selected);UI.post(()->{
            if(a.isFinishing()||a.isDestroyed())return;
            if(ready&&selected!=null){ok.run();return;}
            dialog(a,ok,false);
        });});
    }
    private static void dialog(Activity a,Runnable ok,boolean manage){
        String current=selected==null?"未选择":selected.label;
        String[] choices=manage?new String[]{"Shizuku","Root","断开并清除项目信任"}:new String[]{"Shizuku","Root"};
        new AlertDialog.Builder(a).setTitle("疯狂模式 · "+current).setItems(choices,(d,n)->{
            if(n==0)shizuku(a,ok);
            else if(n==1)new AlertDialog.Builder(a).setTitle("直接使用 Root？").setMessage("系统将向 Pocket CLI 授权。Root 管理器可能按整个应用 UID 记住授权，其他终端和脚本也可能使用它。建议优先使用 Shizuku，或只允许本次。")
                .setNegativeButton("取消",null).setPositiveButton("请求 Root",(x,y)->root(a,ok)).show();
            else new AlertDialog.Builder(a).setTitle("清除全部会话和项目授权？").setMessage("会停止当前交互任务。撤销系统授权请前往 Shizuku 或 Root 管理器。")
                .setNegativeButton("取消",null).setPositiveButton("清除",(x,y)->{
                    serial++;selected=null;WorkspaceGateway.revokeAll();IO.execute(()->{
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
            done.accept(valid(s)&&(expected.isEmpty()||s.lease.equals(expected))?new Session.DeviceInfo(s.lease,s.label,""):null);
        });
    }
    public void execute(String lease,String command,java.util.function.BooleanSupplier live,Consumer<Session.ExecResult> done){
        IO.execute(()->{
            Source s=selected;
            if(!valid(s)||!s.lease.equals(lease)||!live.getAsBoolean()||!AndroidCommand.allowed(command)){
                done.accept(new Session.ExecResult(-1,"授权已失效或命令不受支持"));return;
            }
            try{
                Session.ExecResult r=run(s,command,14000);
                if(!valid(s)||!live.getAsBoolean())done.accept(new Session.ExecResult(-1,"授权已失效"));
                else done.accept(r);
            }catch(Exception e){done.accept(new Session.ExecResult(-1,"命令超时或授权不可用"));}
        });
    }
    private static Session.ExecResult run(Source s,String command,long timeout)throws Exception{
        if(!AndroidCommand.allowed(command))throw new SecurityException();
        String[] argv=command.split(" ");argv[0]="/system/bin/"+argv[0];
        final Process p;
        if(s.su.isEmpty()){
            Method m=Shizuku.class.getDeclaredMethod("newProcess",String[].class,String[].class,String.class);m.setAccessible(true);
            p=(Process)m.invoke(null,argv,null,"/");
        }else{
            ProcessBuilder pb=new ProcessBuilder(s.su,"-c",String.join(" ",argv));pb.directory(new File("/"));
            pb.environment().clear();pb.environment().put("PATH","/system/bin:/system/xbin:/sbin");p=pb.start();
        }
        try{
            p.getOutputStream().close();FutureTask<String> out=drain(p.getInputStream()),err=drain(p.getErrorStream());
            FutureTask<Integer> wait=new FutureTask<>(()->p.waitFor());new Thread(wait,"priv-wait").start();
            int code=wait.get(timeout,TimeUnit.MILLISECONDS);
            return new Session.ExecResult(code,(out.get(2,TimeUnit.SECONDS)+"\n"+err.get(2,TimeUnit.SECONDS)).trim());
        }finally{try{p.destroy();}catch(Throwable ignored){}}
    }
    private static FutureTask<String> drain(InputStream in){
        FutureTask<String> task=new FutureTask<>(()->{try(in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[2048];int n,total=0;while((n=in.read(b))>0){out.write(b,0,Math.min(n,16384-out.size()));total+=n;}
            return out.toString(StandardCharsets.UTF_8.name())+(total>16384?"\n[已截断]":"");
        }});new Thread(task,"priv-output").start();return task;
    }
    public void settings(String screen,Consumer<Boolean> done){
        UI.post(()->{
            MainActivity owner=WorkspaceGateway.visibleActivity();
            if(owner==null){done.accept(false);return;}
            Intent i=switch(screen){
                case "display"->new Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS);
                case "storage"->new Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
                case "battery"->new Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS);
                case "app"->new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+owner.getPackageName()));
                default->null;
            };
            if(i==null){done.accept(false);return;}
            try{owner.startActivity(i);done.accept(true);}catch(RuntimeException e){done.accept(false);}
        });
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
