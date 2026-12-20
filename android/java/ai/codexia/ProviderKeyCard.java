package ai.codexia;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.ThemeDialogHelper;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Native settings and composer share the same explicit switch. No credential travels over HTTP to Node. */
public final class ProviderKeyCard {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Context ctx;
    private final NativeTheme theme;
    private final ProviderVault vault;
    private final Runnable refresh;
    private final LinkedHashMap<String,JSONObject> profiles=new LinkedHashMap<>();
    private int revision;
    private String active;
    private boolean saving;
    private static final String CHAT=ProviderConfig.CHAT;
    private ProviderKeyCard(Context c,NativeTheme t,Runnable refresh){
        ctx=c;theme=t;this.refresh=refresh;vault=new ProviderVault(c.getApplicationContext());
    }
    public static void show(Context context,NativeTheme t,Runnable changed){new ProviderKeyCard(context,t,changed).load("");}
    public static void choose(Context context,NativeTheme t,String id){new ProviderKeyCard(context,t,()->{}).load(id);}
    private boolean alive(){
        Context c=ctx;
        while(c instanceof android.content.ContextWrapper w){if(c instanceof MainActivity a)return WorkspaceGateway.visibleActivity()==a;c=w.getBaseContext();}
        return false;
    }
    private void toast(String s){Toast.makeText(ctx,s,Toast.LENGTH_LONG).show();}
    private AlertDialog.Builder box(String title){return ThemeDialogHelper.alertBuilder(ctx,theme).setTitle(NativeTheme.t(title));}
    private void confirm(String title,String body,String button,Runnable run){
        box(title).setMessage(body).setNegativeButton("取消",null).setPositiveButton(button,(d,w)->run.run()).show();
    }
    private void load(String requested){
        IO.execute(()->{
            try{
                JSONObject db=vault.read(),all=db.getJSONObject("profiles");
                active=db.getString("active");revision=db.getInt("revision");
                for(Iterator<String> it=all.keys();it.hasNext();){
                    String id=it.next();JSONObject row=all.getJSONObject(id);ProviderConfig p=new ProviderConfig(row);
                    row.remove("key");row.remove("headers");row.put("hasKey",!p.key.isEmpty()).put("canUse",p.usable())
                        .put("headerNames",String.join(", ",p.headers.keySet()));profiles.put(id,row);
                }
                main.post(()->{if(!alive())return;if(requested.isEmpty())list();else if(requested.equals(CHAT)||profiles.containsKey(requested))activate(requested);else toast("提供商已变化，请刷新");});
            }catch(Exception e){main.post(()->{if(alive())toast("无法打开加密配置，未切换提供商");});}
        });
    }
    private String title(String id){return CHAT.equals(id)?"OpenAI · ChatGPT":profiles.get(id).optString("label");}
    private void list(){
        List<String> ids=new ArrayList<>(),rows=new ArrayList<>();ids.add(CHAT);ids.addAll(profiles.keySet());
        for(String id:ids)rows.add((active.equals(id)?"✓  ":"")+title(id)+(!id.equals(CHAT)&&!profiles.get(id).optBoolean("canUse")?" · 未配置认证":""));
        rows.add("＋ OpenAI API Key");rows.add("＋ 自定义提供商");
        box("模型提供商").setItems(rows.toArray(new String[0]),(d,i)->{
            if(i>=ids.size()){new Editor(null,i==ids.size()).open();return;}
            String id=ids.get(i);
            if(id.equals(CHAT)){if(active.equals(id))NativeHostBridge.openCodex(ctx);else activate(id);return;}
            JSONObject p=profiles.get(id);boolean on=active.equals(id);
            String[] options=on?new String[]{"编辑与测试","重新连接","查看验证状态"}:new String[]{"编辑与测试","切换到此接口","清除认证信息","删除提供商"};
            box(title(id)).setItems(options,(dia,idx)->{
                if(idx==0)new Editor(p,false).open();
                else if(idx==1)activate(id);
                else if(on)box("验证状态").setMessage(WorkspaceGateway.providerEvidence(id)+"\n只统计本次连接实际完成的任务与工具，不发起新请求。").setPositiveButton("关闭",null).show();
                else confirm(options[idx],idx==2?"移除 API Key 和请求头。保留模型、地址及历史文件。":"移除本机配置和密钥。历史文件不会被删除，重新添加的接口不能恢复原关联。",idx==2?"清除":"删除",()->commit(id,null,idx==2?"clear":"remove",false,null));
            }).setNegativeButton("返回",(dia,which)->list()).show();
        }).setNegativeButton("关闭",null).show();
    }
    private String warning(String label,String url){
        return label+(url.isEmpty()?"":"\n"+url)+"\n\n将重新连接官方 Codex，切换整个工作台的会话列表，不转发旧聊天、排队任务或原接口的登录凭据。请先保留未发送的草稿。"+
            (url.isEmpty()?"":"\n新任务中的对话、代码、附件及工具结果可能发送至此服务并产生费用。完全访问的工具能读写本应用数据，请仅连接可信服务。");
    }
    private void activate(String id){
        JSONObject p=profiles.get(id);
        if(p!=null&&!p.optBoolean("canUse")){toast("请先填写认证信息");return;}
        confirm("切换整个工作台？",warning(title(id)+(p==null?"":" · "+p.optString("model")),p==null?"":p.optString("url")),"确认连接",()->commit(id,null,"activate",true,null));
    }
    private JSONObject current()throws Exception{
        JSONObject db=vault.read();if(db.getInt("revision")!=revision)throw new ProviderConfig.Invalid("提供商已变更，请重新打开");return db;
    }
    // Blank secrets mean retain only for this exact, immutable endpoint and profile.
    private JSONObject merge(JSONObject db,JSONObject draft)throws Exception{
        JSONObject old=db.getJSONObject("profiles").optJSONObject(draft.getString("id"));
        JSONObject data=new JSONObject(draft.toString());
        data.put("url",ProviderConfig.endpoint(data.optString("url")));
        if(old!=null){
            if(!old.getString("url").equals(data.getString("url")))throw new ProviderConfig.Invalid("更换地址请另建提供商，原凭据不能带入新地址");
            for(String k:new String[]{"key","headers"})if(data.optString(k).trim().isEmpty())data.put(k,old.optString(k,""));
        }
        return data;
    }
    private void commit(String id,JSONObject draft,String operation,boolean restart,AlertDialog editor){
        if(saving)return;saving=true;
        if(editor!=null){editor.setCancelable(false);editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);}
        WorkspaceGateway.changeProviders(()->{
            JSONObject db=current(),all=db.getJSONObject("profiles");
            if(draft!=null){
                JSONObject merged=merge(db,draft);ProviderConfig config=new ProviderConfig(merged);
                if(!all.has(id)&&all.length()>=24)throw new ProviderConfig.Invalid("最多配置 24 个接口");
                for(Iterator<String> it=all.keys();it.hasNext();){String k=it.next();if(!k.equals(id)&&all.getJSONObject(k).getString("label").equalsIgnoreCase(config.label))throw new ProviderConfig.Invalid("提供商名称已存在");}
                all.put(id,merged);
            }
            if(operation.equals("activate"))db.put("active",id);
            if(operation.equals("clear"))all.getJSONObject(id).put("key","").put("headers","").put("anonymous",false);
            if(operation.equals("remove"))all.remove(id);
            vault.commit(db);
        },restart,error->{
            saving=false;if(editor!=null){editor.setCancelable(true);editor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);}
            if(!error.isEmpty()){toast(error);return;}
            if(editor!=null)editor.dismiss();toast(restart?"配置已保存，正在重新连接 Codex":"已保存");refresh.run();
        });
    }
    private final class Editor {
        final JSONObject previous;
        final LinkedHashMap<String,EditText> fields=new LinkedHashMap<>();
        final LinkedHashMap<String,CheckBox> flags=new LinkedHashMap<>();
        final String id;
        final boolean preset;
        final LinearLayout form=new LinearLayout(ctx);
        AlertDialog dialog;
        int seq;
        Editor(JSONObject old,boolean preset){this.preset=preset;previous=old==null?Wire.obj("label",preset?"OpenAI API":"","url",preset?ProviderConfig.OPENAI:""):old;id=previous.optString("id",ProviderConfig.id());}
        TextView note(LinearLayout parent,String label){TextView t=new TextView(ctx);t.setTextSize(13);t.setText(NativeTheme.t(label));t.setTextColor(theme.fgMuted);t.setPadding(0,theme.dp(9),0,theme.dp(3));parent.addView(t);return t;}
        EditText field(LinearLayout parent,String id,String name,String hint,boolean multiline,boolean sensitive){
            note(parent,name);EditText f=new EditText(ctx);f.setHint(NativeTheme.t(hint));f.setTextColor(theme.fg);f.setTextSize(14);f.setSaveEnabled(false);
            f.setSingleLine(!multiline);f.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|(sensitive?InputType.TYPE_TEXT_VARIATION_PASSWORD:0)|(multiline?InputType.TYPE_TEXT_FLAG_MULTI_LINE:0));
            if(!sensitive)f.setText(previous.optString(id,""));else{f.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);f.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);}
            fields.put(id,f);parent.addView(f);return f;
        }
        void flag(LinearLayout parent,String id,String label){CheckBox c=new CheckBox(ctx);c.setText(NativeTheme.t(label));c.setTextColor(theme.fg);c.setChecked(previous.optBoolean(id));flags.put(id,c);parent.addView(c);}
        Button button(LinearLayout parent,String label,Runnable task){Button b=new Button(ctx);b.setAllCaps(false);b.setText(NativeTheme.t(label));b.setOnClickListener(v->{if(!saving)task.run();});parent.addView(b);return b;}
        void open(){
            ScrollView scroll=new ScrollView(ctx);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(theme.dp(20),0,theme.dp(20),theme.dp(12));scroll.addView(form);
            note(form,"官方 Codex · Responses API（不转换 Chat Completions）");
            field(form,"label","名称","提供商名称",false,false);
            EditText base=field(form,"url","API 基础地址","https://api.example.com/v1",false,false);
            if(preset||previous.has("id")){base.setEnabled(false);note(form,"地址已绑定。更换地址请另建提供商。");}
            field(form,"key","API Key",previous.optBoolean("hasKey")?"已加密保存，留空不更改":"不带 Bearer 前缀",false,true);
            field(form,"model","默认模型 ID","按服务商提供的名称填写",false,false);
            field(form,"extra","额外模型（可选，每行一个）","可手动填写或从清单选择",true,false);
            LinearLayout bar=new LinearLayout(ctx);form.addView(bar);
            button(bar,"拉取模型",()->discover(true));button(bar,"测试连接",()->discover(false));
            note(form,"仅查询 /models，不触发模型对话。推理与工具状态来自实际任务。");
            LinearLayout advanced=new LinearLayout(ctx);advanced.setOrientation(LinearLayout.VERTICAL);advanced.setVisibility(View.GONE);
            button(form,"高级设置",()->advanced.setVisibility(advanced.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));form.addView(advanced);
            field(advanced,"window","上下文窗口（tokens，当前接口全部模型）","留空由 Codex 决定",false,false);
            field(advanced,"efforts","可选思考档位（按实际支持填写）","例：low medium high",false,false);
            String names=previous.optString("headerNames","");
            field(advanced,"headers","附加请求头（每行 名称: 值）",names.isEmpty()?"不填写 Authorization":"已保存 "+names+"，填写后整体替换",true,true);
            field(advanced,"query","非敏感查询参数（每行 名称=值）","禁止密钥或隐私信息，将进入启动参数",true,false);
            field(advanced,"request_max_retries","请求重试次数","0–10，留空跟随官方",false,false);
            field(advanced,"stream_max_retries","流式重试次数","0–10，留空跟随官方",false,false);
            field(advanced,"stream_idle_timeout_ms","流式空闲超时（毫秒）","1000–3600000，留空跟随官方",false,false);
            flag(advanced,"ws","声明支持 Responses WebSocket");flag(advanced,"anonymous","仅本机 HTTP 服务：不使用 API Key");flag(advanced,"hidden","非当前接口时从模型选单隐藏");
            note(form,"更换密钥、请求头或查询参数将切换到独立的会话与权限记录，恢复原配置可重新访问。仅连接可信服务。");
            button(form,active.equals(id)?"保存并重连":"保存并启用",()->save(true));
            if(!active.equals(id))button(form,"仅保存",()->save(false));
            dialog=box(previous.has("id")?"编辑提供商":"添加提供商").setView(scroll).setNegativeButton("取消",null).create();
            dialog.setOnDismissListener(d->{seq++;fields.get("key").setText("");fields.get("headers").setText("");});dialog.show();
        }
        JSONObject snapshot(){
            JSONObject draft=Wire.obj("id",id);
            try{for(var e:fields.entrySet())draft.put(e.getKey(),e.getValue().getText().toString().trim());for(var e:flags.entrySet())draft.put(e.getKey(),e.getValue().isChecked());}
            catch(Exception e){throw new IllegalStateException();}return draft;
        }
        void save(boolean enable){
            JSONObject draft=snapshot();seq++;
            try{ProviderConfig.endpoint(draft.optString("url"));}catch(ProviderConfig.Invalid e){toast(e.getMessage());return;}
            if(enable)confirm("启用此接口？",warning(draft.optString("label"),draft.optString("url")),"保存并启用",()->commit(id,draft,"activate",true,dialog));
            else commit(id,draft,"save",false,dialog);
        }
        void discover(boolean pick){
            JSONObject draft=snapshot();final String target;
            try{target=ProviderConfig.endpoint(draft.optString("url"));}catch(Exception e){toast(e.getMessage());return;}
            confirm("查询模型清单？",target+"/models\n将发送该接口的认证信息及附加请求头。不跟随重定向，不发送对话。","查询",()->{
                int cur=++seq;toast("正在查询模型清单…");
                IO.execute(()->{
                    try{
                        JSONObject merged=merge(current(),draft);if(merged.optString("model").isEmpty())merged.put("model","catalog");
                        if(merged.optString("label").isEmpty())merged.put("label","API");
                        ProviderDiscovery.Result r=ProviderDiscovery.read(new ProviderConfig(merged));
                        main.post(()->{
                            if(!alive()||!dialog.isShowing()||cur!=seq)return;
                            if(!draft.toString().equals(snapshot().toString())){toast("配置已变化，请重新查询");return;}
                            if(pick&&r.models().length>0)pick(r.models());
                            else box("连接测试").setMessage(r.message()+"\n\n"+(id.equals(active)?"已启用配置："+WorkspaceGateway.providerEvidence(id):"推理：未验证\n工具调用：未验证")).setPositiveButton("关闭",null).show();
                        });
                    }catch(Exception e){main.post(()->{if(alive()&&cur==seq)toast(e instanceof ProviderConfig.Invalid?e.getMessage():"未能读取此接口的认证信息");});}
                });
            });
        }
        void pick(String[] ids){
            LinkedHashSet<String> selected=new LinkedHashSet<>();
            box("首个勾选作为默认，其余加入额外模型").setMultiChoiceItems(ids,null,(d,i,on)->{if(on)selected.add(ids[i]);else selected.remove(ids[i]);})
                .setNegativeButton("取消",null).setPositiveButton("添加",(d,w)->{
                    if(selected.isEmpty())return;
                    String primary=selected.iterator().next();selected.remove(primary);fields.get("model").setText(primary);
                    String old=fields.get("extra").getText().toString().trim();fields.get("extra").setText((old+"\n"+String.join("\n",selected)).trim());
                }).show();
        }
    }
}
