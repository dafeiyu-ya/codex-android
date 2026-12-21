package ai.codexia.ui.shell;

import ai.codexia.ui.model.*;
import java.util.LinkedHashMap;

/** Recent tail pages, bounded by both count and an estimate of retained content.
 * A cache miss always falls back to the signed session endpoint. */
public final class SessionPageCache {
    public static final int DEFAULT_CAPACITY=20;
    private static final long DEFAULT_BYTES=8L<<20;
    private final int limit;
    private final long budget;
    private long used;
    private record Entry(NativeSessionPage page,long bytes){}
    private final LinkedHashMap<String,Entry> map=new LinkedHashMap<>(DEFAULT_CAPACITY,.75f,true);
    public SessionPageCache(){this(DEFAULT_CAPACITY);}
    public SessionPageCache(int limit){this(limit,DEFAULT_BYTES);}
    public SessionPageCache(int limit,long bytes){this.limit=Math.max(1,limit);budget=Math.max(1,bytes);}
    private static long estimate(NativeSessionPage page){
        long size=512L+2L*(page.title().length()+page.cwd().length());
        for(UiBlock b:page.blocks()){
            size+=256L;
            if(b instanceof ToolGroupBlock g){
                for(ToolEntry row:g.items())size+=256L+2L*(row.inputPreview().length()+row.outputPreview().length()+row.summary().length());
            }else if(b instanceof MsgFooterBlock f)size+=2L*f.copyText().length();
            else if(b instanceof CodeBlock c)size+=2L*c.code().length()+64L*c.tokens().size();
            else if(b instanceof ParagraphBlock p)size+=2L*p.text().length()+64L*p.spans().size();
            else size+=2L*b.fallbackPlainText().length();
        }
        for(ToolResultPatch r:page.toolResults().values())size+=128L+2L*r.text().length();
        return size;
    }
    public synchronized NativeSessionPage get(String id){Entry row=map.get(id);return row==null?null:row.page();}
    public synchronized void put(String id,NativeSessionPage page){
        if(id==null||id.isEmpty()||page==null)return;
        invalidate(id);long bytes=estimate(page);if(bytes>budget)return;
        map.put(id,new Entry(page,bytes));used+=bytes;
        while(map.size()>limit||used>budget)invalidate(map.keySet().iterator().next());
    }
    public synchronized void invalidate(String id){Entry old=map.remove(id);if(old!=null)used-=old.bytes();}
    public synchronized void clear(){map.clear();used=0;}
    public synchronized int size(){return map.size();}
}
