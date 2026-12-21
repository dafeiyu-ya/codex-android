package ai.codexia;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static ai.codexia.Wire.obj;

/** Only the Android settings UI can request a download or choose a save destination.
 * No executable is launched from downloaded content. The OS installer remains external. */
public final class SignedUpdates {
    private SignedUpdates(){}
    static final int SAVE_APK=1913;
    private static final String REPO="dafeiyu-ya/codex-android";
    private static final String SIGNER="63bfedcb84f645ceefed443ce3d368062ac75f2465c0b829069e08eff54aeb9e";
    private static final String VERSION="(?:0|[1-9][0-9]{0,6})[.](?:0|[1-9][0-9]{0,6})[.](?:0|[1-9][0-9]{0,6})";
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static volatile JSONObject appState=item("unknown","","手动检查 Pocket CLI 正式版",0,0);
    private static volatile String audit="";
    private static volatile boolean checking,working,verifying,auditFailed;
    private static volatile Asset candidate,exporting;
    private static volatile long exportingAt;
    private static boolean exportBusy(){
        if(exporting==null)return false;
        if(System.currentTimeMillis()-exportingAt>90_000L){exporting=null;exportingAt=0;return false;}
        return true;
    }
    record Asset(String version,String name,String url,String sha,long size){}
    private static JSONObject item(String state,String next,String detail,long done,long total){
        return obj("id","app","name","Pocket CLI","current",Pins.APP_VERSION,"latest",next,"state",state,"message",detail,"done",done,"total",total);
    }
    static JSONObject status(){return obj("ok",true,"app",appState,"checking",checking,"audit",audit,"auditFailed",auditFailed,"verifying",verifying);}
    static int compare(String x,String y){
        if(!x.matches(VERSION)||!y.matches(VERSION))throw new IllegalArgumentException();
        String[] a=x.split("[.]"),b=y.split("[.]");
        for(int i=0;i<3;i++){int v=Integer.compare(Integer.parseInt(a[i]),Integer.parseInt(b[i]));if(v!=0)return v;}return 0;
    }
    static Asset parse(JSONObject j)throws Exception{
        String tag=j.getString("tag_name"),v=tag.startsWith("v")?tag.substring(1):tag;
        if(!v.matches(VERSION)||j.getBoolean("draft")||j.getBoolean("prerelease"))throw new IOException();
        String name="pocket-cli-"+v+"-arm64.apk",url="https://github.com/"+REPO+"/releases/download/"+tag+"/"+name;
        JSONArray a=j.getJSONArray("assets");Asset hit=null;
        for(int i=0;i<a.length();i++){
            JSONObject x=a.getJSONObject(i);if(!name.equals(x.optString("name")))continue;
            String digest=x.optString("digest");long size=x.optLong("size");
            if(hit!=null||!url.equals(x.optString("browser_download_url"))||!digest.matches("sha256:[a-f0-9]{64}")||size<=0||size>512L*1024*1024)throw new IOException();
            hit=new Asset(v,name,url,digest.substring(7),size);
        }
        return hit;
    }
    static synchronized void check(){
        if(checking||working||exportBusy()||"ready".equals(appState.optString("state")))return;
        checking=true;candidate=null;appState=item("unknown","","正在查询公开发行版…",0,0);
        IO.execute(()->{
            HttpURLConnection c=null;
            try{
                c=Installer.open("https://api.github.com/repos/"+REPO+"/releases/latest");
                c.setInstanceFollowRedirects(false);c.setUseCaches(false);c.setConnectTimeout(12000);c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent","Pocket-CLI");c.setRequestProperty("Accept","application/vnd.github+json");
                int code=c.getResponseCode();
                if(code==404){appState=item("unpublished","","未找到可访问的公开正式版，保留当前安装。",0,0);return;}
                if(code!=200)throw new IOException();
                JSONObject json;
                try(InputStream in=c.getInputStream();ByteArrayOutputStream buf=new ByteArrayOutputStream()){
                    byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(buf.size()+n>2*1024*1024)throw new IOException();buf.write(b,0,n);}
                    json=new JSONObject(buf.toString(StandardCharsets.UTF_8.name()));
                }
                Asset a=parse(json);
                if(a==null){appState=item("unpublished","","正式版未附带匹配的 ARM64 安装包。",0,0);return;}
                int order=compare(a.version,Pins.APP_VERSION);
                if(order>0){candidate=a;appState=item("available",a.version,"下载后校验应用签名，再由你打开 APK 覆盖安装。",0,a.size);}
                else appState=item("uptodate","",order==0?"与公开正式版一致。":"当前版本高于公开正式版，不降级。",0,0);
            }catch(Exception e){appState=item("error","","无法核实正式版或安装包摘要，未更改应用。",0,0);}
            finally{if(c!=null)c.disconnect();checking=false;}
        });
    }
    public static synchronized void verifyRuntime(Context ctx){
        if(verifying||working)return;
        final Context app=ctx.getApplicationContext();verifying=true;audit="";
        IO.execute(()->{
            String[] names={"Codex CLI","Code Mode Host","bwrap"};
            String[] files={"libcodex.so","codex-code-mode-host","libbwrap.so"};
            String[] pins={Pins.CODEX,Pins.CODEX_CODE_MODE_HOST,Pins.BWRAP};
            StringBuilder failed=new StringBuilder();
            try{
                for(int i=0;i<names.length;i++)try{RuntimeFiles.verify(new File(app.getApplicationInfo().nativeLibraryDir,files[i]),pins[i]);}
                catch(Exception bad){if(failed.length()>0)failed.append("、");failed.append(names[i]);}
                auditFailed=failed.length()!=0;
                audit=failed.length()==0?"CLI、Host、bwrap 三项 SHA-256 校验通过。":"未通过："+failed+"。请用可信同签名 APK 重新安装。";
                Ledger.add(new Env(app),"verify",failed.length()==0,audit,null);
            }finally{verifying=false;}
        });
    }
    private static File path(Context app,Asset a)throws IOException{
        File dir=new File(app.getCacheDir(),"pocket-updates");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        if(!dir.getCanonicalFile().equals(new File(app.getCacheDir().getCanonicalFile(),"pocket-updates")))throw new IOException();
        File f=new File(dir,a.name);
        for(String suffix:new String[]{"",".part",".sha256",".part.seg"}){
            File file=new File(f.getPath()+suffix);
            if(Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS)&&!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException();
        }
        return f;
    }
    private static String signer(PackageInfo pi)throws Exception{
        if(pi==null||pi.signingInfo==null)throw new IOException();
        Signature[] signers=pi.signingInfo.getApkContentsSigners();if(signers==null||signers.length!=1)throw new IOException();
        return Installer.hex(MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray()));
    }
    private static void validate(Context app,Asset a,File f)throws Exception{
        if(f.length()!=a.size||!a.sha.equals(Installer.sha256(f)))throw new IOException();
        PackageManager pm=app.getPackageManager();int flags=PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo old=pm.getPackageInfo(app.getPackageName(),flags),next=pm.getPackageArchiveInfo(f.getPath(),flags);
        if(next==null||!app.getPackageName().equals(next.packageName)||!a.version.equals(next.versionName)
            ||next.getLongVersionCode()<=old.getLongVersionCode()||next.applicationInfo==null
            ||next.applicationInfo.targetSdkVersion<app.getApplicationInfo().targetSdkVersion
            ||!SIGNER.equals(signer(old))||!SIGNER.equals(signer(next)))throw new IOException();
    }
    public static synchronized boolean download(Context ctx,String version){
        Asset a=candidate;
        if(a==null||!a.version.equals(version)||working||checking||verifying||exportBusy())return false;
        Context app=ctx.getApplicationContext();working=true;appState=item("downloading",a.version,"下载后将核对签名",0,a.size);
        IO.execute(()->{
            File f=null;boolean downloaded=false;
            try{
                f=path(app,a);
                if(f.getParentFile().getUsableSpace()<Math.max(0,a.size-Installer.reusableBytes(f,a.size,a.sha))+(32L<<20)){
                    appState=item("error",a.version,"可用空间不足，请清理后重试。",0,a.size);return;
                }
                Installer ins=new Installer(new Env(app),new Installer.Progress(){
                    public void step(String s){}
                    public void bytes(long n,long total){appState=item("downloading",a.version,"正在下载 Pocket CLI",n,a.size);}
                });
                ins.download(a.url,f,a.size,a.sha);downloaded=true;
                appState=item("verifying",a.version,"校验包名、版本、证书和 SHA-256…",0,0);
                validate(app,a,f);
                appState=item("ready",a.version,"已核验同签名安装包。保存后请在文件管理器中打开。",a.size,a.size);
            }catch(Exception e){
                if(downloaded&&f!=null)f.delete();
                appState=item("error",a.version,downloaded?"未通过安装包校验，已拒绝。":"下载未完成，请重试，已有有效分段会复用。",0,a.size);
            }finally{working=false;}
        });return true;
    }
    public static synchronized boolean save(Context ctx,String version){
        Asset a=candidate;
        if(a==null||!a.version.equals(version)||working||exportBusy()||!"ready".equals(appState.optString("state")))return false;
        while(ctx instanceof android.content.ContextWrapper w){
            if(ctx instanceof MainActivity ma){
                try{
                    exporting=a;exportingAt=System.currentTimeMillis();
                    ma.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_TITLE,a.name),SAVE_APK);
                    return true;
                }catch(RuntimeException e){exporting=null;exportingAt=0;return false;}
            }
            ctx=w.getBaseContext();
        }return false;
    }
    static synchronized void saved(Context ctx,Uri dest){
        Asset a=exporting;exporting=null;exportingAt=0;
        if(a==null||dest==null||!"content".equals(dest.getScheme())||MainActivity.isOwnAuthority(dest.getAuthority(),dest.getHost(),ctx.getPackageName()))return;
        Context app=ctx.getApplicationContext();working=true;appState=item("verifying",a.version,"复核并保存安装包…",0,0);
        IO.execute(()->{
            boolean verified=false,saved=false;
            try{
                File f=path(app,a);validate(app,a,f);verified=true;
                MessageDigest h=MessageDigest.getInstance("SHA-256");
                try(InputStream in=Files.newInputStream(f.toPath(),LinkOption.NOFOLLOW_LINKS);OutputStream out=app.getContentResolver().openOutputStream(dest,"wt")){
                    if(out==null)throw new IOException();byte[] buf=new byte[131072];int n;long count=0;
                    while((n=in.read(buf))!=-1){if((count+=n)>a.size)throw new IOException();out.write(buf,0,n);h.update(buf,0,n);}
                    if(count!=a.size||!Installer.hex(h.digest()).equals(a.sha))throw new IOException();
                }
                saved=true;f.delete();candidate=null;
                appState=item("saved",a.version,"安装包已保存，请在文件管理器中打开并确认覆盖安装。",0,0);
            }catch(Exception invalid){appState=item(verified?"ready":"error",a.version,verified?"保存失败，请重新选择位置。":"缓存失效，请重新下载。",0,a.size);}
            finally{
                working=false;String msg=saved?"已保存，请打开 APK 完成更新":"未能保存完整安装包，请勿使用未完成的文件";
                new Handler(Looper.getMainLooper()).post(()->Toast.makeText(app,msg,Toast.LENGTH_LONG).show());
            }
        });
    }
}
