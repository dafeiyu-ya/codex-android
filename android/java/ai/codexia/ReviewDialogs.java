package ai.codexia;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Read consent and post-turn local diff review are separate operations. */
final class ReviewDialogs implements ProjectReview.Ui {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService disk=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"edit-save");t.setDaemon(true);return t;});
    private final ArrayDeque<WorkspaceFiles.Change> proposals=new ArrayDeque<>();
    private final ArrayDeque<WorkspaceFiles.Change> undo=new ArrayDeque<>();
    private Consumer<Boolean> answer;
    private AlertDialog active;
    private boolean busy;
    private int epoch;
    private String title,detail;
    public void ask(String title,String detail,Consumer<Boolean> yes){
        main.post(()->{
            WorkspaceGateway.waitingReview();
            this.title=title;this.detail=detail;this.answer=yes;
            main.postDelayed(()->{if(yes==answer)decide(false);},90000);
            show();
        });
    }
    public void preview(List<WorkspaceFiles.Change> edits){main.post(()->{proposals.addAll(edits);if(!edits.isEmpty())WorkspaceGateway.waitingReview();show();});}
    public void cancel(){main.post(()->{if(answer!=null){answer=null;dismiss();show();}});}
    void detach(){dismiss();}
    void clear(){epoch++;dismiss();proposals.clear();undo.clear();answer=null;}
    private void dismiss(){if(active!=null){active.dismiss();active=null;}}
    private void decide(boolean accept){Consumer<Boolean> cb=answer;answer=null;dismiss();if(cb!=null)cb.accept(accept);show();}
    void show(){
        MainActivity a=WorkspaceGateway.visibleActivity();if(a==null||busy||active!=null)return;
        if(answer!=null){
            active=new AlertDialog.Builder(a).setTitle(title).setMessage(detail)
              .setNegativeButton("拒绝",(d,w)->decide(false)).setPositiveButton("允许一次",(d,w)->decide(true))
              .setOnCancelListener(d->decide(false)).show();
            return;
        }
        if(!proposals.isEmpty())confirm(a,proposals.peek(),false);
    }
    void undo(MainActivity a){
        if(busy||active!=null||undo.isEmpty()){Toast.makeText(a,"当前没有可撤销的已保存修改",Toast.LENGTH_SHORT).show();return;}
        confirm(a,undo.peek(),true);
    }
    private void confirm(MainActivity a,WorkspaceFiles.Change edit,boolean reverse){
        TextView preview=new TextView(a);preview.setTypeface(android.graphics.Typeface.MONOSPACE);preview.setTextSize(14);
        preview.setPadding(36,18,36,18);preview.setText(edit.preview());ScrollView scroll=new ScrollView(a);scroll.addView(preview);
        Runnable decline=()->{dismiss();if(!reverse)proposals.remove(edit);show();};
        active=new AlertDialog.Builder(a).setTitle(reverse?"撤销这次保存？":edit.before==null?"创建文件？":"保存修改？")
          .setView(scroll).setNegativeButton(reverse?"取消":"不保存",(d,w)->decline.run()).setOnCancelListener(d->decline.run())
          .setPositiveButton(reverse?"确认撤销":"确认保存",(d,w)->{
              dismiss();busy=true;int generation=epoch;
              if(!reverse)proposals.remove(edit);
              disk.execute(()->{
                  boolean saved=false;
                  try{edit.save();saved=true;}catch(Exception ignored){ /* surface conflict without leaking local file content */ }
                  boolean ok=saved;
                  main.post(()->{busy=false;if(generation!=epoch){show();return;}
                      if(ok){if(reverse)undo.remove(edit);else{undo.push(edit.reverse());while(undo.size()>10)undo.removeLast();}}
                      Toast.makeText(a.getApplicationContext(),ok?(reverse?"已撤销":"已保存，可用 /undo 撤销"):"未保存：文件已变化或存储不可用",Toast.LENGTH_LONG).show();show();});
              });
          }).show();
    }
}
