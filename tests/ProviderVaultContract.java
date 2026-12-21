package ai.codexia;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Host-side file preflight only. No Android Keystore, initialized accounts or real keys. */
public final class ProviderVaultContract {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory(Path.of(args[0]),"provider-state-");
        ProviderVault vault=new ProviderVault(root.toFile());
        check(vault.read().getString("active").equals(ProviderConfig.CHAT));
        try{vault.resetDamaged();throw new AssertionError("stale reset");}catch(ProviderConfig.Invalid expected){}
        Path main=root.resolve("providers.v1"),bak=root.resolve("providers.v1.bak");
        for(Path p:new Path[]{main,bak}){
            for(int n:new int[]{0,28,(1<<20)+1}){
                Files.write(p,new byte[n]);
                for(int attempt=0;attempt<2;attempt++){
                    try{vault.read();throw new AssertionError("implicit fallback");}catch(ProviderVault.Damaged expected){}
                    check(Files.size(p)==n);
                }
                Files.delete(p);
            }
        }
        Files.createDirectory(main);
        try{vault.read();throw new AssertionError("invalid file");}
        catch(ProviderVault.Damaged wrong){throw new AssertionError("I/O errors must not offer a reset");}
        catch(IOException expected){check(Files.isDirectory(main));}
        System.out.println("PASS: provider vault file preflight, no silent fallback, retry without mutation, reject stale reset");
    }
}
