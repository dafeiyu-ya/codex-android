package ai.codexia;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.WorkCandidate.*;
import static ai.codexia.Wire.obj;

/** Exercise the production reader and journal against throwaway files, including a killed child JVM. */
public final class WorkSafetyChecks {
    static final String USER="a".repeat(64);
    static final byte[] KEY=new byte[32];
    static void check(boolean b,String msg){if(!b)throw new AssertionError(msg);}
    interface Attempt{void run()throws Exception;}
    static void reject(Attempt run)throws Exception{try{run.run();}catch(IOException|org.json.JSONException ok){return;}throw new AssertionError("unexpected acceptance");}
    static byte[] frame(WorkCandidate.Base base,String[] names,String[] bodies,int verdict)throws IOException{
        var wire=new ByteArrayOutputStream();var out=new DataOutputStream(wire);out.writeBytes("WCP1");
        var meta=new ByteArrayOutputStream();var h=new DataOutputStream(meta);
        h.writeByte(verdict);h.writeShort(verdict==1?1:0);h.writeInt(0);h.writeInt(names.length);out.write(meta.toByteArray());
        for(int i=0;i<names.length;i++){
            byte[] path=utf(names[i]),content=utf(bodies[i]),sha=hash().digest(content);
            var entry=new ByteArrayOutputStream();var e=new DataOutputStream(entry);e.writeShort(path.length);e.write(path);e.writeInt(content.length);e.write(sha);
            h.write(entry.toByteArray());out.write(entry.toByteArray());
            var old=base.originals.get(names[i]);if(old==null||!old.matches(content.length,sha))out.write(content);
        }
        out.writeBytes("DONE");MessageDigest digest=hash();digest.update(KEY);out.write(digest.digest(meta.toByteArray()));return wire.toByteArray();
    }
    static WorkCandidate read(WorkCandidate.Base base,byte[] bytes)throws IOException{
        return WorkCandidate.read(new DataInputStream(new ByteArrayInputStream(bytes)),base,KEY,"account:session:run:thread:turn");
    }
    static WorkCandidate proposal(Path project)throws IOException{
        var base=new WorkCandidate.Base(project);base.include("a.py",utf("old"));base.include("test_a.py",utf("assert True"));
        return read(base,frame(base,new String[]{"a.py","nested/新增.py","test_a.py"},new String[]{"new","中文\r\n末尾","assert True"},1));
    }
    static void killWriter(Path root)throws Exception{
        var c=proposal(root.resolve("project"));var j=new SaveJournal(root.resolve("journal"),root);
        c.claim();j.begin(USER,c);j.mark(USER,c,1);c.changes.get(0).save();Runtime.getRuntime().halt(57);
    }
    public static void main(String[] args)throws Exception{
        if(args.length==2){killWriter(Path.of(args[1]));return;}
        Path root=Files.createTempDirectory(Path.of(args[0]),"safety").toRealPath();Path p=Files.createDirectory(root.resolve("project"));
        Path a=Files.writeString(p.resolve("a.py"),"old"),t=Files.writeString(p.resolve("test_a.py"),"assert True");
        WorkCandidate c=proposal(p);check(c.verified()&&c.changes.size()==2,"valid batch");
        var base=c.base;var j=new SaveJournal(root.resolve("journal"),root);
        for(String bad:List.of("../file.py","a.py","foo/../bar.py",".env","/etc/file.py","secrets.yaml","bin/x.py","data.bin","file\n.py","folder//file.py")){
            reject(()->read(base,frame(base,new String[]{"a.py",bad,"test_a.py"},new String[]{"new","evil","assert True"},0)));
        }
        reject(()->read(base,frame(base,new String[]{"a.py","test_a.py"},new String[]{"new","print('ok')"},1)));
        byte[] b=frame(base,new String[]{"a.py","test_a.py"},new String[]{"new","assert True"},1);
        for(int cut:List.of(0,4,13,b.length-1))reject(()->read(base,Arrays.copyOf(b,cut)));
        b[b.length-1]^=1;reject(()->read(base,b));b[b.length-1]^=1;b[58]^=1;reject(()->read(base,b));
        reject(()->read(base,frame(base,new String[]{"a.py"},new String[]{"new"},0)));
        Files.writeString(t,"edited outside");reject(()->j.commit(USER,c,()->true));check(Files.readString(a).equals("old"),"independent edit");Files.writeString(t,"assert True");
        reject(()->j.commit(USER,c,()->true));
        int[] step={0};reject(()->j.commit(USER,proposal(p),()->++step[0]<3));check(Files.readString(a).equals("old")&&j.inspect(USER)==null,"rollback after cancellation");
        Process other=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",System.getProperty("java.class.path"),WorkSafetyChecks.class.getName(),"kill",root.toString()).inheritIO().start();
        check(other.waitFor()==57,"abrupt stop");check(j.inspect("b".repeat(64))==null,"cross account");
        var rec=j.inspect(USER);check(rec.rollback().size()==1&&rec.untouched()==1&&!rec.committed(),"partial write");
        check(Files.readString(a).equals("new"),"no automatic rollback");Files.writeString(a,"external");
        check(j.inspect(USER).conflicts()==1&&j.inspect(USER).rollback().isEmpty(),"edited after crash");
        reject(()->WorkspaceFiles.saveAll(rec.rollback()));check(Files.readString(a).equals("external"),"conflict overwritten");
        Files.writeString(a,"new");WorkspaceFiles.saveAll(rec.rollback());j.dismiss(USER,rec.binding());check(j.inspect(USER)==null&&Files.readString(a).equals("old"),"explicit recovery");
        var valid=proposal(p);j.commit(USER,valid,()->true);check(Files.readString(p.resolve("nested/新增.py")).equals("中文\r\n末尾"),"utf8");
        WorkspaceFiles.saveAll(WorkspaceFiles.reversed(valid.changes));check(!Files.exists(p.resolve("nested")),"undo directory");
        System.out.println("PASS workcopy: invalid paths, bad digests, truncated frames, stale tests, external edit, single-use review, partial crash, account-scoped recovery and grouped undo");
        JSONObject fake=obj("thread",obj("id","t","ephemeral",false,"environments",Wire.workEnvironment()),"approvalPolicy","on-request","approvalsReviewer","user","sandbox",Wire.workPolicy(),"modelProvider","openai","cwd","/control");
        check(Wire.checkedWorkThread(fake,"/control","").equals("t"),"scoped workspace");reject(()->Wire.checkedThread(fake,"/control",false));
        for(String flag:List.of("excludeSlashTmp","excludeTmpdirEnvVar","networkAccess")){
            JSONObject bad=new JSONObject(fake.toString());bad.getJSONObject("sandbox").put(flag,flag.equals("networkAccess"));reject(()->Wire.checkedWorkThread(bad,"/control",""));
        }
        JSONObject otherEnv=new JSONObject(fake.toString());otherEnv.getJSONObject("thread").getJSONArray("environments").put(obj("environmentId","local"));reject(()->Wire.checkedWorkThread(otherEnv,"/control",""));
        String cmd="/bin/bash -lc 'pwd && id && python3 --version && git --version && rg -n TODO .'";
        String output="/bin/bash: warning: setlocale: LC_ALL: cannot change locale (C.UTF-8)\n/workspace\nuid=1000(user) gid=1000(user) groups=1000(user)\nPython 3.12.3\ngit version 2.43.0\n";
        check(ShellOutcome.noMatch(cmd,output,1)&&ShellOutcome.noMatch("rg -n TODO .","",1),"rg absent");
        check(!ShellOutcome.noMatch(cmd,"",1)&&!ShellOutcome.noMatch(cmd,output+"permission denied",1),"chain failure");
        for(String bad:List.of("false && rg -n TODO .","pytest","rg TODO . | grep a","echo test; rg x .","python3 test_calc.py"))check(!ShellOutcome.noMatch(bad,"",1),"false no-match");
        check(!ShellOutcome.noMatch("rg x missing","error",2)&&!ShellOutcome.noMatch("rg x .","",0),"exit status");
        System.out.println("PASS exact remote-only workspace policy, readonly gate, rg no-match vs process/test error");
    }
}
