package ai.codexia;
import ai.codexia.ui.model.*;
import ai.codexia.ui.model.WorkspaceFiles;
import ai.codexia.ui.net.TerminalSseReader;
import org.json.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Production response parsers with a shared cross-runtime clone fixture. No accounts. */
public final class WorkbenchContract {
    private static void require(boolean ok,String where){if(!ok)throw new AssertionError(where);}
    public static void main(String[] args)throws Exception{
        var cases=new JSONObject(Files.readString(Path.of("tests/workbench-urls.json")));
        for(String k:List.of("valid","invalid")){
            var urls=cases.getJSONArray(k);
            for(int i=0;i<urls.length();i++)require(ProjectModels.isValidGitUrl(urls.getString(i))==k.equals("valid"),k+" URL "+i);
        }
        require(ProjectModels.slugName("..").equals("project"),"nontraversal");
        var trash=DrawerCodec.parseTrashPage("""
            {"keepDays":0,"items":[{"id":"demo","deletedAt":1780000000000,"size":2048}]}
            """);
        require(trash.keepDays()==0&&trash.items().get(0).sizeBytes()==2048&&trash.items().get(0).deletedAt()==1780000000000L,"manual trash retention");
        var catalog=ProjectModels.parseProviderModels("""
            {"models":[{"id":"a","efforts":["low"]},{"id":"b","efforts":["high"]}],"effortLevels":["low"]}
            """);
        require(catalog.effortsFor("b").equals(List.of("high"))&&catalog.effortsFor("removed").isEmpty(),"project model-specific effort");
        System.out.println("PASS Android trash date, size, manual retention and model-specific project levels");
        String root="/example/home/workspace";
        for(String up:List.of("",root)){
            var d=WorkspaceFiles.parseDirectory(new JSONObject().put("path",root).put("parent",up).put("entries",new JSONArray()).toString());
            require(d.parent().equals(root),"root boundary");
        }
        var crumbs=WorkspaceFiles.visibleCrumbs(root+"/a b/子目录",List.of(root+"/uploads",root));
        require(crumbs.size()==3&&crumbs.get(0).path().equals(root)&&crumbs.get(2).current(),"breadcrumb confinement");
        require(WorkspaceFiles.listRequest(root,true,"a b&c").endsWith("&hidden=1&q=a%20b%26c"),"query");
        require(WorkspaceFiles.diffRequest(root+"/file[1].txt").endsWith("file%5B1%5D.txt"),"literal diff");
        require(ComposerTextUtil.formatAtPath(root+"/a b").equals("@\""+root+"/a b\""),"quoted file reference");
        require(new ExtCoreModels.GhJob("setup","","","",null).isPolling(),"setup progress");
        require(new ExtCoreModels.GhJob("waiting","","https://example.invalid","",null).effectiveUrl().isEmpty(),"device URL");
        var frames=new ArrayList<String>();
        var stream="event: replay\ndata: {\"data\":\"终端😀\",\"total\":4}\n\nevent: o\ndata: \"new\"\n\nevent: exit\ndata: {\"code\":7}\n\n";
        TerminalSseReader.read(new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8)),(kind,json)->{frames.add(kind);return true;});
        require(frames.equals(List.of("replay","o","exit")),"SSE order");
        System.out.println("PASS Android: clone URL parity, root, breadcrumbs, search, references, GitHub pending setup and terminal SSE");
    }
}
