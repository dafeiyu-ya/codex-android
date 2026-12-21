package ai.codexia;

import org.json.JSONObject;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** One UI run. Only presentation data travels to Node; the login protocol stays in Session. */
final class CodexTurn {
    final String id, session, scope, text, thread, cwd, previousCwd, model, effort;
    private final Consumer<JSONObject> out;
    private final Map<String,StringBuilder> streamed = new HashMap<>();
    private boolean ended, first = true;
    private final java.util.Set<String> completedItems=new java.util.HashSet<>();
    private final java.util.Set<String> startedItems=new java.util.HashSet<>();
    private String activeMessage="";
    final boolean scheduled,planOnly,reviewOnly;
    String deviceSource="";
    final String mode;
    final JSONObject mcp,skill;
    final String serverNames,extraDirs,installedTools,serverKey;
    boolean projectScope;
    final boolean knownExec;
    boolean renewThread,registeredExec;
    private org.json.JSONArray expectedTools=new org.json.JSONArray();
    boolean resumed;
    void bindToolSchema(JSONObject params, boolean resume, org.json.JSONArray tools)throws org.json.JSONException{
        resumed=resume;
        expectedTools=new org.json.JSONArray();
        for(int i=0;i<tools.length();i++)expectedTools.put(tools.getJSONObject(i).getString("name"));
        params.remove("dynamicTools"); // only register the current tool set on fresh threads
        if(resume){
            params.remove("ephemeral");params.put("threadId",thread).put("excludeTurns",true);
            registeredExec=knownExec;
        }else{
            params.put("ephemeral",false);
            if(tools.length()!=0)params.put("dynamicTools",tools);
            registeredExec=false;
            for(int i=0;i<expectedTools.length();i++)if(AndroidCommand.NAME.equals(expectedTools.getString(i)))registeredExec=true;
        }
    }
    boolean hasAttachments(){return attachments!=null&&attachments.length()>0;}
    boolean insane(){return !scheduled&&mode.equals("insane");}
    boolean fullAccess(){return !scheduled&&(mode.equals("fullAccess")||insane());}
    final int autoCompactWindow;
    private final org.json.JSONArray attachments,attachmentHashes;
    private final TurnMedia media=new TurnMedia();
    private final org.json.JSONArray prepared=new org.json.JSONArray();
    boolean cancelled,attachmentRejected;
    CodexTurn(JSONObject m, Consumer<JSONObject> sink) {
        autoCompactWindow=m.optInt("autoCompactWindow",0);
        planOnly=m.optBoolean("planOnly")&&"plan".equals(m.optString("mode"));
        knownExec=m.optBoolean("knownExec");
        scheduled=m.optBoolean("scheduled");attachments=m.optJSONArray("attachments");attachmentHashes=m.optJSONArray("attachmentHashes");
        mode=scheduled?"dontAsk":switch(m.optString("mode")){
            case "fullAccess","insane","plan","review","dontAsk" -> m.optString("mode");
            default -> "dontAsk";
        };
        reviewOnly=mode.equals("review");
        mcp=fullAccess()&&m.optJSONObject("mcp")!=null?m.optJSONObject("mcp"):new JSONObject();
        extraDirs=fullAccess()&&m.optJSONArray("dirs")!=null&&m.optJSONArray("dirs").length()>0?m.optJSONArray("dirs").toString():"";
        installedTools=fullAccess()&&m.optJSONArray("installedTools")!=null?m.optJSONArray("installedTools").toString():"[]";
        skill=fullAccess()?m.optJSONObject("skill"):null;
        org.json.JSONArray roots=skill==null?null:skill.optJSONArray("roots");
        serverKey=serverFingerprint(mcp.toString()+"\n"+extraDirs+(roots==null||roots.length()==0?"":"\nskills:"+roots));
        serverNames=mcp.length()==0?"":mcp.names().toString();
        session=m.optString("sid",m.optString("id"));scope=m.optString("scope");
        id=m.optString("id"); text=m.optString("message"); cwd=m.optString("cwd");previousCwd=m.optString("previousCwd","");
        thread=m.optString("thread"); model=m.optString("model"); effort=m.optString("effort"); out=sink;
    }
    static String serverFingerprint(String data){
        try{return java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(data.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static String instructionSource(String cwd,org.json.JSONArray sources){
        if(sources==null)return "";
        boolean agents=false;
        for(int i=0;i<sources.length();i++){
            String name=sources.optString(i);
            if(name.equals(cwd+"/AGENTS.override.md"))return "override";
            if(name.equals(cwd+"/AGENTS.md"))agents=true;
        }
        return agents?"agents":"unlisted";
    }
    void bound(String actual, String current) {bound(actual,current,null);}
    void bound(String actual,String current,org.json.JSONArray sources) {
        out.accept(obj("op","thread","id",id,"thread",actual,"model",current,"execution",planOnly?"planOnce":mode,
            "deviceSource",deviceSource,"replaces",renewThread?thread:"","registeredExec",registeredExec,
            "instructions",instructionSource(cwd,sources),"expectedTools",expectedTools,"toolNames",resumed?JSONObject.NULL:expectedTools));
    }
    void disconnected(){
        if(ended)return;ended=true;media.close();
        out.accept(obj("op","end","id",id,"error","Codex 已断开","aborted",true,"disconnected",true,"cancelled",cancelled));
    }
    void complete(String error,String note,boolean aborted) {
        if(ended)return;
        ended=true;media.close();
        out.accept(obj("op","end","id",id,"error",error,"note",note,"aborted",aborted,"attachmentRejected",attachmentRejected));
    }
    private void delta(String text) { if(!text.isEmpty())out.accept(obj("op","delta","id",id,"text",text)); }
    private String activeStage="";
    private boolean retrying;
    void activity(String stage){
        retrying=false;activeStage=stage;
        if(!ended)out.accept(obj("op","activity","id",id,"stage",stage));
    }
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
    private final Map<String,String> tails=new HashMap<>();
    private final Map<String,Long> lastOutput=new HashMap<>();
    private final Map<String,Long> lastProgress=new HashMap<>();
    private final Map<String,Integer> updates=new HashMap<>();
    private static final long OUTPUT_NS=150_000_000L, PROGRESS_NS=200_000_000L;
    private String relativePath(String path){
        if(path==null||path.isBlank()||path.indexOf('\n')>=0||path.indexOf('\r')>=0)return "";
        if(path.startsWith(cwd+"/"))path=path.substring(cwd.length()+1);
        if(path.equals(cwd)||path.equals("."))return ".";
        if(java.util.Arrays.stream(path.split("/")).anyMatch(WorkspaceFiles::denied))return "";
        return Wire.clip(path,240);
    }
    // Only use the CLI's explicit classification for a single action. The actual command remains in details.
    private JSONObject commandInput(JSONObject item){
        JSONObject input=obj("command",Wire.clip(item.optString("command"),600));
        org.json.JSONArray actions=item.optJSONArray("commandActions");
        if(actions==null||actions.length()!=1)return input;
        JSONObject action=actions.optJSONObject(0);if(action==null)return input;
        String type=action.optString("type");if(!java.util.Set.of("read","listFiles","search").contains(type))return input;
        String path=relativePath(action.isNull("path")?"":action.optString("path"));
        if(path.isEmpty()&&type.equals("read")&&action.isNull("path"))path=relativePath(action.optString("name",""));
        // Never copy search predicates, credentials or arbitrary MCP output into the collapsed header.
        try{input.put("action",type);if(!path.isEmpty())input.put("toolSummary",path);}catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
        return input;
    }
    private void progress(String method,JSONObject p){
        String key=p.optString("itemId");boolean mcp=method.equals("item/mcpToolCall/progress");
        if(key.isEmpty()||!startedItems.contains((mcp?"mcpToolCall:":"fileChange:")+key))return;
        boolean patch=method.equals("item/fileChange/patchUpdated");
        long now=System.nanoTime();int n=updates.merge(key,1,Integer::sum);
        if(!patch&&lastProgress.containsKey(key)&&now-lastProgress.get(key)<PROGRESS_NS)return;
        lastProgress.put(key,now);
        String kind="update";JSONObject input=obj();
        if(patch){
            org.json.JSONArray changes=p.optJSONArray("changes");if(changes==null||changes.length()==0)return;
            kind="files";n=changes.length();
            for(int i=0;i<Math.min(n,48);i++){
                JSONObject file=changes.optJSONObject(i);if(file==null)continue;
                String path=relativePath(file.optString("path"));if(!path.isEmpty()){input=obj("path",path);break;}
            }
        }else if(mcp){
            String msg=p.optString("message").trim();
            if(msg.matches("(?:100|[1-9]?[0-9])%")){kind="percent";n=Integer.parseInt(msg.substring(0,msg.length()-1));}
        }
        out.accept(obj("op","progress","id",id,"key",key,"kind",kind,"count",n,"input",input));
    }
    private final Map<String,Session.ExecResult> deviceResults=new HashMap<>();
    void deviceResult(String key,Session.ExecResult result){
        if(!key.isEmpty()&&deviceResults.size()<128)deviceResults.put(key,result);
    }
    private static String tail(String s,int limit){
        if(s.length()<=limit)return s;
        int n=s.length()-limit;if(Character.isLowSurrogate(s.charAt(n)))n++;
        return "…\n"+s.substring(n);
    }
    private static String excerpt(String s){
        return s.length()<=12000?s:Wire.clip(s,2400)+"\n[中间内容省略]\n"+tail(s,9500);
    }
    private static String displayState(String state){
        return switch(state){case "inProgress","running","started"->"执行中";case "completed","success"->"已完成";
            case "failed","error"->"失败";case "declined"->"已拒绝";case "cancelled","canceled"->"已取消";
            case "interrupted"->"已中断";default->state;};
    }
    private boolean secretPath(String raw){
        if(raw==null||raw.isEmpty())return false;
        String p=raw.trim();
        if(p.length()>=2&&p.startsWith("\"")&&p.endsWith("\""))p=p.substring(1,p.length()-1);
        if(p.equals("/dev/null"))return false;
        if(p.startsWith("a/")||p.startsWith("b/"))p=p.substring(2);
        if(!cwd.isEmpty()&&p.startsWith(cwd+"/"))p=p.substring(cwd.length()+1);
        if(p.startsWith("/"))p=p.substring(1);
        for(String seg:p.split("[/\\\\]"))if(!seg.isEmpty()&&WorkspaceFiles.denied(seg))return true;
        return false;
    }
    private boolean diffHeaderSecret(String line){
        if(line.startsWith("diff --git ")){
            String rest=line.substring("diff --git ".length()).trim();
            int split=rest.indexOf(" b/");
            if(split>0)return secretPath(rest.substring(0,split))||secretPath(rest.substring(split+1));
            int qsplit=rest.indexOf("\" \"");
            if(qsplit>0)return secretPath(rest.substring(0,qsplit+1))||secretPath(rest.substring(qsplit+2));
            return secretPath(rest);
        }
        if(line.startsWith("--- ")||line.startsWith("+++ "))return secretPath(line.substring(4));
        if(line.startsWith("rename from "))return secretPath(line.substring("rename from ".length()));
        if(line.startsWith("rename to "))return secretPath(line.substring("rename to ".length()));
        if(line.startsWith("copy from "))return secretPath(line.substring("copy from ".length()));
        if(line.startsWith("copy to "))return secretPath(line.substring("copy to ".length()));
        return false;
    }
    private String sanitizeDiff(String raw){
        if(raw==null||raw.isEmpty())return "";
        String[] lines=raw.split("\n",-1);
        StringBuilder out=new StringBuilder(Math.min(raw.length(),48000));
        StringBuilder chunk=new StringBuilder();
        boolean inHeader=true,hasDiffGit=false,sawPlus=false,secret=false;
        for(int idx=0;idx<lines.length;idx++){
            String line=lines[idx];
            boolean startNew=line.startsWith("diff --git ")
                ||(!hasDiffGit&&line.startsWith("--- ")&&sawPlus);
            if(startNew&&chunk.length()>0){
                out.append(secret?"[敏感文件，未展示差异]\n":chunk);
                chunk.setLength(0);inHeader=true;hasDiffGit=false;sawPlus=false;secret=false;
            }
            if(line.startsWith("diff --git "))hasDiffGit=true;
            if(line.startsWith("@@ "))inHeader=false;
            if(inHeader){
                if(line.startsWith("+++ "))sawPlus=true;
                if(!secret&&diffHeaderSecret(line))secret=true;
            }
            chunk.append(line);
            if(idx<lines.length-1)chunk.append('\n');
        }
        if(chunk.length()>0)out.append(secret?"[敏感文件，未展示差异]\n":chunk);
        return out.toString();
    }
    void event(String method, JSONObject params) {
        if(ended)return;
        if(method.equals("error")&&params.optBoolean("willRetry")){
            if(!retrying)out.accept(obj("op","activity","id",id,"stage","retrying"));
            retrying=true;return;
        }
        if(retrying&&(method.startsWith("item/")||method.equals("turn/plan/updated")))activity(activeStage);
        if(method.equals("turn/diff/updated")&&fullAccess()){
            String patch=sanitizeDiff(params.optString("diff"));
            out.accept(obj("op","diff","id",id,"text",Wire.clip(patch,48000),"limited",patch.length()>48000));return;
        }
        if(fullAccess()&&(method.equals("item/mcpToolCall/progress")||method.equals("item/fileChange/patchUpdated")||method.equals("item/fileChange/outputDelta"))){
            progress(method,params);return;
        }
        if(method.equals("item/commandExecution/outputDelta")&&fullAccess()){
            String key=params.optString("itemId"),chunk=params.optString("delta");
            if(key.isEmpty()||chunk.isEmpty()||!tails.containsKey(key))return;
            String text=tail(tails.get(key)+chunk,12000);tails.put(key,text);
            long now=System.nanoTime();if(!lastOutput.containsKey(key)||now-lastOutput.get(key)>=OUTPUT_NS){
                lastOutput.put(key,now);out.accept(obj("op","output","id",id,"key",key,"text",tail(text,3500)));
            }return;
        }
        if(method.equals("turn/plan/updated")){
            org.json.JSONArray plan=params.optJSONArray("plan");if(plan==null)return;
            StringBuilder summary=new StringBuilder();org.json.JSONArray tasks=new org.json.JSONArray();
            for(int n=0;n<Math.min(plan.length(),24);n++){
                JSONObject item=plan.optJSONObject(n);if(item==null)continue;
                String tag=switch(item.optString("status")){case "completed"->"✓ ";case "inProgress"->"▶ ";default->"○ ";};
                String step=Wire.clip(item.optString("step"),140);
                tasks.put(obj("id",String.valueOf(n+1),"subject",step,"status",tag.equals("✓ ")?"completed":tag.equals("▶ ")?"in_progress":"pending","active",step));
                summary.append(tag).append(Wire.clip(item.optString("step"),140)).append('\n');
            }
            String text=summary.toString().trim();
            if(!text.equals(previousPlan)){
                previousPlan=text;out.accept(obj("op","plan","id",id,"text",text,"tasks",tasks));
            }
            return;
        }
        if(method.equals("thread/tokenUsage/updated")) {
            JSONObject usage=params.optJSONObject("tokenUsage");
            if(usage!=null) out.accept(obj("op","tokens","id",id,"last",counts(usage.optJSONObject("last")),
                    "total",counts(usage.optJSONObject("total")),"window",usage.optLong("modelContextWindow",0)));
            return;
        }
        if(method.equals("item/agentMessage/delta")||method.equals("item/plan/delta")) {
            String kind=method.equals("item/plan/delta")?"plan":"agentMessage";
            String key=kind+":"+params.optString("itemId"),text=params.optString("delta");
            if(text.isEmpty()||completedItems.contains(key))return;
            activeMessage=key;
            StringBuilder buf=streamed.get(key);
            if(buf==null){buf=new StringBuilder();streamed.put(key,buf);if(!first)delta("\n\n"); first=false;}
            buf.append(text);delta(text);return;
        }
        boolean done=method.equals("item/completed");
        if(!done&&!method.equals("item/started"))return;
        JSONObject i=params.optJSONObject("item"); if(i==null)return;
        String kind=i.optString("type"),key=i.optString("id");
        // Deduplicate by protocol identity, never collapse repeated words or legitimate matching answers.
        if(!key.isEmpty()){
            String ident=kind+":"+key;
            if(done){if(!completedItems.add(ident))return;startedItems.remove(ident);}
            else if(completedItems.contains(ident)||!startedItems.add(ident))return;
        }
        if(done){lastProgress.remove(key);updates.remove(key);}
        if((kind.equals("agentMessage")||kind.equals("plan"))&&done){
            key=kind+":"+key;
            StringBuilder buf=streamed.remove(key);
            String text=i.optString("text");
            if(buf==null){if(text.isEmpty())return;activeMessage=key;if(!first)delta("\n\n");first=false;delta(text);}
            else if(activeMessage.equals(key)&&text.startsWith(buf.toString()))delta(text.substring(buf.length()));
            else if(!text.isEmpty()&&activeMessage.equals(key))out.accept(obj("op","correct","id",id,"length",buf.length(),"text",text));
            return;
        }
        if(kind.equals("dynamicToolCall")&&AndroidCommand.NAME.equals(i.optString("tool"))){
            JSONObject args=i.optJSONObject("arguments");String command=args==null?"":args.optString("command");
            String state=i.optString("status");boolean failed=state.equals("failed")||state.equals("declined")||!i.optBoolean("success",true);
            Session.ExecResult actual=done?deviceResults.remove(key):null;
            if(actual!=null){
                out.accept(obj("op","tool","id",id,"key",key,"name",AndroidCommand.NAME,"done",true,"failed",actual.code()!=0,"cancelled",actual.code()==-5,
                    "exitCode",actual.code()<0?JSONObject.NULL:actual.code(),"display",excerpt(actual.text()),"text",deviceSource+" · "+(switch(actual.code()){case -1->"授权失效";case -2->"执行超时";case -3->"未授权";case -4->"命令无效";case -5->"已取消";case -6->"启动失败";default->"exit "+actual.code();})));return;
            }
            out.accept(obj("op","tool","id",id,"key",key,"name",AndroidCommand.NAME,"input",obj("description",AndroidCommand.cardLabel(command)),"done",done,"rawStatus",state,"failed",failed,"text",deviceSource+(failed?" · 未完成":"")));return;
        }
        if(kind.equals("dynamicToolCall")&&(WorkspaceFiles.supports(i.optString("tool"))||TurnQuestion.ASK.equals(i.optString("tool"))))return;
        if(kind.equals("fileChange")){
            org.json.JSONArray changes=i.optJSONArray("changes");StringBuilder patch=new StringBuilder();String firstFile="";
            int count=changes==null?0:changes.length();
            for(int n=0;n<count&&n<48&&patch.length()<12000;n++){
                JSONObject change=changes.optJSONObject(n);if(change==null)continue;
                String path=change.optString("path");if(path.startsWith(cwd+"/"))path=path.substring(cwd.length()+1);
                if(path.isEmpty())continue;
                JSONObject op=change.optJSONObject("kind");
                String move=op!=null&&!op.isNull("movePath")?op.optString("movePath"):"";
                boolean secret=secretPath(path)||secretPath(move);
                if(secret){patch.append("[敏感文件，未展示差异]\n");continue;}
                if(firstFile.isEmpty())firstFile=path;
                String action=op==null?"update":op.optString("type");
                patch.append(switch(action){case "add"->"新增 ";case "delete"->"删除 ";default->"修改 ";}).append(Wire.clip(path,512));
                if(!move.isEmpty())patch.append(" → ").append(Wire.clip(move,512));
                patch.append('\n');if(done)patch.append(Wire.clip(change.optString("diff"),8000)).append('\n');
            }
            String state=i.optString("status");boolean failed=state.equals("failed")||state.equals("declined");
            out.accept(obj("op","tool","id",id,"key",key,"name","Edit","done",done,"rawStatus",state,"input",obj("path",firstFile),
                "text",(failed?"未完成":done?"已处理":"编辑中")+" · "+count+" 个文件","display",Wire.clip(patch.toString(),12000),"failed",failed));return;
        }
        if(kind.equals("collabAgentToolCall")){
            String tool=i.optString("tool"),state=i.optString("status");
            String label=switch(tool){case "spawnAgent"->"启动子任务";case "wait"->"等待子任务";
                case "sendInput"->"发送指令";case "resumeAgent"->"恢复子任务";case "closeAgent"->"关闭子任务";default->"子任务";};
            org.json.JSONArray agents=i.optJSONArray("receiverThreadIds");JSONObject states=i.optJSONObject("agentsStates");
            if(done&&agents!=null)for(int n=0;n<Math.min(agents.length(),24);n++){
                String agent=agents.optString(n);if(agent.isEmpty())continue;
                JSONObject info=states==null?null:states.optJSONObject(agent);String st=info==null?state:info.optString("status");
                out.accept(obj("op","agent","id",id,"key",key,"agent",agent,"action",tool,"status",st,
                    "prompt",i.isNull("prompt")?"":Wire.clip(i.optString("prompt"),1000),"summary",info==null||info.isNull("message")?"":Wire.clip(info.optString("message"),2500)));
            }
            out.accept(obj("op","tool","id",id,"key",key,"name","Agent","input",obj("description",label),"done",done,"text",label+" · "+displayState(state),"failed",state.equals("failed")));return;
        }
        if(kind.equals("webSearch")||kind.equals("mcpToolCall")||kind.equals("contextCompaction")){
            String name=kind.equals("webSearch")?"WebSearch":kind.equals("mcpToolCall")?"MCP":"上下文压缩";
            String detail=kind.equals("mcpToolCall")?i.optString("server")+" · "+i.optString("tool"):i.optString("query","");
            out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",done,"input",obj("description",Wire.clip(detail,300)),"text",(detail.isBlank()?"":detail+" · ")+displayState(i.optString("status",done?"已完成":"执行中")),"failed",i.optString("status").equals("failed")));return;
        }
        if(!kind.equals("dynamicToolCall")&&!kind.equals("commandExecution"))return;
        String name=kind.equals("dynamicToolCall")? i.optString("tool"):"Bash";
        String state=i.optString("status");
        if(kind.equals("commandExecution")&&fullAccess()){
            int exit=i.isNull("exitCode")?-1:i.optInt("exitCode",-1);
            if(!done&&tails.size()<16)tails.putIfAbsent(key,"");
            String cached=done?tails.remove(key):null;if(done)lastOutput.remove(key);
            String raw=i.isNull("aggregatedOutput")?"":i.optString("aggregatedOutput");
            String detail=done?excerpt(raw.isEmpty()&&cached!=null?cached:raw):"";
            boolean empty=done&&!state.equals("declined")&&!i.isNull("aggregatedOutput")&&ShellOutcome.noMatch(i.optString("command"),i.optString("aggregatedOutput"),exit);
            String label=empty?"本机 · 未找到匹配 · exit 1":state.equals("declined")?"本机 · 已拒绝":exit<0?displayState(state):"本机 · exit "+exit;
            out.accept(obj("op","tool","id",id,"key",key,"name","Bash","done",done,"rawStatus",state,"exitCode",exit,
                "input",commandInput(i),"outcome",empty?"no_match":"","display",detail,
                "text",label,"failed",done&&!empty&&(exit>0||state.equals("failed")||state.equals("declined"))));
            return;
        }
        out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",done,"rawStatus",state,"text",displayState(state),
            "failed",state.equals("failed")||state.equals("declined")||!i.optBoolean("success",true)));
    }
    private static JSONObject counts(JSONObject j) {
        return j==null?null:obj("inputTokens",j.optLong("inputTokens"),"outputTokens",j.optLong("outputTokens"),
            "cachedInputTokens",j.optLong("cachedInputTokens"),"totalTokens",j.optLong("totalTokens"));
    }
    /** Only files explicitly picked in the composer. Never interpret @paths in free-form prompts. */
    boolean acceptsMedia(org.json.JSONArray modes){
        if(!hasAttachments())return true;
        boolean audio=false,image=modes==null;
        for(int i=0;modes!=null&&i<modes.length();i++){
            audio|="audio".equals(modes.optString(i));image|="image".equals(modes.optString(i));
        }
        for(int i=0;i<attachments.length();i++){
            String path=attachments.optString(i);
            if(AttachmentLimits.audio(path)&&!audio||!image&&(AttachmentLimits.image(path)||AttachmentLimits.pdf(path)))return false;
        }
        return true;
    }
    void prepareAttachments(java.nio.file.Path root,java.io.File privateBase) throws Exception {
        if(attachments==null || attachments.length()==0)return;
        if(scheduled||attachmentHashes==null||attachmentHashes.length()!=attachments.length()||attachments.length()>AttachmentLimits.COUNT)throw new java.io.IOException("invalid attachment count");
        long bytes=0;int pagesLeft=8,imagesBudget=3*1024*1024,charsLeft=AttachmentLimits.CHARS;
        for(int i=0;i<attachments.length();i++){
            if(Thread.currentThread().isInterrupted())throw new java.io.IOException("已取消");
            java.nio.file.Path path=java.nio.file.Paths.get(attachments.getString(i));
            if(!path.isAbsolute() || !path.startsWith(root))throw new java.io.IOException("invalid attachment");
            String rel=root.relativize(path).toString();
            java.nio.file.Path f=WorkspaceFiles.resolve(root,rel,false);
            if(!f.equals(path)||!java.nio.file.Files.isRegularFile(f,WorkspaceFiles.NO))throw new java.io.IOException("invalid attachment");
            long length=java.nio.file.Files.size(f);
            String issue=AttachmentLimits.problem(f.toString(),length,bytes);
            if(!issue.isEmpty())throw new java.io.IOException(issue);
            boolean audio=AttachmentLimits.audio(rel),image=AttachmentLimits.image(rel),pdf=AttachmentLimits.pdf(rel);
            byte[] data=WorkspaceFiles.bytes(f,audio||image||pdf?AttachmentLimits.SINGLE:AttachmentLimits.TEXT);
            if(data.length==0||data.length!=length||!TurnMedia.fingerprint(data).equals(attachmentHashes.optString(i)))
                throw new java.io.IOException("attachment changed");
            bytes+=length;
            if(image||audio){
                java.nio.file.Path snapshot=media.stage(privateBase,f,data);
                WorkspaceFiles.platform.validateMedia(snapshot,audio);
                prepared.put(obj("type",audio?"localAudio":"localImage","path",snapshot.toString()));
            } else {
                if(pdf){
                    java.nio.file.Path snapshot=media.stage(privateBase,f,data);
                    java.util.List<String> pages=WorkspaceFiles.platform.pdfImages(snapshot,pagesLeft,imagesBudget);
                    if(pages.isEmpty()||pages.size()>pagesLeft)throw new java.io.IOException();
                    prepared.put(obj("type","text","text",Prompts.attachmentsPdfDocument(rel,String.valueOf(pages.size()))));
                    for(String url:pages){prepared.put(obj("type","image","url",url));imagesBudget-=url.length();pagesLeft--;}
                    continue;
                }
                String text=WorkspaceFiles.text(data);
                if((charsLeft-=text.length())<0)throw new java.io.IOException("附件正文过长");
                prepared.put(obj("type","text","text",Prompts.attachmentsTextFile(rel,text)));
            }
        }
    }
    JSONObject prompt(String current) {
        JSONObject p=Wire.prompt(current,text);
        try {
            if(text.isBlank()&&prepared.length()>0)p.getJSONArray("input").remove(0);
            if(!cwd.isEmpty())p.put("cwd",cwd);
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
