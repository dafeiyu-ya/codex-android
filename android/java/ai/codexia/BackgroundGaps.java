package ai.codexia;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;

/** Observe unusually late dispatch only during active background work. Uptime excludes
 * deep sleep. A gap is not proof that a vendor froze the app or the network failed. */
final class BackgroundGaps {
    private static final long INTERVAL=15000;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final Runnable sample=this::sample;
    private long due;
    BackgroundGaps(Context app){prefs=app.getSharedPreferences("bg",Context.MODE_PRIVATE);}
    static long delay(long due,long now){return due>0&&now-due>15000?now-due:0;}
    synchronized void watch(boolean on){
        if(on==(due!=0))return;
        if(on){due=SystemClock.uptimeMillis()+INTERVAL;main.postAtTime(sample,due);}
        else{main.removeCallbacks(sample);record(SystemClock.uptimeMillis());due=0;}
    }
    private synchronized void sample(){
        if(due==0)return;
        long now=SystemClock.uptimeMillis();record(now);due=now+INTERVAL;main.postAtTime(sample,due);
    }
    private void record(long now){
        long gap=delay(due,now);if(gap==0)return;
        prefs.edit().putLong("at",System.currentTimeMillis()).putLong("ms",gap)
            .putInt("count",Math.min(10000,prefs.getInt("count",0)+1)).apply();
    }
    synchronized JSONObject snapshot(){return Wire.obj("at",prefs.getLong("at",0),"ms",prefs.getLong("ms",0),
        "count",prefs.getInt("count",0),"vendor",android.os.Build.MANUFACTURER);}
    synchronized boolean clear(){return prefs.edit().remove("at").remove("ms").remove("count").commit();}
}
