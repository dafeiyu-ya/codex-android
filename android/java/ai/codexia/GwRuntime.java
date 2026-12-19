package ai.codexia;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Iterator;
import org.json.JSONObject;

/** The APK pins both sides of the Termux relocation. Only this exact closure can start Node. */
final class GwRuntime {
    private static final LinkOption[] NO={LinkOption.NOFOLLOW_LINKS};
    private final Env env;
    private final JSONObject pins;
    final File dir;
    File node(){return new File(dir,"node");}
    File preload(){return new File(dir,"libtermux-exec-linker-ld-preload.so");}
    GwRuntime(Context c,Env env)throws Exception{
        this.env=env;dir=new File(env.files,"gw");
        JSONObject meta=new JSONObject(AppFiles.assetText(c,"gwpin.json"));
        pins=meta.getJSONObject("gw");
        if(!env.pkg.equals(meta.getString("target"))||!pins.has("node")||!pins.has(preload().getName()))throw new IOException("网关清单不匹配");
    }
    static void verifyShims(Context c,Env env)throws Exception{
        JSONObject shims=new JSONObject(AppFiles.assetText(c,"native-devkit.json"));
        for(Iterator<String> it=shims.keys();it.hasNext();){
            String name=it.next();RuntimeFiles.verify(new File(env.nativeLib,name),shims.getString(name));
        }
    }
    private static boolean valid(File f,JSONObject e)throws IOException{
        return Files.isRegularFile(f.toPath(),NO)&&f.length()==e.optLong("size")&&Installer.sha256(f).equals(e.optString("sha256"));
    }
    private void clean()throws IOException{
        if(!dir.exists()&&!dir.mkdir())throw new IOException("无法创建网关目录");
        if(!Files.isDirectory(dir.toPath(),NO)||!dir.getCanonicalFile().getParentFile().equals(env.files.getCanonicalFile()))throw new IOException("网关目录无效");
        File[] entries=dir.listFiles();if(entries==null)throw new IOException("无法检查网关目录");
        for(File f:entries)if(!pins.has(f.getName())||!Files.isRegularFile(f.toPath(),NO)){
            Installer.deleteTree(f);if(Files.exists(f.toPath(),NO))throw new IOException("无法清理网关目录");
        }
    }
    // Use a small sliding window, so the full Node / ICU binaries never occupy the Java heap.
    private void copy(File src,File dst,JSONObject e)throws IOException{
        byte[][] from=new byte[2][],to=new byte[2][];
        for(int i=0;i<2;i++){
            String pre=i==0?"data/data/":"data/user/0/";
            from[i]=(pre+DevkitCatalog.SOURCE+"/").getBytes(StandardCharsets.US_ASCII);
            to[i]=(pre+env.pkg+"/").getBytes(StandardCharsets.US_ASCII);
            if(from[i].length!=to[i].length)throw new IOException("运行库前缀长度错误");
        }
        File tmp=new File(dir,".gw-"+java.util.UUID.randomUUID());long expected=e.optLong("size");
        java.io.FileDescriptor handle=null;
        try{
            handle=Os.open(tmp.getPath(),OsConstants.O_WRONLY|OsConstants.O_CREAT|OsConstants.O_EXCL|OsConstants.O_NOFOLLOW,0600);
            try(InputStream in=new BufferedInputStream(Files.newInputStream(src.toPath(),LinkOption.NOFOLLOW_LINKS),131072);
                FileOutputStream out=new FileOutputStream(handle)){
                StructStat fd=Os.fstat(out.getFD());
                if(!OsConstants.S_ISREG(fd.st_mode)||fd.st_nlink!=1)throw new IOException("网关临时文件异常");
                int retain=Math.max(from[0].length,from[1].length)-1,held=0;long size=0;
                byte[] block=new byte[262144];
                while(true){
                    int n=in.read(block,held,block.length-held);
                    if(n>0&&(size+=n)>expected)throw new IOException("运行库大小异常");
                    int length=held+Math.max(0,n),emit=n<0?length:Math.max(0,length-retain);
                    for(int pos=0;pos<emit;pos++){
                        if(block[pos]!='d')continue;
                        for(int k=0;k<2;k++){
                            if(length-pos<from[k].length)continue;
                            int j=0;while(j<from[k].length&&block[pos+j]==from[k][j])j++;
                            if(j==from[k].length){System.arraycopy(to[k],0,block,pos,j);pos+=j-1;break;}
                        }
                    }
                    out.write(block,0,emit);if(n<0)break;held=length-emit;System.arraycopy(block,emit,block,0,held);
                }
                if(size!=expected)throw new IOException("运行库长度不符");
                out.getFD().sync();Os.fchmod(out.getFD(),0500);
                if(fd.st_ino!=Os.lstat(tmp.getPath()).st_ino)throw new IOException("网关临时文件已变化");
            }
            if(!valid(tmp,e))throw new IOException("运行库摘要不符："+dst.getName());
            Os.rename(tmp.getPath(),dst.getPath());
        }catch(Exception failed){if(failed instanceof IOException ex)throw ex;throw new IOException("网关运行库部署失败",failed);}
        finally{
            if(handle!=null){try{if(handle.valid())Os.close(handle);}catch(Exception ignored){}tmp.delete();}
        }
    }
    /** srcRoot is either the verified, unpacked usr.new, or the existing installed usr. */
    boolean ensure(File srcRoot)throws IOException{
        clean();
        for(Iterator<String> it=pins.keys();it.hasNext();){
            String name=it.next();JSONObject e=pins.optJSONObject(name);
            if(e==null||!name.matches("[A-Za-z0-9.+_-]+")||!e.optString("src").matches("(?:lib|bin)/[A-Za-z0-9.+_-]+"))throw new IOException("网关清单路径错误");
            File dst=new File(dir,name);if(valid(dst,e))continue;
            File src=new File(srcRoot,e.optString("src"));
            if(!Files.isRegularFile(src.toPath(),NO)||!src.getCanonicalPath().startsWith(srcRoot.getCanonicalPath()+"/")||src.length()!=e.optLong("size"))return false;
            String sha=Installer.sha256(src);
            if(!sha.equals(e.optString("sha256"))&&!sha.equals(e.optString("sourceSha256")))return false;
            copy(src,dst,e);
        }
        return true;
    }
    void verify()throws IOException{
        clean();
        for(Iterator<String> it=pins.keys();it.hasNext();){
            String name=it.next();if(!valid(new File(dir,name),pins.optJSONObject(name)))throw new IOException("网关运行库校验失败："+name);
        }
    }
}
