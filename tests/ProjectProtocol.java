package ai.codexia;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Linux-only fixture. All file grants are simulated, scoped to this one throwaway directory. */
public final class ProjectProtocol {
    public static void main(String[] args)throws Exception {
        Path cwd=Path.of(args[0]).toRealPath();
        if(!cwd.endsWith("demo")||!Files.readString(cwd.resolve("calc.py")).equals("def add(a,b): return a-b"))throw new IllegalArgumentException();
        JSONArray tools=new JSONArray();WorkspaceFiles.register(tools);tools.put(TurnQuestion.spec());
        System.out.println(Wire.obj("dynamicTools",tools,"developerInstructions",TestPrompts.legacyWorkspaceGuide()));
        ProjectReview.Ui ui=new ProjectReview.Ui(){
            public void cancel(){}
            public void ask(String t,String detail,Consumer<Boolean> cb){cb.accept(true);}
            public void preview(List<WorkspaceFiles.Change> edits){throw new AssertionError("unexpected deferred preview");}
            public void review(List<WorkspaceFiles.Change> edits,Consumer<String> result){
                try{
                    if(edits.size()!=2||!edits.get(0).after.equals("def add(a,b): return a+b")||!edits.get(1).rel.equals("tests/unit/check.py"))throw new AssertionError("draft");
                    if(!Files.readString(cwd.resolve("calc.py")).contains("a-b")||Files.exists(cwd.resolve("tests")))throw new AssertionError("premature write");
                    WorkspaceFiles.saveAll(edits);result.accept("saved");
                }catch(Exception e){throw new IllegalStateException(e);}
            }
        };
        var reader=new BufferedReader(new InputStreamReader(System.in));
        ProjectReview review=new ProjectReview(cwd.toString(),ui,Runnable::run,System.out::println);
        for(String line;(line=reader.readLine())!=null;){
            if(line.equals("finish")){review.close(true,false);review=new ProjectReview(cwd.toString(),ui,Runnable::run,System.out::println);continue;}
            JSONObject req=new JSONObject(line);review.handle(req.get("id"),req.getJSONObject("params"));
        }
    }
}
