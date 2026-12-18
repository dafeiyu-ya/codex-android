package ai.codexia;

import android.content.Context;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

/** Package-managed executable files stay in nativeLibraryDir. Only runtime data is extracted. */
final class Toolchain {
    private Toolchain() {}
    static void install(Context app, Env env) throws Exception {
        JSONObject index=new JSONObject(AppFiles.assetText(app,"tools.json"));
        JSONObject libs=index.getJSONObject("native"),links=index.getJSONObject("links");
        JSONObject gateway=new JSONObject(AppFiles.assetText(app,"gwpin.json")).getJSONObject("gw");
        File nativeDir=new File(env.nativeLib);
        String hash=index.getString("sha256");
        if(!hash.matches("[0-9a-f]{64}"))throw new IOException("基础模块摘要异常");
        for(Iterator<String> i=libs.keys();i.hasNext();){
            String file=i.next();
            if(!file.matches("[A-Za-z0-9_.+-]+"))throw new IOException("非法运行库名");
            RuntimeFiles.verify(new File(nativeDir,file),libs.getString(file));
        }
        Path parent=env.files.toPath(),usr=env.usr.toPath();
        String rev=hash.substring(0,16)+"-"+Integer.toHexString(env.nativeLib.hashCode());
        Path root=parent.resolve("base-"+rev);
        if(Files.isSymbolicLink(usr)&&Files.readSymbolicLink(usr).equals(root)
                && Files.isRegularFile(root.resolve(".installed"),LinkOption.NOFOLLOW_LINKS)
                && Files.isExecutable(root.resolve("bin/git")) && Files.isExecutable(root.resolve("bin/bash")))return;
        if(Files.exists(usr,LinkOption.NOFOLLOW_LINKS)&& !Files.isSymbolicLink(usr)) {
            String[] files=env.usr.list();
            if(files==null||files.length>0)throw new IOException("原工具目录已有用户文件，未覆盖");
            Files.delete(usr); // Only the empty directory made by 0.2.0.
        }
        Path stage=Files.createTempDirectory(parent,".base-stage-");
        Path link=parent.resolve(".usr-next");
        try {
            try(InputStream archive=app.getAssets().open("tools.zip")) {
                unpack(archive,stage,hash,index.getInt("files"));
            }
            for(Iterator<String> i=links.keys();i.hasNext();) {
                String rel=i.next(),name=links.getString(rel);
                Path out=safe(stage,rel);
                if(!name.matches("[A-Za-z0-9+_.-]+") || name.startsWith(".") || !(libs.has(name)||gateway.has(name)))
                    throw new IOException("程序链接无效");
                Path target=nativeDir.toPath().resolve(name);
                if(!Files.isExecutable(target))throw new IOException("未提取："+name);
                Files.createDirectories(out.getParent());Files.createSymbolicLink(out,target);
            }
            Files.createDirectories(stage.resolve("tmp"));
            Files.write(stage.resolve(".installed"),new byte[0],StandardOpenOption.CREATE_NEW);
            if(Files.exists(root,LinkOption.NOFOLLOW_LINKS))root=parent.resolve("base-"+rev+"-"+System.nanoTime());
            Files.move(stage,root,StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(link);Files.createSymbolicLink(link,root);
            Files.move(link,usr,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(link);Installer.deleteTree(stage.toFile());
        }
    }
    static Path safe(Path root,String name) throws IOException {
        Path target=root.resolve(name).normalize();
        if(!target.startsWith(root)||target.equals(root)||name.startsWith("/")||name.contains("\\")||name.indexOf('\0')>=0)
            throw new IOException("非法工具包条目");
        return target;
    }
    static void unpack(InputStream archive,Path stage,String hash,int files) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        int entries=0;long bytes=0;
        try(DigestInputStream src=new DigestInputStream(new BufferedInputStream(archive,65536),digest);
            ZipInputStream zip=new ZipInputStream(src)) {
            byte[] buf=new byte[65536];
            for(ZipEntry e;(e=zip.getNextEntry())!=null;) {
                if(e.isDirectory()||++entries>files)throw new IOException("模块目录异常");
                Path file=safe(stage,e.getName());Files.createDirectories(file.getParent());
                try(OutputStream out=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)) {
                    int n;while((n=zip.read(buf))!=-1){if((bytes+=n)>256L*1024*1024)throw new IOException("基础模块超出容量");out.write(buf,0,n);}
                }
                zip.closeEntry();
            }
            while(src.read(buf)!=-1){ /* digest includes the central directory */ }
        }
        StringBuilder hex=new StringBuilder();for(byte b:digest.digest())hex.append(Integer.toHexString(256+(b&255)).substring(1));
        if(entries!=files || !hash.contentEquals(hex))throw new IOException("基础模块校验失败");
    }
}
