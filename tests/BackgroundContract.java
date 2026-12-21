package ai.codexia;
import ai.codexia.ui.model.*;
import ai.codexia.ui.shell.SessionPageCache;
import ai.codexia.ui.net.NativeSseFrameReader;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static ai.codexia.Wire.obj;

public final class BackgroundContract {
    static void check(boolean value){if(!value)throw new AssertionError();}
    static NativeSessionPage page(String id,int n){
        return new NativeSessionPage(id,"x","/",1,List.of(new MsgFooterBlock("foot","m","assistant","", "z".repeat(n),false)),"",false,1,"",Map.of(),"boot",0,0,0,0);
    }
    public static void main(String[] args)throws Exception{
        check(BackgroundGaps.delay(0,90000)==0&&BackgroundGaps.delay(100,15100)==0&&BackgroundGaps.delay(100,17100)==17000);
        BackgroundLease state=new BackgroundLease();BackgroundLease.Work idle=BackgroundLease.Work.NONE;
        state.install(true);check(!state.manual()&&state.wanted());state.manual(true);state.install(false);check(state.manual());
        state.install(true);state.manual(false);check(state.installing()&&state.wanted());state.install(false);check(!state.wanted());
        state.manual(true);state.swiped();long old=state.probe();state.returned();check(!state.releaseIdle(old,idle));
        state.swiped();old=state.probe();state.manual(false);state.manual(true);check(!state.releaseIdle(old,idle));
        state.swiped();for(var work:List.of(new BackgroundLease.Work(1,0,0,false,false,false),new BackgroundLease.Work(0,1,0,false,false,false),new BackgroundLease.Work(0,0,1,false,false,false),new BackgroundLease.Work(0,0,0,true,false,false),new BackgroundLease.Work(0,0,0,false,true,false),new BackgroundLease.Work(0,0,0,false,false,true)))check(!state.releaseIdle(state.probe(),work));
        check(state.releaseIdle(state.probe(),idle)&&!state.wanted());
        var cache=new SessionPageCache(20,2000);cache.put("a",page("a",10));cache.put("b",page("b",10));check(cache.size()==2);
        cache.get("a");cache.put("c",page("c",10));check(cache.get("a")!=null&&cache.get("b")==null);
        cache.put("a",page("a",4000));check(cache.get("a")==null&&cache.get("c")!=null);cache.clear();check(cache.size()==0);
        for(boolean attached:List.of(false,true))for(boolean accepted:List.of(false,true)){
            var row=Map.<String,Object>of("id","r","sessionId","s","started",true,"accepted",accepted,"bound",true,"attached",attached,"canContinue",true);
            var intr=LiveStatusCodec.decodeSnapshotObj(Map.of("interrupted",List.of(row))).interruptedForSession("s");
            check(intr.canContinue()==(accepted&&!attached));
        }
        var events=new ArrayList<org.json.JSONObject>();var r=new CodexTurn(obj("id","r","mode","plan"),events::add);
        r.event("error",obj("willRetry",true));r.event("error",obj("willRetry",true));r.event("item/agentMessage/delta",obj("itemId","i","delta","ok"));
        check(events.size()>=3&&events.get(0).getString("stage").equals("retrying")&&events.get(1).getString("stage").isEmpty()&&events.stream().noneMatch(x->x.optString("op").equals("note")));
        var store=new ai.codexia.ui.store.Store<>(ChatState.initial(9,"s","s"),Runnable::run);
        var scheduler=new ai.codexia.ui.shell.ChatFrameBatcher.FrameScheduler(){
            Runnable task;
            public void schedule(Runnable next){task=next;}
            public void cancel(){task=null;}
        };
        var batcher=new ai.codexia.ui.shell.ChatFrameBatcher(store,scheduler);batcher.reset(9);batcher.background(true);
        batcher.enqueue(9,new NativeStreamEvent.RunLifecycle("run_start","s","r",false));
        batcher.enqueue(9,new NativeStreamEvent.RunLifecycle("run_end","s","r",false,8700,-1,0,543));
        check(batcher.pendingCount()==2);batcher.background(false);
        check(!store.getState().liveStreaming()&&store.getState().lastRunOutputTokens()==543&&batcher.pendingCount()==0);
        batcher.enqueue(8,new NativeStreamEvent.RunLifecycle("run_start","s","old",false));check(batcher.pendingCount()==0);
        var frames=new ArrayList<String>();String data="id: a.1\r\ndata: hello\r\n\r\nid: a.2\ndata: incomplete";
        NativeSseFrameReader.read(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)),1000,()->false,(id,json)->frames.add(id));
        check(frames.equals(List.of("a.1")));
        try{NativeSseFrameReader.read(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)),8,()->false,(id,json)->true);throw new AssertionError();}catch(NativeSseFrameReader.InvalidFrame ok){}
        System.out.println("PASS: foreground ownership, obsolete idle results, task and PTY protection, weighted LRU, interruption actions, transient retry and partial SSE frames");
    }
}
