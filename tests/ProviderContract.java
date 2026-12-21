package ai.codexia;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import static ai.codexia.Wire.obj;

/** Optional App Server check never sends turn/start or a real credential. */
public final class ProviderContract {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static JSONObject sample(){return obj("label","Local check","id",ProviderConfig.id(),"model","org/demo-one","extra","org/demo-two\norg/demo-one","url","https://gateway.invalid/v1/","key",UUID.randomUUID().toString(),"headers","X-App: "+UUID.randomUUID(),"query","api-version=2025-01-01","window",128000,"request_max_retries",0,"stream_max_retries",2,"stream_idle_timeout_ms",30000,"efforts","low high");}
    static JSONObject call(Process process,BufferedReader reader,int id,String method,JSONObject args)throws Exception{
        PrintWriter w=new PrintWriter(process.getOutputStream(),true);
        w.println(obj("id",id,"method",method,"params",args));
        String line;
        while((line=reader.readLine())!=null){JSONObject msg=new JSONObject(line);if(msg.optInt("id")!=id||msg.has("method"))continue;
            if(msg.has("error"))throw new AssertionError(method+" failed: "+msg.optJSONObject("error").optInt("code"));
            return msg.getJSONObject("result");}
        throw new IOException("unexpected server exit");
    }
    public static void main(String[] args)throws Exception{
        JSONObject j=sample();ProviderConfig p=new ProviderConfig(j);
        check(p.catalog().length()==2&&p.scope.length()==64&&p.url.equals("https://gateway.invalid/v1"));
        String vid=p.id;
        check(new ProviderConfig(j.put("model","other")).scope.equals(p.scope));
        check(!new ProviderConfig(j.put("key","different")).scope.equals(p.scope));
        for(String[] bad:new String[][]{{"model","model=abc"},{"id","openai"},{"url","http://remote.invalid/v1"},{"url","https://user:pw@example.com"},{"url","https://site/v1/responses"},{"url","https://site/v1?x=y"},{"url","https://site/../v1"},{"headers","Host: site"},{"headers","Authorization: ignored"},{"headers","X-Name: test\rSet-Cookie: v"},{"query","token=unexpected"},{"request_max_retries","11"},{"efforts","invalid"}}){
            try{new ProviderConfig(sample().put(bad[0],bad[1]));throw new AssertionError(bad[0]);}catch(ProviderConfig.Invalid ok){}
        }
        JSONObject ans=obj("modelProvider",vid,"cwd","/workspace","sandbox",obj("type","dangerFullAccess"),"approvalPolicy","never","thread",obj("id","x","ephemeral",false));
        check(Wire.checkedNativeThread(ans,"/workspace",vid).equals("x"));
        try{Wire.checkedNativeThread(ans,"/workspace");throw new AssertionError();}catch(IOException wanted){}
        check(!p.publicView().toString().contains(p.key)&&!p.publicView().has("headers"));
        System.out.println("PASS provider config, endpoint/credential rejection, identity binding, catalog and thread mismatch");
        if(args.length!=2)return;
        File dir=new File(args[1]).getCanonicalFile();File cwd=new File(dir,"demo");check(cwd.mkdir());
        ProcessBuilder pb=new ProcessBuilder(new File(args[0]).getCanonicalPath(),"app-server","--stdio").directory(cwd);
        pb.environment().clear();pb.environment().putAll(Map.of("SHELL","/bin/sh","PATH","/usr/bin:/bin","TMPDIR",dir.getPath(),"LANG","C.UTF-8"));
        p.apply(pb,dir);
        check(!pb.command().toString().contains(p.key)&&!pb.command().toString().contains(p.headers.get("X-App"))&&p.key.equals(pb.environment().get(ProviderConfig.KEY)));
        Process cli=pb.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try(BufferedReader in=new BufferedReader(new InputStreamReader(cli.getInputStream()))){
            call(cli,in,1,"initialize",Wire.init());new PrintWriter(cli.getOutputStream(),true).println(obj("method","initialized","params",obj()));
            JSONObject a=call(cli,in,2,"account/read",obj("refreshToken",false));
            check(a.isNull("account")&&!a.getBoolean("requiresOpenaiAuth"));
            JSONObject cfg=call(cli,in,6,"config/read",obj("includeLayers",false)).getJSONObject("config");
            JSONObject provider=cfg.getJSONObject("model_providers").getJSONObject(p.id);
            check(cfg.getString("model_provider").equals(p.id)&&cfg.getInt("model_context_window")==128000);
            check(provider.getString("base_url").equals(p.url)&&provider.getString("wire_api").equals("responses"));
            check(provider.getString("env_key").equals(ProviderConfig.KEY)&&provider.getJSONObject("env_http_headers").getString("X-App").startsWith("POCKET_PROVIDER_"));
            check(provider.getJSONObject("query_params").getString("api-version").equals("2025-01-01")&&provider.getInt("stream_idle_timeout_ms")==30000);
            check(!cfg.toString().contains(p.key)&&!cfg.toString().contains(p.headers.get("X-App")));
            JSONObject params=Wire.start(cwd.getPath(),false).put("modelProvider",p.id).put("model",p.model);params.remove("dynamicTools");
            params.getJSONObject("config").put("shell_environment_policy",obj("inherit","core","exclude",new JSONArray().put("POCKET_PROVIDER_*")));
            JSONObject r=call(cli,in,3,"thread/start",params);
            Wire.checkedThread(r,cwd.getPath(),true,p.id);check(p.model.equals(r.getString("model")));
            params.put("model","org/demo-two").put("ephemeral",false);Wire.nativeThread(params,Map.of("LANG","C.UTF-8"));
            JSONObject n=call(cli,in,4,"thread/start",params);Wire.checkedNativeThread(n,cwd.getPath(),p.id);check("org/demo-two".equals(n.getString("model")));
            String tid=n.getJSONObject("thread").getString("id");
            String moved=Files.createDirectory(dir.toPath().resolve("moved")).toRealPath().toString();
            call(cli,in,7,"thread/settings/update",obj("threadId",tid,"cwd",moved));
            JSONObject actual=call(cli,in,8,"thread/read",obj("threadId",tid,"includeTurns",false)).getJSONObject("thread");
            check(tid.equals(actual.getString("id"))&&moved.equals(actual.getString("cwd")));
            System.out.println("PASS pinned CLI thread/settings/update and thread/read in a second temporary directory, same thread, no model turn");
            System.out.println("PASS pinned App Server, no ChatGPT account, actual provider argv, read-only and native threads, two selected models. No turn sent.");
        }finally{cli.destroy();cli.waitFor(2,java.util.concurrent.TimeUnit.SECONDS);if(cli.isAlive())cli.destroyForcibly();}
    }
}
