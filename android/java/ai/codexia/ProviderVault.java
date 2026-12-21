package ai.codexia;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    ProviderVault(Context c){path=new File(c.getNoBackupFilesDir(),"providers.v1");}
    private static SecretKey secret(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        SecretKey key=(SecretKey)ks.getKey(ALIAS,null);
        if(key!=null)return key;
        if(!create)throw new IOException("密钥不可用");
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    private static JSONObject emptyVault(){return Wire.obj("active",ProviderConfig.CHAT,"profiles",new JSONObject(),"revision",0);}
    private void quarantineBroken(){
        long ts=System.currentTimeMillis();
        File bak=new File(path+".bak");
        if(path.exists())path.renameTo(new File(path+".broken-"+ts));
        if(bak.exists())bak.renameTo(new File(path+".bak.broken-"+ts));
        try{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(ALIAS);}catch(Exception ignored){}
    }
    public JSONObject read()throws Exception{
        synchronized(ProviderVault.class){
            File bak=new File(path+".bak");
            if(!path.exists()&&!bak.exists())return emptyVault();
            if(path.length()>1<<20||bak.length()>1<<20){quarantineBroken();return emptyVault();}
            try{
                byte[] data=new AtomicFile(path).readFully();if(data.length<29)throw new IOException("truncated vault");
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE,secret(false),new GCMParameterSpec(128,data,0,12));
                byte[] plain=cipher.doFinal(data,12,data.length-12);
                try{return new JSONObject(new String(plain,StandardCharsets.UTF_8));}finally{Arrays.fill(plain,(byte)0);}
            }catch(java.security.GeneralSecurityException|IOException|org.json.JSONException unreadable){
                // Keystore 密钥失效/密文损坏时隔离损坏凭据库并回退默认 ChatGPT 模式，避免应用永久无法启动
                quarantineBroken();
                return emptyVault();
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
