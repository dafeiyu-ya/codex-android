package ai.codexia;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import static ai.codexia.WorkspaceFiles.*;

/** Content-addressed, single-use offer. The guest never supplies a host path or a save operation. */
final class WorkCandidate {
    static final int MAX_EDITS=12, MAX_PAYLOAD=3*1024*1024;
    static MessageDigest hash(){try{return MessageDigest.getInstance("SHA-256");}catch(Exception e){throw new IllegalStateException(e);}}
    static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(Integer.toHexString(256+(v&255)).substring(1));return s.toString();}
    static byte[] utf(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static void require(boolean ok,String msg)throws IOException{if(!ok)throw new IOException(msg);}
    static void field(MessageDigest h,byte[] b){h.update(ByteBuffer.allocate(4).putInt(b.length).array());h.update(b);}
    record Stamp(int length,byte[] sha){
        boolean matches(int n,byte[] digest){return n==length&&MessageDigest.isEqual(sha,digest);}
    }
    static final class Base {
        final Path root;
        final Object identity;
        final Map<String,Stamp> originals=new LinkedHashMap<>();
        Base(Path path)throws IOException{
            root=path;identity=platform.directory(path);require(identity!=null&&root.toRealPath().equals(root),"项目身份不可用");
        }
        void include(String rel,byte[] data){originals.put(rel,new Stamp(data.length,hash().digest(data)));}
        void validateRoot()throws IOException{
            require(root.toRealPath().equals(root)&&identity.equals(platform.directory(root)),"项目目录已更换");
        }
        byte[] original(String name)throws IOException{
            Stamp stamp=originals.get(name);byte[] b=bytes(resolve(root,name,false),SOURCE_MAX);
            require(stamp!=null&&stamp.matches(b.length,hash().digest(b)),"项目已在其他位置更改："+name);return b;
        }
        void validate()throws IOException{
            validateRoot();for(String path:originals.keySet())original(path);validateRoot();
        }
    }
    final Base base;
    final List<Change> changes;
    final String revision,binding;
    final int checks,verdict,ignored;
    private final AtomicBoolean used=new AtomicBoolean();
    private WorkCandidate(Base base,List<Change> diff,String rev,String binding,int checks,int verdict,int ignored){
        this.base=base;this.changes=List.copyOf(diff);this.revision=rev;this.binding=binding;
        this.checks=checks;this.verdict=verdict;this.ignored=ignored;
    }
    boolean verified(){return verdict==1;}
    String evidence(){
        String state=switch(verdict){
            case 1 -> "冻结复测通过 · Python "+checks+" 个测试文件";
            case 2 -> "冻结复测失败 · 未通过";
            case 3 -> "原测试被修改 · 不能确认通过";
            case 4 -> "测试不足、跳过或超限 · 未验证";
            case 5 -> "复测环境异常 · 未验证";
            case 6 -> "冻结复测超时 · 未验证";
            default -> "没有可复测的 test_*.py · 未验证";
        };
        return "副本 "+revision.substring(0,12)+" · "+state+(ignored>0?" · 排除 "+ignored+" 项缓存":"");
    }
    void claim()throws IOException{
        require(used.compareAndSet(false,true),"该候选已经处理");
        base.validate();for(Change c:changes)c.validate();
    }
    private static String failure(int code){return switch(code){
        case 1 -> "副本包含删除或重命名，本版不写回此类变动";
        case 2 -> "无法冻结副本或仍有写入者";
        case 3 -> "改动超限：最多 12 个文件、3 MiB";
        case 4 -> "副本存在不支持的权限、链接、文件类型或大小";
        default -> "快照完整性校验失败";
    };}
    static WorkCandidate read(DataInputStream in,Base base,byte[] ticket,String context)throws IOException{
        require(ticket.length==32&&!context.isEmpty(),"缺少任务身份");base.validateRoot();
        int magic=in.readInt();if(magic==0x4641494c)throw new IOException(failure(in.readUnsignedByte()));
        require(magic==0x57435031,"无效副本头");
        int verdict=in.readUnsignedByte(),checks=in.readUnsignedShort(),ignored=in.readInt(),count=in.readInt();
        require(verdict<=6&&checks<=12&&ignored>=0&&ignored<=15000&&count>=base.originals.size()&&count<=GuestSnapshot.MAX_FILES,"副本清单不完整");
        MessageDigest frame=hash(),content=hash(),bind=hash();field(bind,utf(context));field(bind,ticket);
        frame.update(ticket);frame.update(ByteBuffer.allocate(11).put((byte)verdict).putShort((short)checks).putInt(ignored).putInt(count).array());
        Set<String> seen=new HashSet<>();List<Change> diff=new ArrayList<>();int total=0,delta=0,tests=0;boolean existingTest=false,modifiedTest=false;
        byte[] previous=null;
        for(int k=0;k<count;k++){
            int n=in.readUnsignedShort();require(n>0&&n<=600,"路径长度无效");byte[] pathBytes=new byte[n];in.readFully(pathBytes);
            String rel=text(pathBytes);require(seen.add(rel)&&GuestSnapshot.allowed(rel),"重复路径或不允许写回的文件");
            if(previous!=null)require(compare(previous,pathBytes)<0,"清单顺序错误");previous=pathBytes;
            int size=in.readInt();require(size>=0&&size<=SOURCE_MAX&&(total+=size)<=GuestSnapshot.MAX_BYTES,"副本超出限制");
            byte[] sha=new byte[32];in.readFully(sha);
            byte[] meta=ByteBuffer.allocate(2+n+4+32).putShort((short)n).put(pathBytes).putInt(size).put(sha).array();
            frame.update(meta);content.update(meta);
            Stamp old=base.originals.get(rel);
            if(old!=null){field(bind,pathBytes);field(bind,old.sha);}
            String leaf=rel.substring(rel.lastIndexOf('/')+1);boolean test=leaf.startsWith("test_")&&leaf.endsWith(".py");
            if(test){tests++;if(old!=null)existingTest=true;}
            if(old!=null&&old.matches(size,sha))continue;
            if(test&&old!=null)modifiedTest=true;
            require(diff.size()<MAX_EDITS&&(delta+=size)<=MAX_PAYLOAD&&(old!=null||size<=MAX),"候选文件超出限制");
            byte[] next=new byte[size];in.readFully(next);require(MessageDigest.isEqual(hash().digest(next),sha),"文件摘要不符");
            String after=text(next),before=old==null?null:text(base.original(rel));
            Change change=new Change(base.root,rel,before,after,before==null?"":before,after);
            change.validate();diff.add(change);
        }
        require(seen.containsAll(base.originals.keySet()),"缺少原文件，禁止部分提交");
        for(String name:seen)for(int at=name.indexOf('/');at>=0;at=name.indexOf('/',at+1))require(!seen.contains(name.substring(0,at)),"目录冲突");
        require(in.readInt()==0x444f4e45,"导出未完成");byte[] end=new byte[32];in.readFully(end);
        require(MessageDigest.isEqual(frame.digest(),end),"任务或清单摘要不符");
        require(verdict!=1||existingTest&&!modifiedTest&&tests>0&&checks==tests,"无法将复测结果绑定到此版本");
        byte[] revision=content.digest();field(bind,revision);field(bind,end);
        return new WorkCandidate(base,diff,hex(revision),hex(bind.digest()),checks,verdict,ignored);
    }
    private static int compare(byte[] a,byte[] b){
        for(int i=0;i<Math.min(a.length,b.length);i++){int d=(a[i]&255)-(b[i]&255);if(d!=0)return d;}
        return a.length-b.length;
    }
}
