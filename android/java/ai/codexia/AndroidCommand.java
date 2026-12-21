package ai.codexia;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** One immutable Android argv. The approval preview and both transports use the same tokens. */
final class AndroidCommand {
    static final String NAME="android_exec";
    private static final String BIN="/system/bin/";
    private static final Set<String> BASIC=Set.of(
        "id","id -u","id -g","whoami","uname","uname -a","uname -m","uname -r","nproc","uptime",
        "free","free -m","df -h","df -h /data","df -h /system","getenforce","wm size","wm density",
        "am get-current-user","am get-config","pm list features","pm list libraries",
        "dumpsys battery","dumpsys thermalservice","dumpsys meminfo ai.codexia","dumpsys cpuinfo ai.codexia",
        "pm path ai.codexia","settings get system screen_brightness","settings get system screen_off_timeout",
        "settings get system accelerometer_rotation","settings get system user_rotation","settings get global low_power");
    private static final Set<String> PROPERTIES=Set.of("ro.build.version.sdk","ro.build.version.release",
        "ro.build.version.security_patch","ro.product.model","ro.product.cpu.abi","ro.product.cpu.abilist",
        "ro.soc.model","ro.soc.manufacturer","ro.product.manufacturer","ro.build.version.codename");
    // This tool is for system programs, not a shell, nested privilege broker or arbitrary script runtime.
    private static final Set<String> INDIRECT=Set.of("sh","mksh","bash","ash","dash","zsh","su","sudo","adb",
        "toybox","toolbox","busybox","env","xargs","run-as","exec","nohup","setsid","nice","timeout","chroot",
        "nsenter","linker","linker64","app_process","app_process32","app_process64","dalvikvm","dalvikvm32","dalvikvm64",
        "runcon","setpriv","logwrapper","strace","gdb","gdbserver","lldb-server","nc","netcat","telnetd","sshd",
        "time","taskset","flock","ionice","chrt","watch","unshare","prlimit","stdbuf","script","awk","gawk","nawk");
    private final List<String> args;
    private final boolean review;
    private AndroidCommand(List<String> parts){
        args=List.copyOf(parts);
        // Never classify a single quoted argument with spaces as a sequence of approved flags.
        boolean simple=true;
        for(String a:args)if(a.isEmpty()||a.indexOf(' ')>=0){simple=false;break;}
        review=!(simple&&(BASIC.contains(String.join(" ",args))
            ||args.size()==2&&program().equals("getprop")&&PROPERTIES.contains(args.get(1))));
    }
    static AndroidCommand parse(String raw){
        if(raw==null||raw.isEmpty()||raw.length()>2048)throw new IllegalArgumentException("单条命令需为 1–2048 个字符");
        List<String> words=new ArrayList<>();StringBuilder word=new StringBuilder();
        char quote=0;boolean started=false;
        for(int i=0;i<raw.length();){
            int cp=raw.codePointAt(i);i+=Character.charCount(cp);
            int kind=Character.getType(cp);
            if(Character.isISOControl(cp)||kind==Character.FORMAT||kind==Character.SURROGATE
                    ||kind==Character.LINE_SEPARATOR||kind==Character.PARAGRAPH_SEPARATOR
                    ||cp!=' '&&(Character.isWhitespace(cp)||Character.isSpaceChar(cp))
                    ||Character.getDirectionality(cp)==Character.DIRECTIONALITY_RIGHT_TO_LEFT
                    ||Character.getDirectionality(cp)==Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)
                throw new IllegalArgumentException("命令含换行、不可见字符或不支持的文字方向");
            if(quote!=0){
                if(cp==quote){quote=0;continue;}
                if(quote=='"'&&(cp=='$'||cp=='`'||cp=='\\'))throw new IllegalArgumentException("不支持变量、命令替换或反斜杠转义");
            }else if(cp==' '){
                if(started){words.add(word.toString());word.setLength(0);started=false;}continue;
            }else if(cp=='\''||cp=='"'){
                quote=(char)cp;started=true;continue;
            }else if(";&|<>`$\\(){}*?[]~#".indexOf(cp)>=0){
                throw new IllegalArgumentException("仅支持单个系统命令，不支持管道、重定向、通配或命令拼接");
            }
            started=true;word.appendCodePoint(cp);
        }
        if(quote!=0)throw new IllegalArgumentException("命令引号未闭合");
        if(started)words.add(word.toString());
        if(words.isEmpty()||words.size()>96)throw new IllegalArgumentException("需要一个程序和不超过 95 个参数");
        String name=words.get(0);if(name.startsWith(BIN))name=name.substring(BIN.length());
        if(!name.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}")||INDIRECT.contains(name))
            throw new IllegalArgumentException(Prompts.feedbackAndroidSingleCommand());
        if("find".equals(name)){
            for(int k=1;k<words.size();k++){
                String a=words.get(k);
                if("-exec".equals(a)||"-execdir".equals(a)||"-ok".equals(a)||"-okdir".equals(a))
                    throw new IllegalArgumentException(Prompts.feedbackAndroidSingleCommand());
            }
        }
        if("tar".equals(name)){
            for(int k=1;k<words.size();k++){
                String a=words.get(k);
                if("-I".equals(a)||a.startsWith("--checkpoint-action")||a.startsWith("--to-command")||a.startsWith("--use-compress-program"))
                    throw new IllegalArgumentException(Prompts.feedbackAndroidSingleCommand());
            }
        }
        words.set(0,name);return new AndroidCommand(words);
    }
    String program(){return args.get(0);}
    String[] argv(){String[] a=args.toArray(new String[0]);a[0]=BIN+program();return a;}
    boolean needsApproval(){return review;}
    String label(){return review?program():String.join(" ",args);}
    private static String quote(String arg){return "'"+arg.replace("'","'\\''")+"'";}
    String display(){
        StringBuilder s=new StringBuilder();
        for(String a:argv()){
            if(s.length()>0)s.append(' ');
            s.append(a.matches("[a-zA-Z0-9_./:+,@%=-]+")?a:quote(a));
        }
        return s.toString();
    }
    /** su accepts one command string. Quote every argument even if it was quoted in the input. */
    String rootExec(){
        StringBuilder s=new StringBuilder("exec");
        for(String arg:argv())s.append(' ').append(quote(arg));return s.toString();
    }
    static String output(String out,String err){
        if(err.isBlank())return out;
        return (out.isEmpty()?"":out+(out.endsWith("\n")?"":"\n"))+"[stderr]\n"+err;
    }
    static String cardLabel(String raw){
        try{return parse(raw).label();}catch(IllegalArgumentException invalid){return "Android";}
    }
    static String description(){return Prompts.toolsAndroidExecutePrivilegedCommand();}
}
