package ai.codexia;

import java.util.Arrays;
import java.util.List;

/** Pure argument, consent and result contracts. No process or privileged service is started. */
public final class AndroidCommandContract {
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    public static void main(String[] args){
        for(String raw:List.of("id -u","   /system/bin/id    -u  ","wm size","getprop ro.build.version.sdk","uname -a"))
            check(!AndroidCommand.parse(raw).needsApproval(),"unexpected approval for basic query");
        for(String raw:List.of("wm help","settings get global animator_duration_scale","dumpsys display","pm list packages -3",
                "settings put system screen_brightness 120","pm 'list features'","id ''","getprop ro.product.model extra"))
            check(AndroidCommand.parse(raw).needsApproval(),"unexpected auto-approval");
        for(String raw:List.of("","  ","id ; id","id && id","id | wc","id > a","id\nwhoami","id\t-u","id \u202e-u",
                "id \u200b-u","sh -c id","su -c id","../id","/system/bin/../bin/id","/system/bin/sh -c id","id $(id)","id `id`",
                "echo 'unclosed","id \u0000","a".repeat(2049),"id"+" -u".repeat(96))){
            try{AndroidCommand.parse(raw);throw new AssertionError("unexpected syntax accepted");}catch(IllegalArgumentException ok){}
        }
        AndroidCommand c=AndroidCommand.parse("echo \"Hannah's notes\" '文件 1' ''");
        String[] before=c.argv();check(Arrays.equals(before,new String[]{"/system/bin/echo","Hannah's notes","文件 1",""}),"argv boundaries");
        before[0]="other";check(c.program().equals("echo")&&c.argv()[0].equals("/system/bin/echo"),"mutated command");
        check(c.rootExec().equals("exec '/system/bin/echo' 'Hannah'\\''s notes' '文件 1' ''"),"root quoting");
        check(c.display().equals("/system/bin/echo 'Hannah'\\''s notes' '文件 1' ''"),"visible arguments");
        check(AndroidCommand.cardLabel("echo 'sensitive argument'").equals("echo"),"card exposed reviewed args");
        check(AndroidCommand.output("out\n","err").equals("out\n[stderr]\nerr"),"stderr tag");
        check(AndroidCommand.output("0\n","").equals("0\n"),"identity output");
        System.out.println("PASS Android system argv, approval boundary, immutability, quoting, display and stream formatting");
    }
}
