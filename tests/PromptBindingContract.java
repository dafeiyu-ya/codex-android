package ai.codexia;
import ai.codexia.ui.model.ComposerModels.AttachmentItem;
import ai.codexia.ui.model.ComposerTextUtil;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import static ai.codexia.Wire.obj;

/** Isolated serialization and local reader checks, never starts a thread on the server. */
public final class PromptBindingContract {
    static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static AttachmentItem att(String name,long size){return new AttachmentItem("/example/"+name,name,"",size,false);}
    static void reader(Path root)throws Exception{
        List<JSONObject> replies=new ArrayList<>();
        ProjectReview.Ui ui=new ProjectReview.Ui(){
            public void ask(String title,String detail,Consumer<Boolean> answer){answer.accept(true);}
            public void cancel(){}
            public void preview(List<WorkspaceFiles.Change> edits){throw new AssertionError();}
        };
        ProjectReview review=new ProjectReview(root.toString(),ui,Runnable::run,replies::add);
        review.configure("plan",false,new ProjectReview.Grant());
        Files.writeString(root.resolve("long.txt"),"界".repeat(23000)+"\nshort");
        for(int i=1;i<=2;i++)review.handle(i,obj("tool",WorkspaceFiles.RANGE,"callId","a"+i,"arguments",obj("path","long.txt","startLine",i,"endLine",i)));
        review.handle(3,obj("tool",WorkspaceFiles.READ,"callId","a3","arguments",obj("path","long.txt")));
        check(replies.size()==3,"missing response");
        check(!replies.get(0).getJSONObject("result").getBoolean("success")&&replies.get(0).toString().contains(Prompts.feedbackFilesystemNarrowRange()),"bounded range feedback");
        check(replies.get(1).getJSONObject("result").getBoolean("success")&&replies.get(1).toString().contains("short"),"valid range");
        check(!replies.get(2).getJSONObject("result").getBoolean("success")&&replies.get(2).toString().contains(Prompts.feedbackFilesystemReadFailed()),"generic read feedback");
        review.close(false,false);
    }
    public static void main(String[] args)throws Exception{
        check(ComposerTextUtil.attachmentProblem(List.of(att("a.txt",262144))).isEmpty(),"exact text limit");
        check(!ComposerTextUtil.attachmentProblem(List.of(att("a.txt",262145))).isEmpty(),"large text");
        check(ComposerTextUtil.attachmentProblem(List.of(att("a.PNG",8L<<20),att("b.pdf",4L<<20))).isEmpty(),"exact batch limit");
        check(!ComposerTextUtil.attachmentProblem(List.of(att("a.pdf",(8L<<20)+1))).isEmpty(),"large PDF");
        check(!ComposerTextUtil.attachmentProblem(List.of(att("a.pdf",8L<<20),att("b.jpg",(4L<<20)+1))).isEmpty(),"total");
        check(!ComposerTextUtil.attachmentProblem(Collections.nCopies(9,att("a.txt",1))).isEmpty(),"count");
        check(!ComposerTextUtil.attachmentProblem(List.of(new AttachmentItem("/old","a","",0,true))).isEmpty(),"explicit large flag");
        check(ComposerTextUtil.attachmentProblem(List.of(att("unknown.txt",0))).isEmpty(),"defer unknown size to actual file checks");
        JSONArray tools=new JSONArray();WorkspaceFiles.registerReadTools(tools);tools.put(TurnQuestion.spec());
        tools.put(WorkspaceFiles.spec(AndroidCommand.NAME,AndroidCommand.description(),"command"));
        check(tools.length()==7,"cross-mode tools");
        for(int i=0;i<tools.length();i++)check(!tools.getJSONObject(i).getString("name").startsWith("pocket_propose"),"legacy registration");
        check(TurnQuestion.spec().getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("options").getInt("maxItems")==8,"choice limit");
        JSONArray options=new JSONArray();for(int i=0;i<8;i++)options.put("item"+i);
        JSONObject question=obj("arguments",obj("question","sample","options",options));new TurnQuestion(1,question,true);options.put("extra");
        try{new TurnQuestion(2,question,true);throw new AssertionError("accepted ninth option");}catch(IllegalArgumentException expected){}
        List<JSONObject> events=new ArrayList<>();CodexTurn fresh=new CodexTurn(obj("id","a","mode","fullAccess"),events::add);
        JSONObject start=Wire.start("/example",true);fresh.bindToolSchema(start,false,tools);fresh.bound("tid","model");
        check(start.getJSONArray("dynamicTools").length()==7&&!start.getBoolean("ephemeral"),"fresh tool binding");
        check(events.get(0).getJSONArray("toolNames").length()==7,"new registrations");
        CodexTurn old=new CodexTurn(obj("id","b","mode","plan","thread","tid","knownExec",true),events::add);
        JSONObject resume=Wire.start("/example",false);old.bindToolSchema(resume,true,tools);old.bound("tid","model");
        check(!resume.has("dynamicTools")&&!resume.has("ephemeral")&&resume.getBoolean("excludeTurns")&&resume.getString("threadId").equals("tid"),"resume schema");
        check(events.get(1).isNull("toolNames")&&events.get(1).getBoolean("registeredExec"),"resume cannot re-register");
        JSONObject noHost=Wire.start("/example",false);fresh.bindToolSchema(noHost,false,new JSONArray());check(!noHost.has("dynamicTools"),"no host");
        check(!Prompts.profileFullAccess("[]","").contains("Additional directories"),"optional directories");
        check(Prompts.draftsGitResolveDivergence("zh","demo").contains("不推送"),"git no push");
        reader(Files.createTempDirectory(Path.of(args[0]),"read-"));
        System.out.println("PASS: Android attachments, schema, question limit, thread binding, range feedback and Git scope");
    }
}
