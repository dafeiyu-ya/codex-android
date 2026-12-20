package ai.codexia;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static ai.codexia.Wire.obj;

/** The only MCP information returned to the UI is a typed status and a bounded tool inventory. */
final class McpRuntime {
    private McpRuntime() {}
    static JSONObject prepare(JSONObject requested,Map<String,String> nativeTools,String cwd,List<String> missing)throws Exception{
        JSONObject ready=new JSONObject();
        for(var it=requested.keys();it.hasNext();){
            String name=it.next();JSONObject server=requested.getJSONObject(name);
            if(server.has("command")){
                String command=server.optString("command"),loader=nativeTools.get("CCAPP_LOADER_BIN");
                File launcher=loader==null?null:new File(loader,command);
                if(!command.matches("[A-Za-z0-9_][A-Za-z0-9_.+-]*")||launcher==null||!launcher.isFile()){
                    missing.add(name);continue;
                }
                JSONObject env=new JSONObject(nativeTools),custom=server.optJSONObject("env");
                if(custom!=null)for(var keys=custom.keys();keys.hasNext();){
                    String key=keys.next();
                    if(env.has(key)||key.startsWith("LD_")||key.startsWith("CCAPP_")||key.startsWith("POCKET_")){
                        missing.add(name);break;
                    }
                    env.put(key,custom.getString(key));
                }
                if(missing.contains(name))continue;
                server.put("env",env).put("command",launcher.getPath()).put("cwd",cwd);
            }
            ready.put(name,server);
        }
        return ready;
    }
    static JSONObject query(String tid,String name){
        return obj("threadId",tid,"serverName",name,"detail","toolsAndAuthOnly");
    }
    static String failure(String raw){
        String t=raw==null?"":raw.toLowerCase(Locale.ROOT);
        if(t.contains("401")||t.contains("403")||t.contains("unauthorized")||t.contains("authentication required")||t.contains("invalid_token"))return "auth_needed";
        if(t.contains("timed out")||t.contains("timeout"))return "startup_timeout";
        if(t.contains("dns")||t.contains("name resolution")||t.contains("lookup address"))return "dns";
        if(t.contains("certificate")||t.contains("tls"))return "tls";
        if(t.contains("connection refused"))return "refused";
        if(t.contains("no such file")||t.contains("permission denied")||t.contains("spawn"))return "launch";
        if(t.contains("content-type")||t.contains("content type")||t.contains("404")||t.contains("protocol version"))return "protocol";
        return "failed";
    }
    static JSONObject startup(JSONObject notice){
        String phase=switch(notice.optString("status")){
            case "starting"->"starting";case "ready"->"connected";case "cancelled"->"cancelled";
            case "failed"->"reauthenticationRequired".equals(notice.optString("failureReason"))?"auth_needed":failure(notice.optString("error"));
            default->"unknown";
        };
        return obj("phase",phase);
    }
    static JSONObject inventory(String name,JSONObject result,String error){
        if(error!=null||result==null)return obj("phase","timeout".equals(error)?"timeout":"unknown");
        JSONArray list=result.optJSONArray("data");if(list==null)return obj("phase","unknown");
        for(int i=0;i<list.length();i++){
            JSONObject row=list.optJSONObject(i);
            if(row==null||!name.equals(row.optString("name"))||!row.isNull("pluginId"))continue;
            JSONObject tools=row.optJSONObject("tools");
            String state=row.optString("runtimeStatus"),phase=switch(state){
                case "connected","starting","notStarted","cancelled","disabled","failed"->state;
                case "authenticationRequired"->"auth_needed";
                default->"unknown";
            };
            if(!row.isNull("toolsError")){
                String reason=failure(row.optString("toolsError"));
                if(!phase.equals("auth_needed"))phase=reason.equals("failed")?"tools_error":reason;
            }
            if(phase.equals("failed")&&"notLoggedIn".equals(row.optString("authStatus")))phase="auth_needed";
            if(tools==null||!row.isNull("toolsError"))return obj("phase",phase);
            List<String> names=new ArrayList<>();
            for(var it=tools.keys();it.hasNext()&&names.size()<8;){
                String key=it.next();if(key.matches("[A-Za-z0-9_.-]{1,80}"))names.add(key);
            }
            return obj("phase",phase,"total",tools.length(),"tools",new JSONArray(names));
        }
        return obj("phase","missing");
    }
}
