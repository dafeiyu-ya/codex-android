package ai.codexia;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** Offline, no providers, credentials, real projects or API traffic. */
final class DocumentChecks {
    static class Dialogs implements ProjectReview.Ui {
        Consumer<Boolean> answer;
        List<WorkspaceFiles.Change> previews=List.of();
        public void ask(String title,String detail,Consumer<Boolean> cb){answer=cb;}
        public void cancel(){answer=null;}
        public void preview(List<WorkspaceFiles.Change> edits){previews=edits;}
    }
    static JSONObject event(String name,int n,JSONObject args){return obj("callId","call-"+n,"arguments",args,"tool",name);}
    static void check(boolean test,String name){if(!test)throw new AssertionError(name);}
    public static void main(String[] args)throws Exception{
        Path parent=Files.createTempDirectory(Path.of(args[0]),"doc"),root=Files.createDirectory(parent.resolve("proj"));
        Path source=root.resolve("a.py");String before="def add(a,b):\n    return a-b\n";Files.writeString(source,before);
        CodexTurn attachment=new CodexTurn(obj("message","see @a.py","attachments",new org.json.JSONArray().put(source.toString())),v->{});
        attachment.prepareAttachments(root);
        check(attachment.prompt("tid").getJSONArray("input").getJSONObject(1).getString("text").contains(before),"explicit file attachment");
        CodexTurn typed=new CodexTurn(obj("message","see @a.py"),v->{});typed.prepareAttachments(root);
        check(typed.prompt("tid").getJSONArray("input").length()==1,"no reads from typed paths");
        CodexTurn outside=new CodexTurn(obj("attachments",new org.json.JSONArray().put(parent.resolve("other").toString())),v->{});
        try{outside.prepareAttachments(root);throw new AssertionError("outside attachment");}catch(IOException expected){}
        for(String path:new String[]{"../a",".git/config",".codex/auth.json","sub/../../x","/system/bin/sh","auth.json",".env","x.pem","secret\\key"}){
            try{WorkspaceFiles.resolve(root,path,false);throw new AssertionError("unsafe file");}catch(IOException good){}
        }
        Files.createSymbolicLink(root.resolve("escape"),parent);
        try{WorkspaceFiles.resolve(root,"escape/a",false);throw new AssertionError("link");}catch(IOException good){}
        Dialogs ui=new Dialogs();List<JSONObject> messages=new ArrayList<>();
        ProjectReview engine=new ProjectReview(root.toString(),ui,Runnable::run,messages::add);
        engine.handle(100,event(WorkspaceFiles.READ,1,obj("path","a.py")));
        check(messages.isEmpty(),"cannot read before permission");ui.answer.accept(false);
        check(!messages.get(0).getJSONObject("result").getBoolean("success"),"denied");
        engine.handle(101,event(WorkspaceFiles.READ,2,obj("path","a.py")));ui.answer.accept(true);
        check(messages.get(1).toString().contains("return a-b"),"read reply");
        engine.handle(102,event(WorkspaceFiles.EDIT,3,obj("path","a.py","oldText","return a-b","newText","return a+b")));
        engine.handle(103,event(WorkspaceFiles.CREATE,4,obj("path","test.txt","content","ok")));
        check(ui.previews.isEmpty()&&Files.readString(source).equals(before),"agent cannot apply");
        engine.close(true,false);check(ui.previews.size()==2,"proposals");
        WorkspaceFiles.Change edit=ui.previews.get(0),create=ui.previews.get(1);
        Files.writeString(source,"newer version");
        try{edit.save();throw new AssertionError("stale proposal");}catch(IOException good){}
        check(Files.readString(source).equals("newer version"),"conflict preserved");Files.writeString(source,before);
        edit.save();check(Files.readString(source).contains("return a+b"),"apply");edit.reverse().save();check(Files.readString(source).equals(before),"undo");
        create.save();check(Files.readString(root.resolve("test.txt")).equals("ok"),"create");create.reverse().save();check(!Files.exists(root.resolve("test.txt")),"undo create");
        ProjectReview expired=new ProjectReview(root.toString(),ui,Runnable::run,messages::add);
        expired.handle(104,event(WorkspaceFiles.LIST,5,obj("path",".")));Consumer<Boolean> late=ui.answer;
        expired.close(false,true);int count=messages.size();late.accept(true);check(count==messages.size(),"late consent ignored");
        System.out.println("PASS: document approval / no auto-save / conflict / undo / symlink and credential rejection / late approval");
    }
}
