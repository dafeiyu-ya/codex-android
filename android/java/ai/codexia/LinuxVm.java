package ai.codexia;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** One disposable, offline Linux environment for one user-approved turn. No host filesystem or network devices. */
final class LinuxVm implements Closeable {
    interface Assets {InputStream open(String name)throws IOException;}
    interface Factory {LinuxVm create();}
    static final String ENV="pocket-linux";
    static final String GUIDE="""
        This turn's sole command environment is an offline Linux VM running the official Codex executor.
        /workspace is a read-only, filtered snapshot of the user's selected project taken before this turn. Use relative paths there. Shell, Bash, rg, Git and Python 3 are available; no network, no .git directory, no Android paths and no elevated permissions. Some files and build artifacts are excluded. Use Python -B for tests, and do not assume the entire developer toolchain is present. Report actual command results. Never ask to bypass isolation. Project changes still require the Android document tools and the user's explicit approval. A saved change won't appear in this snapshot: request a new Linux turn to test changes.
        """;
    static final String WORK_GUIDE="""
        Isolated development: use only the selected pocket-linux command environment. /workspace is a fresh, filtered and disposable writable copy of the approved Android project. It is NOT the user's original. Work only there, using relative paths. No Android shell, network, elevation, other environments, or persistent caches. Bash, rg, Git and Python 3 are available, but no .git history or installed project dependencies. Files can be missing from the snapshot. Never try to recover excluded credentials.
        Reproduce the failure, make focused changes in this copy, run real tests, correct the problem and rerun the tests within this same turn. Use python3 -B. Do not remove or weaken existing tests. Limit retries to three; stop if the same error repeats without changes. Do not rewrite the project for an advice-only task. Only regular UTF-8 source changes and additions are exportable. Do not delete or rename, change modes, create links or export build outputs. Keep the diff within 12 files and 3 MiB, with at most 64 KiB per new file. Finish all commands and stop background work before replying.
        Summarize observed results and outstanding risks. Never claim changes are saved on the phone. The client will freeze the copy, independently check supported Python tests, and offer the final diff for the user's approval after this turn.
        """;
    private final Assets assets;
    private final File nativeDir,storage;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final String token;
    private volatile Process process;
    private volatile GuestChannel channel;
    private volatile GuestSeal seal;
    private boolean editable;
    void enableWorkCopy(){editable=true;}
    String isolatedCwd()throws IOException{
        Path cwd=storage.toPath().resolve("control");Files.createDirectories(cwd);
        if(Files.isSymbolicLink(cwd)||!Files.isDirectory(cwd,LinkOption.NOFOLLOW_LINKS))throw new IOException("控制目录不可用");
        return cwd.toRealPath().toString();
    }
    interface Frozen {void done(WorkCandidate candidate,String error);}
    void finish(String context,Frozen callback){
        new Thread(()->{
            WorkCandidate result=null;String error="";
            try{
                if(!editable||!alive()||seal==null)throw new IOException("执行器断开，已丢弃候选");
                channel.freeze();result=seal.seal(context);
            }catch(Exception e){error=e instanceof IOException&&e.getMessage()!=null&&!(e instanceof java.nio.file.FileSystemException)?Wire.clip(e.getMessage(),128):"候选导出中断，未写回";}
            finally{close();}
            callback.done(result,error);
        },"freeze-work-copy").start();
    }
    private volatile Path job;
    private volatile String failure="沙箱启动失败";
    private volatile GuestSnapshot.Summary summary;
    private volatile String nativeIssue="";
    LinuxVm(Assets assets,File nativeDir,File storage){
        this.assets=assets;this.nativeDir=nativeDir;this.storage=storage;
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);token=hex(bytes);
    }
    private static String hex(byte[] value){StringBuilder s=new StringBuilder();for(byte b:value)s.append(Integer.toHexString((b&255)+256).substring(1));return s.toString();}
    private static String digest(Path p)throws Exception{
        MessageDigest h=MessageDigest.getInstance("SHA-256");
        try(InputStream in=Files.newInputStream(p,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            byte[] buf=new byte[131072];for(int n;(n=in.read(buf))!=-1;)h.update(buf,0,n);
        }
        return hex(h.digest());
    }
    private static void copy(InputStream src,OutputStream dest)throws IOException{
        try(InputStream in=src){byte[] buf=new byte[131072];for(int n;(n=in.read(buf))!=-1;)dest.write(buf,0,n);}
    }
    private byte[] asset(String name,int max)throws IOException{
        java.io.ByteArrayOutputStream sink=new java.io.ByteArrayOutputStream();
        try(InputStream in=assets.open(name)){
            byte[] buf=new byte[65536];for(int n;(n=in.read(buf))!=-1;){if(sink.size()+n>max)throw new IOException("asset limit");sink.write(buf,0,n);}
        }
        return sink.toByteArray();
    }
    private interface Write {void send(OutputStream out)throws Exception;}
    private void ensure(Path dst,String hash,Write writer)throws Exception{
        if(Files.isRegularFile(dst,LinkOption.NOFOLLOW_LINKS)&&digest(dst).equals(hash))return;
        Path tmp=Files.createTempFile(dst.getParent(),".vm-",".part");
        try{
            try(OutputStream out=Files.newOutputStream(tmp,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){writer.send(out);}
            if(!hash.equals(digest(tmp)))throw new IOException("bad VM asset");
            Files.move(tmp,dst,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    private void checkOpen()throws IOException{if(closed.get()||Thread.currentThread().isInterrupted())throw new IOException("cancelled");}
    private void prepare(Path base,Path libs)throws Exception{
        failure="沙箱运行库校验失败，请检查存储空间及 APK 原生文件";
        JSONObject index=new JSONObject(new String(asset("linuxvm.json",262144),StandardCharsets.UTF_8));
        JSONObject data=index.getJSONObject("data"),runtime=index.getJSONObject("libs"),core=index.getJSONObject("core");
        Files.createDirectory(libs);
        for(Iterator<String> it=runtime.keys();it.hasNext();){
            checkOpen();String name=it.next();JSONObject entry=runtime.getJSONObject(name);
            if(!name.matches("[A-Za-z0-9+_.-]+")||name.startsWith("."))throw new IOException("library");
            Path target=nativeDir.toPath().resolve(entry.getString("file"));
            if(!Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS)||!digest(target).equals(entry.getString("sha256")))throw new IOException("runtime changed");
            if(!name.equals("qemu-system-aarch64"))Files.createSymbolicLink(libs.resolve(name),target);
        }
        failure="无法准备 Linux 内核或工具镜像，请保留至少 500 MiB 可用空间";
        ensure(base.resolve("Image"),data.getString("kernel"),out->copy(new GZIPInputStream(assets.open("linuxvm/kernel.gz")),out));
        ensure(base.resolve("tools.img"),data.getString("tools.img"),out->copy(assets.open("linuxvm/tools.img"),out));
        checkOpen();
        // Only filesystem header and trailer come from the image layout. Both ELF files are copied verbatim.
        ensure(base.resolve("core.img"),core.getString("sha256"),out->{
            out.write(Base64.getDecoder().decode(core.getString("header")));
            for(String name:new String[]{"libbwrap.so","libcodex.so"})copy(Files.newInputStream(nativeDir.toPath().resolve(name),LinkOption.NOFOLLOW_LINKS),out);
            out.write(Base64.getDecoder().decode(core.getString("tail")));
        });
        checkOpen();
    }
    static List<String> arguments(Path root,Path dir){
        return List.of("-machine","virt,highmem=off","-accel","tcg,thread=single","-cpu","cortex-a72","-smp","1","-m","448",
            "-drive","file="+root.resolve("core.img")+",format=raw,if=none,id=core,readonly=on","-device","virtio-blk-device,drive=core",
            "-drive","file="+root.resolve("tools.img")+",format=raw,if=none,id=tools,readonly=on","-device","virtio-blk-device,drive=tools",
            "-no-reboot","-nodefaults","-display","none","-monitor","none","-nic","none","-kernel",root.resolve("Image").toString(),
            "-initrd",dir.resolve("job.cpio").toString(),"-append","console=ttyAMA0 loglevel=2 panic=1 random.trust_cpu=on",
            "-serial","file:"+dir.resolve("boot.log"),"-chardev","stdio,id=rpc,signal=off","-device","virtio-serial-device,id=serial0",
            "-device","virtserialport,chardev=rpc,nr=1,name=codex");
    }
    void start(Path project,Consumer<String> callback){
        new Thread(()->{
            try{
                boot(project);
                if(!closed.get())callback.accept("");
            }catch(Exception e){if(!closed.get())callback.accept(failure);close();}
            finally{if(closed.get())clearJob();}
        },"linux-sandbox-start").start();
    }
    private void boot(Path project)throws Exception{
        checkOpen();Path base=storage.toPath();Files.createDirectories(base);
        if(Files.isSymbolicLink(base))throw new IOException("storage");
        File[] old=storage.listFiles(f->f.getName().startsWith("job-")||f.getName().startsWith(".vm-"));
        if(old!=null)for(File f:old)remove(f);
        job=Files.createTempDirectory(base,"job-");Path libs=job.resolve("libraries");
        prepare(base,libs);
        byte[] boot=asset("linuxvm/base.cpio",4*1024*1024);
        failure="项目快照失败，限 3000 个文本文件、总计 24 MiB";
        if(editable)seal=new GuestSeal(project);
        summary=GuestSnapshot.write(project,job.resolve("job.cpio"),boot,hex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII))),closed::get,seal);
        checkOpen();failure="本机 Linux 模拟器无法启动";
        ArrayList<String> cmd=new ArrayList<>();cmd.add(new File(nativeDir,"libpocketvm.so").getPath());cmd.addAll(arguments(base,job));
        if(editable)cmd.addAll(List.of("-chardev","socket,id=seal,host=127.0.0.1,port="+seal.port()+",server=off","-device","virtserialport,chardev=seal,nr=2,name=freeze"));
        ProcessBuilder pb=new ProcessBuilder(cmd).directory(job.toFile());
        Map<String,String> env=pb.environment();env.clear();env.put("LD_LIBRARY_PATH",libs.toString());env.put("HOME",job.toString());env.put("TMPDIR",job.toString());env.put("PATH","/system/bin");env.put("LANG","C");
        process=pb.start();Process vm=process;checkOpen();
        new Thread(()->{
            try(InputStream in=vm.getErrorStream()){
                byte[] buf=new byte[2048];int n;
                while((n=in.read(buf))>0){
                    if(!nativeIssue.isEmpty())continue;
                    // Keep a category, not raw stderr, arguments, guest data or credentials.
                    String line=new String(buf,0,n,StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
                    if(line.contains("cannot link executable")||line.contains("cannot locate symbol"))nativeIssue="安卓动态库不兼容";
                    else if(line.contains("cannot allocate memory")||line.contains("out of memory"))nativeIssue="内存不足";
                    else if(line.contains("permission denied")||line.contains("operation not permitted"))nativeIssue="系统拒绝启动模拟器";
                    else if(line.contains("invalid parameter")||line.contains("is not a valid"))nativeIssue="模拟器不支持指定设备";
                }
            }catch(IOException ignored){}
        },"linux-stderr").start();
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);Path log=job.resolve("boot.log");
        failure="Linux 启动或权限自检未通过，未开放 Shell";
        while(System.nanoTime()<until){
            checkOpen();
            if(!vm.isAlive()){
                if(!Files.exists(log)||Files.size(log)==0)failure=(nativeIssue.isEmpty()?"模拟器启动失败":nativeIssue)+" · rc="+vm.exitValue();
                throw new IOException("VM exit");
            }
            if(Files.isRegularFile(log,LinkOption.NOFOLLOW_LINKS)){
                if(Files.size(log)>131072)throw new IOException("console limit");
                String text=new String(Files.readAllBytes(log),StandardCharsets.UTF_8);
                if(text.contains("CODEX_PROBE_PASS")&&text.contains("POCKET_VM_READY")){
                    if(editable){
                        if(!text.contains("CODEX_ISOLATED_PASS"))throw new IOException("no workcopy gate");
                        failure="无法确认副本导出通道";seal.connect();
                    }
                    Files.deleteIfExists(job.resolve("job.cpio"));
                    channel=new GuestChannel(vm,token);checkOpen();return;
                }
            }
            Thread.sleep(160);
        }
        failure="本机 Linux 启动超时";throw new IOException("timeout");
    }
    boolean alive(){return !closed.get()&&channel!=null&&channel.alive();}
    String summary(){return (editable?"隔离副本已连接 · ":"只读 Linux 已连接 · ")+summary.files()+" 个文件 · "+summary.skipped()+" 项未纳入 · 网络已禁用";}
    JSONObject registration(){return obj("environmentId",ENV,"execServerUrl","ws://127.0.0.1:"+channel.port(),"authBearerToken",token,"connectTimeoutMs",12000);}
    static JSONArray selection(){return new JSONArray().put(obj("environmentId",ENV,"cwd","/workspace"));}
    private static void remove(File f){
        if(Files.isDirectory(f.toPath(),LinkOption.NOFOLLOW_LINKS)){File[] list=f.listFiles();if(list!=null)for(File child:list)remove(child);}
        f.delete();
    }
    private void clearJob(){if(job!=null)remove(job.toFile());}
    public void close(){
        boolean first=closed.compareAndSet(false,true);
        if(seal!=null)seal.close();
        if(channel!=null)channel.close();if(process!=null&&process.isAlive())process.destroyForcibly();
        if(first)new Thread(this::clearJob,"linux-cleanup").start();
    }
}
