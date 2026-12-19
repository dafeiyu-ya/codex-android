package ai.codexia;

import java.util.Set;

/** Direct argv, not a language for arbitrary shell programs. */
final class AndroidCommand {
    static final String NAME="android_exec";
    private static final Set<String> READ=Set.of("id","id -u","wm size","wm density","df -h /data","df -h /system","uptime","getenforce","dumpsys battery","dumpsys thermalservice","dumpsys meminfo ai.codexia","dumpsys cpuinfo ai.codexia","pm list features","pm list libraries","pm path ai.codexia","getprop ro.build.version.sdk","getprop ro.build.version.release","getprop ro.product.model","getprop ro.product.cpu.abi","getprop ro.build.version.security_patch","settings get system screen_brightness","settings get system screen_off_timeout","settings get system accelerometer_rotation","settings get system user_rotation","settings get global low_power");
    static boolean write(String command){
        return command.matches("settings put system (accelerometer_rotation [01]|user_rotation [0-3]|screen_brightness ([1-9]|[1-9][0-9]|1[0-9][0-9]|2[0-4][0-9]|25[0-5])|screen_off_timeout (15000|30000|60000|120000|300000|600000))");
    }
    private static final Set<String> BASIC=Set.of("whoami","uname","uname -a","uname -m","uname -r","nproc","free","free -m","df -h","am get-current-user","am get-config","pm list users","pm list packages -3","pm list packages -s","dumpsys display","dumpsys power","dumpsys diskstats","dumpsys gfxinfo ai.codexia");
    static boolean needsApproval(String cmd){
        return write(cmd)||(!READ.contains(cmd)&&(!BASIC.contains(cmd)||cmd.startsWith("pm ")||cmd.startsWith("dumpsys ")));
    }
    static boolean allowed(String cmd){
        if(cmd==null||cmd.length()>300||!cmd.matches("[a-zA-Z0-9_. /-]+"))return false;
        if(READ.contains(cmd)||write(cmd)||BASIC.contains(cmd))return true;
        String pkg="[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z0-9_]+)+";
        return cmd.matches("(?:pm path|pm has-feature|cmd package path|dumpsys meminfo|dumpsys gfxinfo|am get-standby-bucket) "+pkg)
            ||cmd.matches("getprop ro[.](?:build[.]version|product|soc)[.][a-zA-Z0-9_.-]{1,60}")&&!cmd.contains("serial")
            ||cmd.matches("(?:cat|stat) /proc/(?:cpuinfo|meminfo|uptime|version|loadavg)");
    }
    static String description(){return "Execute one supported system command as the selected Shizuku ADB (UID 2000), Shizuku Root or direct Root (UID 0) identity. Use id -u to verify. Plain argv, no shell syntax. Supported: "+String.join(", ",new java.util.TreeSet<>(READ))+", "+String.join(", ",new java.util.TreeSet<>(BASIC))+". Also: pm path PACKAGE, pm has-feature FEATURE, cmd package path PACKAGE, dumpsys meminfo PACKAGE, dumpsys gfxinfo PACKAGE, am get-standby-bucket PACKAGE, getprop ro.build.version.*, ro.product.*, ro.soc.*, cat/stat /proc/{cpuinfo,meminfo,uptime,version,loadavg}. Sensitive queries and settings put system screen_brightness 1..255, accelerometer_rotation 0|1, user_rotation 0..3, screen_off_timeout 15000|30000|60000|120000|300000|600000 require confirmation.";}
}
