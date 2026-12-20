package ai.codexia.ui.model;

import java.util.List;

/** One deadline per real tool boundary. A result update never restarts the text catch-up. */
public final class ToolHandoff {
    static final int SHORT_TAIL=80;
    static final double WINDOW_MS=80.0;
    private String group="";
    private double remaining;
    void reset(){group="";remaining=0;}

    int floor(List<UiBlock> target,int index,int queued,double dt){
        int i=index;
        boolean code=false;
        while(i<target.size()&&StreamRevealText.isPaceable(target.get(i))){
            code|=target.get(i) instanceof CodeBlock;i++;
        }
        if(i>=target.size()||!(target.get(i) instanceof ToolGroupBlock g)||!g.msgId().equals(target.get(index).msgId())){
            reset();return 0;
        }
        if(!group.equals(g.blockId())){
            // Taper the budget through medium prose rather than jumping at 80 → 81 characters.
            group=g.blockId();
            remaining=code||queued>2*SHORT_TAIL?0:WINDOW_MS+7.0*Math.max(0,queued-SHORT_TAIL);
        }
        if(remaining<=0||code||queued>2*SHORT_TAIL){remaining=0;return 0;}
        double left=remaining;
        remaining=Math.max(0,left-dt);
        return remaining<=0?queued:Math.max(1,(int)Math.floor(queued*dt/left));
    }

    public record Hint(String activity,ToolGroupBlock pending){}
    private static final Hint NONE=new Hint("",null);
    /** Only inspect the active assistant segment. Match the group already committed, not the last requested diff. */
    public static Hint hint(List<UiBlock> target,List<UiBlock> shown){
        if(target==null||target.isEmpty())return NONE;
        String msg=target.get(target.size()-1).msgId();if(!msg.startsWith("live:"))return NONE;
        ToolGroupBlock pending=null;boolean seen=false;
        String last=null;
        for(int i=target.size()-1;i>=0;i--){
            UiBlock block=target.get(i);if(!msg.equals(block.msgId()))break;
            if(block instanceof MsgFooterBlock)continue;
            if(block instanceof MsgHeaderBlock header){
                if(!header.streaming()&&(pending==null||pending.status().equals("running")))return NONE;
                return new Hint(header.activity(),pending);
            }
            if(block instanceof PermCardBlock perm&&!perm.resolved())return NONE;
            if(block instanceof ToolGroupBlock g){
                if(last==null){
                    last="";
                    for(int j=shown.size()-1;j>=0;j--){
                        UiBlock visible=shown.get(j);if(!msg.equals(visible.msgId()))break;
                        if(visible instanceof ToolGroupBlock){last=visible.blockId();break;}
                    }
                }
                if(last.equals(g.blockId()))seen=true;
                if(!seen&&!g.items().isEmpty()&&!g.items().get(0).isThinking())pending=g;
            }
        }
        return NONE;
    }
}
