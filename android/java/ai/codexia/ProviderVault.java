package ai.codexia;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** One authenticated snapshot for activation, endpoint binding, options and secrets. No backup/export. */
final class ProviderVault implements ProviderConfig.Source {
    private static final String ALIAS="ai.codexia.providers.v1";
    private final File path;
    ProviderVault(Context c){this(c.getNoBackupFilesDir());}
    ProviderVault(File dir){path=new File(dir,"providers.v1");}
    static final class Damaged extends IOException {}
    private static SecretKey secret(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        SecretKey key=(SecretKey)ks.getKey(ALIAS,null);
        if(key!=null)return key;
        if(!create)throw new Damaged();
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    private static JSONObject emptyVault(){return Wire.obj("active",ProviderConfig.CHAT,"profiles",new JSONObject(),"revision",0);}
    // Only an absent file is a new installation. A temporary I/O or Keystore error
    // must not erase credentials or start the default provider.
    private static long size(File file)throws IOException{
        try{
            BasicFileAttributes a=Files.readAttributes(file.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!a.isRegularFile())throw new IOException();
            return a.size();
        }catch(NoSuchFileException absent){return -1;}
    }
    public JSONObject read()throws Exception{
        synchronized(ProviderVault.class){
            long main=size(path),backup=size(new File(path+".bak"));
            if(main<0&&backup<0)return emptyVault();
            if(main>1<<20||backup>1<<20||(backup>=0?backup:main)<29)throw new Damaged();
            byte[] data=new AtomicFile(path).readFully();
            if(data.length<29||data.length>1<<20)throw new Damaged();
            try{
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE,secret(false),new GCMParameterSpec(128,data,0,12));
                byte[] plain=cipher.doFinal(data,12,data.length-12);
                try{return new JSONObject(new String(plain,StandardCharsets.UTF_8));}finally{Arrays.fill(plain,(byte)0);}
            }catch(android.security.keystore.KeyPermanentlyInvalidatedException|java.security.UnrecoverableKeyException|
                   javax.crypto.BadPaddingException|org.json.JSONException broken){throw new Damaged();}
        }
    }
    // Called only after an explicit settings confirmation under the gateway queue lock.
    void resetDamaged()throws Exception{
        synchronized(ProviderVault.class){
            try{read();throw new ProviderConfig.Invalid("配置已变化，请重新打开");}
            catch(Damaged confirmed){/* Recheck under the same lock; never reset a readable vault. */}
            File bak=new File(path+".bak");
            String suffix=".broken-"+java.util.UUID.randomUUID();
            File prior=new File(path+suffix),priorBak=new File(bak+suffix);
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            boolean moved=false,movedBak=false;
            try{
                if(size(bak)>=0){Files.move(bak.toPath(),priorBak.toPath());movedBak=true;}
                if(size(path)>=0){Files.move(path.toPath(),prior.toPath());moved=true;}
                if(!moved&&!movedBak)throw new IOException();
                ks.deleteEntry(ALIAS);
            }catch(Exception failed){
                if(moved)Files.move(prior.toPath(),path.toPath());
                if(movedBak)Files.move(priorBak.toPath(),bak.toPath());
                throw failed;
            }
        }
    }
    void commit(JSONObject db)throws Exception{
        synchronized(ProviderVault.class){
            int rev=db.getInt("revision");
            if(rev!=read().getInt("revision"))throw new ProviderConfig.Invalid("配置已变化，请重新打开");
            ProviderConfig.summaries(db);
            String active=db.getString("active");
            if(!ProviderConfig.CHAT.equals(active)&&!new ProviderConfig(db.getJSONObject("profiles").getJSONObject(active)).usable())
                throw new ProviderConfig.Invalid("当前提供商未配置认证，请先切换接口或设置密钥");
            byte[] plain=db.put("revision",rev+1).toString().getBytes(StandardCharsets.UTF_8);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,secret(rev==0));
            byte[] encrypted;
            try{encrypted=cipher.doFinal(plain);}finally{Arrays.fill(plain,(byte)0);}
            if(encrypted.length+12>1<<20||cipher.getIV().length!=12)throw new IOException();
            AtomicFile f=new AtomicFile(path);FileOutputStream out=f.startWrite();
            try{out.write(cipher.getIV());out.write(encrypted);out.getFD().sync();f.finishWrite(out);}
            catch(Exception failure){f.failWrite(out);throw failure;}
            if(read().getInt("revision")!=rev+1)throw new IOException();
        }
    }
}
