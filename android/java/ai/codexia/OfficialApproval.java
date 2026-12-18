package ai.codexia;

import org.json.JSONArray;
import org.json.JSONObject;
import static ai.codexia.Wire.obj;

/** Converts official v2 requests to a bounded, user-visible decision. No tool is run here. */
final class OfficialApproval {
    static final String COMMAND="item/commandExecution/requestApproval", FILE="item/fileChange/requestApproval", PERMS="item/permissions/requestApproval";
    static boolean handles(String method){return COMMAND.equals(method)||FILE.equals(method)||PERMS.equals(method);}
    record Prompt(String title,String detail,JSONObject yes,JSONObject no){}
    private static String value(JSONObject p,String key){return p.isNull(key)?"":p.optString(key,"");}
    private static boolean safe(String text){
        if(text.isBlank()||text.length()>16000)return false;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if((Character.isISOControl(c)&&c!='\n'&&c!='\t')||Character.getType(c)==Character.FORMAT)return false;
        }
        return true;
    }
    private static boolean offers(JSONObject p,String choice){
        if(p.isNull("availableDecisions"))return true;
        JSONArray a=p.optJSONArray("availableDecisions");
        if(a!=null)for(int n=0;n<a.length();n++)if(choice.equals(a.opt(n)))return true;
        return false;
    }
    // No wildcard/special paths, policy amendments, session grants or incomplete previews.
    private static String profile(JSONObject raw)throws Exception{
        StringBuilder b=new StringBuilder();
        for(java.util.Iterator<String> it=raw.keys();it.hasNext();){
            String key=it.next();if(raw.isNull(key))continue;
            JSONObject part=raw.getJSONObject(key);
            if("network".equals(key)){
                if(part.length()!=1||!Boolean.TRUE.equals(part.opt("enabled")))return null;
                b.append("\n允许网络访问（不限单个域名）");continue;
            }
            if(!"fileSystem".equals(key))return null;
            for(java.util.Iterator<String> keys=part.keys();keys.hasNext();){
                String op=keys.next();if(part.isNull(op))continue;
                if(!op.equals("read")&&!op.equals("write")&&!op.equals("entries"))return null;
                JSONArray paths=part.getJSONArray(op);if(paths.length()>32)return null;
                for(int n=0;n<paths.length();n++){
                    String access=op,path;
                    if(op.equals("entries")){
                        JSONObject entry=paths.getJSONObject(n),target=entry.getJSONObject("path");
                        if(entry.length()!=2||target.length()!=2||!"path".equals(target.getString("type")))return null;
                        access=entry.getString("access");path=target.getString("path");
                    }else path=paths.getString(n);
                    if(!access.equals("read")&&!access.equals("write")||!path.startsWith("/")||path.contains("\n")||path.contains("\t")||!safe(path))return null;
                    b.append(access.equals("read")?"\n读取：":"\n读写：").append(path);
                }
            }
        }
        return b.length()==0?null:b.toString();
    }
    static Prompt parse(String method,Object id,JSONObject p,JSONObject fileItem){
        try{
            String env=value(p,"environmentId"),item=value(p,"itemId"),reason=value(p,"reason"),dir=value(p,"cwd");
            if(item.isEmpty()||(!env.isEmpty()&&!env.equals("local")))return null;
            String title,body;
            JSONObject no=Wire.refuse(method,id),yes=obj("id",id,"result",obj("decision","accept"));
            if(COMMAND.equals(method)){
                String kind=value(p,"kind"),cmd=value(p,"command");
                if(!offers(p,"accept")||(!kind.isEmpty()&&!kind.equals("command")&&!kind.equals("humanCommand")))return null;
                if(!offers(p,"decline")){if(!offers(p,"cancel"))return null;no=obj("id",id,"result",obj("decision","cancel"));}
                JSONObject net=p.optJSONObject("networkApprovalContext");
                if(cmd.isBlank()&&net==null)return null;
                if(!cmd.isBlank()&&dir.isBlank())return null;
                title=net==null?"允许这条命令？":"允许这次网络请求？";
                body="仅本次。命令可能突破工作区限制并访问项目外文件。";
                if(net!=null)body+="\n网络目标："+net.getString("protocol")+" · "+net.getString("host");
                if(!p.isNull("additionalPermissions")){
                    String text=profile(p.getJSONObject("additionalPermissions"));if(text==null)return null;body+=text;
                }
                if(!cmd.isEmpty())body+="\n\n完整命令：\n"+cmd;
            }else if(FILE.equals(method)){
                if(!p.isNull("grantRoot")||fileItem==null||!item.equals(fileItem.optString("id")))return null;
                JSONArray changes=fileItem.getJSONArray("changes");if(changes.length()==0||changes.length()>32)return null;
                title="允许这组文件变更？";StringBuilder out=new StringBuilder("仅本次 · "+changes.length()+" 项");
                for(int i=0;i<changes.length();i++){
                    JSONObject c=changes.getJSONObject(i),k=c.getJSONObject("kind");String path=c.getString("path");
                    if(path.isBlank()||path.contains("\n"))return null;
                    String action=switch(k.getString("type")){case "add"->"新增";case "update"->"修改";case "delete"->"删除";default->null;};
                    if(action==null)return null;
                    out.append("\n\n").append(action).append("：").append(path);
                    if(!k.isNull("movePath"))out.append(" → ").append(k.getString("movePath"));
                    out.append('\n').append(c.getString("diff"));if(out.length()>16000)return null;
                }
                body=out.toString();
            }else if(PERMS.equals(method)){
                JSONObject req=p.getJSONObject("permissions");String text=profile(req);if(text==null)return null;
                title="授予本轮额外权限？";body="仅本轮有效，可能超出当前项目。"+text;
                yes=obj("id",id,"result",obj("permissions",req,"scope","turn"));
            }else return null;
            if(!dir.isEmpty())body="执行目录："+dir+"\n"+body;
            if(!reason.isEmpty())body+="\n\n请求方说明：\n"+reason;
            return safe(body)?new Prompt(title,body,yes,no):null;
        }catch(Exception invalid){return null;}
    }
}
