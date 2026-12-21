package ai.codexia;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;
import static ai.codexia.Wire.obj;
import static ai.codexia.ProviderContract.check;

/** Uses the packaged CLI's local configuration and discovery RPCs, never turn/start or a real account. */
public final class SkillsMediaContract {
    private Process server;private BufferedReader in;private int seq;
    private JSONObject rpc(String m,JSONObject params)throws Exception{return ProviderContract.call(server,in,++seq,m,params);}
    private JSONObject list(Path work)throws Exception{return rpc("skills/list",obj("cwds",new JSONArray().put(work.toString()),"forceReload",true));}
    private JSONObject catalog(Path work)throws Exception{
        return CodexSkills.catalog(rpc("config/read",obj("includeLayers",false)),rpc("experimentalFeature/list",obj("limit",500)),list(work));
    }
    private void toggle(String key,boolean on)throws Exception{
        check(rpc("config/value/write",obj("keyPath",key,"value",on,"mergeStrategy","replace")).getString("status").equals("ok"));
    }
    private void run(Path exe,Path base)throws Exception{
        Path home=Files.createDirectories(base.resolve("account/.codex")),work=Files.createDirectory(base.resolve("work"));
        Path root=Files.createDirectories(base.resolve("user/.pocket/skills/demo example"));
        Path doc=Files.writeString(root.resolve("SKILL.md"),"---\nname: sample-skill\ndescription: Isolated check of extra skill roots.\n---\n"+"content\n".repeat(3000));
        String stamp=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(doc)));
        JSONObject plan=obj("roots",new JSONArray().put(obj("dir","demo example","stamp",stamp)),"selected",obj("dir","demo example","request","fixture"));
        CodexSkills skill=new CodexSkills(base.resolve("user").toFile(),plan);
        Files.writeString(home.resolve("config.toml"),"check_for_update_on_startup=false\n[memories]\ngenerate_memories=false\nversion=\"v2\"\n[analytics]\nenabled=false\n[mcp_servers.leave_me]\nenabled=false\ncommand=\"not-started\"\n");
        ProcessBuilder pb=new ProcessBuilder(exe.toString(),"app-server","--stdio").directory(work.toFile());
        pb.environment().clear();pb.environment().putAll(Map.of("CODEX_HOME",home.toString(),"HOME",home.getParent().toString(),"TMPDIR",base.toString(),"SHELL","/bin/sh","PATH","/usr/bin:/bin","LANG","C.UTF-8"));
        server=pb.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(server.getInputStream()))){
            in=r;rpc("initialize",Wire.init());new PrintWriter(server.getOutputStream(),true).println(obj("method","initialized","params",obj()));
            JSONObject initial=catalog(work);int count=initial.getJSONArray("system").length();check(count>0);
            check(initial.has("apps")&&initial.has("image_generation")&&initial.getBoolean("bundled"));
            JSONObject first=list(work);JSONObject image=CodexSkills.findSystem(first,"imagegen");check(image!=null);
            try{skill.match(first);throw new AssertionError("unexpected implicit discovery");}catch(IOException expected){}
            rpc("skills/extraRoots/set",obj("extraRoots",skill.roots));skill.match(list(work));check(skill.missing==0);
            JSONObject p=Wire.prompt("local","/skill sample-skill fixture");skill.addInput(p);
            JSONArray args=p.getJSONArray("input");check(args.getJSONObject(0).getString("text").equals("fixture"));
            check(args.getJSONObject(1).getString("path").equals(doc.toString())&&args.getJSONObject(1).getString("name").equals("sample-skill")&&args.getJSONObject(1).getString("type").equals("skill"));
            check(!p.toString().contains("content"));
            check(!rpc("skills/config/write",obj("path",image.getString("path"),"enabled",false)).getBoolean("effectiveEnabled"));
            check(!CodexSkills.findSystem(list(work),"imagegen").getBoolean("enabled"));
            check(rpc("skills/config/write",obj("path",image.getString("path"),"enabled",true)).getBoolean("effectiveEnabled"));
            toggle("skills.bundled.enabled",false);toggle("features.apps",false);toggle("features.image_generation",false);
            JSONObject disabled=catalog(work);check(disabled.getJSONArray("system").length()==0&&!disabled.getBoolean("apps")&&!disabled.getBoolean("image_generation")&&!disabled.getBoolean("bundled"));
            CodexSkills local=new CodexSkills(base.resolve("user").toFile(),plan);local.match(list(work));check(local.missing==0);
            rpc("skills/extraRoots/set",obj("extraRoots",new JSONArray()));check(CodexSkills.entries(list(work)).length()==0);
            toggle("skills.bundled.enabled",true);toggle("features.apps",true);toggle("features.image_generation",true);
            JSONObject reset=catalog(work);check(reset.getBoolean("apps")&&reset.getBoolean("image_generation")&&reset.getJSONArray("system").length()==count);
            check(Files.readString(home.resolve("config.toml")).contains("mcp_servers.leave_me"));
            // Private throwaway CODEX_HOME only; generation disabled. No turn/start.
            for(String version:List.of("memories","memories_v2"))
                Files.writeString(Files.createDirectories(home.resolve(version)).resolve("memory_summary.md"),"fixture-"+version);
            Files.writeString(work.resolve("AGENTS.md"),"document fixture");
            for(boolean on:new boolean[]{true,false}){
                toggle("features.memories",on);
                CodexMemory.State mem=CodexMemory.decode("isolated",rpc("experimentalFeature/list",obj("limit",500)),rpc("config/read",obj("includeLayers",false)));
                check(mem!=null&&mem.enabled()==on&&mem.generationBlocked());
                if(!on)Files.writeString(work.resolve("AGENTS.override.md"),"override fixture");
                JSONObject thread=rpc("thread/start",Wire.start(work.toString(),false));
                String id=Wire.checkedThread(thread,work.toString());
                String source=CodexTurn.instructionSource(work.toString(),thread.getJSONArray("instructionSources"));
                check(source.equals(on?"agents":"override"));
                JSONObject memory=rpc("thread/memory/read",obj("threadId",id));
                if(on)check("fixture-memories_v2".equals(memory.optString("summary")));else check(memory.isNull("summary"));
                rpc("thread/unsubscribe",obj("threadId",id));
            }
            System.out.println("PASS pinned CLI: AGENTS.md and same-directory override, memory feature on/off, scoped v2 summary and null when off, no model turn");
            Files.writeString(doc,"changed");try{new CodexSkills(base.resolve("user").toFile(),plan);throw new AssertionError("changed skill accepted");}catch(IOException expected){}
            System.out.println("PASS: "+count+" real bundled skills, named local skill in 24 KiB document, structured input, imagegen toggle, bundled/apps/image_generation off and on, custom MCP preserved, no model turn");
        }finally{server.destroy();if(!server.waitFor(2,java.util.concurrent.TimeUnit.SECONDS))server.destroyForcibly();}
    }
    private static void media(Path root)throws Exception{
        String scope="a".repeat(64),other="b".repeat(64),thread="thread-abcd-001";
        File base=root.toFile(),home=Files.createDirectories(root.resolve("h/.codex")).toFile();
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        String url="data:image/png;base64,"+Base64.getEncoder().encodeToString(png);
        String ref=GeneratedMedia.store(base,scope,home,thread,obj("result",url));
        check(ref.startsWith(GeneratedMedia.PREFIX)&&Arrays.equals(png,GeneratedMedia.read(base,scope,ref,1000)));
        for(String blocked:List.of(GeneratedMedia.PREFIX+"../auth.json",GeneratedMedia.PREFIX+"x.png",home+"/auth.json")){
            try{GeneratedMedia.read(base,scope,blocked,1024);throw new AssertionError("unchecked path");}catch(IOException expected){}
        }
        try{GeneratedMedia.read(base,other,ref,1024);throw new AssertionError("scope");}catch(IOException expected){}
        Path generated=Files.createDirectories(home.toPath().resolve("generated_images/"+thread));
        Path file=Files.write(generated.resolve("ig_demo.png"),png);
        String old=GeneratedMedia.restore(base,scope,home,thread,file.toString());
        check(old.equals(GeneratedMedia.restore(base,scope,home,thread,file.toString())));
        check(Arrays.equals(png,GeneratedMedia.read(base,scope,file.toString(),1024)));
        // Replacing the legacy alias must neither overwrite a previous image nor
        // truncate a second name that happens to refer to the old alias inode.
        Path folder=root.resolve("generated-media").resolve(scope),alias;
        try(var files=Files.list(folder)){alias=files.filter(x->x.toString().endsWith(".ref")).findFirst().orElseThrow();}
        Path previous=Files.createLink(root.resolve("previous.ref"),alias);
        String fresh=GeneratedMedia.store(base,scope,home,thread,obj("savedPath",file.toString()));
        check(!fresh.equals(old)&&old.equals(GeneratedMedia.PREFIX+Files.readString(previous)));
        check(fresh.equals(GeneratedMedia.restore(base,scope,home,thread,file.toString())));
        check(GeneratedMedia.source(home,"other-thread",file.toString())==null);
        Path link=Files.createSymbolicLink(generated.resolve("ig_bad.png"),file);
        for(String path:List.of(link.toString(),home+"/auth.json",file.toString().replace(thread,"other-thread"))){
            try{GeneratedMedia.restore(base,scope,home,thread,path);throw new AssertionError("invalid source");}catch(Exception expected){}
        }
        Files.delete(link);Files.delete(file);check(Arrays.equals(png,GeneratedMedia.read(base,scope,old,1024)));
        try{GeneratedMedia.store(base,scope,home,thread,obj("result",Base64.getEncoder().encodeToString(new byte[64])));throw new AssertionError("non-image");}catch(IOException expected){}
        System.out.println("PASS: inline and saved media, controlled historical reference, missing source recovery, account, path, thread, symlink and non-image rejection");
    }
    public static void main(String[] args)throws Exception{
        Path tmp=Paths.get(args[1]).toRealPath();media(tmp);new SkillsMediaContract().run(Paths.get(args[0]).toRealPath(),tmp);
    }
}
