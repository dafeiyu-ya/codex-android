package ai.codexia;

import org.json.JSONObject;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** One UI run. Only presentation data travels to Node; the login protocol stays in Session. */
final class CodexTurn {
    final String id, text, thread, cwd, model, effort;
    private final Consumer<JSONObject> out;
    private final Map<String,StringBuilder> streamed = new HashMap<>();
    private boolean ended, first = true;
    boolean cancelled;
    CodexTurn(JSONObject m, Consumer<JSONObject> sink) {
        id=m.optString("id"); text=m.optString("message"); cwd=m.optString("cwd");
        thread=m.optString("thread"); model=m.optString("model"); effort=m.optString("effort"); out=sink;
    }
    void bound(String actual, String current) { out.accept(obj("op","thread","id",id,"thread",actual,"model",current)); }
    void complete(String error,String note,boolean aborted) {
        if(ended)return;
        ended=true;
        out.accept(obj("op","end","id",id,"error",error,"note",note,"aborted",aborted));
    }
    private void delta(String text) { if(!text.isEmpty())out.accept(obj("op","delta","id",id,"text",text)); }
    void event(String method, JSONObject params) {
        if(ended)return;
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
        if(!kind.equals("dynamicToolCall")&&!kind.equals("commandExecution")&&!kind.equals("fileChange"))return;
        String name=kind.equals("dynamicToolCall")? i.optString("tool"):kind.equals("fileChange")?"Edit":"Bash";
        String state=i.optString("status");
        out.accept(obj("op","tool","id",id,"key",key,"name",name,"done",done,"text",state,
            "failed",state.equals("failed")||state.equals("declined")||!i.optBoolean("success",true)));
    }
    JSONObject prompt(String current) {
        JSONObject p=Wire.prompt(current,text);
        try {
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
