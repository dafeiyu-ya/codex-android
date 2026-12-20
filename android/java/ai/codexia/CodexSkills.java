package ai.codexia;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** Paths come only from validated package roots and the official, current skills/list response. */
final class CodexSkills {
    static final int MAX_ROOTS=128;
    final JSONArray roots=new JSONArray();
    final Map<String,String> docs=new LinkedHashMap<>();
    final JSONObject selected;
    final String names,legacy;
    JSONObject input;
    int missing;
    final Set<String> found=new LinkedHashSet<>();
    CodexSkills(File home,JSONObject plan)throws Exception{
        selected=plan.optJSONObject("selected");names=plan.optString("names","");legacy=plan.optString("legacy","");
        JSONArray directories=plan.optJSONArray("roots");
        if(directories==null||directories.length()>MAX_ROOTS||names.length()>24000||legacy.length()>60000)throw new IOException();
        if(directories.length()==0)return;
        Path base=home.getCanonicalFile().toPath().resolve(".pocket/skills");
        for(int i=0;i<directories.length();i++){
            JSONObject entry=directories.getJSONObject(i);String dir=entry.getString("dir");
            if(dir.isEmpty()||dir.length()>200||dir.contains("/")||dir.contains("\\")||dir.equals(".")||dir.equals(".."))throw new IOException();
            Path root=base.resolve(dir),doc=root.resolve("SKILL.md");
            if(!root.toRealPath().equals(root)||!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))throw new IOException();
            byte[] bytes=WorkspaceFiles.bytes(doc,1<<20);
            StringBuilder hash=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))hash.append(Integer.toHexString((b&255)+256).substring(1));
            if(!entry.getString("stamp").equals(hash.toString()))throw new IOException();
            docs.put(doc.toString(),dir);roots.put(root.toString());
        }
    }
    static JSONArray entries(JSONObject reply)throws Exception{
        return reply.getJSONArray("data").getJSONObject(0).getJSONArray("skills");
    }
    static boolean system(JSONObject skill){return "system".equals(skill.optString("scope"))&&skill.isNull("pluginId");}
    static JSONObject findSystem(JSONObject reply,String name)throws Exception{
        JSONArray rows=entries(reply);JSONObject found=null;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(system(row)&&name.equals(row.optString("name"))){if(found!=null)return null;found=row;}
        }
        return found;
    }
    void match(JSONObject reply)throws Exception{
        JSONArray rows=entries(reply);found.clear();input=null;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);if(!row.optBoolean("enabled"))continue;
            String name=row.optString("name"),path=row.optString("path");
            if(!path.startsWith("/")||name.isBlank())continue;
            String local=docs.get(path);
            if(local!=null)found.add(local);
            if(selected==null)continue;
            boolean hit=selected.has("system")?system(row)&&name.equals(selected.optString("system")):
                local!=null&&local.equals(selected.optString("dir"));
            if(hit){if(input!=null)throw new IOException("ambiguous");input=obj("type","skill","name",name,"path",path);}
        }
        missing=docs.size()-found.size();
        if(selected!=null&&input==null)throw new IOException("not loaded");
    }
    void addInput(JSONObject p)throws Exception{
        JSONArray inputs=p.getJSONArray("input");
        if(input!=null){
            String task=selected.optString("request","");
            inputs.getJSONObject(0).put("text",task.isBlank()?"$"+input.getString("name"):task);
            inputs.put(input);
        }else if(!legacy.isEmpty())inputs.getJSONObject(0).put("text",legacy);
    }
    static JSONObject catalog(JSONObject cfg,JSONObject flags,JSONObject list)throws Exception{
        JSONObject config=cfg.getJSONObject("config"),skills=config.optJSONObject("skills");
        JSONObject bundled=skills==null?null:skills.optJSONObject("bundled");
        JSONObject out=obj("ok",true,"bundled",bundled==null||bundled.optBoolean("enabled",true));
        JSONArray features=flags.getJSONArray("data");
        for(int i=0;i<features.length();i++){
            JSONObject f=features.getJSONObject(i);String key=f.optString("name");
            if(key.equals("apps")||key.equals("image_generation"))out.put(key,f.getBoolean("enabled"));
        }
        JSONArray builtins=new JSONArray(),rows=entries(list);
        for(int i=0;i<rows.length()&&builtins.length()<128;i++){
            JSONObject row=rows.getJSONObject(i);String name=row.optString("name");
            if(system(row)&&name.matches("[a-zA-Z0-9_.-]{1,120}"))builtins.put(obj("name",name,"enabled",row.optBoolean("enabled"),"description",Wire.clip(row.optString("description"),180)));
        }
        return out.put("system",builtins);
    }
}
