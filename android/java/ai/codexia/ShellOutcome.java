package ai.codexia;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Presentation only. Raw server status and exit code are retained and sent to the model unchanged. */
final class ShellOutcome {
    private static final Pattern SHELL=Pattern.compile("^(?:/bin/|/usr/bin/)?(?:bash|sh) -l?c (['\"])(.*)\\1$");
    // Conservative: no pipelines, redirection, command substitution or arbitrary prefix commands.
    private static final Pattern RG=Pattern.compile("(?:/usr/bin/)?rg(?: +(?:-[niwF]+|--line-number|--fixed-strings|--ignore-case))* +(?:-- +)?(?:[\\p{L}0-9_./:+-]+|'[\\p{L}0-9_./:+ -]+'|\"[\\p{L}0-9_./:+ -]+\")(?: +[\\p{L}0-9_./+-]+)*");
    private static final Pattern CHECKS=Pattern.compile("^pwd && id && python3 --version && git --version && (.+)$");
    private static final Pattern PROOF=Pattern.compile("/workspace\\nuid=1000\\(user\\) gid=1000\\(user\\)(?: groups=1000\\(user\\))?\\nPython 3\\.\\d+\\.\\d+\\ngit version [0-9.]+$");
    static boolean noMatch(String input,String output,int code){
        if(code!=1||input==null||output==null||input.length()>1200||output.length()>1024)return false;
        String cmd=input.trim();Matcher wrapped=SHELL.matcher(cmd);
        if(wrapped.matches())cmd=wrapped.group(2).trim();
        String text=output.replace("\r\n","\n").trim();
        String locale="/bin/bash: warning: setlocale: LC_ALL: cannot change locale (C.UTF-8)";
        if(text.startsWith(locale))text=text.substring(locale.length()).trim();
        Matcher checks=CHECKS.matcher(cmd);
        if(checks.matches())return PROOF.matcher(text).matches()&&RG.matcher(checks.group(1)).matches();
        return text.isEmpty()&&RG.matcher(cmd).matches();
    }
    private ShellOutcome(){}
}
