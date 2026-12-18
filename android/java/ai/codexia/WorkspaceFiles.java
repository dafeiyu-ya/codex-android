package ai.codexia;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** Client-side document decisions. The model cannot call save(), choose the root, or invoke a shell. */
final class WorkspaceFiles {
    static final String LIST="pocket_list", READ="pocket_read", EDIT="pocket_propose_edit", CREATE="pocket_propose_create";
    static final int MAX=65536;
    static final LinkOption NO=LinkOption.NOFOLLOW_LINKS;
    static boolean supports(String name){return LIST.equals(name)||READ.equals(name)||EDIT.equals(name)||CREATE.equals(name);}
    static JSONObject spec(String name,String description,String... fields) {
        JSONObject properties=obj();JSONArray required=new JSONArray();
        try {for(String f:fields){properties.put(f,obj("type","string"));required.put(f);}}
        catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
        return obj("type","function","name",name,"description",description,"deferLoading",false,
            "inputSchema",obj("type","object","properties",properties,"additionalProperties",false,"required",required));
    }
    static void register(JSONArray tools){
        tools.put(spec(LIST,"Ask to list one directory in the active phone project. Use . for its root. Relative paths only.","path"));
        tools.put(spec(READ,"Request user consent to read a UTF-8 text file in the current Android project (relative path, 64 KiB).","path"));
        tools.put(spec(EDIT,"Propose one exact, unique replacement in a file already read in this turn. No write takes place. User reviews after your reply; group edits per file.","path","oldText","newText"));
        tools.put(spec(CREATE,"Propose a new text file in an existing project folder. Nothing is saved until user review after the turn.","path","content"));
    }
    static JSONObject reply(Object id,boolean ok,String message){
        return obj("id",id,"result",obj("success",ok,"contentItems",new JSONArray().put(obj("type","inputText","text",message))));
    }
    static boolean denied(String name){
        for(int i=0;i<name.length();i++)if(Character.isISOControl(name.charAt(i)))return true;
        String n=name.toLowerCase(Locale.ROOT);
        return n.isEmpty()||n.startsWith(".")||n.equals("node_modules")||n.equals("__pycache__")||n.matches(".*[\\p{Cntrl}\\\\\u202a-\u202e\u2066-\u2069].*")
            ||n.matches(".*\\.(pem|key|jks|keystore|pfx|p12|kdbx|der|p8)$")||n.matches("(id_rsa|id_ed25519|id_ecdsa|credentials|auth|secrets|oauth|token|tokens|private_key|local\\.properties)(\\..*)?");
    }
    static Path resolve(Path root,String rel,boolean listing) throws IOException {
        if(!root.isAbsolute()||!root.toRealPath().equals(root)||!Files.isDirectory(root,NO))throw new IOException("项目路径已改变");
        if(listing&&rel.equals("."))return root;
        if(rel.length()>600||rel.startsWith("/")||rel.indexOf('\\')>=0||rel.indexOf(0)>=0)throw new IOException("只允许项目相对路径");
        Path f=root;
        for(String part:rel.split("/",-1)){
            if(denied(part))throw new IOException("隐藏文件、敏感文件或不安全路径不可用");
            f=f.resolve(part);
            if(Files.isSymbolicLink(f))throw new IOException("不跟随符号链接");
        }
        if(!f.startsWith(root)||f.equals(root)||!f.getParent().toRealPath().equals(f.getParent()))throw new IOException("目录无效");
        return f;
    }
    static byte[] bytes(Path f) throws IOException {
        BasicFileAttributes st=Files.readAttributes(f,BasicFileAttributes.class,NO);
        if(!st.isRegularFile()||st.size()>MAX||!f.toRealPath().equals(f))throw new IOException("需要 64 KiB 内的普通文本文件");
        try{if(((Number)Files.getAttribute(f,"unix:nlink",NO)).intValue()!=1)throw new IOException("不允许硬链接");}
        catch(UnsupportedOperationException | IllegalArgumentException unsupported){throw new IOException("无法验证链接数");}
        try(InputStream in=Files.newInputStream(f,StandardOpenOption.READ,NO); ByteArrayOutputStream result=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int n;
            while((n=in.read(buf))!=-1){if(result.size()+n>MAX)throw new IOException("文件太大");result.write(buf,0,n);}
            return result.toByteArray();
        }
    }
    static String text(byte[] data) throws IOException {
        String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        if(s.indexOf(0)>=0)throw new IOException("不支持二进制");return s;
    }
    static String share(Path root,String rel,boolean list) throws IOException {
        Path file=resolve(root,rel,list);
        if(!list)return text(bytes(file));
        List<String> names=new ArrayList<>();
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(file)){
            for(Path p:entries){String n=p.getFileName().toString();if(denied(n)||Files.isSymbolicLink(p))continue;
                if(names.size()==150){names.add("[truncated]");break;}
                if(Files.isRegularFile(p,NO)||Files.isDirectory(p,NO))names.add(n+(Files.isDirectory(p,NO)?"/":""));}
        }
        Collections.sort(names);return new JSONArray(names).toString();
    }
    static final class Change {
        final Path root;final String rel,before,after,minus,plus;
        Change(Path root,String rel,String before,String after,String minus,String plus) {
            this.root=root;this.rel=rel;this.before=before;this.after=after;this.minus=minus;this.plus=plus;
        }
        Change reverse(){return new Change(root,rel,after,before,plus,minus);}
        String preview(){return rel+"\n\n"+(minus.isEmpty()?"":"− "+minus.replace("\n","\n− ")+"\n")+(plus.isEmpty()?"":"+ "+plus.replace("\n","\n+ "));}
        synchronized void save() throws IOException {
            Path f=resolve(root,rel,false);
            if(before==null){
                if(Files.exists(f,NO))throw new IOException("目标已存在");
            } else if(!Arrays.equals(bytes(f),before.getBytes(StandardCharsets.UTF_8))) throw new IOException("文件已变化");
            if(after==null){Files.delete(f);return;}
            Path temp=Files.createTempFile(f.getParent(),".pocket-edit-",".tmp");
            try{
                Files.write(temp,after.getBytes(StandardCharsets.UTF_8),StandardOpenOption.WRITE,NO);
                if(before!=null){
                    Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(f,NO));
                    if(!text(bytes(resolve(root,rel,false))).equals(before))throw new IOException("写入冲突");
                    Files.move(temp,f,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                }else Files.move(temp,f);
            }finally{Files.deleteIfExists(temp);}
        }
    }
    static Change propose(Path root,String rel,JSONObject args,String previous,boolean create) throws IOException {
        Path file=resolve(root,rel,false);String minus,plus,after;
        if(create){
            if(Files.exists(file,NO)||args.length()!=2||!(args.opt("content") instanceof String))throw new IOException("新文件不可用");
            minus="";plus=after=args.optString("content");previous=null;
        }else{
            if(previous==null||!previous.equals(text(bytes(file))))throw new IOException("请先读取文件，或文件已变化");
            if(args.length()!=3||!(args.opt("oldText") instanceof String)||!(args.opt("newText") instanceof String))throw new IOException("替换格式无效");
            minus=args.optString("oldText");plus=args.optString("newText");
            if(minus.isEmpty()||!previous.contains(minus)||previous.indexOf(minus)!=previous.lastIndexOf(minus)||minus.equals(plus))throw new IOException("需要唯一的原文");
            after=previous.replace(minus,plus);
        }
        if(after.getBytes(StandardCharsets.UTF_8).length>MAX||after.indexOf(0)>=0||!StandardCharsets.UTF_8.newEncoder().canEncode(after))throw new IOException("仅允许 64 KiB 内的 UTF-8 文本");
        return new Change(root,rel,previous,after,minus,plus);
    }
}
