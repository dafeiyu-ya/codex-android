import ai.codexia.ui.model.BlockCodec;
import ai.codexia.ui.model.NativeStreamEvent;
import ai.codexia.ui.model.NativeSessionPage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Replay the bytes the signed workbench API returned with the actual Android Java decoder. */
public final class NativeRenderContract {
    public static void main(String[] args) throws Exception {
        List<String> lines=Files.readAllLines(Path.of(args[0]));
        NativeSessionPage page=BlockCodec.decodeSessionPage(lines.get(0));
        if(page.blocks().isEmpty() || page.id().isEmpty() || page.busBoot().isEmpty())throw new AssertionError("invalid native page");
        boolean started=false,ended=false,created=false;
        int patches=0;
        for(String line:lines.subList(1,lines.size())){
            NativeStreamEvent event=BlockCodec.decodeStreamEvent(line);
            if(event instanceof NativeStreamEvent.SessionCreated)created=true;
            if(event instanceof NativeStreamEvent.PatchBlocks)patches++;
            if(event instanceof NativeStreamEvent.RunLifecycle run){
                if(!run.sessionId().equals(page.id()))throw new AssertionError("session mismatch");
                if(run.kind().equals("run_start"))started=true;
                if(run.kind().equals("run_end"))ended=true;
            }
        }
        if(!started||!ended||!created||patches<3)throw new AssertionError("native SSE contract");
        System.out.println("PASS native BlockCodec: "+page.blocks().size()+" history blocks, "+patches+" incremental patches, full run lifecycle");
    }
}
