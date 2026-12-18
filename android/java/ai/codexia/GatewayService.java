package ai.codexia;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** User-started, non-exported native workbench service. Never boots a new chat or login. */
public final class GatewayService extends Service {
    private static final String CHANNEL="pocket-workspace";
    private static final int ID=79;
    static volatile boolean active;
    static void toggle(Context ctx){
        Intent i=new Intent(ctx,GatewayService.class);
        if(active)ctx.stopService(i);else ctx.startForegroundService(i);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null||"stop".equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"本地工作台",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,ID+1,new Intent(this,GatewayService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_bolt).setContentTitle("Pocket CLI · 后台工作台")
            .setContentText("终端与本机会话保持运行 · 点按返回").setOngoing(true).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE).addAction(new Notification.Action.Builder(null,"停止常驻",stop).build()).build();
        try {
            if(Build.VERSION.SDK_INT>=34)startForeground(ID,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID,n);
            active=true;
        }catch(RuntimeException denied){stopSelf();android.widget.Toast.makeText(this,"系统未允许后台常驻",android.widget.Toast.LENGTH_LONG).show();}
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){active=false;stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();}
}
