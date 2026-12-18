package ai.codexia;
import android.system.Os;
import java.io.File;
import android.content.Context;
/** APK-owned gateway files retain the upstream atomic staging, rollback and verification. */
final class Installer {
    static void install(Context context, Env env) throws Exception {
        if(!AppConfig.APP_PKG.equals(context.getPackageName()) || context.getPackageName().length()!=10)
            throw new java.io.IOException("工具链包名不匹配");
        for (File dir : new File[]{env.home, new File(env.home,"workspace"),env.usr}) {
            java.nio.file.Files.createDirectories(dir.toPath());
        }
        AppFiles.ensureSynced(context,env,false,null,null);
        if (!AppFiles.tampered(context,env.app).isEmpty()) throw new java.io.IOException("工作台文件校验失败");
        GwRuntime.install(context,env);
    }
    static void deleteTree(File f) {
        if (f == null) return;
        android.system.StructStat st;
        try { st = Os.lstat(f.getPath()); }
        catch (Exception e) { return; }
        if ((st.st_mode & 0170000) == 0040000) {
            // 只读目录（如 go/pkg/mod 的 0555）会让子项删除失败、整棵 usr.old 删不掉，进而导致后续 usr 换名 ENOTEMPTY
            if ((st.st_mode & 0700) != 0700) {
                try { Os.chmod(f.getPath(), 0700); } catch (Exception ignored) {}
            }
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }
}
