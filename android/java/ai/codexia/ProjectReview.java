package ai.codexia;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;
import static ai.codexia.WorkspaceFiles.*;

/** A separate document session per official turn. Responses to pending calls are serialized. */
final class ProjectReview {
    interface Ui {
        void ask(String title,String detail,Consumer<Boolean> decision);
        default void askCommand(String identity,String command,Consumer<Boolean> answer){
            ask("确认特权命令",identity+"\n"+command,answer);
        }
        default void askScope(String title,String detail,boolean session,Consumer<Boolean> yes){ask(title,detail,yes);}
        default void askProject(String detail,Consumer<String> answer){
            askScope("允许本会话读取项目？",detail,true,v->answer.accept(v?"read":"declined"));
        }
        default void authorizedSave(List<Change> batch,java.util.function.BooleanSupplier valid,Consumer<String> done){review(batch,done);}
        default void askThread(String detail,Consumer<String> decision){askScope("开启疯狂模式？",detail,true,ok->decision.accept(ok?"yes":"declined"));}
        default void askTrust(String detail,Consumer<String> decision){askScope("允许完全访问？",detail,true,ok->decision.accept(ok?"yes":"declined"));}
        void cancel();
        default boolean committing(){return false;}
        void preview(List<Change> changes);
        default Ui scope(String sid,String run,String cwd){return this;}
        default void review(List<Change> changes,Consumer<String> done){done.accept("deferred");}
        default void load(java.util.concurrent.Callable<Read> job,Consumer<Read> done){
            try{done.accept(job.call());}catch(Exception e){done.accept(null);}
        }
    }
    record Read(String output,String original,boolean rangeExceeded){
        Read(String output,String original){this(output,original,false);}
    }
    private record Call(Object id,String name,String path,JSONObject args){}
    private static final class Seen {
        final String original;
        final List<String> parts=new ArrayList<>();
        Seen(String s){original=s;}
        boolean permits(String text){return !text.isEmpty()&&parts.stream().anyMatch(x->x.contains(text));}
    }
    // This grant is never serialized. Its lifetime is one session in one CLI account/process.
    static final class Grant {
        private Path root;
        private Object identity;
        private volatile boolean writable;
        void clear(){writable=false;root=null;identity=null;}
        boolean canWrite(Path selected,Object current){return writable&&matches(selected,current);}
        void approveWrite(Path selected,Object current){allow(selected,current);writable=true;}
        boolean matches(Path selected,Object current){return selected.equals(root)&&current!=null&&current.equals(identity);}
        void allow(Path selected,Object current){if(!matches(selected,current))writable=false;root=selected;identity=current;}
    }
    private String mode="default";
    private Grant grant=new Grant();
    private boolean projectScope,deniedScope;
    private volatile int accessEpoch;
    void configure(String mode,boolean projectScope,Grant session){
        this.mode=mode;this.projectScope=projectScope;
        if("sessionRead".equals(mode)||"plan".equals(mode))grant=session;else session.clear();
    }
    void revoke(){
        accessEpoch++;grant.clear();
        if(grouped()&&!"plan".equals(mode))mode="default";
    }
    private boolean grouped(){return mode.equals("sessionRead")||mode.equals("plan")||mode.equals("turnRead");}
    private final Path root;
    private final Ui ui;
    private final Consumer<Runnable> schedule;
    private final Consumer<JSONObject> reply;
    private final Map<String,Seen> read=new LinkedHashMap<>();
    private final Set<String> calls=new HashSet<>();
    private final LinkedHashMap<String,Change> changes=new LinkedHashMap<>();
    private final ArrayDeque<Call> pending=new ArrayDeque<>();
    private volatile boolean closed;
    private boolean blocked;
    private int delivery,submissions;
    ProjectReview(String cwd,Ui ui,Consumer<Runnable> schedule,Consumer<JSONObject> reply){
        root=Paths.get(cwd);this.ui=ui;this.schedule=schedule;this.reply=reply;
    }
    void handle(Object id,JSONObject p){
        String name=p.optString("tool"),key=p.optString("callId");JSONObject a=p.optJSONObject("arguments");
        if(closed||ui==null||a==null||!p.isNull("namespace")||key.isEmpty()||calls.size()>=80||!calls.add(key)
              ||pending.size()>=16||!supports(name)||(!REVIEW.equals(name)&&!(a.opt("path") instanceof String))){
            respond(id,false,"Invalid or expired project request");return;
        }
        pending.add(new Call(id,name,a.optString("path"),a));if(pending.size()==1)runNext();
    }
    private boolean alive(Call c){return !closed&&pending.peek()==c;}
    private void finish(Call c,boolean ok,String result){
        if(!alive(c))return;
        pending.remove();respond(c.id,ok,result);runNext();
    }
    private void runNext(){
        Call c=pending.peek();if(c==null||closed)return;
        try{
            if("dontAsk".equals(mode)){finish(c,false,"Access disabled for this turn");return;}
            if("plan".equals(mode)&&(REVIEW.equals(c.name)||EDIT.equals(c.name)||CREATE.equals(c.name))){
                finish(c,false,Prompts.feedbackFilesystemPlanReadOnly());return;
            }
            if(REVIEW.equals(c.name)){submit(c);return;}
            if(EDIT.equals(c.name)||CREATE.equals(c.name)){stage(c);return;}
            if(delivery>=2*SOURCE_MAX)throw new IOException("本轮项目内容已达上限");
            boolean list=LIST.equals(c.name),tree=TREE.equals(c.name),search=SEARCH.equals(c.name),range=RANGE.equals(c.name);
            if(c.args.length()!=(search?2:range?3:1))throw new IOException("参数无效");
            String what=list?"目录列表":tree?"目录树":search?"匹配的文件名和代码行":"文件内容";
            String hint=root.getFileName()+" / "+c.path;
            if(search){
                String q=c.args.optString("query");
                if(!(c.args.opt("query") instanceof String)||q.trim().isEmpty()||q.length()>160||q.indexOf('\n')>=0||q.indexOf('\r')>=0)throw new IOException(Prompts.feedbackFilesystemSingleLineQuery());
                hint+="\n递归搜索："+q+"\n最多返回 80 处匹配，包含行内其他内容。";
            }
            if(range){int from=ProjectScan.number(c.args,"startLine"),to=ProjectScan.number(c.args,"endLine");
                if(to<from||to-from>=400)throw new IOException("每次最多 400 行");
                hint+="\n第 "+from+" 至 "+to+" 行";
            }
            Change draft=changes.get(c.path);
            if(draft==null)resolve(root,c.path,list||tree||search);
            else hint+="\n当前未保存的草稿";
            final int epoch=accessEpoch;
            final Object identity=grouped()&&projectScope?platform.directory(root):null;
            final boolean batch=identity!=null;
            Consumer<Boolean> decide=yes->schedule.accept(()->{
                if(!alive(c))return;
                if(epoch!=accessEpoch){finish(c,false,"Access mode changed");return;}
                if(!yes){if(batch)deniedScope=true;finish(c,false,"User declined this request");return;}
                if(batch&&!sameDirectory(identity)){grant.clear();finish(c,false,"Project directory changed");return;}
                if(batch)grant.allow(root,identity);
                ui.load(()->read(c,draft),result->schedule.accept(()->{
                    if(!alive(c))return;
                    if(epoch!=accessEpoch||batch&&!sameDirectory(identity)){grant.clear();finish(c,false,"Directory or consent changed");return;}
                    if(result==null){finish(c,false,Prompts.feedbackFilesystemReadFailed());return;}
                    if(result.rangeExceeded()){finish(c,false,Prompts.feedbackFilesystemNarrowRange());return;}
                    if(result.original!=null){
                        Seen seen=read.get(c.path);
                        if(seen==null||!seen.original.equals(result.original)){
                            if(read.size()>=8)read.remove(read.keySet().iterator().next());
                            read.put(c.path,seen=new Seen(result.original));
                        }
                        seen.parts.add(result.output);
                    }
                    delivery+=result.output.length();finish(c,true,result.output);
                }));
            });
            if(batch){
                boolean session=!"turnRead".equals(mode);
                if(deniedScope){finish(c,false,"User denied project access this turn");return;}
                if(grant.matches(root,identity)){decide.accept(true);return;}
                String term=session?"本会话":"本轮";
                String detail="项目："+root+"\n首次请求："+what+" · "+c.path+"\n\n允许后，"+term+"可在该项目中列目录、搜索并读取符合规则的文本文件，不再逐个询问。文件名、匹配行和正文可能发送给模型服务。"
                    +"\n\n只授权读取，不包含保存或命令。切换模式可撤销授权。";
                if(mode.equals("sessionRead")){
                    String message="项目："+root+"\n\n本会话可读取项目文本、搜索和列目录。相关内容会发送给模型。\n\n「读写」还允许自动保存项目内新增和修改的文本文件，不逐批询问，不包含删除、运行命令或联网。可用 /undo 撤销。\n\n「仅授权读取」仍可逐批审阅改动。切换模式或重启工作台后授权失效。";
                    ui.askProject(message,choice->schedule.accept(()->{
                        if(!alive(c))return;
                        if(epoch==accessEpoch&&"write".equals(choice)&&sameDirectory(identity))grant.approveWrite(root,identity);
                        decide.accept("read".equals(choice)||"write".equals(choice));
                    }));
                }else ui.askScope("允许"+term+"连续读取项目？",detail,session,decide);
            }else{
                if(grouped())hint+="\n尚未绑定独立项目，不会授权整个工作区。";
                ui.ask("向 Codex 发送"+what+"？",hint+"\n\n仅限本次。内容会发送给模型服务。",decide);
            }
        }catch(IOException invalid){
            String reason=invalid instanceof java.nio.file.FileSystemException?Prompts.feedbackFilesystemCheckPath():invalid.getMessage();
            finish(c,false,reason==null?"Cannot access the requested project file":Wire.clip(reason,200));
        }
        catch(Exception invalid){finish(c,false,"Invalid path, file format or tool arguments.");}
    }
    private boolean sameDirectory(Object id){
        try{return root.toRealPath().equals(root)&&id.equals(platform.directory(root));}
        catch(Exception changed){return false;}
    }
    private Read read(Call c,Change draft)throws IOException{
        if(LIST.equals(c.name))return new Read(share(root,c.path,true),null);
        if(TREE.equals(c.name)||SEARCH.equals(c.name))return new Read(ProjectScan.scan(root,c.path,SEARCH.equals(c.name)?c.args.optString("query"):null),null);
        boolean range=RANGE.equals(c.name);
        String s=draft!=null?draft.after:text(bytes(resolve(root,c.path,false),range?SOURCE_MAX:MAX));
        if(!range&&s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>MAX)return null;
        try{
            String body=range?ProjectScan.range(s,ProjectScan.number(c.args,"startLine"),ProjectScan.number(c.args,"endLine")):s;
            return new Read(body,s);
        }catch(ProjectScan.RangeTooLarge oversized){
            // Preserve this specific, non-sensitive failure through the async reader. Never echo raw IO errors.
            return new Read(null,null,true);
        }
    }
    private void stage(Call c)throws IOException{
        if(blocked)throw new IOException(Prompts.feedbackFilesystemDeclinedBatch());
        Change draft=changes.get(c.path);Seen seen=read.get(c.path);
        if(changes.size()>=12&&draft==null)throw new IOException("最多同时预览 12 个文件");
        if(EDIT.equals(c.name)&&draft==null&&(seen==null||!seen.permits(c.args.optString("oldText"))))throw new IOException(Prompts.feedbackFilesystemReadSourceFirst());
        Change next=WorkspaceFiles.propose(root,c.path,c.args,seen==null?null:seen.original,CREATE.equals(c.name),draft);
        if(draft!=null&&draft.before!=null){
            if(seen==null||(!seen.permits(next.minus)&&!draft.plus.contains(next.minus)))throw new IOException(Prompts.feedbackFilesystemReadDraftFirst());
        }
        int size=next.after.length();
        for(Change other:changes.values())if(!other.rel.equals(c.path)){
            if(other.rel.startsWith(c.path+"/")||c.path.startsWith(other.rel+"/"))throw new IOException("文件与目录路径冲突");
            size+=other.after.length();
        }
        if(size>3*SOURCE_MAX)throw new IOException(Prompts.feedbackFilesystemReviewBeforeStaging());
        if(next.after.equals(next.before))changes.remove(c.path);else changes.put(c.path,next);
        finish(c,true,Prompts.feedbackFilesystemDraftPending());
    }
    private void submit(Call c)throws IOException{
        if(c.args.length()!=0||changes.isEmpty()||++submissions>4)throw new IOException("没有可提交的修改，或已达到本轮审核上限");
        List<Change> batch=List.copyOf(changes.values());
        for(Change change:batch)change.validate();
        int epoch=accessEpoch;
        Object key=projectScope&&mode.equals("sessionRead")?platform.directory(root):null;
        boolean auto=key!=null&&grant.canWrite(root,key)&&sameDirectory(key);
        Consumer<String> completed=status->schedule.accept(()->{
            if(!alive(c))return;
            if(status.equals("deferred")){finish(c,false,Prompts.feedbackFilesystemDeferredReview());return;}
            changes.clear();
            boolean ok=status.equals("saved");
            for(Change change:batch)read.remove(change.rel);
            if(status.equals("declined"))blocked=true;
            finish(c,ok,ok?Prompts.feedbackFilesystemSavedBatch(String.valueOf(batch.size())):blocked?Prompts.feedbackFilesystemSaveDeclined():Prompts.feedbackFilesystemSaveConflict());
        });
        if(auto)ui.authorizedSave(batch,()->!closed&&epoch==accessEpoch&&grant.canWrite(root,key)&&sameDirectory(key),completed);
        else ui.review(batch,completed);
    }
    private void respond(Object id,boolean ok,String s){reply.accept(WorkspaceFiles.reply(id,ok,s));}
    void resolveRequest(Object requestId){
        if(closed||requestId==null)return;
        String want=(requestId instanceof Number?"n:":"s:")+requestId;
        Call head=pending.peek();
        for(Call c:List.copyOf(pending)){
            String key=(c.id instanceof Number?"n:":"s:")+c.id;
            if(!key.equals(want))continue;
            boolean wasHead=c==head;
            pending.remove(c);
            if(wasHead){
                if(ui!=null)ui.cancel();
                runNext();
            }
            return;
        }
    }
    void close(boolean completed,boolean rejectPending){
        if(closed)return;closed=true;
        if(!pending.isEmpty()&&ui!=null)ui.cancel();
        if(rejectPending)for(Call q:pending)respond(q.id,false,"Cancelled");
        pending.clear();read.clear();
        if(completed&&!changes.isEmpty()&&ui!=null)ui.preview(List.copyOf(changes.values()));
        changes.clear();
    }
}
