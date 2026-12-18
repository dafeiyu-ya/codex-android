package ai.codexia;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** Only interactive questions cross this bridge. It has no mapping to shell, filesystem or permission approvals. */
final class TurnQuestion {
    static final String ASK="pocket_ask";
    final String token=UUID.randomUUID().toString();
    final Object requestId;
    private final boolean dynamic;
    private final Map<String,String> labels=new LinkedHashMap<>();
    private final JSONArray questions=new JSONArray();
    static JSONObject spec(){
        return obj("type","function","name",ASK,"deferLoading",false,
            "description","Ask for a project decision when necessary. The user can decline. Never ask for credentials, tokens or permissions. Provide 0 to 6 choices.",
            "inputSchema",obj("type","object","properties",obj("question",obj("type","string"),"options",obj("type","array","items",obj("type","string"))),
            "required",new JSONArray().put("question").put("options"),"additionalProperties",false));
    }
    TurnQuestion(Object id,JSONObject params,boolean dynamic)throws Exception{
        this.requestId=id;this.dynamic=dynamic;
        JSONArray input=dynamic?new JSONArray().put(params.getJSONObject("arguments")):params.getJSONArray("questions");
        if(input.length()==0||input.length()>4)throw new IllegalArgumentException();
        for(int i=0;i<input.length();i++){
            JSONObject q=input.getJSONObject(i);
            String key=dynamic?"answer":q.getString("id"),text=q.getString("question").trim();
            if(java.util.Set.of("__proto__","constructor","prototype").contains(text)||q.optBoolean("isSecret")||text.isEmpty()||text.length()>500||key.isEmpty()||key.length()>128||labels.containsKey(text)||labels.containsValue(key))throw new IllegalArgumentException();
            labels.put(text,key);JSONArray opts=q.optJSONArray("options"),shown=new JSONArray();
            if(opts!=null){
                if(opts.length()>8)throw new IllegalArgumentException();
                for(int n=0;n<opts.length();n++){
                    JSONObject opt=opts.optJSONObject(n);
                    String name=opt==null?opts.getString(n):opt.getString("label");
                    if(name.isBlank()||name.length()>160)throw new IllegalArgumentException();
                    shown.put(obj("label",name,"description",opt==null?"":Wire.clip(opt.optString("description"),300)));
                }
            }
            questions.put(obj("question",text,"multiSelect",false,"options",shown));
        }
    }
    JSONObject card(String run){return obj("op","question","id",run,"token",token,"questions",questions);}
    JSONObject response(JSONObject answers)throws Exception{
        JSONObject values=obj();
        for(var entry:labels.entrySet()){
            if(answers==null)break;
            Object v=answers.opt(entry.getKey());
            if(v instanceof String answer&&!answer.isBlank()&&answer.length()<=2000)
                values.put(entry.getValue(),obj("answers",new JSONArray().put(answer)));
        }
        if(dynamic)return WorkspaceFiles.reply(requestId,values.length()>0,values.length()>0?values.toString():"User declined");
        return obj("id",requestId,"result",obj("answers",values));
    }
}
