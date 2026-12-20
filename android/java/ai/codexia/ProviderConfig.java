package ai.codexia;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native Responses providers. Only publicView() and the model catalog may cross the UI gateway. */
final class ProviderConfig {
    interface Source { JSONObject read() throws Exception; }
    static final String CHAT="codex", OPENAI="https://api.openai.com/v1";
    static final String KEY="POCKET_PROVIDER_API_KEY";
    static final String MODEL="[a-zA-Z0-9_][a-zA-Z0-9_.:/-]{0,119}";
    static final class Invalid extends IOException { Invalid(String why){super(why);} }
    static String id(){return "p_"+UUID.randomUUID().toString().replace("-","");}
    final String id,label,url,key,model,scope;
    final int window;
    final boolean hidden,ws,anonymous;
    final LinkedHashMap<String,String> headers=new LinkedHashMap<>(),query=new LinkedHashMap<>();
    final LinkedHashMap<String,Integer> numbers=new LinkedHashMap<>();
    final LinkedHashSet<String> models=new LinkedHashSet<>(),efforts=new LinkedHashSet<>();

    static String endpoint(String raw)throws Invalid {
        String s=raw.trim().replaceFirst("/+$","");
        try{
            URI u=new URI(s);
            boolean loop="127.0.0.1".equals(u.getHost())&&u.getPort()>0;
            if(s.length()<=512&&u.getHost()!=null&&u.getRawUserInfo()==null&&u.getRawQuery()==null&&u.getRawFragment()==null
                &&u.getPort()!=0&&u.getPort()<=65535&&!u.getRawAuthority().endsWith(":")
                &&("https".equals(u.getScheme())||loop&&"http".equals(u.getScheme()))
                &&u.getRawPath().matches("(?:/[A-Za-z0-9._~-]+)*")&&u.normalize().equals(u)&&!s.contains("/..")
                &&!s.matches("(?i).*/(responses|models|chat/completions|messages)$"))return s;
        }catch(Exception ignored){}
        throw new Invalid("填写 HTTPS 基础地址（如 https://api.example.com/v1），不带密钥、参数或 /responses。本机可用 http://127.0.0.1:端口/v1");
    }
    private static int number(JSONObject j,String field,int lo,int hi)throws Invalid{
        String v=j.optString(field,"").trim(); if(v.isEmpty())return -1;
        if(v.matches("[0-9]{1,8}")){int n=Integer.parseInt(v);if(n>=lo&&n<=hi)return n;}
        throw new Invalid(field+" 范围："+lo+"–"+hi);
    }
    private void pairs(String lines,boolean header)throws Invalid{
        Map<String,String> out=header?headers:query;
        if(lines.length()>8192)throw new Invalid("请求参数过长");
        for(String line:lines.split("\n")){
            if(line.trim().isEmpty())continue;
            int pos=line.indexOf(header?':':'=');if(pos<1)throw new Invalid(header?"请求头格式为 名称: 值":"查询参数格式为 名称=值");
            String name=line.substring(0,pos).trim(),v=line.substring(pos+1).trim();
            if(!name.matches("[A-Za-z][A-Za-z0-9_-]{0,62}")||out.size()>=12||out.keySet().stream().anyMatch(name::equalsIgnoreCase))throw new Invalid("请求字段名无效、重复或数量超过 12");
            if(header){
                if(name.matches("(?i)authorization|host|connection|content-.*|cookie|set-cookie|transfer-encoding|proxy-.*|upgrade|accept|user-agent|origin|openai-beta|sec-.*|forwarded|x-forwarded-.*|expect|te|trailer")||!v.matches("[ -~]{1,2048}"))throw new Invalid("不支持此请求头或值；Bearer 令牌请填写 API Key");
            }else if(name.matches("(?i).*(key|token|auth|secret|signature|password|credential|session|cookie|sig).*" )||!v.matches("[A-Za-z0-9._~-]{1,128}")||v.startsWith("sk-"))throw new Invalid("查询参数仅允许非敏感名称与值，例如 api-version=2025-01-01");
            out.put(name,v);
        }
    }
    ProviderConfig(JSONObject j)throws Exception{
        id=j.getString("id");label=j.optString("label").trim();url=endpoint(j.optString("url"));key=j.optString("key","").trim();
        model=j.optString("model").trim();hidden=j.optBoolean("hidden");ws=j.optBoolean("ws");anonymous=j.optBoolean("anonymous");
        if(!id.matches("p_[a-f0-9]{32}")||label.isEmpty()||label.length()>48||label.matches("(?s).*[\\p{Cc}\\p{Cf}].*")||label.equalsIgnoreCase("ChatGPT"))throw new Invalid("提供商名称应为 1–48 个可见字符");
        if(label.matches("(?i).*sk-[a-z0-9_-]{12,}.*")||model.startsWith("sk-")||url.contains("/sk-"))throw new Invalid("请勿将密钥填入名称、模型或地址");
        if(!key.isEmpty()&&!key.matches("[!-~]{1,2048}"))throw new Invalid("API Key 不应含空格或换行，请直接填写密钥");
        if(anonymous&&(!url.startsWith("http://127.0.0.1:")||!key.isEmpty()))throw new Invalid("免密仅适用于未设置密钥的本机 HTTP 服务");
        if(!model.matches(MODEL))throw new Invalid("填写有效的默认模型 ID，最多 120 个字符");
        models.add(model);
        for(String m:j.optString("extra","").split("[\\s,]+")){
            if(m.isEmpty())continue;
            if(m.startsWith("sk-")||!m.matches(MODEL))throw new Invalid("额外模型 ID 无效，多个型号以换行分隔");
            models.add(m);if(models.size()>100)throw new Invalid("每个提供商最多配置 100 个模型");
        }
        for(String e:j.optString("efforts","").split("[\\s,]+"))if(!e.isEmpty()){
            if(!e.matches("none|minimal|low|medium|high|xhigh"))throw new Invalid("不识别的思考强度");efforts.add(e);
        }
        int w=number(j,"window",1024,10000000);window=Math.max(w,0);
        for(String k:new String[]{"request_max_retries","stream_max_retries","stream_idle_timeout_ms"}){
            boolean timeout=k.endsWith("_ms");int n=number(j,k,timeout?1000:0,timeout?3600000:10);if(n>=0)numbers.put(k,n);
        }
        pairs(j.optString("headers",""),true);pairs(j.optString("query",""),false);
        if(!key.isEmpty()&&(models.contains(key)||label.equals(key)||query.containsValue(key)))throw new Invalid("密钥不能用于公开配置字段");
        // A changed credential gets a separate identity; restoring the original reopens its history.
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        for(String s:new String[]{"pocket-provider-v1",id,url,key,new JSONObject(headers).toString(),new JSONObject(query).toString()}){
            sha.update(s.getBytes(StandardCharsets.UTF_8));sha.update((byte)0);
        }
        StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(Integer.toHexString((b&255)+256).substring(1));scope=hex.toString();
    }
    boolean usable(){return !key.isEmpty()||anonymous||!headers.isEmpty();}
    JSONObject publicView(){return Wire.obj("id",id,"label",label,"hidden",hidden,"defaultModel",model,"usable",usable(),"keyMode","key","login",false,"hasKey",!key.isEmpty(),"protocol","responses");}
    JSONArray catalog(){
        JSONArray a=new JSONArray();for(String m:models)a.put(Wire.obj("id",m,"name",m,"configured",true,"context_window",window,"efforts",new JSONArray(efforts)));return a;
    }
    static JSONArray summaries(JSONObject db)throws Exception{
        JSONArray entries=new JSONArray();JSONObject all=db.getJSONObject("profiles");
        for(Iterator<String> it=all.keys();it.hasNext();){String k=it.next();ProviderConfig p=new ProviderConfig(all.getJSONObject(k));if(!p.id.equals(k))throw new Invalid("提供商编号不一致");entries.put(p.publicView());}
        return entries;
    }
    // TOML basic strings for the CLI's own -c overrides. No credential values in argv or config.toml.
    private static String quote(String s){return "\""+s.replace("\\","\\\\").replace("\"","\\\"")+"\"";}
    private static void option(ProcessBuilder b,String k,String v){b.command().add("-c");b.command().add(k+"="+v);}
    void apply(ProcessBuilder b,File base)throws Exception{
        if(!usable())throw new Invalid("未配置认证");
        File home=new File(base,"provider-"+scope),codex=new File(home,".codex");
        Files.createDirectories(codex.toPath());
        if(!codex.getCanonicalFile().equals(new File(base.getCanonicalFile(),"provider-"+scope+"/.codex")))throw new IOException("提供商目录异常");
        Map<String,String> env=b.environment();env.put("HOME",home.getAbsolutePath());env.put("CODEX_HOME",codex.getAbsolutePath());
        StringBuilder spec=new StringBuilder("{name=").append(quote(label)).append(",base_url=").append(quote(url))
            .append(",wire_api=\"responses\",requires_openai_auth=false,supports_websockets=").append(ws);
        if(!key.isEmpty()){spec.append(",env_key=").append(quote(KEY));env.put(KEY,key);}
        int i=0;
        if(!headers.isEmpty()){
            StringJoiner names=new StringJoiner(",","{","}");
            for(var h:headers.entrySet()){
                String variable="POCKET_PROVIDER_HEADER_"+(i++);env.put(variable,h.getValue());names.add(quote(h.getKey())+"="+quote(variable));
            }
            spec.append(",env_http_headers=").append(names);
        }
        if(!query.isEmpty()){
            StringJoiner pairs=new StringJoiner(",","{","}");for(var e:query.entrySet())pairs.add(quote(e.getKey())+"="+quote(e.getValue()));
            spec.append(",query_params=").append(pairs);
        }
        for(var e:numbers.entrySet())spec.append(',').append(e.getKey()).append('=').append(e.getValue());
        option(b,"model_providers."+id,spec.append('}').toString());option(b,"model_provider",quote(id));option(b,"model",quote(model));
        if(window>0)option(b,"model_context_window",Integer.toString(window));
        option(b,"analytics.enabled","false");option(b,"check_for_update_on_startup","false");
    }
}
