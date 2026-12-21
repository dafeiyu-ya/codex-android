package ai.codexia;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import ai.codexia.WorkspaceFiles.Change;

/** One visible review at a time, independently cancellable by the owning session and run. */
final class ReviewDialogs {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService disk=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"documents");t.setDaemon(true);return t;});
    private final ArrayDeque<Request> pending=new ArrayDeque<>();
    private final ArrayDeque<Batch> undo=new ArrayDeque<>();
    private AlertDialog active;
    private SaveJournal journal;
    private volatile String account="";
    void journal(SaveJournal j){journal=j;}
    void account(String scope){
        if(scope==null||scope.isEmpty()||account.equals(scope))return;
        account=scope;recover(scope);
    }
    private void recover(String scope){
        int at=epoch;
        disk.execute(()->{
            try{
                SaveJournal.Recovery rec=journal.inspect(scope);if(rec==null)return;
                main.post(()->{
                    if(at!=epoch||!scope.equals(account))return;
                    Request r=new Request();r.owner=new Scope("恢复","",rec.root().toString());r.recovery=rec;r.user=scope;
                    pending.addFirst(r);dismiss();show();
                });
            }catch(Exception ex){main.post(()->{MainActivity a=WorkspaceGateway.visibleActivity();if(a!=null&&at==epoch)toast(a,"中断记录异常或目录已更换，未自动处理");});}
        });
    }
    private void recoveryDialog(MainActivity a,Request r){
        SaveJournal.Recovery info=r.recovery;
        String message="项目："+info.root()+"\n与保存后相符："+info.rollback().size()+" · 原样："+info.untouched()+" · 冲突："+info.conflicts()+"\n\n没有自动写回或重发。保留现状只清除恢复记录；冲突文件不会被覆盖。";
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle(info.committed()?"上次保存已完成":"上次保存中断").setMessage(message)
            .setNegativeButton("稍后处理",(d,w)->resolve(r,"later")).setOnCancelListener(d->resolve(r,"later"))
            .setNeutralButton("保留现状",(d,w)->{
                disk.execute(()->{try{journal.dismiss(r.user,info.binding());}catch(Exception e){main.post(()->toast(a,"记录未清除"));}});resolve(r,"kept");
            });
        if(!info.rollback().isEmpty()&&!info.committed())b.setPositiveButton("审核可回退项",(d,w)->{
            dismiss();r.batch=new Batch("",info.rollback());r.reverse=true;show();
        });
        active=b.show();
    }
    private volatile boolean busy;
    private volatile int epoch;
    private record Batch(String session,List<Change> changes){}
    private static final class Request {
        String title,detail,command,allow="允许一次";
        Scope owner;
        int index,seen,page;
        Batch batch;
        boolean reverse,projectChoice,trustChoice,threadChoice;
        java.util.function.BooleanSupplier authorized;
        SaveJournal.Recovery recovery;
        String user;
        Consumer<String> callback;
        Runnable expire;
    }
    ProjectReview.Ui forRun(String sid,String id,String cwd){return new Scope(sid,id,cwd);}
    private final class Scope implements ProjectReview.Ui {
        final String session,tag;
        final int born=epoch;
        volatile boolean cancelled,writing;
        public boolean committing(){return writing;}
        Scope(String sid,String id,String cwd){
            session=sid;tag=new java.io.File(cwd).getName()+" · "+sid.substring(0,Math.min(8,sid.length()));
        }
        public void ask(String title,String detail,Consumer<Boolean> yes){
            Request r=new Request();r.title=title;r.detail=detail;r.owner=this;
            r.callback=status->yes.accept(status.equals("yes"));post(r);
        }
        public void askCommand(String source,String command,Consumer<Boolean> answer){
            Request r=new Request();r.title="确认特权命令";r.owner=this;r.command=command;r.detail=source;
            r.callback=status->answer.accept(status.equals("yes"));post(r);
        }
        public void askScope(String title,String detail,boolean persist,Consumer<Boolean> yes){
            Request r=new Request();r.title=title;r.detail=detail;r.owner=this;
            r.allow=persist?"允许本会话":"允许本轮";
            r.callback=status->yes.accept(status.equals("yes"));post(r);
        }
        public void askThread(String detail,Consumer<String> choice){
            Request r=new Request();r.owner=this;r.title="开启疯狂模式 · 旧会话";r.detail=detail;
            r.threadChoice=true;r.allow="授权并保留原线程";r.callback=choice;post(r);
        }
        public void askTrust(String detail,Consumer<String> choice){
            Request r=new Request();r.owner=this;r.title="授权完全访问";r.detail=detail;r.trustChoice=true;
            r.allow="仅本会话";r.callback=choice;post(r);
        }
        public void askProject(String detail,Consumer<String> answer){
            Request r=new Request();r.owner=this;r.title="本会话的项目权限";r.detail=detail;r.projectChoice=true;
            r.allow="允许读写";r.callback=answer;post(r);
        }
        public void authorizedSave(List<Change> changes,java.util.function.BooleanSupplier valid,Consumer<String> done){
            Request r=new Request();r.owner=this;r.batch=new Batch(session,changes);r.authorized=valid;r.callback=done;post(r);
        }
        public void preview(List<Change> changes){review(changes,null);}
        public void review(List<Change> changes,Consumer<String> cb){
            Request r=new Request();r.owner=this;r.batch=new Batch(session,changes);r.callback=cb;post(r);
        }
        private void post(Request r){
            main.post(()->{
                if(cancelled||born!=epoch)return;
                pending.add(r);WorkspaceGateway.waitingReview();show();
                if(r.callback!=null){
                    r.expire=()->{if(pending.contains(r))resolve(r,"declined");};
                    main.postDelayed(r.expire,r.batch==null?180000L:600000L);
                }
            });
        }
        public void load(Callable<ProjectReview.Read> job,Consumer<ProjectReview.Read> callback){
            disk.execute(()->{
                if(cancelled||born!=epoch)return;
                ProjectReview.Read data;
                try {data=job.call();}catch(Exception e){data=null;}
                if(!cancelled&&born==epoch)callback.accept(data);
            });
        }
        public void cancel(){
            cancelled=true;
            main.post(()->{
                if(pending.peek()!=null&&pending.peek().owner==this)dismiss();
                pending.removeIf(q->{if(q.owner!=this)return false;removeExpiry(q);return true;});show();
            });
        }
    }
    boolean saving(){return busy;}
    boolean waiting(){return !pending.isEmpty();}
    void detach(){dismiss();}
    private void removeExpiry(Request r){if(r.expire!=null){main.removeCallbacks(r.expire);r.expire=null;}}
    void clear(){account="";epoch++;dismiss();for(Request r:pending)removeExpiry(r);pending.clear();undo.clear();WorkspaceGateway.reviewCleared(this);}
    void shutdown(){clear();disk.shutdown();}
    private void dismiss(){if(active!=null){active.dismiss();active=null;}}
    private void resolve(Request r,String status){
        if(pending.peek()==r)dismiss();
        if(!pending.remove(r))return;removeExpiry(r);
        if(r.callback!=null)r.callback.accept(status);
        show();
    }
    void show(){
        if(pending.isEmpty())WorkspaceGateway.reviewCleared(this);
        MainActivity a=WorkspaceGateway.visibleActivity();Request r=pending.peek();
        if(a==null||busy||active!=null||r==null||r.owner.cancelled)return;
        if(r.recovery!=null&&r.batch==null){recoveryDialog(a,r);return;}
        if(r.authorized!=null){
            if(!r.authorized.getAsBoolean()){resolve(r,"declined");return;}
            save(a,r);return;
        }
        if(r.batch!=null){confirm(a,r);return;}
        AlertDialog.Builder question=new AlertDialog.Builder(a).setTitle(r.title).setMessage(r.owner.tag+"\n"+r.detail)
            .setNegativeButton("拒绝",(d,w)->resolve(r,"declined")).setPositiveButton(r.allow,(d,w)->resolve(r,r.projectChoice?"write":"yes"))
            .setOnCancelListener(d->resolve(r,"declined"));
        ScrollView commandPreview=null;
        if(r.command!=null){
            question.setMessage(null);
            int pad=(int)(20*a.getResources().getDisplayMetrics().density);
            LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(pad,pad/2,pad,0);
            TextView source=new TextView(a);source.setText(r.detail+" · 目录 /\n会话 "+r.owner.session.substring(0,Math.min(8,r.owner.session.length())));body.addView(source);
            ScrollView scroll=new ScrollView(a);commandPreview=scroll;TextView command=new TextView(a);command.setTypeface(Typeface.MONOSPACE);
            command.setTextDirection(View.TEXT_DIRECTION_LTR);command.setText(r.command);command.setPadding(0,pad/2,0,pad/2);
            scroll.addView(command);body.addView(scroll,new LinearLayout.LayoutParams(-1,Math.min(pad*7,a.getResources().getDisplayMetrics().heightPixels/4)));
            TextView warning=new TextView(a);warning.setText("只允许这一次。输出将发送给模型并写入会话，系统修改可能持续生效。若包含私密数据或并非你要求的操作，请拒绝。");body.addView(warning);
            question.setView(body);
            question.setPositiveButton("仅执行一次",(d,w)->resolve(r,active==d&&pending.peek()==r&&WorkspaceGateway.visibleActivity()==a&&!r.owner.cancelled&&r.owner.born==epoch?"yes":"declined"));
        }
        if(r.threadChoice)question.setNeutralButton("授权并换新线程",(d,w)->resolve(r,"renew"));
        if(r.trustChoice)question.setNeutralButton("信任此项目",(d,w)->resolve(r,"trust"));
        if(r.projectChoice)question.setNeutralButton("仅授权读取",(d,w)->resolve(r,"read"));
        active=question.show();
        if(commandPreview!=null){
            ScrollView preview=commandPreview;Button once=active.getButton(AlertDialog.BUTTON_POSITIVE);
            once.setEnabled(false);
            Runnable refresh=()->{
                boolean read=preview.getHeight()>0&&!preview.canScrollVertically(1);
                once.setEnabled(read);once.setText(read?"仅执行一次":"请查看完整命令");
            };
            preview.addOnLayoutChangeListener((v,l,t,right,b,ol,ot,or,ob)->refresh.run());
            preview.setOnScrollChangeListener((v,x,y,px,py)->refresh.run());preview.post(refresh);
        }
        if(r.projectChoice||r.trustChoice||r.threadChoice)active.getButton(AlertDialog.BUTTON_NEUTRAL).setFilterTouchesWhenObscured(true);
        active.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    void undo(MainActivity a,String sid){
        if(busy||!pending.isEmpty()){toast(a,"请先完成当前审核");return;}
        for(Batch b:undo)if(!sid.isEmpty()&&sid.equals(b.session)){
            Request r=new Request();r.owner=new Scope(sid,"",b.changes.get(0).root.toString());r.batch=b;r.reverse=true;
            pending.add(r);show();return;
        }
        toast(a,"当前会话没有可撤销的保存");
    }
    private static void toast(MainActivity a,String s){Toast.makeText(a.getApplicationContext(),s,Toast.LENGTH_LONG).show();}
    private void confirm(MainActivity a,Request r){
        List<Change> edits=r.batch.changes;int size=edits.size();
        int pad=(int)(16*a.getResources().getDisplayMetrics().density);
        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(pad,pad/2,pad,0);
        TextView index=new TextView(a);index.setTextSize(13);box.addView(index);
        ScrollView scroll=new ScrollView(a);TextView preview=new TextView(a);preview.setTextSize(13);preview.setTypeface(Typeface.MONOSPACE);
        preview.setPadding(0,pad/2,0,pad);scroll.addView(preview);box.addView(scroll,new LinearLayout.LayoutParams(-1,Math.min(pad*25,a.getResources().getDisplayMetrics().heightPixels/2)));
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle((r.reverse?"撤销修改":"审核修改")+" · "+size+" 个文件")
          .setView(box).setNegativeButton(r.reverse?"取消":"全部拒绝",(d,w)->resolve(r,"declined"))
          .setNeutralButton("上一个",null).setPositiveButton("下一项",null).setOnCancelListener(d->resolve(r,"declined")).create();
        active=dialog;dialog.show();
        Button back=dialog.getButton(AlertDialog.BUTTON_NEUTRAL),advance=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        advance.setFilterTouchesWhenObscured(true);
        final int chunk=12000;
        final String[] full={edits.get(r.index).preview()};
        Runnable draw=()->{
            int pages=Math.max(1,(full[0].length()+chunk-1)/chunk);
            r.page=Math.min(r.page,pages-1);
            index.setText(r.owner.tag+"   "+(r.index+1)+" / "+size+(pages>1?" · 第 "+(r.page+1)+" / "+pages+" 页":""));
            int start=r.page*chunk,pageEnd=Math.min(full[0].length(),start+chunk);
            if(start>0&&Character.isLowSurrogate(full[0].charAt(start)))start--;
            if(pageEnd<full[0].length()&&Character.isLowSurrogate(full[0].charAt(pageEnd)))pageEnd--;
            String diff=full[0].substring(start,pageEnd);
            android.text.SpannableString styled=new android.text.SpannableString(diff);
            boolean dark=ai.codexia.ui.theme.UiPaletteCompat.night(a);
            for(int i=0;i<diff.length();){
                int end=diff.indexOf('\n',i);if(end<0)end=diff.length();
                boolean plus=diff.startsWith("+ ",i),minus=diff.startsWith("− ",i);
                if(plus||minus)styled.setSpan(new android.text.style.ForegroundColorSpan(plus?(dark?0xff8bdba8:0xff096638):(dark?0xffffa299:0xffad2626)),i,end,33);
                i=end+1;
            }
            preview.setText(styled);scroll.scrollTo(0,0);
            back.setVisibility(size==1&&pages==1?View.GONE:View.VISIBLE);back.setEnabled(r.index>0||r.page>0);back.setText(r.page>0?"上一页":"上一个");
            advance.setText(r.page+1<pages?"下一页":r.index+1<size?"下一项":r.reverse?"确认撤销":"确认保存");
            r.seen=Math.max(r.seen,r.index+1);
        };
        back.setOnClickListener(v->{
            if(r.page>0)r.page--;
            else if(r.index>0){r.index--;full[0]=edits.get(r.index).preview();r.page=(full[0].length()-1)/chunk;}
            draw.run();
        });
        advance.setOnClickListener(v->{
            if((r.page+1)*chunk<full[0].length()){r.page++;draw.run();return;}
            if(r.index+1<size){r.page=0;r.index++;full[0]=edits.get(r.index).preview();draw.run();return;}
            if(r.seen==size&&active==dialog&&pending.peek()==r&&!r.owner.cancelled)save(a,r);
        });draw.run();
    }
    private void save(MainActivity a,Request r){
        if(r.owner.cancelled||r.owner.born!=epoch||WorkspaceGateway.visibleActivity()!=a)return;
        if(a.hasDirtyViewer()){toast(a,"编辑器还有未保存的修改或正在保存，未覆盖。请先处理草稿。");resolve(r,"编辑器有未保存内容");return;}
        r.owner.writing=true;busy=true;dismiss();pending.remove(r);removeExpiry(r);
        disk.execute(()->{
            String error="";
            try{
                if(r.owner.born!=epoch||r.owner.cancelled)throw new java.io.IOException("授权已失效");
                for(Change c:r.batch.changes){
                    String path=c.root.resolve(c.rel).toString();
                    if(ai.codexia.ui.theme.UiPrefsStore.getDraft(a.getApplicationContext(),path)!=null)
                        throw new java.io.IOException("文件具有未保存草稿："+c.rel);
                }
                {
                    if(r.authorized!=null&&!r.authorized.getAsBoolean())throw new java.io.IOException("会话授权已失效");
                    WorkspaceFiles.saveAll(r.batch.changes,()->r.owner.born==epoch&&!r.owner.cancelled&&(r.authorized==null||r.authorized.getAsBoolean()));
                    if(r.recovery!=null)journal.dismiss(r.user,r.recovery.binding());
                }
            }
            catch(Exception e){error=e instanceof java.io.IOException&&e.getMessage()!=null?Wire.clip(e.getMessage(),150):"存储不可用";}
            String why=error;
            main.post(()->{
                busy=false;
                if(r.owner.born!=epoch){show();return;}
                boolean ok=why.isEmpty();
                if(ok){
                    if(r.reverse)undo.remove(r.batch);else undo.push(new Batch(r.owner.session,WorkspaceFiles.reversed(r.batch.changes)));
                    int chars=0;for(Batch batch:undo)for(Change ch:batch.changes)chars+=(ch.after==null?0:ch.after.length())+(ch.before==null?0:ch.before.length());
                    while(undo.size()>1&&(undo.size()>10||chars>8000000)){
                        for(Change ch:undo.removeLast().changes)chars-=(ch.after==null?0:ch.after.length())+(ch.before==null?0:ch.before.length());
                    }
                    MainActivity current=WorkspaceGateway.visibleActivity();if(current!=null)current.refreshDocuments();
                }
                toast(a,ok?(r.reverse?"已撤销本组修改":"已保存 "+r.batch.changes.size()+" 个文件，可用 /undo 撤销"):"未完成："+why);
                if(r.callback!=null&&!r.owner.cancelled)r.callback.accept(ok?"saved":"conflict");
                show();
            });
        });
    }
}
