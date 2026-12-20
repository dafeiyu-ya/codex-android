package ai.codexia;

import ai.codexia.ui.model.*;
import ai.codexia.ui.net.NativePagesClient;
import java.util.*;
import org.json.*;
import static ai.codexia.Wire.obj;

/** No credentials, network or model. Exercises the Android request and response contracts. */
public class McpContract {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[]args)throws Exception{
        var env=ExtManageModels.parseEnvOrHeaders("CHECK_VALUE=alpha=beta\nMORE=hello");
        var fields=ExtManageModels.parseEnvOrHeaders("Authorization: Bearer fixture-token\nX-Demo: a:b=c");
        var stdio=ExtManageModels.buildAddMcpPayload("fixture_stdio","stdio","python3 --fixture",env);
        var http=ExtManageModels.buildAddMcpPayload("fixture_http","http","https://example.invalid/mcp",fields);
        check(((Map<?,?>)stdio.get("env")).get("CHECK_VALUE").equals("alpha=beta"),"stdio env key");
        check(((Map<?,?>)http.get("headers")).get("X-Demo").equals("a:b=c"),"colon preservation");
        if(args.length>0&&args[0].equals("payload")){
            System.out.println(ExtManageModels.stringifyPayload(stdio));System.out.println(ExtManageModels.stringifyPayload(http));return;
        }
        check(!ExtManageModels.validateMcpForm("S","stdio","node demo.js",fields).ok(),"mixed input");
        check(!ExtManageModels.validateMcpForm("H","http","https://example.invalid",env).ok(),"env not silently lost");
        var dup=ExtManageModels.parseEnvOrHeaders("Authorization: x, authorization: y");
        check(!ExtManageModels.validateMcpForm("H","http","https://example.invalid",dup).ok(),"duplicate header");
        check(!ExtManageModels.validateMcpForm("H","http","https://example.invalid",ExtManageModels.parseEnvOrHeaders("bad")).ok(),"malformed header");
        var server=obj("name","foo","runtimeStatus","connected","authStatus","unsupported","tools",obj("sum",obj("description","private")),"httpUrl","private");
        var result=obj("data",new JSONArray().put(server));var inventory=McpRuntime.inventory("foo",result,null);
        check(!inventory.toString().contains("private")&&inventory.getInt("total")==1,"only normalized inventory");
        check("connected".equals(inventory.getString("phase")),"connected");
        server.put("runtimeStatus",JSONObject.NULL);check("unknown".equals(McpRuntime.inventory("foo",result,null).getString("phase")),"cache is not live");
        server.put("toolsError","401 private error");var auth=McpRuntime.inventory("foo",result,null);
        check("auth_needed".equals(auth.getString("phase"))&&!auth.toString().contains("private"),"sanitized error");
        check("missing".equals(McpRuntime.inventory("other",result,null).getString("phase")),"different server");
        check("auth_needed".equals(McpRuntime.startup(obj("status","failed","failureReason","reauthenticationRequired")).getString("phase")),"reauth");
        var missing=new ArrayList<String>();var loaded=McpRuntime.prepare(obj("bad",obj("command","uninstalled"),"good",obj("url","https://example.invalid")),Map.of(),"/example",missing);
        check(loaded.length()==1&&loaded.has("good")&&missing.equals(List.of("bad")),"missing program isolation");
        var dynamic=obj("mcpServers",new JSONArray().put(obj("name","foo","status","configured","type","stdio","detail","state")));
        var list=NativePagesClient.parseMcpListBody(dynamic.toString());check(list.ok()&&list.servers().size()==1&&!list.servers().get(0).isHealthy(),"structured list");
        check(!new CapsModels.McpServer("foo","enabled").isHealthy(),"enabled is not connected");
        System.out.println("PASS Android MCP forms, runtime status, tool count, redaction, missing executable and structured capabilities");
    }
}
