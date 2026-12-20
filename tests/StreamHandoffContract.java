package ai.codexia;

import ai.codexia.ui.model.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.json.*;
import static ai.codexia.Wire.obj;

/** App Server public frames only; no account, device UI, network or model. */
public final class StreamHandoffContract {
    static void check(boolean b,String name){if(!b)throw new AssertionError(name);}
    static void item(CodexTurn r,String method,JSONObject item){r.event(method,obj("turnId","test","threadId","thread","item",item));}
    static void frames()throws Exception{
        ArrayList<JSONObject> events=new ArrayList<>();
        CodexTurn r=new CodexTurn(obj("id","demo","sid","s","mode","fullAccess","cwd","/job"),events::add);
        var cmd=obj("id","a","type","commandExecution","command","rg token src","commandActions",new JSONArray().put(obj("type","search","query","token","path","src")),"status","inProgress");
        item(r,"item/started",cmd);item(r,"item/started",cmd);
        item(r,"item/completed",cmd.put("exitCode",1).put("status","failed").put("aggregatedOutput",""));
        var edit=obj("id","b","type","fileChange","changes",new JSONArray(),"status","inProgress");item(r,"item/started",edit);
        var changes=new JSONArray().put(obj("path","/job/src/Model.java","kind",obj("type","update"),"diff","-old\n+new"));
        r.event("item/fileChange/patchUpdated",obj("itemId","b","changes",changes));
        item(r,"item/completed",edit.put("changes",changes).put("status","completed"));
        var mcp=obj("id","c","type","mcpToolCall","server","fixture","tool","lookup","status","inProgress");item(r,"item/started",mcp);
        r.event("item/mcpToolCall/progress",obj("itemId","c","message","PRIVATE"));item(r,"item/completed",mcp.put("status","completed"));
        item(r,"item/completed",obj("id","d","type","commandExecution","command","pwd","status","completed","exitCode",0,"aggregatedOutput","/job"));
        var more=obj("id","e","type","commandExecution","command","cat src/Foo","commandActions",new JSONArray().put(obj("type","read","path","/job/src/Foo")),"status","inProgress");
        item(r,"item/started",more);r.event("item/commandExecution/outputDelta",obj("itemId","e","delta","first output"));
        item(r,"item/completed",more.put("exitCode",0).put("status","completed"));
        item(r,"item/completed",obj("id","f","type","fileChange","status","declined"));
        item(r,"item/completed",obj("id","g","type","commandExecution","command","ls && pwd","commandActions",new JSONArray().put(obj("type","listFiles")).put(obj("type","unknown")),"exitCode",0,"status","completed"));
        r.event("item/plan/delta",obj("itemId","h","delta","公开计划"));
        item(r,"item/completed",obj("type","plan","id","h","text","公开计划"));
        check(!events.toString().contains("PRIVATE"),"progress leak");
        for(var e:events)System.out.println(e);
    }
    static void replay(Path file)throws Exception{
        var doc=BlockReducer.Document.empty(1);
        boolean image=false,waiting=false,shown=false;
        for(String line:Files.readAllLines(file)){
            var ev=BlockCodec.decodeStreamEvent(line);
            doc=BlockReducer.applyEvent(doc,ev);
            var hint=ToolHandoff.hint(doc.blocks(),List.of());
            image|=hint.activity().equals("image");
            if(hint.pending()!=null){
                waiting|=hint.pending().items().get(0).isRunning();
                check(ToolHandoff.hint(doc.blocks(),doc.blocks()).pending()==null,"duplicate footer after commit");
                shown|=hint.pending().items().get(0).status().equals("no_match");
            }
        }
        check(image&&waiting&&shown,"activity and tool status");
        check(ToolHandoff.hint(doc.blocks(),List.of()).activity().isEmpty(),"stale activity");
        var groups=doc.blocks().stream().filter(ToolGroupBlock.class::isInstance).map(ToolGroupBlock.class::cast).toList();
        check(groups.size()==1,"groups");var rows=groups.get(0).items();
        check(rows.size()==7&&rows.get(0).category().equals("search")&&rows.get(0).status().equals("no_match"),"search outcome");
        check(rows.get(1).summary().equals("src/Model.java")&&rows.get(1).inputPath().equals("src/Model.java"),"late path");
        check(rows.get(4).category().equals("read")&&rows.get(4).inputPreview().contains("cat src/Foo"),"raw command retained");
        check(rows.get(5).status().equals("declined")&&rows.get(6).category().equals("shell"),"decline and unknown");
        System.out.println("PASS JVM patch routing, transient handoff, action classification, late paths, declined and no-match states");
    }
    static void timing(){
        String m="live:demo:a1";
        var head=new MsgHeaderBlock(m+":head",m,"assistant","Codex","",true);
        var step=new ToolEntry("t","tool","Bash","demo","","","running");
        var card=new ToolGroupBlock(m+":tg:t",m,"assistant","","","running",false,List.of(step));
        var output=new ToolEntry("t","tool","Bash","demo","","tail","running");
        var changed=card.withPatch(null,null,null,List.of(output));
        check(card.sameCollapsedFace(changed)&&!card.withExpanded(true).sameCollapsedFace(changed),"preview-only changes");
        check(!card.sameCollapsedFace(card.withPatch(null,null,"done",List.of(step.withResult(true,false,"ok")))),"terminal update is visible");
        for(int hz:new int[]{60,90,120,144}){
            var p=new StreamRevealPlan();p.snap(List.of(head),true);
            var text=new ParagraphBlock("p",m,"assistant","body",0,0,"",false,"字".repeat(80),List.of());
            p.onTargetUpdate(List.of(head,text),true,false);
            double dt=1000.0/hz;
            for(int i=0;i<Math.round(hz/10.);i++)p.tick(dt,false);
            var target=List.<UiBlock>of(head,text,card);
            p.onTargetUpdate(target,true,false);
            check(ToolHandoff.hint(target,List.of(head,text)).pending()==card,"first pending card");
            int frame=0;
            while(p.isActive()&&frame<100){p.onTargetUpdate(target,true,false);p.tick(dt,false);frame++;}
            check(frame*dt<=80+dt+0.01&&!p.isActive(),"bounded timing for "+hz);
            check(p.authoritativeTarget().get(1).equals(text),"preserve source");
        }
        System.out.println("PASS bounded short tail at 60/90/120/144 Hz without timer restart");
    }
    public static void main(String[] args)throws Exception{if(args.length==0)frames();else{timing();replay(Path.of(args[0]));}}
}
