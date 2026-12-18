package ai.codexia;

import java.io.BufferedOutputStream;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import static ai.codexia.WorkspaceFiles.*;
import static ai.codexia.WorkCandidate.*;

/** Private write-ahead record for one explicitly approved batch per account. Reading it never applies changes. */
final class SaveJournal {
    private final Path vault,workspace;
    private static final int MAGIC=0x504a3037;
    private static final int COMMITTED=0x7000;
    private static final LinkOption NO=LinkOption.NOFOLLOW_LINKS;
    SaveJournal(Path vault,Path workspace){this.vault=vault;this.workspace=workspace;}
    record Recovery(String binding,Path root,List<Change> rollback,int untouched,int conflicts,boolean committed){}
    private Path dir(String scope)throws IOException{
        require(scope!=null&&scope.matches("[a-f0-9]{64}"),"账号身份不可用");
        Path dir=vault.resolve(scope);
        require(!Files.isSymbolicLink(vault)&&!Files.isSymbolicLink(dir),"恢复目录异常");
        return dir;
    }
    private static void textOut(DataOutputStream out,String s)throws IOException{
        if(s==null){out.writeInt(-1);return;}
        byte[] b=utf(s);require(b.length<=SOURCE_MAX,"恢复记录过大");out.writeInt(b.length);out.write(b);
    }
    private static String textIn(DataInputStream in)throws IOException{
        int length=in.readInt();if(length==-1)return null;
        require(length>=0&&length<=SOURCE_MAX,"恢复数据无效");
        byte[] b=new byte[length];in.readFully(b);return text(b);
    }
    private interface Write{void run(DataOutputStream out)throws IOException;}
    private static void atomic(Path target,Write write)throws IOException{
        Path tmp=Files.createTempFile(target.getParent(),".save-",".part");
        try{
            try(FileOutputStream f=new FileOutputStream(tmp.toFile());BufferedOutputStream buffered=new BufferedOutputStream(f)){
                MessageDigest hash=hash();DataOutputStream out=new DataOutputStream(new DigestOutputStream(buffered,hash));
                write.run(out);out.flush();buffered.write(hash.digest());buffered.flush();f.getFD().sync();
            }
            Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    private static <T>T read(Path file,Read<T> reader)throws IOException{
        require(Files.isRegularFile(file,NO)&&Files.size(file)<=17L*SOURCE_MAX,"恢复记录大小或类型异常");
        try(BufferedInputStream buf=new BufferedInputStream(platform.open(file))){
            MessageDigest h=hash();DataInputStream in=new DataInputStream(new DigestInputStream(buf,h));
            T result=reader.run(in);byte[] expected=h.digest(),got=new byte[32];new DataInputStream(buf).readFully(got);
            require(buf.read()==-1&&MessageDigest.isEqual(expected,got),"恢复校验失败，未操作原件");return result;
        }
    }
    private interface Read<T>{T run(DataInputStream in)throws IOException;}
    private void step(Path d,String id,int next)throws IOException{
        atomic(d.resolve("step"),o->{o.writeUTF(id);o.writeInt(next);});
    }
    private Path inside(Path root)throws IOException{
        Path w=workspace.toRealPath();
        require(root.isAbsolute()&&root.toRealPath().equals(root)&&root.startsWith(w)&&!root.equals(w),"项目位置已变更");
        return w.relativize(root);
    }
    // No before-images are recorded until the user presses the final save button.
    void begin(String scope,WorkCandidate c)throws IOException{
        require(!c.changes.isEmpty()&&c.changes.size()<=MAX_EDITS,"无可用写入批次");
        Path d=dir(scope);Files.createDirectories(d);
        require(!Files.exists(d.resolve("batch"),NO),"上次保存被中断，请先处理恢复记录");
        Path rel=inside(c.base.root);
        Files.deleteIfExists(d.resolve("step"));
        atomic(d.resolve("batch"),o->{
            o.writeInt(MAGIC);o.writeUTF(scope);o.writeUTF(c.binding);o.writeUTF(rel.toString());o.writeUTF(c.base.identity.toString());
            o.writeInt(c.changes.size());
            for(Change change:c.changes){o.writeUTF(change.rel);textOut(o,change.before);textOut(o,change.after);}
        });
    }
    void mark(String scope,WorkCandidate c,int index)throws IOException{step(dir(scope),c.binding,index);}
    void commit(String scope,WorkCandidate c,BooleanSupplier current)throws IOException{
        synchronized(WorkspaceFiles.class){
            c.claim();require(current.getAsBoolean(),"授权已失效");begin(scope,c);
            ArrayList<Change> written=new ArrayList<>();
            try{
                for(Change change:c.changes){
                    require(current.getAsBoolean(),"授权已失效");c.base.validateRoot();
                    mark(scope,c,2*written.size()+1);change.save();written.add(change);
                    require(change.after.equals(text(bytes(resolve(c.base.root,change.rel,false),SOURCE_MAX))),"保存后校验不符");
                    mark(scope,c,2*written.size());
                }
                require(current.getAsBoolean(),"授权已失效");c.base.validateRoot();
                for(Change change:written)change.reverse().validate();
                mark(scope,c,COMMITTED);
            }catch(Exception failure){
                boolean ok=true;
                for(Change change:reversed(written))try{c.base.validateRoot();change.save();}catch(Exception conflict){ok=false;}
                if(ok)drop(scope);
                throw new IOException(ok?"保存失败，已回退本批写入":"回退不完整，请核对中断记录",failure);
            }
            try{drop(scope);}catch(IOException ignored){/* completed marker is durable */}
        }
    }
    Recovery inspect(String scope)throws IOException{
        Path d=dir(scope),file=d.resolve("batch");if(!Files.exists(file,NO))return null;
        return read(file,in->{
            require(in.readInt()==MAGIC&&scope.equals(in.readUTF()),"恢复账号不符");String id=in.readUTF();
            String rel=in.readUTF();Path root=workspace.toRealPath().resolve(rel);
            require(inside(root).toString().equals(rel)&&in.readUTF().equals(String.valueOf(platform.directory(root))),"原项目已更换，请手动核对");
            int count=in.readInt();require(count>=1&&count<=MAX_EDITS,"恢复文件数无效");
            int step=Files.exists(d.resolve("step"),NO)?read(d.resolve("step"),x->{require(x.readUTF().equals(id),"恢复版本不符");return x.readInt();}):0;
            require(step==COMMITTED||step>=0&&step<=count*2,"恢复阶段无效");
            Set<String> seen=new HashSet<>();List<Change> matched=new ArrayList<>();int unchanged=0,conflicts=0;
            for(int k=0;k<count;k++){
                String path=in.readUTF(),before=textIn(in),after=textIn(in);
                require(after!=null&&seen.add(path)&&GuestSnapshot.allowed(path),"恢复路径无效");
                Change change=new Change(root,path,before,after,before==null?"":before,after);
                try{change.validate();unchanged++;continue;}catch(IOException changed){/* compare the after-image next */}
                if(k*2>=step){conflicts++;continue;}
                try{change.reverse().validate();matched.add(change);}catch(IOException different){conflicts++;}
            }
            return new Recovery(id,root,reversed(matched),unchanged,conflicts,step==COMMITTED);
        });
    }
    void dismiss(String scope,String id)throws IOException{
        synchronized(WorkspaceFiles.class){Recovery current=inspect(scope);if(current!=null&&current.binding.equals(id))drop(scope);}
    }
    private void drop(String scope)throws IOException{
        Path d=dir(scope);Files.deleteIfExists(d.resolve("batch"));Files.deleteIfExists(d.resolve("step"));
    }
}
