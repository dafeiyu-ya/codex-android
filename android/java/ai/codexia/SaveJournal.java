package ai.codexia;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static ai.codexia.WorkspaceFiles.*;
import java.util.Locale;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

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
    private static String textIn(DataInputStream in)throws IOException{
        int length=in.readInt();if(length==-1)return null;
        require(length>=0&&length<=SOURCE_MAX,"恢复数据无效");
        byte[] b=new byte[length];in.readFully(b);return text(b);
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
    private Path inside(Path root)throws IOException{
        Path w=workspace.toRealPath();
        require(root.isAbsolute()&&root.toRealPath().equals(root)&&root.startsWith(w)&&!root.equals(w),"项目位置已变更");
        return w.relativize(root);
    }
    // Read-only compatibility with the 0.7 recovery format.
    private static final int MAX_EDITS=12;
    private static MessageDigest hash(){try{return MessageDigest.getInstance("SHA-256");}catch(Exception e){throw new IllegalStateException(e);}}
    private static void require(boolean ok,String msg)throws IOException{if(!ok)throw new IOException(msg);}
    private static final Set<String> SKIP=Set.of("out","target","dist","build","vendor","coverage","venv","env","cache","tmp","logs","bin","obj","secrets","private","__pycache__");
    private static final Pattern SOURCE=Pattern.compile(".+[.](?:c|h|cc|cpp|hpp|hh|cxx|m|mm|rs|go|mod|java|kt|kts|gradle|cs|swift|scala|dart|lua|rb|php|py|pyi|js|mjs|cjs|ts|tsx|jsx|vue|svelte|sh|bash|zsh|sql|css|scss|less|html|htm|xml|svg|md|rst|txt|toml|yaml|yml|json|jsonc|proto|ex|exs|r|hs|ml|cmake)|makefile|dockerfile|readme|license|gemfile");
    private static final Pattern SECRET=Pattern.compile(".*(?:credential|secret|passwd|password|service[-_]?account|oauth|private[-_]?key|api[-_]?key|access[-_]?token|firebase[-_]?admin|google-services|keystore|cookies|sessions?[-_]?key).*|(?:auth|tokens?|settings|env|config|secrets?|local)[.].*");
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
                require(after!=null&&seen.add(path)&&allowed(path),"恢复路径无效");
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
