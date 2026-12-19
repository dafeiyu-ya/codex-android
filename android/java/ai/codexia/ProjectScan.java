package ai.codexia;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;
import static ai.codexia.WorkspaceFiles.*;

/** A bounded, literal search of an explicitly approved scope. Never uses an external process. */
final class ProjectScan extends SimpleFileVisitor<Path> {
    private final Path root,dir;
    private final String query;
    private int entries,remaining=12*1024*1024,available=40000;
    private boolean truncated;
    private final JSONArray results=new JSONArray();
    private final long deadline=System.nanoTime()+4000000000L;
    private ProjectScan(Path root,Path dir,String query){this.root=root;this.dir=dir;this.query=query;}
    static String scan(Path root,String rel,String query)throws IOException {
        Path dir=resolve(root,rel,true);
        if(!Files.isDirectory(dir,NO))throw new IOException("不是项目文件夹");
        ProjectScan scan=new ProjectScan(root,dir,query);
        Files.walkFileTree(dir,EnumSet.noneOf(java.nio.file.FileVisitOption.class),12,scan);
        return obj("entries",scan.results,"partial",scan.truncated).toString();
    }
    private FileVisitResult limit(){truncated=true;return FileVisitResult.TERMINATE;}
    private boolean full(){return entries++>3000||available<200||results.length()>=(query==null?480:80)||System.nanoTime()>deadline||Thread.currentThread().isInterrupted();}
    public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes st){
        if(full())return limit();
        if(!dir.equals(p)){
            String n=p.getFileName().toString();
            if(denied(n)||n.matches("vendor|target|build|dist|out|coverage"))return FileVisitResult.SKIP_SUBTREE;
            if(query==null)add(p,"/",0);
        }
        return FileVisitResult.CONTINUE;
    }
    private void add(Path p,String line,int i){
        String rel=root.relativize(p).toString();
        Object item=query==null?rel+line:obj("path",rel,"line",i,"text",line);
        available-=item.toString().getBytes(StandardCharsets.UTF_8).length;
        if(available>=0)results.put(item);else truncated=true;
    }
    public FileVisitResult visitFile(Path p,BasicFileAttributes st){
        if(full())return limit();
        if(st.isDirectory())truncated=true;
        if(!st.isRegularFile()||denied(p.getFileName().toString()))return FileVisitResult.CONTINUE;
        try{
            if(query==null){add(p,"",0);return FileVisitResult.CONTINUE;}
            if(st.size()>SOURCE_MAX){truncated=true;return FileVisitResult.CONTINUE;}
            if(st.size()>remaining)return limit();
            Path safe=resolve(root,root.relativize(p).toString(),false);
            remaining-=st.size();String s=text(bytes(safe,SOURCE_MAX));
            int n=1;
            for(int i=0;i<s.length();n++){
                int end=s.indexOf('\n',i);if(end<0)end=s.length();
                String line=s.substring(i,end);int j=line.indexOf(query);
                if(j>=0){
                    if(full())return limit();
                    int start=Math.max(j-90,0);
                    if(start>0&&Character.isLowSurrogate(line.charAt(start)))start--;
                    add(p,Wire.clip(line.substring(start),370),n);
                }
                i=end+1;
            }
        }catch(IOException skipped){/* binary, link or unreadable: never disclose */}
        return FileVisitResult.CONTINUE;
    }
    public FileVisitResult visitFileFailed(Path p,IOException ignored){truncated=true;return FileVisitResult.CONTINUE;}
    static int number(JSONObject args,String key)throws IOException{
        Object o=args.opt(key);
        if(!(o instanceof Number v)||v.doubleValue()!=v.intValue()||v.intValue()<1||v.intValue()>SOURCE_MAX)throw new IOException("行号无效");
        return v.intValue();
    }
    static String range(String s,int first,int last)throws IOException{
        if(last<first||last-first>=400)throw new IOException("每次最多 400 行");
        int begin=0;
        for(int n=1;n<first;n++){
            begin=s.indexOf('\n',begin)+1;
            if(begin==0||begin==s.length())throw new IOException("起始行超过文件长度");
        }
        int i=begin;
        for(int n=first;n<=last&&i<s.length();n++){
            int pos=s.indexOf('\n',i);i=pos<0?s.length():pos+1;
            if(i-begin>MAX)throw new IOException(Prompts.feedbackFilesystemNarrowRange());
        }
        String result=s.substring(begin,i);
        if(result.getBytes(StandardCharsets.UTF_8).length>MAX)throw new IOException(Prompts.feedbackFilesystemNarrowRange());
        return result;
    }
}
