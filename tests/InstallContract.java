package ai.codexia;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
public final class InstallContract {
    public static void main(String[] argv) throws Exception {
        Path root=Files.createTempDirectory(Path.of(argv[1]),"install");
        try(ZipFile apk=new ZipFile(argv[0])){
            JSONObject cfg=new JSONObject(new String(apk.getInputStream(apk.getEntry("assets/tools.json")).readAllBytes(),StandardCharsets.UTF_8));
            Toolchain.unpack(apk.getInputStream(apk.getEntry("assets/tools.zip")),root,cfg.getString("sha256"),cfg.getInt("files"));
            for(String f:new String[]{"lib/python3.14/os.py","lib/node_modules/npm/bin/npm-cli.js","etc/tls/cert.pem","etc/pocket.bashrc"})
                if(!Files.isRegularFile(root.resolve(f)))throw new AssertionError(f);
            for(String n:new String[]{"../escape","/absolute","foo/../../private","."}){
                try{Toolchain.safe(root,n);throw new AssertionError(n);}catch(IOException good){}
            }
            System.out.println("PASS: actual APK base ZIP + Java extractor; "+cfg.getInt("files")+" data files, "+cfg.getJSONObject("native").length()+" native entries");
        }
    }
}
