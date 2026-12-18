package ai.codexia;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Offline child for workcopy_roundtrip.py. Private stdio only; no host project or credentials. */
public final class WorkCopyFixture {
    public static void main(String[] args)throws Exception{
        Path tmp=Path.of(args[0]).toRealPath(),assets=tmp.resolve("assets"),project=tmp.resolve("project");
        try(LinuxVm vm=new LinuxVm(n->Files.newInputStream(assets.resolve(n)),tmp.resolve("native").toFile(),tmp.resolve("disk").toFile())){
            vm.enableWorkCopy();var q=new LinkedBlockingQueue<String>();vm.start(project,q::add);
            String err=q.poll(100,TimeUnit.SECONDS);if(err==null||!err.isEmpty())throw new AssertionError(err);
            System.out.println(Wire.obj("registration",vm.registration(),"thread",Wire.workThread(vm.isolatedCwd(),args[1]),"selected",Wire.workEnvironment(),"policy",Wire.workPolicy()));
            BufferedReader ctrl=new BufferedReader(new InputStreamReader(System.in));
            String context=ctrl.readLine();if(context==null)return;
            var finished=new LinkedBlockingQueue<Object>();vm.finish(context,(result,error)->finished.add(result==null?error:result));
            Object v=finished.poll(80,TimeUnit.SECONDS);if(!(v instanceof WorkCandidate c))throw new AssertionError("export: "+v);
            if(!Files.readString(project.resolve("calc.py")).contains("a-b")||Files.exists(project.resolve("tests/test_zero.py")))throw new AssertionError("premature save");
            System.out.println(Wire.obj("revision",c.revision,"changes",c.changes.size(),"status",c.verdict,"checks",c.checks));
            String action=ctrl.readLine();if(!"apply".equals(action))return;
            if(!c.verified())throw new AssertionError("not verified");
            SaveJournal store=new SaveJournal(tmp.resolve("approved"),tmp);
            store.commit("a".repeat(64),c,()->true);
            if(store.inspect("a".repeat(64))!=null)throw new AssertionError("stale journal");
            if(!Files.readString(project.resolve("calc.py")).contains("a+b")||!Files.isRegularFile(project.resolve("tests/test_zero.py")))throw new AssertionError("save");
            WorkspaceFiles.saveAll(WorkspaceFiles.reversed(c.changes));
            System.out.println("undo-ok");
        }
    }
}
