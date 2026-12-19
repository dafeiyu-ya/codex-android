package ai.codexia;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.util.Log;
import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static ai.codexia.Wire.obj;

/** Pocket CLI basic tools, adapted for Codex dynamic tools. Android, not model text, owns consent. */
public final class DeviceTools implements Session.BasicAccess {
    static final String TAG = "Pocket CLI";
    static final String PREFS = "devtools";
    static final String CH = "agent";
    static final String[] BASIC = {"device_status", "notify", "clipboard_read", "clipboard_write", "open", "share_file", "app_list"};
    private static final java.util.concurrent.atomic.AtomicInteger noteId = new java.util.concurrent.atomic.AtomicInteger(600);

    // Gateway writes can disable tools, but cannot silently authorize the master switch.
    private static final java.util.concurrent.atomic.AtomicLong approvedUntil=new java.util.concurrent.atomic.AtomicLong();
    public static void userApproved(){approvedUntil.set(android.os.SystemClock.elapsedRealtime()+8000);}
    private final Context app;
    private static final ExecutorService work=Executors.newSingleThreadExecutor();
    DeviceTools(Context c){app=c.getApplicationContext();}
    private static SharedPreferences sp(Context c){return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);}
    private static boolean known(String name){for(String n:BASIC)if(n.equals(name))return true;return false;}
    static boolean on(Context c){return sp(c).getBoolean("on",false);}
    static synchronized JSONObject status(Context c){
        JSONArray tools=new JSONArray();Set<String> off=sp(c).getStringSet("off",Set.of());
        for(String n:BASIC)tools.put(obj("name",n,"enabled",!off.contains(n)));
        return obj("ok",true,"on",on(c),"tools",tools);
    }
    static synchronized JSONObject set(Context c,JSONObject req){
        if(WorkspaceGateway.visibleActivity()==null)return obj("ok",false,"message","请回到应用内操作");
        SharedPreferences prefs=sp(c);SharedPreferences.Editor edit=prefs.edit();
        if(req.length()==1&&req.opt("on") instanceof Boolean){
            if(req.optBoolean("on")&&!on(c)&&approvedUntil.getAndSet(0)<=android.os.SystemClock.elapsedRealtime())return obj("ok",false,"message","请在设备与权限页面确认开启");
            edit.putBoolean("on",req.optBoolean("on"));
        }
        else if(req.length()==2&&known(req.optString("tool"))&&req.opt("enabled") instanceof Boolean){
            Set<String> off=new HashSet<>(prefs.getStringSet("off",Set.of()));
            if(req.optBoolean("enabled"))off.remove(req.optString("tool"));else off.add(req.optString("tool"));
            edit.putStringSet("off",off);
        }else return obj("ok",false,"message","设备工具选项无效");
        if(!edit.commit())return obj("ok",false,"message","无法保存设备设置");
        return status(c);
    }
    public void register(JSONArray tools){
        if(!on(app))return;
        for(String key:BASIC){
            if(!enabled(key))continue;
            JSONObject tool=switch(key){
                case "device_status"->WorkspaceFiles.spec(key,"Read current battery, screen, storage and Android version when asked.");
                case "clipboard_read"->WorkspaceFiles.spec(key,"Read foreground clipboard plain text with explicit confirmation. Do not request secrets.");
                case "clipboard_write"->WorkspaceFiles.spec(key,"Copy the supplied text to Android clipboard with confirmation.","text");
                case "share_file"->WorkspaceFiles.spec(key,"Open Android sharing sheet for an existing regular project file. Relative path. The user selects the destination.","path");
                case "app_list"->WorkspaceFiles.spec(key,"List visible launchable apps by package or label substring. Use empty query for all visible apps.","query");
                case "notify"->WorkspaceFiles.spec(key,"Post a local Android notification with confirmation.","title","text");
                case "open"->WorkspaceFiles.spec(key,"Open an Android UI, never auto-send. kind: url, map, dial, email, sms, calendar_event, share_text, app. Supply JSON string in parameters, e.g. {\"url\":\"https://example.org\"}. Other fields: query, number, to, body, subject, title, description, location, start, end, all_day, text, package.","kind","parameters");
                default->null;
            };
            if(tool!=null)tools.put(tool);
        }
    }
    public boolean enabled(String name){return known(name)&&on(app)&&!sp(app).getStringSet("off",Set.of()).contains(name);}
    public void execute(String name,JSONObject args,String cwd,BooleanSupplier live,Consumer<JSONObject> done){
        work.execute(()->{
            try{
                if(!live.getAsBoolean()||!enabled(name)){done.accept(fail("授权失效或工具已关闭"));return;}
                if(name.equals("share_file")){
                    File root=new File(cwd).getCanonicalFile();String requested=args.getString("path");
                    File target=new File(requested);if(!target.isAbsolute())target=new File(root,requested);
                    File actual=target.getCanonicalFile();
                    if(!actual.getPath().startsWith(root.getPath()+"/")||!target.getAbsolutePath().equals(actual.getPath())||!actual.isFile()){
                        done.accept(fail("只能分享当前项目内的普通文件"));return;
                    }
                    File share=Share.shareable(app,actual);
                    done.accept(onMain(()->{
                        MainActivity owner=WorkspaceGateway.visibleActivity();
                        if(owner==null||!live.getAsBoolean()||!enabled(name))return fail("已离开前台或取消");
                        JSONObject r=Share.send(owner,share,Share.mimeOf(actual));
                        return r.optBoolean("ok")?obj("ok",true,"message","已打开系统分享面板，未确认发送"):r;
                    }));return;
                }
                if(name.equals("app_list")){done.accept(appList(app,args));return;}
                done.accept(onMain(()->{
                    MainActivity owner=WorkspaceGateway.visibleActivity();
                    if(owner==null||!live.getAsBoolean()||!enabled(name))return fail("已离开前台或取消");
                    if(name.equals("open")){
                        JSONObject fields=new JSONObject(args.getString("parameters"));fields.put("kind",args.getString("kind"));return open(owner,fields);
                    }
                    return switch(name){
                        case "device_status"->deviceStatus(owner);
                        case "notify"->notify(owner,args);
                        case "clipboard_read"->clipRead(owner);
                        case "clipboard_write"->clipWrite(owner,args);
                        default->fail("未知设备工具");
                    };
                }));
            }catch(Exception e){done.accept(obj("ok",false,"message","Android 未完成操作："+e.getClass().getSimpleName()));}
        });
    }
    static JSONObject deviceStatus(Context c) throws Exception {
        JSONObject r = new JSONObject().put("ok", true);
        Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) {
            int lv = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            r.put("battery", new JSONObject()
                .put("percent", sc > 0 ? lv * 100 / sc : lv)
                .put("charging", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL)
                .put("temperature_c", bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0));
        }
        PowerManager pm = c.getSystemService(PowerManager.class);
        r.put("screen_on", pm.isInteractive()).put("power_save", pm.isPowerSaveMode());
        r.put("app_in_foreground", (WorkspaceGateway.visibleActivity()!=null));
        JSONObject st = new JSONObject();
        for (String[] d : new String[][]{{"app", c.getFilesDir().getPath()}, {"shared", "/sdcard"}}) {
            try { StatFs fs = new StatFs(d[1]); st.put(d[0] + "_free_gb", Math.round(fs.getAvailableBytes() / 1e8) / 10.0); } catch (Exception ignored) {}
        }
        r.put("storage", st);
        r.put("device", Build.MANUFACTURER + " " + Build.MODEL).put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT);
        return r;
    }

    private static void channel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, Tr.t("Codex 发的通知"), NotificationManager.IMPORTANCE_DEFAULT));
    }

    /** 通知到底能不能出现在通知栏：系统总开关关掉、或这个渠道被用户关成 IMPORTANCE_NONE 时，
     *  notify() 不抛异常、只是静默不显示（BUG-A04） */
    static boolean notifyUsable(boolean enabled, int channelImportance) {
        return enabled && channelImportance != NotificationManager.IMPORTANCE_NONE;
    }

    /** notify 投递前纯判定：能发回 null，否则回明确报错文案（BUG-A04） */
    static String notifyGuardError(boolean enabled, int channelImportance) {
        if (notifyUsable(enabled, channelImportance)) return null;
        if (channelImportance == NotificationManager.IMPORTANCE_NONE && enabled)
            return Tr.t("系统设置里关掉了「Codex 发的通知」这个通知类别");
        return Tr.t("系统设置里关掉了本应用的通知");
    }
    private static int channelImportance(NotificationManager nm) {
        NotificationChannel ch = nm.getNotificationChannel(CH);
        return ch == null ? NotificationManager.IMPORTANCE_DEFAULT : ch.getImportance();
    }

    /** 统一的通知投递前检查：能用回 null，否则回一条给调用方的失败结果（不自动改系统设置 / 通知权限） */
    private static JSONObject notifyBlocked(Context c) throws Exception {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        String err = notifyGuardError(nm.areNotificationsEnabled(), channelImportance(nm));
        return err == null ? null : fail(err);
    }

    private static JSONObject notify(Context c, JSONObject a) throws Exception {
        String title = a.optString("title", "").trim(), text = a.optString("text", "").trim();
        if (title.isEmpty() && text.isEmpty()) return fail(Tr.t("title 和 text 至少给一个"));
        channel(c);
        JSONObject blocked = notifyBlocked(c);
        if (blocked != null) return blocked;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        PendingIntent pi = PendingIntent.getActivity(c, 60, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int id = noteId.getAndIncrement();
        nm.notify(id, new Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title.isEmpty() ? "Codex" : clip(title, 200))
            .setContentText(clip(text, 1000))
            .setStyle(new Notification.BigTextStyle().bigText(clip(text, 4000)))
            // 锁屏上只露「Codex」，正文解锁后才看得到（审查 10-29 第六份 低3）
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(new Notification.Builder(c, CH).setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Codex").build())
            .setContentIntent(pi).setAutoCancel(true).build());
        return new JSONObject().put("ok", true).put("id", id);
    }

    /** 剪贴板要在主线程碰 */
    private static <T> T onMain(java.util.concurrent.Callable<T> f) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return f.call();
        AtomicReference<T> out = new AtomicReference<>();
        AtomicReference<Exception> err = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        // 0 排着 / 1 已开始 / 2 已作废。超时时还没开始的作废掉（审查 #107 09-013）：以前只是不等了，
        // 主线程闲下来照样执行，工具已经报了错、剪贴板却在之后被写了
        java.util.concurrent.atomic.AtomicInteger st = new java.util.concurrent.atomic.AtomicInteger();
        new Handler(Looper.getMainLooper()).post(() -> {
            if (!st.compareAndSet(0, 1)) return;
            try { out.set(f.call()); } catch (Exception e) { err.set(e); }
            done.countDown();
        });
        if (!done.await(5, TimeUnit.SECONDS)) {
            if (st.compareAndSet(0, 2)) throw new Exception("timeout");
            // 已经在主线程上跑了：等它跑完，结果照实报
            if (!done.await(10, TimeUnit.SECONDS)) throw new Exception("timeout");
        }
        if (err.get() != null) throw err.get();
        return out.get();
    }

    static JSONObject clipRead(Context c) throws Exception {
        String s = onMain(() -> {
            ClipboardManager cm = c.getSystemService(ClipboardManager.class);
            ClipData d = cm.getPrimaryClip();
            if (d == null || d.getItemCount() == 0) return null;
            CharSequence t = d.getItemAt(0).getText();
            return t == null ? "" : t.toString();
        });
        // 安卓 10 起，应用不在前台读不到剪贴板（系统直接给 null）
        if (s == null||s.isEmpty()) return fail((WorkspaceGateway.visibleActivity()!=null) ? Tr.t("剪贴板是空的") : Tr.t("安卓不让后台应用读剪贴板：要读的话，请用户先切回 Pocket CLI"));
        return new JSONObject().put("ok", true).put("text", clip(s, 20000));
    }

    static JSONObject clipWrite(Context c, JSONObject a) throws Exception {
        String text = a.optString("text", "");
        // 剪贴板走 Binder，内容过大系统直接抛异常；也别让一段巨量文字把剪贴板占住（审查 10-30 第九份 安卓低12）
        if (text.length() > 200000) return fail(Tr.f("太长了（{0} 字），剪贴板一次最多放 20 万字", text.length()));
        onMain(() -> { c.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Codex", text)); return null; });
        return new JSONObject().put("ok", true).put("chars", text.length());
    }

    private static JSONObject appList(Context c, JSONObject a) throws Exception {
        String q = a.optString("query", "").toLowerCase();
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> l = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : l) {
            String pkg = ri.activityInfo.packageName, label = String.valueOf(ri.loadLabel(pm));
            if (!seen.add(pkg)) continue;
            if (!q.isEmpty() && !pkg.toLowerCase().contains(q) && !label.toLowerCase().contains(q)) continue;
            if(out.length()>=150)break;
            out.put(new JSONObject().put("label", clip(label,100)).put("package", pkg));
        }
        return obj("ok",true,"apps",out,"limited",out.length()>=150,"scope","Android-visible launchable apps only");
    }

    private static boolean isValidPort(String port) {
        if (port == null || port.isEmpty() || port.length() > 5) return false;
        int val = 0;
        for (int i = 0; i < port.length(); i++) {
            char pc = port.charAt(i);
            if (pc < '0' || pc > '9') return false;
            val = val * 10 + (pc - '0');
        }
        return val >= 1 && val <= 65535;
    }

    /** 纯 Java 侧严格校验 http/https 地址（供安卓与桌面 JVM 单元测试共用）：
     *  禁空白与控制字符、只收 http/https、禁内嵌凭据（user:pass@host）与反斜杠/%编码混淆、要求非空有效主机与合法端口。 */
    static boolean isSafeHttpUrl(String u) {
        if (u == null || u.isEmpty()) return false;
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c <= 0x20 || c == 0x7f || Character.isWhitespace(c)) return false;
        }
        int sep = u.indexOf("://");
        if (sep <= 0) return false;
        String scheme = u.substring(0, sep);
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) return false;
        int authStart = sep + 3;
        int authEnd = u.length();
        for (int i = authStart; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c == '/' || c == '?' || c == '#') { authEnd = i; break; }
            if (c == '\\' || c == '%') return false;
        }
        String auth = u.substring(authStart, authEnd);
        if (auth.isEmpty() || auth.indexOf('@') >= 0) return false;
        String host;
        if (auth.charAt(0) == '[') {
            int rb = auth.indexOf(']');
            if (rb <= 1) return false;
            for (int i = 1; i < rb; i++) {
                char hc = auth.charAt(i);
                boolean hex = (hc >= '0' && hc <= '9') || (hc >= 'a' && hc <= 'f') || (hc >= 'A' && hc <= 'F');
                if (!hex && hc != ':' && hc != '.') return false;
            }
            host = auth.substring(0, rb + 1);
            if (rb + 1 < auth.length()) {
                if (auth.charAt(rb + 1) != ':' || !isValidPort(auth.substring(rb + 2))) return false;
            }
        } else {
            int colon = auth.indexOf(':');
            host = colon >= 0 ? auth.substring(0, colon) : auth;
            if (colon >= 0 && !isValidPort(auth.substring(colon + 1))) return false;
        }
        return !host.isEmpty() && !".".equals(host);
    }

    /** 严格校验 http/https 地址：禁空白与控制字符、要求非空有效主机、禁内嵌凭据（user:pass@host） */
    static Uri safeHttpUri(String u) {
        if (!isSafeHttpUrl(u)) return null;
        Uri uri = Uri.parse(u);
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) return null;
        if (uri.getUserInfo() != null) return null;
        String auth = uri.getEncodedAuthority();
        if (auth != null && auth.indexOf('@') >= 0) return null;
        String host = uri.getHost();
        if (host == null || host.isEmpty() || ".".equals(host)) return null;
        return uri;
    }

    /** 固定几类「打开并预填」：不收任意 action，免得模型拼出拨打、静默发送之类的东西 */
    private static JSONObject open(Context c, JSONObject a) throws Exception {
        String kind = a.optString("kind");
        Intent i;
        String what;
        switch (kind) {
            case "url": {
                Uri uri = safeHttpUri(a.optString("url"));
                if (uri == null) return fail(Tr.t("url 只收 http / https"));
                i = new Intent(Intent.ACTION_VIEW, uri); what = uri.getScheme() + "://" + uri.getHost(); break;
            }
            case "map":
                i = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.optString("query"))));
                what = a.optString("query"); break;
            case "dial":       // 只把号码填进拨号盘，打不打由用户按
                i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(a.optString("number"))));
                what = a.optString("number"); break;
            case "email":
                i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(a.optString("to"), "@,.+-_")))
                    .putExtra(Intent.EXTRA_SUBJECT, a.optString("subject")).putExtra(Intent.EXTRA_TEXT, a.optString("body"));
                what = a.optString("to"); break;
            case "sms":
                i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(a.optString("number"))))
                    .putExtra("sms_body", a.optString("body"));
                what = a.optString("number"); break;
            case "calendar_event": {
                i = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, a.optString("title"))
                    .putExtra(CalendarContract.Events.DESCRIPTION, a.optString("description"))
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, a.optString("location"))
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, a.optBoolean("all_day", false));
                long b = time(a.optString("start")), e = time(a.optString("end"));
                if (b > 0) i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, b);
                if (e > 0) i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e);
                what = a.optString("title"); break;
            }
            case "share_text":
                i = Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.optString("text")), null);
                what = Tr.t("分享文字"); break;
            case "app": {
                i = c.getPackageManager().getLaunchIntentForPackage(a.optString("package"));
                if (i == null) return fail(Tr.t("没装这个应用，或者它没有启动入口：") + a.optString("package"));
                what = a.optString("package"); break;
            }
            default:
                return fail(Tr.t("kind 只能是 url / map / dial / email / sms / calendar_event / share_text / app"));
        }
        return launch(c, i, what);
    }

    private static long time(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Exception ignored) {}
        try { return java.time.LocalDateTime.parse(s).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(); } catch (Exception ignored) {}
        try { return java.time.LocalDate.parse(s).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(); } catch (Exception ignored) {}
        return 0;
    }
    private static JSONObject launch(Context c,Intent i,String what)throws Exception{
        try{c.startActivity(i);return obj("ok",true,"shown","opened","message","已打开系统界面，不表示已发送或保存");}
        catch(ActivityNotFoundException e){return fail("没有可处理该请求的应用");}
    }
    private static String clip(String s, int n) { return s == null ? "" : s.length() > n ? s.substring(0, n) + "…" : s; }
    private static JSONObject fail(String m) throws Exception { return new JSONObject().put("ok", false).put("message", m); }
}
