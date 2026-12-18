package ai.codexia;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.function.Consumer;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;

/** All mutations here are serialized by Session. Only the UI can consent or apply proposals. */
final class ProjectReview {
    interface Ui {
        void ask(String title,String detail,Consumer<Boolean> decision);
        void cancel();
        void preview(List<WorkspaceFiles.Change> changes);
    }
    private static final class Call {
        final Object id; final String name,path;
        Call(Object id,String name,String path){this.id=id;this.name=name;this.path=path;}
    }
    private final Path root;
    private final Ui ui;
    private final Consumer<Runnable> schedule;
    private final Consumer<JSONObject> reply;
    private final Map<String,String> read=new HashMap<>();
    private final Set<String> calls=new HashSet<>();
    private final ArrayList<WorkspaceFiles.Change> changes=new ArrayList<>();
    private final ArrayDeque<Call> pending=new ArrayDeque<>();
    private boolean closed;
    ProjectReview(String cwd,Ui ui,Consumer<Runnable> schedule,Consumer<JSONObject> reply) {
        root=Paths.get(cwd);this.ui=ui;this.schedule=schedule;this.reply=reply;
    }
    void handle(Object id,JSONObject p) {
        String name=p.optString("tool"),key=p.optString("callId");JSONObject a=p.optJSONObject("arguments");
        if(closed||ui==null||a==null||!p.isNull("namespace")||key.isEmpty()||calls.size()>=32||!calls.add(key)||!(a.opt("path") instanceof String)){
            respond(id,false,"Invalid or expired request");return;
        }
        String path=a.optString("path");
        try {
            if(name.equals(WorkspaceFiles.LIST)||name.equals(WorkspaceFiles.READ)) {
                if(a.length()!=1||pending.size()>=8)throw new IllegalArgumentException();
                WorkspaceFiles.resolve(root,path,name.equals(WorkspaceFiles.LIST));
                pending.add(new Call(id,name,path));if(pending.size()==1)ask();
            }else if(name.equals(WorkspaceFiles.EDIT)||name.equals(WorkspaceFiles.CREATE)) {
                if(changes.size()>=8||changes.stream().anyMatch(v->v.rel.equals(path)))throw new IllegalArgumentException();
                changes.add(WorkspaceFiles.propose(root,path,a,read.get(path),name.equals(WorkspaceFiles.CREATE)));
                respond(id,true,"Proposal pending user review after this turn. Nothing has been saved. Do not claim it was saved.");
            }else respond(id,false,"Unsupported tool");
        }catch(Exception bad){respond(id,false,"Unavailable. Check path, file size and unique text. Read the file in this turn before proposing an edit.");}
    }
    private void ask(){
        Call q=pending.peek();if(q==null||closed)return;
        boolean list=q.name.equals(WorkspaceFiles.LIST);
        ui.ask(list?"向 Codex 发送目录列表？":"向 Codex 发送文件内容？",root.getFileName()+" / "+q.path+"\n\n仅限本次，内容会发送给模型服务。",yes->schedule.accept(()->{
            if(closed||q!=pending.peek())return;
            pending.remove();
            if(!yes)respond(q.id,false,"User declined");
            else try {
                String content=WorkspaceFiles.share(root,q.path,list);
                if(!list)read.put(q.path,content);
                respond(q.id,true,content);
            }catch(Exception e){respond(q.id,false,"Cannot read the requested file");}
            ask();
        }));
    }
    private void respond(Object id,boolean ok,String s){reply.accept(WorkspaceFiles.reply(id,ok,s));}
    void close(boolean completed,boolean rejectPending){
        if(closed)return;closed=true;
        if(!pending.isEmpty()&&ui!=null)ui.cancel();
        if(rejectPending)for(Call q:pending)respond(q.id,false,"Cancelled");
        pending.clear();read.clear();
        if(completed&& !changes.isEmpty() && ui!=null)ui.preview(List.copyOf(changes));
        changes.clear();
    }
}
