package ai.codexia;

import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Current Codex environment, not a project memory database. Never expose a
 * generic RPC or private CLI file paths to the gateway. */
public final class CodexMemory {
    private CodexMemory(){}
    public record State(String scope,boolean enabled,boolean useBlocked,boolean generationBlocked,String summary) {
        @Override public String toString(){return "CodexMemory.State[enabled="+enabled+"]";}
        public boolean current(){return !scope.isEmpty()&&scope.equals(WorkspaceGateway.mediaScope());}
    }
    static State decode(String scope,JSONObject features,JSONObject read)throws Exception{
        JSONArray list=features.getJSONArray("data");
        for(int i=0;i<list.length();i++){
            JSONObject row=list.optJSONObject(i);
            if(row==null||!"memories".equals(row.optString("name")))continue;
            JSONObject mem=read.getJSONObject("config").optJSONObject("memories");
            return new State(scope,row.getBoolean("enabled"),mem!=null&&!mem.optBoolean("use_memories",true),
                mem!=null&&!mem.optBoolean("generate_memories",true),null);
        }
        return null;
    }
    public static void get(String cwd,boolean summary,Consumer<State> done){WorkspaceGateway.memory(cwd,summary,done);}
    public static void toggle(State state,Consumer<String> done){WorkspaceGateway.switchMemory(state,done);}
}
