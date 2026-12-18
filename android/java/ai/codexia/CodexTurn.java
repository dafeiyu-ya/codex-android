package ai.codexia;

import org.json.JSONObject;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** One UI run. Only presentation data travels to Node; the login protocol stays in Session. */
final class CodexTurn {
    final String id, session, scope, text, thread, cwd, model, effort;
    private final Consumer<JSONObject> out;
    private final Map<String,StringBuilder> streamed = new HashMap<>();
    private boolean ended, first = true;
    final boolean scheduled;
    final String mode;
    final boolean development,devThread;
    boolean projectScope;
    boolean hasAttachments(){return attachments!=null&&attachments.length()>0;}
    boolean vmMode(){return development||mode.equals("linux");}
    final int autoCompactWindow;
    private final org.json.JSONArray attachments;
    private final org.json.JSONArray prepared=new org.json.JSONArray();
    boolean cancelled;
    CodexTurn(JSONObject m, Consumer<JSONObject> sink) {
        autoCompactWindow=m.optInt("autoCompactWindow",0);
        scheduled=m.optBoolean("scheduled");attachments=m.optJSONArray("attachments");
        mode=scheduled?"dontAsk":switch(m.optString("mode")){
            case "turnRead","sessionRead","plan","dontAsk","linux","workcopy" -> m.optString("mode");
            default -> "default";
        };
        development=mode.equals("workcopy");devThread=m.optBoolean("devThread");
        session=m.optString("sid",m.optString("id"));scope=m.optString("scope");
        id=m.optString("id"); text=m.optString("message"); cwd=m.optString("cwd");
        thread=m.optString("thread"); model=m.optString("model"); effort=m.optString("effort"); out=sink;
    }
    void bound(String actual, String current) { out.accept(obj("op","thread","id",id,"thread",actual,"model",current)); }
    void disconnected(){
        if(ended)return;ended=true;
        out.accept(obj("op","end","id",id,"error","Codex 已断开","aborted",true,"disconnected",true));
    }
    void complete(String error,String note,boolean aborted) {
        if(ended)return;
        ended=true;
        out.accept(obj("op","end","id",id,"error",error,"note",note,"aborted",aborted));
    }
    private void delta(String text) { if(!text.isEmpty())out.accept(obj("op","delta","id",id,"text",text)); }
    void notice(String message){if(!ended)out.accept(obj("op","note","id",id,"text",message));}
    private final Map<String,String> docs=new HashMap<>();
    void documentStart(String key,String name,JSONObject args){
        if(ended||docs.containsKey(key))return;
        docs.put(key,name);String rel=args==null?"":args.optString("path");
        // Don't relay source, search text, prompts, diffs or tool output through the event bus.
        JSONObject label=obj();
        if(!rel.isEmpty()&&rel.length()<=600&&!rel.startsWith("/")&&!rel.contains("..")&&!rel.contains("\\")){
            boolean safe=rel.equals(".")||java.util.Arrays.stream(rel.split("/")).noneMatch(WorkspaceFiles::denied);
            if(safe)label=obj("path",rel);
        }
        out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",false,"input",label));
    }
    void documentResult(String key,JSONObject result){
        String name=docs.remove(key);if(name==null||ended)return;
        boolean ok=result.optBoolean("success");
        String text=!ok?"请求被拒绝或未完成":switch(name){
            case WorkspaceFiles.REVIEW -> "已确认并保存";
            case WorkspaceFiles.EDIT,WorkspaceFiles.CREATE -> "已加入草稿，尚未保存";
            case WorkspaceFiles.SEARCH -> "已返回匹配结果";
            case WorkspaceFiles.LIST,WorkspaceFiles.TREE -> "已返回目录";
            default -> "已按授权读取";
        };
        out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",true,"failed",!ok,"text",text));
    }
    private String previousPlan="";
    void event(String method, JSONObject params) {
        if(ended)return;
        if(method.equals("turn/plan/updated")){
            org.json.JSONArray plan=params.optJSONArray("plan");if(plan==null)return;
            StringBuilder summary=new StringBuilder();
            for(int n=0;n<Math.min(plan.length(),24);n++){
                JSONObject item=plan.optJSONObject(n);if(item==null)continue;
                String tag=switch(item.optString("status")){case "completed"->"✓ ";case "inProgress"->"▶ ";default->"○ ";};
                summary.append(tag).append(Wire.clip(item.optString("step"),140)).append('\n');
            }
            String text=summary.toString().trim();
            if(!text.isEmpty()&&!text.equals(previousPlan)){
                previousPlan=text;out.accept(obj("op","plan","id",id,"text",text));
            }
            return;
        }
        if(method.equals("error")&&params.optBoolean("willRetry")){notice("Codex 正在重试连接…");return;}
        if(method.equals("thread/tokenUsage/updated")) {
            JSONObject usage=params.optJSONObject("tokenUsage");
            if(usage!=null) out.accept(obj("op","tokens","id",id,"last",counts(usage.optJSONObject("last")),
                    "total",counts(usage.optJSONObject("total")),"window",usage.optLong("modelContextWindow",0)));
            return;
        }
        if(method.equals("item/agentMessage/delta")) {
            String key=params.optString("itemId"), text=params.optString("delta");
            StringBuilder buf=streamed.get(key);
            if(buf==null){buf=new StringBuilder();streamed.put(key,buf);if(!first)delta("\n\n"); first=false;}
            buf.append(text);delta(text);return;
        }
        boolean done=method.equals("item/completed");
        if(!done&&!method.equals("item/started"))return;
        JSONObject i=params.optJSONObject("item"); if(i==null)return;
        String kind=i.optString("type"),key=i.optString("id");
        if(kind.equals("agentMessage")&&done){
            StringBuilder buf=streamed.remove(key);
            String text=i.optString("text");
            if(buf==null){if(!first)delta("\n\n");first=false;delta(text);}
            else if(text.startsWith(buf.toString()))delta(text.substring(buf.length()));
            else if(!text.isEmpty())out.accept(obj("op","correct","id",id,"length",buf.length(),"text",text));
            return;
        }
        if(kind.equals("dynamicToolCall")&&(WorkspaceFiles.supports(i.optString("tool"))||TurnQuestion.ASK.equals(i.optString("tool"))))return;
        if(kind.equals("webSearch")||kind.equals("mcpToolCall")||kind.equals("contextCompaction")){
            String name=kind.equals("webSearch")?"WebSearch":kind.equals("mcpToolCall")?"MCP":"上下文压缩";
            out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",done,"text",i.optString("status","已完成"),"failed",i.optString("status").equals("failed")));return;
        }
        if(!kind.equals("dynamicToolCall")&&!kind.equals("commandExecution")&&!kind.equals("fileChange"))return;
        String name=kind.equals("dynamicToolCall")? i.optString("tool"):kind.equals("fileChange")?"Edit":"Bash";
        String state=i.optString("status");
        if(kind.equals("commandExecution")&&vmMode()){
            int exit=i.isNull("exitCode")?-1:i.optInt("exitCode",-1);
            String detail=done&&!i.isNull("aggregatedOutput")?Wire.clip(i.optString("aggregatedOutput"),1400):"";
            boolean empty=done&&!state.equals("declined")&&!i.isNull("aggregatedOutput")&&ShellOutcome.noMatch(i.optString("command"),i.optString("aggregatedOutput"),exit);
            String label=empty?"Linux · 未找到匹配 · exit 1":state.equals("declined")?"Linux · 已拒绝":exit<0?state:"Linux · exit "+exit;
            out.accept(obj("op","tool","id",id,"key",key,"name","Bash","done",done,"rawStatus",state,"exitCode",exit,
                "input",obj("command",Wire.clip(i.optString("command"),600)),"display",detail,
                "text",label,"failed",done&&!empty&&(exit>0||state.equals("failed")||state.equals("declined"))));
            return;
        }
        out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",done,"text",state,
            "failed",state.equals("failed")||state.equals("declined")||!i.optBoolean("success",true)));
    }
    private static JSONObject counts(JSONObject j) {
        return j==null?null:obj("inputTokens",j.optLong("inputTokens"),"outputTokens",j.optLong("outputTokens"),
            "cachedInputTokens",j.optLong("cachedInputTokens"),"totalTokens",j.optLong("totalTokens"));
    }
    /** Only files explicitly picked in the composer. Never interpret @paths in free-form prompts. */
    void prepareAttachments(java.nio.file.Path root) throws Exception {
        if(attachments==null || attachments.length()==0)return;
        if(scheduled || attachments.length()>8)throw new java.io.IOException("invalid attachment count");
        long bytes=0;
        for(int i=0;i<attachments.length();i++){
            java.nio.file.Path path=java.nio.file.Paths.get(attachments.getString(i));
            if(!path.isAbsolute() || !path.startsWith(root))throw new java.io.IOException("invalid attachment");
            String rel=root.relativize(path).toString();
            java.nio.file.Path f=WorkspaceFiles.resolve(root,rel,false);
            if(!f.equals(path)||!java.nio.file.Files.isRegularFile(f,WorkspaceFiles.NO))throw new java.io.IOException("invalid attachment");
            long length=java.nio.file.Files.size(f);bytes+=length;
            if(length>8*1024*1024 || bytes>12*1024*1024)throw new java.io.IOException("too large");
            if(f.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*[.](png|jpe?g|webp|gif)")) {
                WorkspaceFiles.platform.regular(f);
                if(!f.toRealPath().equals(f))
                    throw new java.io.IOException("invalid image");
                prepared.put(obj("type","localImage","path",f.toString()));
            } else {
                String text=WorkspaceFiles.text(WorkspaceFiles.bytes(f));
                prepared.put(obj("type","text","text","User-selected text file: "+rel+"\n"+text));
            }
        }
    }
    JSONObject prompt(String current) {
        JSONObject p=Wire.prompt(current,text);
        try {
            for(int i=0;i<prepared.length();i++)p.getJSONArray("input").put(prepared.get(i));
            if(model.matches("[A-Za-z0-9_.:/-]{1,120}"))p.put("model",model);
            if(effort.matches("none|minimal|low|medium|high|xhigh"))p.put("effort",effort);
        } catch(org.json.JSONException ex) { throw new IllegalArgumentException(ex); }
        return p;
    }
    static String scope(JSONObject reply) throws Exception {
        JSONObject account=reply.optJSONObject("account");if(account==null)return "";
        String id=reply.optString("userId", "");
        if(id.isEmpty()||id.equals("null"))id=account.optString("email","");
        if(id.isEmpty()||id.equals("null"))id=java.util.UUID.randomUUID().toString();
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(("codex:"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder h=new StringBuilder(); for(byte b:digest)h.append(String.format(Locale.ROOT,"%02x",b&255));return h.toString();
    }
}
