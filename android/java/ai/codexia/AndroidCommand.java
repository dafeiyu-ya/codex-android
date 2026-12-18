package ai.codexia;

import java.util.Set;

/** Direct argv, not a language for arbitrary shell programs. */
final class AndroidCommand {
    static final String NAME="android_exec";
    private static final Set<String> READ=Set.of("id","id -u","wm size","wm density","df -h /data","df -h /system","uptime","getenforce","dumpsys battery","dumpsys thermalservice","dumpsys meminfo ai.codexia","dumpsys cpuinfo ai.codexia","pm list features","pm list libraries","pm path ai.codexia","getprop ro.build.version.sdk","getprop ro.build.version.release","getprop ro.product.model","getprop ro.product.cpu.abi","getprop ro.build.version.security_patch","settings get system screen_brightness","settings get system screen_off_timeout","settings get system accelerometer_rotation","settings get system user_rotation","settings get global low_power");
    static boolean write(String command){
        return command.matches("settings put system (accelerometer_rotation [01]|user_rotation [0-3]|screen_brightness ([1-9]|[1-9][0-9]|1[0-9][0-9]|2[0-4][0-9]|25[0-5])|screen_off_timeout (15000|30000|60000|120000|300000|600000))");
    }
    static boolean allowed(String cmd){return cmd!=null&&cmd.length()<=120&&cmd.matches("[a-zA-Z0-9_. /-]+")&&(READ.contains(cmd)||write(cmd));}
    static String description(){return "Insane mode: run one supported Android command via the user-selected Shizuku or Root, no shell expressions. Commands: "+String.join(", ",new java.util.TreeSet<>(READ))+". With user confirmation: settings put system screen_brightness 1..255, accelerometer_rotation 0|1, user_rotation 0..3, screen_off_timeout 15000|30000|60000|120000|300000|600000.";}
}
