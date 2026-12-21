package ai.codexia;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Presentation only. Raw server status and exit code are retained and sent to the model unchanged. */
final class ShellOutcome {
    private static final Pattern SHELL=Pattern.compile("^(?:(?:[A-Za-z0-9_./+-]+/)?(?:bash|sh)) -l?c (['\"])(.*)\\1$");
    // Conservative: no pipelines, redirection, command substitution or arbitrary prefix commands.
    private static final Pattern RG=Pattern.compile("(?:[A-Za-z0-9_./+-]+/)?rg(?: +(?:-[niwF]+|--line-number|--fixed-strings|--ignore-case))* +(?:-- +)?(?:[\\p{L}0-9_./:+-]+|'[\\p{L}0-9_./:+ -]+'|\"[\\p{L}0-9_./:+ -]+\")(?: +[\\p{L}0-9_./+-]+)*");
    static boolean noMatch(String input,String output,int code){
        if(code!=1||input==null||output==null||input.length()>1200||output.length()>1024)return false;
        String cmd=input.trim();Matcher wrapped=SHELL.matcher(cmd);
        if(wrapped.matches())cmd=wrapped.group(2).trim();
        String text=output.replace("\r\n","\n").trim();
        String locale="/bin/bash: warning: setlocale: LC_ALL: cannot change locale (C.UTF-8)";
        if(text.startsWith(locale))text=text.substring(locale.length()).trim();
        return text.isEmpty()&&RG.matcher(cmd).matches();
    }
    private ShellOutcome(){}
}
