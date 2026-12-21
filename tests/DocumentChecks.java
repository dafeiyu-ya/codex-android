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
        Consumer<Boolean> answer;int asks;
        List<WorkspaceFiles.Change> previews=List.of();
        public void ask(String title,String detail,Consumer<Boolean> cb){asks++;answer=cb;}
        public void cancel(){answer=null;}
        public void preview(List<WorkspaceFiles.Change> edits){previews=edits;}
    }
    static JSONObject event(String name,int n,JSONObject args){return obj("callId","call-"+n,"arguments",args,"tool",name);}
    static void check(boolean test,String name){if(!test)throw new AssertionError(name);}
    public static void main(String[] args)throws Exception{
        Path parent=Files.createTempDirectory(Path.of(args[0]),"doc"),root=Files.createDirectory(parent.resolve("proj"));
        Path source=root.resolve("a.py");String before="def add(a,b):\n    return a-b\n";Files.writeString(source,before);
        CodexTurn attachment=new CodexTurn(obj("message","see @a.py","attachments",new org.json.JSONArray().put(source.toString()),"attachmentHashes",new org.json.JSONArray().put(TurnMedia.fingerprint(Files.readAllBytes(source)))),v->{});
        attachment.prepareAttachments(root,parent.toFile());
        check(attachment.prompt("tid").getJSONArray("input").getJSONObject(1).getString("text").contains(before),"explicit file attachment");
        CodexTurn typed=new CodexTurn(obj("message","see @a.py"),v->{});typed.prepareAttachments(root,parent.toFile());
        check(typed.prompt("tid").getJSONArray("input").length()==1,"no reads from typed paths");
        CodexTurn outside=new CodexTurn(obj("attachments",new org.json.JSONArray().put(parent.resolve("other").toString()),"attachmentHashes",new org.json.JSONArray().put("none")),v->{});
        try{outside.prepareAttachments(root,parent.toFile());throw new AssertionError("outside attachment");}catch(IOException expected){}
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
        Path linked=Files.createLink(root.resolve("link"),source);
        try{WorkspaceFiles.bytes(source);throw new AssertionError("hard link");}catch(IOException expected){}Files.delete(linked);
        Path big=root.resolve("big.txt");Files.writeString(big,"data12345\n".repeat(7500)+"unique-line-7501\n");
        Files.writeString(root.resolve(".env"),"never-visible-should-not-leak");
        String scan=ProjectScan.scan(root,".","unique-line");check(scan.contains("7501")&&!scan.contains("never-visible"),"search");
        check(!ProjectScan.scan(root,".","never-visible").contains("never-visible"),"hidden search");
        check(!ProjectScan.scan(root,".",null).contains(".env"),"tree");
        List<JSONObject> replies=new ArrayList<>();Dialogs fileUi=new Dialogs();
        ProjectReview docs=new ProjectReview(root.toString(),fileUi,Runnable::run,replies::add);
        docs.handle(201,event(WorkspaceFiles.RANGE,20,obj("path","big.txt","startLine",7501,"endLine",7504)));fileUi.answer.accept(true);
        check(replies.get(0).toString().contains("unique-line-7501"),"large file");
        docs.handle(202,event(WorkspaceFiles.EDIT,21,obj("path","big.txt","oldText","unique-line","newText","first")));
        docs.handle(203,event(WorkspaceFiles.EDIT,22,obj("path","big.txt","oldText","first","newText","updated")));
        docs.handle(204,event(WorkspaceFiles.CREATE,23,obj("path","one/two/a.py","content","text")));
        docs.close(true,false);
        check(fileUi.previews.size()==2&&fileUi.previews.get(0).after.contains("updated-7501"),"same-file multiple edits");
        check(!Files.exists(root.resolve("one"))&&Files.readString(big).contains("unique-line"),"nothing auto-applied");
        String version=Files.readString(big);
        Files.createDirectories(root.resolve("one/two"));Files.writeString(root.resolve("one/two/a.py"),"conflict");
        try{WorkspaceFiles.saveAll(fileUi.previews);throw new AssertionError("preflight");}catch(IOException expected){}
        check(Files.readString(big).equals(version),"second target conflict leaves first untouched");
        Files.delete(root.resolve("one/two/a.py"));Files.delete(root.resolve("one/two"));Files.delete(root.resolve("one"));
        WorkspaceFiles.saveAll(fileUi.previews);check(Files.readString(root.resolve("one/two/a.py")).equals("text"),"nested file");
        WorkspaceFiles.saveAll(WorkspaceFiles.reversed(fileUi.previews));check(Files.readString(big).equals(version)&&!Files.exists(root.resolve("one")),"batch undo");
        Dialogs permits=new Dialogs();ProjectReview.Grant shared=new ProjectReview.Grant();
        List<JSONObject> grantReplies=new ArrayList<>();
        for(int round=0;round<4;round++){
            String mode=round<2?"sessionRead":"turnRead";
            ProjectReview runner=new ProjectReview(root.toString(),permits,Runnable::run,grantReplies::add);
            runner.configure(mode,true,shared);
            int prev=permits.asks;
            runner.handle(1,event(WorkspaceFiles.READ,1,obj("path","a.py")));
            if(round==1)check(permits.asks==prev,"existing grant did not persist");
            else {check(permits.asks==prev+1,"expected project scope");permits.answer.accept(true);}
            runner.handle(2,event(WorkspaceFiles.LIST,2,obj("path",".")));
            check(permits.asks==(round==1?prev:prev+1),"unexpected repeated prompt");
            check(grantReplies.size()==2&&grantReplies.get(1).getJSONObject("result").getBoolean("success"),"scoped results");
            runner.handle(3,event(WorkspaceFiles.READ,3,obj("path",".env")));
            check(!grantReplies.get(2).getJSONObject("result").getBoolean("success"),"scope includes hidden file");
            runner.close(true,false);grantReplies.clear();
        }
        Dialogs other=new Dialogs();
        ProjectReview runner=new ProjectReview(root.toString(),other,Runnable::run,grantReplies::add);
        runner.configure("sessionRead",true,shared);
        runner.handle(1,event(WorkspaceFiles.LIST,1,obj("path",".")));runner.revoke();other.answer.accept(true);
        check(!grantReplies.get(0).getJSONObject("result").getBoolean("success"),"late consent on mode change");runner.close(true,false);
        shared.allow(root,WorkspaceFiles.platform.directory(root));
        ProjectReview different=new ProjectReview(parent.toString(),other,Runnable::run,grantReplies::add);
        different.configure("sessionRead",true,shared);different.handle(2,event(WorkspaceFiles.LIST,2,obj("path",".")));
        check(other.asks==2,"grant crossed project");other.answer.accept(false);different.close(false,false);
        for(String mode:List.of("plan","dontAsk")){
            ProjectReview locked=new ProjectReview(root.toString(),other,Runnable::run,grantReplies::add);
            locked.configure(mode,true,shared);grantReplies.clear();
            locked.handle(1,event(WorkspaceFiles.CREATE,1,obj("path","new.txt","content","no")));
            check(!grantReplies.get(0).getJSONObject("result").getBoolean("success"),"write in "+mode);
            if(mode.equals("dontAsk")){
                locked.handle(2,event(WorkspaceFiles.READ,2,obj("path","a.py")));
                check(other.asks==2&&!grantReplies.get(1).getJSONObject("result").getBoolean("success"),"silent read");
            }
            locked.close(true,false);check(other.previews.isEmpty(),"unexpected preview");
        }
        System.out.println("PASS per-turn/per-session read consent, directory and revocation isolation, planning and denied requests");
        System.out.println("PASS authorization-bound search/tree/ranges, hardlink denial, nested multi-file saves, conflict and grouped undo");
        System.out.println("PASS: document approval / no auto-save / conflict / undo / symlink and credential rejection / late approval");
    }
}
