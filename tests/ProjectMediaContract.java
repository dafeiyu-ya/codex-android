package ai.codexia;
import static ai.codexia.Wire.obj;
import ai.codexia.ui.model.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Serialization, identity and cleanup with disposable bytes. No renderer or model. */
public final class ProjectMediaContract {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static CodexTurn turn(String text,Path... paths)throws Exception{
        JSONArray input=new JSONArray(),hashes=new JSONArray();
        for(Path f:paths){input.put(f.toString());hashes.put(TurnMedia.fingerprint(Files.readAllBytes(f)));}
        return new CodexTurn(obj("id","test","cwd",paths[0].getParent().toString(),"message",text,"attachments",input,"attachmentHashes",hashes),ev->{});
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory(Path.of(args[0]),"private-").toRealPath(),root=Files.createDirectory(base.resolve("workspace"));
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Path img=Files.write(root.resolve("input.png"),png),audio=Files.writeString(root.resolve("audio.wav"),"RIFF....WAVE...."),doc=Files.writeString(root.resolve("text.txt"),"file text");
        CodexTurn t=turn("",img,audio,doc);
        check(t.acceptsMedia(new JSONArray(List.of("audio","image","text")))&&!t.acceptsMedia(new JSONArray(List.of("image","text")))&&!t.acceptsMedia(null));
        t.prepareAttachments(root,base.toFile());JSONArray items=t.prompt("official-thread").getJSONArray("input");
        check(items.length()==3&&items.getJSONObject(0).getString("type").equals("localImage")&&items.getJSONObject(1).getString("type").equals("localAudio"));
        check(items.getJSONObject(2).getString("text").contains("file text")&&!items.toString().contains("@/"));
        Path snapshot=Path.of(items.getJSONObject(0).getString("path")),clip=Path.of(items.getJSONObject(1).getString("path"));
        Files.writeString(img,"different");check(!snapshot.startsWith(root)&&Arrays.equals(png,Files.readAllBytes(snapshot))&&Files.exists(clip));
        t.complete("","",false);check(!Files.exists(clip)&&!Files.exists(snapshot)&&Files.exists(img));
        CodexTurn stale=turn("check",audio,doc);Files.writeString(doc,"data text");
        try{stale.prepareAttachments(root,base.toFile());throw new AssertionError("changed contents");}catch(java.io.IOException expected){}finally{stale.disconnected();}
        try(var entries=Files.list(base.resolve("turn-media"))){check(entries.findAny().isEmpty());}
        var event=StreamEventCodec.decodeStreamEvent(obj("type","run_end","sessionId","s","runId","r","attachmentCid","abc","attachmentRejected",true).toString());
        check(event instanceof NativeStreamEvent.RunLifecycle life&&life.attachmentRejected()&&life.attachmentCid().equals("abc"));
        var flags=obj("data",new JSONArray().put(obj("name","memories","enabled",true)));
        var info=CodexMemory.decode("scope",flags,obj("config",obj("memories",obj("use_memories",false,"generate_memories",false))));
        check(info.enabled()&&info.useBlocked()&&info.generationBlocked());
        var instr=ProjectModels.parseProjectInstr(obj("revision","a".repeat(64),"text","body","exists",true,"source","override","override",true,"size",4).toString(),root.toString());
        check(instr.override()&&instr.source().equals("override")&&instr.withPath("next").revision().equals(instr.revision()));
        System.out.println("PASS structured input, text, media snapshots, cleanup, changed bytes, model gate, recovery routing, memory flags and instruction codec");
    }
}
