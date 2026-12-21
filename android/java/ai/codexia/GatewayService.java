package ai.codexia;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.CopyOnWriteArraySet;

/** Same-process foreground lease only. Never boots a chat, reinstalls tools or restarts itself. */
public final class GatewayService extends Service {
    private static final String CHANNEL="pocket-workspace";
    private static final int ID=79;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final BackgroundLease lease=new BackgroundLease();
    private static final CopyOnWriteArraySet<Runnable> listeners=new CopyOnWriteArraySet<>();
    private static BackgroundLease.Work work=BackgroundLease.Work.NONE;
    private static GatewayService service;
    private static boolean starting,denied;
    private int lastStart;
    private long pendingProbe;
    private final Runnable checkIdle=this::checkIdle;
    static boolean active(){return lease.manual()&&service!=null;}
    static boolean pending(){return starting&&lease.manual();}
    static boolean denied(){return denied;}
    static void observe(Runnable listener,boolean on){if(on)listeners.add(listener);else listeners.remove(listener);}
    private static void changed(){for(Runnable r:listeners)r.run();}
    static void manual(Context c,boolean on){
        if(on&&WorkspaceGateway.visibleActivity()==null){denied=true;changed();return;}
        lease.manual(on);denied=false;apply(c.getApplicationContext());
    }
    static void installing(Context c,boolean on){
        Context app=c.getApplicationContext();
        MAIN.post(()->{lease.install(on);apply(app);});
    }
    static void gatewayLost(){
        work=BackgroundLease.Work.NONE;lease.manual(false);
        if(service!=null)apply(service);else changed();
    }
    static void returned(){lease.returned();if(service!=null)service.scheduleIdle();}
    static void update(BackgroundLease.Work next,long probe){
        GatewayService owner=service;
        if(probe>0&&(owner==null||owner.pendingProbe!=probe))return;
        boolean different=!work.equals(next);work=next;
        if(owner==null)return;
        if(probe>0){
            owner.pendingProbe=0;
            if(lease.releaseIdle(probe,work)){apply(owner);return;}
        }
        if(different)owner.refresh();
        if(different||probe>0)owner.scheduleIdle();
    }
    private static void apply(Context app){
        if(service!=null){
            if(!lease.wanted())service.release();
            else{service.refresh();service.scheduleIdle();}
        }else if(lease.wanted()&&!starting){
            starting=true;
            try{
                if(app.startForegroundService(new Intent(app,GatewayService.class))==null)throw new IllegalStateException();
            }catch(RuntimeException blocked){starting=false;denied=true;lease.denied();}
        }
        changed();
    }
    private Notification notification(){
        PendingIntent open=PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        String status=lease.installing()?Tr.t("正在安装开发工具包"):work.waiting()?Tr.t("Codex · 等待确认"):
            work.installing()?Tr.t("正在处理开发组件"):
            work.running()+work.queued()+work.terminals()>0?Tr.f("运行 {0} · 排队 {1} · 终端 {2}",work.running(),work.queued(),work.terminals()):Tr.t("工作台空闲 · 点按返回");
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(Tr.t("Pocket CLI · 后台工作台")).setContentText(status).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(false).setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE);
        if(lease.manual()){
            PendingIntent stop=PendingIntent.getService(this,ID+1,new Intent(this,GatewayService.class).setAction("stop:"+lease.manualId()),PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(null,Tr.t("停止常驻"),stop).build());
        }
        return b.build();
    }
    private void refresh(){
        try{getSystemService(NotificationManager.class).notify(ID,notification());}catch(RuntimeException ignored){}
    }
    private void scheduleIdle(){
        MAIN.removeCallbacks(checkIdle);pendingProbe=0;
        if(service==this&&lease.removed()&&!lease.installing()&&work.running()==0&&work.terminals()==0)
            MAIN.postDelayed(checkIdle,work.busy()?15000:3500);
    }
    private void checkIdle(){
        if(service!=this||!lease.removed())return;
        if(WorkspaceGateway.visibleActivity()!=null){returned();return;}
        long probe=lease.probe();if(probe==0)return;
        pendingProbe=probe;
        // A missing response is not permission to stop a running job.
        MAIN.postDelayed(checkIdle,15000);
        WorkspaceGateway.probeWork(probe);
    }
    private void release(){
        MAIN.removeCallbacks(checkIdle);pendingProbe=0;
        if(service==this)service=null;
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(lastStart);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        lastStart=id;starting=false;
        if(intent!=null&&("stop:"+lease.manualId()).equals(intent.getAction()))lease.manual(false);
        boolean explicitStart=intent!=null&&intent.getAction()==null;
        if(!lease.wanted()&&!explicitStart){release();changed();return START_NOT_STICKY;}
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,Tr.t("本地工作台"),NotificationManager.IMPORTANCE_LOW));
            Notification n=notification();
            if(Build.VERSION.SDK_INT>=34)startForeground(ID,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID,n);
            service=this;denied=false;
            if(lease.wanted())scheduleIdle();else release();
        }catch(RuntimeException blocked){denied=true;lease.denied();release();}
        changed();return START_NOT_STICKY;
    }
    @Override public void onTaskRemoved(Intent root){
        if(root==null||root.getComponent()==null||MainActivity.class.getName().equals(root.getComponent().getClassName())){
            lease.swiped();scheduleIdle();
        }
        super.onTaskRemoved(root);
    }
    @Override public void onDestroy(){
        MAIN.removeCallbacks(checkIdle);
        if(service==this){service=null;lease.denied();stopForeground(STOP_FOREGROUND_REMOVE);changed();}
        super.onDestroy();
    }
}
