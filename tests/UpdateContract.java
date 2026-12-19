package ai.codexia;
import ai.codexia.ui.model.ChangelogModels;
import org.json.*;
import java.nio.file.*;
public final class UpdateContract {
    public static void main(String[] args)throws Exception{
        if(SignedUpdates.compare("0.20.0","0.19.10")<=0||SignedUpdates.compare("0.19.1","0.20.0")>=0)throw new AssertionError();
        String fn="pocket-cli-1.2.3-arm64.apk";
        String base="https://github.com/dafeiyu-ya/codex-android/releases/download/v1.2.3/";
        JSONObject asset=new JSONObject().put("name",fn).put("browser_download_url",base+fn).put("size",100).put("digest","sha256:"+"f".repeat(64));
        JSONObject test=new JSONObject().put("tag_name","v1.2.3").put("prerelease",false).put("draft",false).put("assets",new JSONArray().put(asset));
        if(!SignedUpdates.parse(test).version().equals("1.2.3"))throw new AssertionError();
        for(String path:new String[]{"https://example.org/"+fn,base+"../"+fn}){
            asset.put("browser_download_url",path);reject(test);
        }
        asset.put("browser_download_url",base+fn);test.put("prerelease",true);reject(test);
        test.put("prerelease",false).put("draft",true);reject(test);test.put("draft",false);asset.put("digest",JSONObject.NULL);reject(test);
        asset.put("digest","sha256:"+"f".repeat(64));test.getJSONArray("assets").put(asset);reject(test);
        for(String lang:new String[]{"en","zh"}){
            var entries=ChangelogModels.parseJsonOrThrow(Files.readString(Path.of("gateway/web/changelog",lang+".json")));
            if(entries.size()<2||!entries.get(0).version().equals(Pins.APP_VERSION))throw new AssertionError(lang);
        }
        System.out.println("PASS: version ordering, fixed release origin, draft/pre-release policy, digest, duplicates and changelog");
    }
    static void reject(JSONObject data)throws Exception{
        try{SignedUpdates.parse(data);throw new AssertionError("accepted invalid metadata");}catch(java.io.IOException expected){}
    }
}
