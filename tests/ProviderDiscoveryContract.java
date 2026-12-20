package ai.codexia;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static ai.codexia.ProviderContract.check;

/** Local /models metadata only. No real credential and no inference server. */
public final class ProviderDiscoveryContract {
    public static void main(String[] args)throws Exception{
        var srv=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String host="http://127.0.0.1:"+srv.getAddress().getPort(),nonce=UUID.randomUUID().toString();
        AtomicInteger requests=new AtomicInteger();
        srv.createContext("/",x->{
            requests.incrementAndGet();
            try{
                if(!"GET".equals(x.getRequestMethod())||!("Bearer "+nonce).equals(x.getRequestHeaders().getFirst("Authorization"))||!nonce.equals(x.getRequestHeaders().getFirst("X-App"))){x.sendResponseHeaders(401,-1);return;}
                if(x.getRequestURI().getPath().equals("/moved/models")){
                    x.getResponseHeaders().add("Location",host+"/must-not-follow");x.sendResponseHeaders(302,-1);return;
                }
                if(!x.getRequestURI().toString().equals("/v1/models?api-version=2025-01-01")){x.sendResponseHeaders(400,-1);return;}
                byte[] body=("{\"data\":[{\"id\":\"org/one\"},{\"id\":\"org/one\"},{\"id\":\""+nonce+"\"},{\"id\":\"invalid name\"}]}").getBytes();
                x.sendResponseHeaders(200,body.length);x.getResponseBody().write(body);
            }finally{x.close();}
        });
        srv.start();
        try{
            var json=ProviderContract.sample().put("url",host+"/v1").put("key",nonce).put("headers","X-App: "+nonce);
            var r=ProviderDiscovery.read(new ProviderConfig(json));
            check(r.models().length==1&&r.models()[0].equals("org/one")&&!r.message().contains(nonce));
            check(ProviderDiscovery.read(new ProviderConfig(json.put("url",host+"/moved"))).message().contains("302"));
            check(requests.get()==2);
            var bad=ProviderDiscovery.read(new ProviderConfig(json.put("key","rejected")));
            check(bad.message().contains("401")&&bad.models().length==0&&!bad.message().contains(nonce));
            System.out.println("PASS loopback /models, bearer and header binding, filtering, 401, no redirect");
        }finally{srv.stop(0);}
    }
}
