package ai.codexia;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Signed source bytes stay in their original package namespace. Only the verified staging tree moves. */
final class DevkitCatalog {
    static final String SOURCE="ai.geminia";
    static final String BASE_SHA="6ee89b9c2e98150b87f4fee4e908a4bb05dd7cf57750823305367b7c6bb0c037";
    static JSONObject pin(Context c) throws Exception {
        JSONObject p=new JSONObject(AppFiles.assetText(c,"devkit-pin.json"));
        if (!SOURCE.equals(p.getString("target")) || p.getInt("compat")!=1
                ||!p.getString("base").equals("https://github.com/dafeiyu-ya/gemini-devkit/releases/download/"+p.getString("tag")+"/"))
            throw new IOException("工具包版本或来源不兼容");
        return p;
    }
    /** Only metadata, never a development binary, is available to offline local import. */
    static byte[] localIndex(Context c, JSONObject pin)throws Exception{
        return checked(c,pin,AppFiles.assetText(c,"app/catalog/modules.json").getBytes(StandardCharsets.UTF_8));
    }
    static byte[] download(Context c,Installer installer,JSONObject pin)throws Exception{
        JSONObject index=pin.getJSONObject("modules");
        if(!"modules.json".equals(index.getString("file")))throw new IOException("模块表文件名不匹配");
        installer.step(Tr.t("正在下载开发工具模块清单…"));
        java.io.File dir=new java.io.File(c.getFilesDir(),"devkit-downloads");
        java.io.File f=installer.download(pin.getString("base")+"modules.json",new java.io.File(dir,"modules.json"),index.getLong("bytes"),index.getString("sha256"));
        try{
            if(f.length()!=index.getLong("bytes"))throw new IOException("模块清单大小不符");
            return checked(c,pin,java.nio.file.Files.readAllBytes(f.toPath()));
        }finally{f.delete();}
    }
    static byte[] checked(Context c,JSONObject pin,byte[] bytes)throws Exception{
        if(bytes.length!=pin.getJSONObject("modules").getLong("bytes"))throw new IOException("模块表大小不符");
        String sig=AppFiles.assetText(c,"app/catalog/modules.json.sig");
        String hash=Installer.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!hash.equals(pin.getJSONObject("modules").getString("sha256"))||!Ed25519.verifyIndex(bytes,sig))
            throw new IOException("工具模块清单校验失败");
        JSONObject m=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(!SOURCE.equals(m.getString("target"))||!pin.getString("tag").equals(m.getString("release"))||m.getInt("compat")!=1)
            throw new IOException("工具模块版本不匹配");
        return bytes;
    }
    static String displayDescription(JSONObject m){
        boolean zh=Tr.lang().startsWith("zh");
        if("base".equals(m.optString("kind")))return zh?"命令行基本工具、Git / SSH、Python、Node.js、adb 和 glibc。":"Core command-line tools, Git / SSH, Python, Node.js, adb and glibc.";
        JSONObject desc=m.optJSONObject("desc");String text=desc==null?"":desc.optString(zh?"zh":"en",desc.optString("zh"));
        return text.replace("Claude Code","Codex").replace("Claude","Codex");
    }
}
