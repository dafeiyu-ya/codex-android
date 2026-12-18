package ai.codexia;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** stdout is the private test pipe to sandbox_roundtrip.py; never log a registration. */
public final class VmFixture {
    public static void main(String[] args)throws Exception{
        Path test=Path.of(args[0]).toRealPath(),assets=test.resolve("assets");
        LinuxVm vm=new LinuxVm(n->Files.newInputStream(assets.resolve(n)),test.resolve("native").toFile(),test.resolve("disk").toFile());
        try{
            LinkedBlockingQueue<String> q=new LinkedBlockingQueue<>();
            vm.start(test.resolve("project"),q::add);
            String error=q.poll(98,TimeUnit.SECONDS);if(error==null||!error.isEmpty())throw new AssertionError(error);
            JSONArray tools=new JSONArray();WorkspaceFiles.register(tools);tools.put(TurnQuestion.spec());
            System.out.println(Wire.obj("registration",vm.registration(),"selected",LinuxVm.selection(),"tools",tools,"guide",WorkspaceFiles.GUIDE+LinuxVm.GUIDE));
            System.in.read();
        }finally{vm.close();}
    }
}
