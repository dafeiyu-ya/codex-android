package ai.codexia;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.StringJoiner;
import org.json.JSONArray;
import org.json.JSONObject;

/** User-initiated metadata GET only. No Responses POST, no redirects or alternative endpoints. */
final class ProviderDiscovery {
    record Result(String message,String[] models){}
    static Result read(ProviderConfig p){
        HttpURLConnection c=null;
        try{
            StringJoiner query=new StringJoiner("&");for(var it:p.query.entrySet())query.add(it.getKey()+"="+it.getValue());
            c=(HttpURLConnection)new URL(p.url+"/models"+(query.length()==0?"":"?"+query)).openConnection(java.net.Proxy.NO_PROXY);
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);c.setConnectTimeout(10000);c.setReadTimeout(12000);
            c.setRequestProperty("Accept","application/json");
            if(!p.key.isEmpty())c.setRequestProperty("Authorization","Bearer "+p.key);
            for(var it:p.headers.entrySet())c.setRequestProperty(it.getKey(),it.getValue());
            int status=c.getResponseCode();
            if(status!=200)return new Result("HTTP "+status+" · "+switch(status){
                case 401,403->"认证或权限被拒绝";case 404,405->"此地址不提供模型清单。可手填模型 ID";
                case 429->"服务限流或额度不足";default->status>=300&&status<400?"拒绝重定向，未转发密钥":"模型清单请求失败";},new String[0]);
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] part=new byte[8192];int n;
                while((n=in.read(part))!=-1){if(out.size()+n>1048576)throw new ProviderConfig.Invalid("清单超过 1 MiB");out.write(part,0,n);}
                JSONArray data=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8)).getJSONArray("data");
                LinkedHashSet<String> ids=new LinkedHashSet<>();
                for(int i=0;i<data.length()&&ids.size()<500;i++){
                    JSONObject entry=data.optJSONObject(i);if(entry==null)continue;
                    String m=entry.optString("id","");
                    if(m.matches(ProviderConfig.MODEL)&&!m.startsWith("sk-")&&!m.equals(p.key)&&!p.headers.containsValue(m))ids.add(m);
                }
                return new Result("HTTP 200 · 清单可读，显示 "+ids.size()+" 个型号。清单可能公开，不能据此证明密钥、推理或工具可用。",ids.toArray(new String[0]));
            }
        }catch(ProviderConfig.Invalid e){return new Result(e.getMessage(),new String[0]);}
        catch(org.json.JSONException e){return new Result("服务可达，但不是标准的 data[].id 清单，可手动添加",new String[0]);}
        catch(Exception e){return new Result("获取模型清单失败 · "+Wire.category(e.getClass().getSimpleName()+" "+e.getMessage()),new String[0]);}
        finally{if(c!=null)c.disconnect();}
    }
}
