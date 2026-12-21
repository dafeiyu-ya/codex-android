package ai.codexia;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** Small, closed list of native operations for the original signed settings clients. No command runner. */
final class WorkbenchActions {
    private final Context app;
    private final Env env;
    private final NotificationManager manager;
    private final PendingIntent open;
    private final WorkIsland island;
    private final BackgroundGaps gaps;
    private final SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final String CHANNEL="workspace-tasks";
    private static final int NOTICE=83,ASK_NOTICE=84;
    WorkbenchActions(Context c,Env env){
        this.env=env;this.app=c.getApplicationContext();
        manager=app.getSystemService(NotificationManager.class);
        prefs=app.getSharedPreferences("notify",0);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"任务通知",NotificationManager.IMPORTANCE_DEFAULT));
        open=PendingIntent.getActivity(app,NOTICE,new Intent(app,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        island=new WorkIsland(app,manager,prefs);
        gaps=new BackgroundGaps(app);Battery.watch(app);
    }
    private boolean inForeground,closed,running,asking;
    synchronized void work(int count,boolean waiting){
        if(closed)return;
        running=count>0;gaps.watch(running&&!inForeground);
        if(!waiting)clearQuestion();
    }
    synchronized void clearQuestion(){if(asking){manager.cancel(ASK_NOTICE);asking=false;}}
    synchronized void close(){closed=true;gaps.watch(false);if(inForeground){inForeground=false;Battery.foreground(false);}worker.shutdownNow();island.cancel();manager.cancel(NOTICE);manager.cancel(ASK_NOTICE);}
    synchronized void foreground(boolean on){if(closed)return;if(inForeground!=on){inForeground=on;Battery.foreground(on);gaps.watch(running&&!on);}if(on){manager.cancel(NOTICE);clearQuestion();}}
    void frame(JSONObject f){if(f!=null)island.render(f,open);}
    synchronized void notifyTask(boolean ask){
        if(closed||inForeground||!prefs.getBoolean(ask?"ask":"done",false)||!manager.areNotificationsEnabled())return;
        try{
            if(ask&&asking)return;
            manager.notify(ask?ASK_NOTICE:NOTICE,new Notification.Builder(app,CHANNEL).setSmallIcon(R.drawable.ic_bolt)
                .setContentTitle(Tr.t(ask?"Codex · 等待确认":"Codex · 本轮已结束")).setContentText(Tr.t("点按返回工作台"))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build());
            if(ask)asking=true;
        }catch(RuntimeException ignored){}
    }
    void handle(JSONObject message,Consumer<JSONObject> send){
        String op=message.optString("action"),id=message.optString("id");
        JSONObject args=message.optJSONObject("args");
        Runnable task=()->{
            JSONObject result;
            try {result=run(op,args==null?new JSONObject():args);}
            catch(Exception e){result=obj("ok",false,"message","操作失败："+e.getClass().getSimpleName());}
            send.accept(obj("op","nativeReply","id",id,"result",result));
        };
        if(op.equals("open_app_settings")||op.equals("island_promo_settings")||op.equals("notify_settings")){
            new android.os.Handler(android.os.Looper.getMainLooper()).post(task);return;
        }
        if(op.equals("freeze_ack")||op.equals("share_logs")||op.equals("upd_verify")||op.equals("dev_set")||op.equals("priv_status")||op.equals("mem_status"))worker.execute(task);else task.run();
    }
    private void requestNotifications(){
        if(android.os.Build.VERSION.SDK_INT<33 || manager.areNotificationsEnabled())return;
        MainActivity a=WorkspaceGateway.visibleActivity();
        if(a!=null)a.runOnUiThread(()->{
            if(a.isDestroyed()||a.isFinishing())return;
            a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},572);
        });
    }
    private JSONObject supportInfo(){
        return obj("ok",true,"version",Pins.APP_VERSION,"cli",Pins.VERSION,"android",android.os.Build.VERSION.RELEASE,
            "sdk",android.os.Build.VERSION.SDK_INT,"model",android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL,"abi",android.os.Build.SUPPORTED_ABIS[0]);
    }
    private JSONObject run(String op,JSONObject args) throws Exception {
        switch(op){
            case "support_info":return supportInfo();
            case "share_logs":{
                if(WorkspaceGateway.visibleActivity()==null)return obj("ok",false,"message","请先返回前台");
                java.io.File dir=new java.io.File(env.files,"cache/share");
                if(!dir.isDirectory()&&!dir.mkdirs())return obj("ok",false,"message","无法创建分享目录");
                if(!dir.getCanonicalFile().equals(new java.io.File(env.files.getCanonicalFile(),"cache/share")))return obj("ok",false,"message","目录异常");
                java.io.File out=java.io.File.createTempFile("pocket-support-",".zip",dir);
                try(java.util.zip.ZipOutputStream z=new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(out))){
                    JSONObject report=supportInfo().put("pass",args.optInt("pass")).put("fail",args.optInt("fail")).put("tested",args.optBoolean("tested"));
                    z.putNextEntry(new java.util.zip.ZipEntry("environment.json"));z.write(report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));z.closeEntry();
                }
                MainActivity owner=WorkspaceGateway.visibleActivity();if(owner==null)return obj("ok",false,"message","请先返回前台");
                Share.guard(app,out);return Share.send(app,out,"application/zip");
            }
            case "dev_status":return DeviceTools.status(app);
            case "dev_set":return DeviceTools.set(app,args);
            case "priv_status":return DeviceAccess.info(app).put("frozen",gaps.snapshot());
            case "freeze_ack":return obj("ok",gaps.clear(),"frozen",gaps.snapshot());
            case "priv_audit":return DeviceAccess.auditInfo();
            case "mem_status":{
                android.app.ActivityManager.MemoryInfo m=new android.app.ActivityManager.MemoryInfo();
                app.getSystemService(android.app.ActivityManager.class).getMemoryInfo(m);
                return obj("ok",true,"mem",obj("total",m.totalMem,"available",m.availMem),"message",m.lowMemory?"系统内存紧张":"系统内存正常");
            }
            case "battery":return Battery.snapshot(app);
            case "upd_native_status":return SignedUpdates.status();
            case "upd_check_app":SignedUpdates.check();return SignedUpdates.status();
            case "upd_verify":{
                Installer ins=new Installer(env,new Installer.Progress(){
                    public void step(String s){} public void bytes(long done,long total){}
                });
                JSONObject r=ins.verifyDevkit(true);
                if(!r.optBoolean("manifest"))return obj("ok",false,"message","工具包缺少校验清单");
                boolean ok=r.optInt("missing")==0&&r.optInt("changed")==0;
                String msg="已核对 "+r.optInt("total")+" 项 · 缺失 "+r.optInt("missing")+" · 变动 "+r.optInt("changed");
                Ledger.add(env,"verify",ok,msg,r);
                return obj("ok",true,"message",msg,"verify",r);
            }
            case "island_status":return island.status();
            case "island_set":island.set(args);return island.status();
            case "island_preview":requestNotifications();return island.preview(open);
            case "notify_status":case "notify_set":{
                if("notify_set".equals(op))for(String k:new String[]{"ask","done"})if(args.has(k))prefs.edit().putBoolean(k,args.optBoolean(k)).apply();
                boolean ch=manager.getNotificationChannel(CHANNEL).getImportance()!=NotificationManager.IMPORTANCE_NONE;
                if("notify_set".equals(op)&&(args.optBoolean("done")||args.optBoolean("ask")))requestNotifications();
                return obj("ok",true,"system",manager.areNotificationsEnabled(),"chAsk",ch,"chDone",ch,
                    "ask",prefs.getBoolean("ask",false),"done",prefs.getBoolean("done",false));
            }
            case "open_app_settings":case "island_promo_settings":case "notify_settings":{
                MainActivity a=WorkspaceGateway.visibleActivity();
                if(a==null)return obj("ok",false,"message","请回到前台再试");
                try{
                    if(op.equals("island_promo_settings"))island.openPromoSettings();
                    else if(op.equals("notify_settings"))a.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,app.getPackageName()));
                    else a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+app.getPackageName())));
                    return obj("ok",true);
                }catch(RuntimeException ignored){return obj("ok",false,"message","无法打开系统设置");}
            }
            default:return obj("ok",false,"message","不支持此操作");
        }
    }
}
