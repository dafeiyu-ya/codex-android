package ai.codexia;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** A bounded, detached copy, never a host mount. No names or file bytes enter the boot scripts. */
final class GuestSnapshot extends SimpleFileVisitor<Path> {
    static final int MAX_FILES=3000, MAX_BYTES=24*1024*1024;
    private static final Set<String> SKIP=Set.of("out","target","dist","build","vendor","coverage","venv","env","cache","tmp","logs","bin","obj","secrets","private","__pycache__");
    private static final Pattern SOURCE=Pattern.compile(".+[.](?:c|h|cc|cpp|hpp|hh|cxx|m|mm|rs|go|mod|java|kt|kts|gradle|cs|swift|scala|dart|lua|rb|php|py|pyi|js|mjs|cjs|ts|tsx|jsx|vue|svelte|sh|bash|zsh|sql|css|scss|less|html|htm|xml|svg|md|rst|txt|toml|yaml|yml|json|jsonc|proto|ex|exs|r|hs|ml|cmake)|makefile|dockerfile|readme|license|gemfile");
    private static final Pattern SECRET=Pattern.compile(".*(?:credential|secret|passwd|password|service[-_]?account|oauth|private[-_]?key|api[-_]?key|access[-_]?token|firebase[-_]?admin|google-services|keystore|cookies|sessions?[-_]?key).*|(?:auth|tokens?|settings|env|config|secrets?|local)[.].*");
    private final Path root;
    private final OutputStream dest;
    private final BooleanSupplier stopped;
    private WorkCandidate.Base baseline;
    private int count,bytes,visited,skipped,ino=10000000;
    private static final byte[] ZERO=new byte[512];
    record Summary(int files,int skipped,int bytes){}
    private GuestSnapshot(Path root,OutputStream dest,BooleanSupplier stopped){this.root=root;this.dest=dest;this.stopped=stopped;}
    static Summary write(Path root,Path archive,byte[] boot,String hash,BooleanSupplier stopped)throws IOException{
        return write(root,archive,boot,hash,stopped,null);
    }
    static Summary write(Path root,Path archive,byte[] boot,String hash,BooleanSupplier stopped,GuestSeal seal)throws IOException{
        if(!root.isAbsolute()||!root.toRealPath().equals(root)||!Files.isDirectory(root,WorkspaceFiles.NO)
                ||!hash.matches("[a-f0-9]{64}")||boot.length%4!=0)throw new IOException("无效的沙箱输入");
        try(OutputStream out=new BufferedOutputStream(Files.newOutputStream(archive,StandardOpenOption.CREATE_NEW),131072)){
            out.write(boot);
            GuestSnapshot job=new GuestSnapshot(root,out,stopped);
            if(seal!=null){job.baseline=seal.base;job.entry("root/seal-ticket",0100400,seal.ticket);}
            job.entry("keyhash",0100444,hash.getBytes(StandardCharsets.US_ASCII));
            Files.walkFileTree(root,EnumSet.noneOf(java.nio.file.FileVisitOption.class),24,job);
            job.entry("TRAILER!!!",0,new byte[0]);out.write(ZERO);
            return new Summary(job.count,job.skipped,job.bytes);
        }
    }
    private void entry(String path,int mode,byte[] data)throws IOException{
        byte[] name=path.getBytes(StandardCharsets.UTF_8);
        String h=String.format(Locale.ROOT,"070701%08x%08x00000000000000000000000100000000%08x00000000000000000000000000000000%08x00000000",++ino,mode,data.length,name.length+1);
        if(h.length()!=110)throw new IOException("归档头异常");
        dest.write(h.getBytes(StandardCharsets.US_ASCII));dest.write(name);dest.write(0);dest.write(ZERO,0,(-(111+name.length))&3);
        dest.write(data);dest.write(ZERO,0,(-data.length)&3);
    }
    static boolean allowed(String rel){
        if(rel.isEmpty()||rel.startsWith("/")||rel.getBytes(StandardCharsets.UTF_8).length>600)return false;
        String[] parts=rel.split("/",-1);if(parts.length>24)return false;
        for(int i=0;i<parts.length;i++){
            String part=parts[i],key=part.toLowerCase(Locale.ROOT);
            if(WorkspaceFiles.denied(part)||!part.equals(part.trim())||part.length()>240||SECRET.matcher(key).matches())return false;
            if(i+1<parts.length?SKIP.contains(key):!SOURCE.matcher(key).matches())return false;
        }
        return true;
    }
    private String safe(Path file,boolean directory)throws IOException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())throw new IOException("沙箱启动已取消");
        if(++visited>15000)throw new IOException("项目过大，请选择更小的子项目");
        String n=file.getFileName().toString().toLowerCase(Locale.ROOT);
        if(WorkspaceFiles.denied(n)||SECRET.matcher(n).matches()||directory&&SKIP.contains(n)||!directory&&!SOURCE.matcher(n).matches())return null;
        String rel=root.relativize(file).toString();
        if(rel.getBytes(StandardCharsets.UTF_8).length>600)return null;
        try{if(!WorkspaceFiles.resolve(root,rel,false).equals(file)||!file.toRealPath().equals(file))return null;}
        catch(IOException invalid){return null;}
        return "workspace/"+rel;
    }
    public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes a)throws IOException{
        if(p.equals(root))return FileVisitResult.CONTINUE;
        String n=safe(p,true);if(n==null){skipped++;return FileVisitResult.SKIP_SUBTREE;}
        entry(n,0040555,new byte[0]);return FileVisitResult.CONTINUE;
    }
    public FileVisitResult visitFile(Path p,BasicFileAttributes a)throws IOException{
        String n=safe(p,false);
        if(n==null||!a.isRegularFile()||a.size()>WorkspaceFiles.SOURCE_MAX){skipped++;return FileVisitResult.CONTINUE;}
        byte[] b;
        try{b=WorkspaceFiles.bytes(p,WorkspaceFiles.SOURCE_MAX);WorkspaceFiles.text(b);}
        catch(IOException bad){skipped++;return FileVisitResult.CONTINUE;}
        if(++count>MAX_FILES||(bytes+=b.length)>MAX_BYTES)throw new IOException("超出快照限制，请选择更小的项目");
        if(baseline!=null)baseline.include(n.substring("workspace/".length()),b);
        entry(n,0100444,b);return FileVisitResult.CONTINUE;
    }
    public FileVisitResult visitFileFailed(Path p,IOException ex){skipped++;return FileVisitResult.CONTINUE;}
}
