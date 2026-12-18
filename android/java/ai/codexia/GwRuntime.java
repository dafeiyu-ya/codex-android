package ai.codexia;
import android.content.Context;
import java.io.File;
import org.json.JSONObject;

/** Verified gateway library closure. OS package manager installs files read-only. */
final class GwRuntime {
    static void install(Context ctx, Env env) throws Exception {
        JSONObject pin = new JSONObject(AppFiles.assetText(ctx, "gwpin.json"));
        if (!ctx.getPackageName().equals(pin.getString("target"))) throw new java.io.IOException("网关运行库包名不匹配");
        JSONObject libs = pin.getJSONObject("gw");
        if (!libs.has("libworknode.so")) throw new java.io.IOException("缺少 Node 运行库");
        JSONObject shims = new JSONObject(AppFiles.assetText(ctx, "native-devkit.json"));
        for (java.util.Iterator<String> it=shims.keys();it.hasNext();) {
            String name=it.next(); RuntimeFiles.verify(new File(env.nativeLib,name),shims.getString(name));
        }
        java.util.Iterator<String> keys = libs.keys();
        while (keys.hasNext()) {
            String name = keys.next();
            RuntimeFiles.verify(new File(env.nativeLib,name),libs.getString(name));
        }
    }
}
