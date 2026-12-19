package ai.codexia;
import ai.codexia.ui.model.*;
import org.json.JSONObject;
import java.util.*;
public class UiContract {
    public static void main(String[]args)throws Exception{
        var page=BlockCodec.decodeSessionPage("{\"id\":\"s\",\"contextTokens\":27000,\"contextWindow\":100000,\"blocks\":[]}");
        var state=ChatState.initial(1,"s","s").withInitialPage(page);
        if(state.contextUsage().percent()!=27 || state.contextUsage().contextWindow()!=100000)throw new AssertionError("page");
        var usage=state.withRefreshedInitialPage(BlockCodec.decodeSessionPage("{\"id\":\"s\",\"contextTokens\":31000,\"blocks\":[]}")).contextUsage();
        if(usage.percent()!=31||usage.contextWindow()!=100000)throw new AssertionError("refresh");
        var first=new ToolEntry("a","tool","pocket_propose_create","{}","{}","","done");
        if(!first.summary().isEmpty()||!first.inputPreview().isEmpty()||!first.category().equals("draft"))throw new AssertionError("draft");
        var events=new ArrayList<JSONObject>();
        var turn=new CodexTurn(Wire.obj("id","id","sid","s","mode","fullAccess"),events::add);
        for(String key:List.of("a","b")){
            JSONObject params=Wire.obj("item",Wire.obj("type","agentMessage","id",key,"text","相同文本"));
            turn.event("item/completed",params);turn.event("item/completed",params);
            turn.event("item/agentMessage/delta",Wire.obj("itemId",key,"delta","重复尾部"));
        }
        var text=new StringBuilder();for(var e:events)text.append(e.optString("text"));
        if(!text.toString().equals("相同文本\n\n相同文本"))throw new AssertionError(text.toString());
        System.out.println("PASS session window, refresh, draft fields, duplicate completion and distinct IDs");
    }
}
