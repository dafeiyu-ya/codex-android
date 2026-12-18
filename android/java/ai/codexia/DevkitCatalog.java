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
    static byte[] modules(Context c, JSONObject pin) throws Exception {
        byte[] bytes=AppFiles.assetText(c,"app/catalog/modules.json").getBytes(StandardCharsets.UTF_8);
        String sig=AppFiles.assetText(c,"app/catalog/modules.json.sig");
        String hash=Installer.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!hash.equals(pin.getJSONObject("modules").getString("sha256"))||!Ed25519.verifyIndex(bytes,sig))
            throw new IOException("工具模块清单校验失败");
        JSONObject m=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(!SOURCE.equals(m.getString("target"))||!pin.getString("tag").equals(m.getString("release"))||m.getInt("compat")!=1)
            throw new IOException("工具模块版本不匹配");
        return bytes;
    }
    static boolean cached(JSONObject m) {
        JSONObject gz=m.optJSONObject("gz");
        return "base".equals(m.optString("id"))&&gz!=null&&BASE_SHA.equals(gz.optString("sha256"));
    }
}
