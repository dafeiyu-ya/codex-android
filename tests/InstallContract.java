package ai.codexia;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
public final class InstallContract {
    public static void main(String[] argv) throws Exception {
        Path root=Files.createTempDirectory(Path.of(argv[1]),"install").toAbsolutePath();
        try(ZipFile apk=new ZipFile(argv[0])){
            byte[] data=apk.getInputStream(apk.getEntry("assets/app/catalog/modules.json")).readAllBytes();
            JSONObject catalog=new JSONObject(new String(data,StandardCharsets.UTF_8));
            List<JSONObject> order=Installer.moduleOrder(catalog,List.of("cli","build"));
            Set<String> ids=new HashSet<>();
            for(JSONObject o:order){
                var deps=o.getJSONArray("deps");
                for(int i=0;i<deps.length();i++)if(!ids.contains(deps.getString(i)))throw new AssertionError("dependency order");
                ids.add(o.getString("id"));
            }
            if(!ids.equals(Set.of("base","cli","build","lib-clang","lib-guile","lib-libllvm")))throw new AssertionError(ids);
            byte[] sig=java.util.Base64.getDecoder().decode(new String(apk.getInputStream(apk.getEntry("assets/app/catalog/modules.json.sig")).readAllBytes()).trim());
            if(!Ed25519.verify(java.util.Base64.getDecoder().decode(Ed25519.INDEX_PUBKEY_B64),data,sig))throw new AssertionError("Ed25519");
            Path stage=Files.createDirectory(root.resolve("usr.new"));
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            Installer.TarFs hostFs=new Installer.TarFs(){
                    public void chmod(File file,int mode) throws IOException{if((mode&0100)!=0)file.setExecutable(true,true);}
                    public void symlink(String target,File link)throws IOException{Files.createSymbolicLink(link.toPath(),Path.of(target));}
                    public void link(File target,File link)throws IOException{Files.createLink(link.toPath(),target.toPath());}
                };
            if(apk.getEntry("assets/devkit-base.tar.gz")!=null||apk.getEntry("lib/arm64-v8a/libworknode.so")!=null)throw new AssertionError("embedded Devkit or Node");
            Path archive=Path.of(System.getenv().getOrDefault("CODEX_CACHE","cache"),"devkit-base.tar.gz");
            if(!Installer.sha256(archive.toFile()).equals(order.get(0).getJSONObject("gz").getString("sha256")))throw new AssertionError("base");
            try(InputStream in=new java.security.DigestInputStream(new GZIPInputStream(Files.newInputStream(archive),65536),digest)){
                Installer.untar(in,stage.toFile(),"usr/",hostFs);
                in.transferTo(java.io.OutputStream.nullOutputStream());
            }
            if(!Installer.hex(digest.digest()).equals(order.get(0).getJSONObject("tar").getString("sha256")))throw new AssertionError("raw tar digest");
            if("1".equals(System.getenv("TEST_FULL_DEFAULTS")))for(JSONObject module:order){
                String id=module.getString("id");if(id.equals("base"))continue;
                Path f=Path.of("cache/real",id+".tar.gz");
                if(!Installer.sha256(f.toFile()).equals(module.getJSONObject("gz").getString("sha256")))throw new AssertionError(id);
                try(InputStream in=new java.security.DigestInputStream(new GZIPInputStream(Files.newInputStream(f),65536),digest)){
                    Installer.untar(in,stage.toFile(),"usr/",hostFs);
                    in.transferTo(java.io.OutputStream.nullOutputStream());
                }
                if(!Installer.hex(digest.digest()).equals(module.getJSONObject("tar").getString("sha256")))throw new AssertionError(id);
                System.out.println("Verified default module: "+id);
            }
            for(String name:List.of("comp-relocate.mjs","devkit-stage.mjs"))Files.copy(apk.getInputStream(apk.getEntry("assets/app/gw/"+name)),root.resolve(name));
            if(new ProcessBuilder("node",root.resolve("devkit-stage.mjs").toString(),stage.toString()).directory(root.toFile()).inheritIO().start().waitFor()!=0)throw new AssertionError("stage");
            if(!java.util.Arrays.equals(Files.readAllBytes(stage.resolve("glibc/lib/ld-linux-aarch64.so.1")),apk.getInputStream(apk.getEntry("lib/arm64-v8a/libldlinux.so")).readAllBytes()))throw new AssertionError("loader mismatch");
            for(String f: List.of("bin/git","bin/tar","bin/bash","bin/node","bin/python3","lib/libtermux-exec-linker-ld-preload.so"))if(!Files.exists(stage.resolve(f)))throw new AssertionError(f);
            System.out.println("PASS APK signed catalog, Java module closure, real tar extraction, prefix relocation, matched glibc");
        }
    }
}
