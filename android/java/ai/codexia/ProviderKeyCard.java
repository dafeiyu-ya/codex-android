package ai.codexia;

import ai.codexia.ui.settings.SettingsPage;
import ai.codexia.ui.settings.SettingsHost;
import ai.codexia.ui.widgets.PageShellKit;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import ai.codexia.ui.theme.NativeTheme;

import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;


/** Native settings and composer share the same explicit switch. No credential travels over HTTP to Node. */
public final class ProviderKeyCard {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Context ctx;
    private NativeTheme theme;
    private SettingsPage detail;
    private final ProviderVault vault;
    private final Runnable refresh;
    private final LinkedHashMap<String,JSONObject> profiles=new LinkedHashMap<>();
    private int revision;
    private String active;
    private boolean saving;
    private static final String CHAT=ProviderConfig.CHAT;
    private final SettingsHost host;
    private final LinearLayout list;
    private int generation;
    private boolean attached,ready;
    public void accountReady(boolean value){if(ready==value)return;ready=value;if(attached&&active!=null)render();}
    public ProviderKeyCard(Context c,NativeTheme t,SettingsHost h,LinearLayout list,Runnable refresh){
        ctx=c;theme=t;host=h;this.list=list;this.refresh=refresh;vault=new ProviderVault(c.getApplicationContext());
    }
    public void applyTheme(NativeTheme next){theme=next;if(attached&&active!=null)render();}
    public void detach(){generation++;attached=false;}
    private void toast(String s){if(attached)host.toast(s);}
    private void confirm(String title,String body,String button,Runnable run){
        SettingsPage.confirm(host,ctx,theme,title,body,button,button.equals("删除")||button.equals("清除"),run);
    }
    public void load(String requested){
        attached=true;int gen=++generation;
        IO.execute(()->{
            try{
                JSONObject db=vault.read(),all=db.getJSONObject("profiles");
                LinkedHashMap<String,JSONObject> snapshot=new LinkedHashMap<>();
                String current=db.getString("active");int version=db.getInt("revision");
                for(Iterator<String> it=all.keys();it.hasNext();){
                    String id=it.next();JSONObject row=all.getJSONObject(id);ProviderConfig p=new ProviderConfig(row);
                    row.remove("key");row.remove("headers");row.put("hasKey",!p.key.isEmpty()).put("canUse",p.usable())
                        .put("headerNames",String.join(", ",p.headers.keySet()));snapshot.put(id,row);
                }
                main.post(()->{
                    if(!attached||gen!=generation)return;
                    profiles.clear();profiles.putAll(snapshot);active=current;revision=version;render();
                    if(!requested.isEmpty()&&!active.equals(requested)){
                        if(requested.equals(CHAT)||profiles.containsKey(requested))activate(requested);
                        else toast("提供商已变化，请刷新");
                    }
                });
            }catch(Exception e){
                boolean damaged=e instanceof ProviderVault.Damaged;
                main.post(()->{if(attached&&gen==generation)unavailable(damaged);});
            }
        });
    }
    private void unavailable(boolean damaged){
        active=null;profiles.clear();list.removeAllViews();
        SettingsPage.text(list,theme,NativeTheme.t("无法读取接口配置，未切换提供商"),14,false,theme.errColor,10,10);
        SettingsPage.link(list,theme,NativeTheme.t("重试"),"",false,()->load(""));
        if(!damaged)return;
        String label=NativeTheme.t("重置接口配置");
        SettingsPage.link(list,theme,label,"ChatGPT",false,()->SettingsPage.confirm(host,ctx,theme,label,
            NativeTheme.t("将清除所有 API 配置和密钥并切换到 ChatGPT。项目和历史文件保留，旧消息不会重发。"),label,true,()->{
                if(saving||!attached||active!=null)return;
                saving=true;
                WorkspaceGateway.changeProviders(vault::resetDamaged,true,error->{
                    saving=false;if(!attached)return;
                    if(!error.isEmpty())toast(error);
                    load("");refresh.run();
                });
            }));
    }
    private String title(String id){return CHAT.equals(id)?"ChatGPT":profiles.get(id).optString("label");}
    private void render(){
        list.removeAllViews();
        LinkedHashSet<String> ids=new LinkedHashSet<>();ids.add(active);ids.add(CHAT);ids.addAll(profiles.keySet());
        for(String id:ids){
            boolean on=active.equals(id);JSONObject row=profiles.get(id);
            String label=id.equals(CHAT)?NativeTheme.t(on?(ready?"已登录":"登录 ChatGPT"):"订阅账户"):
                row.optBoolean("canUse")?row.optString("model"):NativeTheme.t("尚未配置认证");
            SettingsPage.link(list,theme,title(id),label,on,()->{
                if(id.equals(CHAT)){if(on)CodexAccount.open(host,theme);else activate(id);}else details(id);
            });
        }
        SettingsPage.link(list,theme,NativeTheme.t("添加提供商"),"OpenAI API Key  /  Responses API",false,()->{
            SettingsPage picker=new SettingsPage(host,ctx,theme,NativeTheme.t("添加提供商"));
            picker.caption("选择连接方式");
            picker.link("OpenAI API Key",ProviderConfig.OPENAI,false,()->{picker.close();new Editor(null,true).open();});
            picker.link("自定义提供商","兼容 Responses API 的服务或本机接口",false,()->{picker.close();new Editor(null,false).open();});picker.open();
        });
    }
    private void details(String id){
        JSONObject p=profiles.get(id);boolean on=id.equals(active);
        SettingsPage page=new SettingsPage(host,ctx,theme,title(id));
        detail=page;page.setOnClose(()->{if(detail==page)detail=null;});
        page.caption(on?"当前接口  /  Responses API":"Responses API");
        page.paragraph(p.optString("url")).setTextIsSelectable(true);
        page.hint("默认模型  ·  "+p.optString("model"));
        page.link("编辑与测试","地址、凭据、型号与高级参数",false,()->new Editor(p,false).open());
        page.link(on?"重新连接":"切换到此接口",on?"重启模型连接":"不会将旧会话发送给此服务",false,()->activate(id));
        if(on){
            page.caption("验证状态");page.paragraph(WorkspaceGateway.providerEvidence(id));
            page.hint("仅记录本次连接中实际收到的回复和工具结果。清除凭据或删除配置前，请先切换到其他提供商。");
        }else{
            page.caption("凭据与配置");
            page.link("清除认证信息","保留地址和模型",false,()->confirm("清除认证信息","移除 API Key 和附加请求头，不清除历史文件。","清除",()->commit(id,null,"clear",false,page)));
            page.link("删除提供商","重新添加后无法恢复原关联",false,()->confirm("删除提供商","移除本机配置和密钥。不会删除历史文件，重新添加后无法恢复原关联。","删除",()->commit(id,null,"remove",false,page)));
        }
        page.interceptBack(()->saving);page.open();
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
    private void commit(String id,JSONObject draft,String operation,boolean restart,SettingsPage editor){
        if(saving)return;saving=true;
        final int expected=revision;
        WorkspaceGateway.changeProviders(()->{
            JSONObject db=vault.read(),all=db.getJSONObject("profiles");
            if(expected!=db.getInt("revision"))throw new ProviderConfig.Invalid("配置已变化，请重新打开");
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
            saving=false;if(!attached)return;
            if(!error.isEmpty()){toast(error);return;}
            if(editor!=null)editor.close();
            if(detail!=null)detail.close();
            load("");toast(restart?"配置已保存，正在重新连接 Codex":"已保存");refresh.run();
        });
    }
    private final class Editor {
        final JSONObject previous;
        final LinkedHashMap<String,EditText> fields=new LinkedHashMap<>();
        final LinkedHashMap<String,CheckBox> flags=new LinkedHashMap<>();
        final String id;
        final boolean preset;
        final SettingsPage page;
        int seq;
        String baseline;
        TextView testResult;
        Editor(JSONObject old,boolean preset){
            this.preset=preset;previous=old==null?Wire.obj("label",preset?"OpenAI API":"","url",preset?ProviderConfig.OPENAI:""):old;
            id=previous.optString("id",ProviderConfig.id());
            page=new SettingsPage(host,ctx,theme,NativeTheme.t(old==null?"添加提供商":"编辑提供商"));
        }
        EditText field(LinearLayout parent,String id,String name,String hint,boolean multi,boolean sensitive){
            TextView label=SettingsPage.text(parent,theme,NativeTheme.t(name),13,true,theme.fgSub,14,7);
            EditText f=new EditText(ctx);f.setId(View.generateViewId());label.setLabelFor(f.getId());
            f.setSaveEnabled(false);f.setHint(NativeTheme.t(hint));f.setTextColor(theme.fg);f.setHintTextColor(theme.fgMuted);
            f.setTextSize(theme.uiSp(14.5f));f.setSingleLine(!multi);f.setMinHeight(theme.dp(50));
            f.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|(sensitive?InputType.TYPE_TEXT_VARIATION_PASSWORD:0)|(multi?InputType.TYPE_TEXT_FLAG_MULTI_LINE:0));
            if(multi){f.setMinLines(2);f.setMaxLines(6);f.setGravity(android.view.Gravity.TOP);}
            if(!sensitive)f.setText(previous.optString(id,""));else{f.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);f.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);}
            f.setTypeface(theme.uiTypeface);f.setBackground(SettingsPage.surface(theme,theme.surface,theme.divider));
            f.setOnFocusChangeListener((v,focused)->v.setBackground(SettingsPage.surface(theme,theme.surface,focused?theme.accent:theme.divider)));
            f.setPadding(theme.dp(14),theme.dp(12),theme.dp(14),theme.dp(12));fields.put(id,f);parent.addView(f,new LinearLayout.LayoutParams(-1,-2));return f;
        }
        void flag(LinearLayout parent,String id,String label){CheckBox c=new CheckBox(ctx);c.setText(NativeTheme.t(label));c.setTextColor(theme.fg);c.setMinHeight(theme.dp(48));c.setChecked(previous.optBoolean(id));flags.put(id,c);parent.addView(c);}
        void open(){
            LinearLayout form=page.body();
            page.hint("Responses API  ·  不转换 Chat Completions");
            field(form,"label","名称","提供商名称",false,false);
            EditText base=field(form,"url","API 基础地址","https://api.example.com/v1",false,false);
            if(preset||previous.has("id")){base.setEnabled(false);page.hint("地址已绑定。更换地址请另建提供商。");}
            field(form,"key","API Key",previous.optBoolean("hasKey")?"已加密保存，留空不更改":"不带 Bearer 前缀",false,true);
            field(form,"model","默认模型 ID","按服务商提供的名称填写",false,false);
            field(form,"extra","额外模型（可选，每行一个）","可手动填写或从清单选择",true,false);
            LinearLayout bar=new LinearLayout(ctx);bar.setPadding(0,theme.dp(14),0,0);form.addView(bar);
            for(boolean pick:new boolean[]{true,false}){
                TextView b=PageShellKit.StyledButton.makeButton(ctx,theme,NativeTheme.t(pick?"拉取模型":"测试连接"),"subtle",false,()->discover(pick));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,theme.dp(46),1);if(!pick)lp.setMarginStart(theme.dp(10));bar.addView(b,lp);
            }
            testResult=page.hint("仅查询 /models，不发起模型对话。");testResult.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            LinearLayout advanced=new LinearLayout(ctx);advanced.setOrientation(LinearLayout.VERTICAL);advanced.setVisibility(View.GONE);
            TextView expand=PageShellKit.StyledButton.makeButton(ctx,theme,NativeTheme.t("高级设置")+"  ＋","ghost",false,null);
            expand.setMinHeight(theme.dp(46));expand.setOnClickListener(v->{boolean open=advanced.getVisibility()!=View.VISIBLE;advanced.setVisibility(open?View.VISIBLE:View.GONE);expand.setText(NativeTheme.t("高级设置")+(open?"  −":"  ＋"));});
            form.addView(expand,new LinearLayout.LayoutParams(-1,-2));form.addView(advanced);
            field(advanced,"window","上下文窗口（tokens，当前接口全部模型）","留空由 Codex 决定",false,false);
            field(advanced,"efforts","可选思考档位（按实际支持填写）","例：low medium high",false,false);
            String names=previous.optString("headerNames","");
            field(advanced,"headers","附加请求头（每行 名称: 值）",names.isEmpty()?"不填写 Authorization":"已保存 "+names+"，填写后整体替换",true,true);
            field(advanced,"query","非敏感查询参数（每行 名称=值）","禁止密钥或隐私信息，将进入启动参数",true,false);
            field(advanced,"request_max_retries","请求重试次数","0–10，留空跟随官方",false,false);
            field(advanced,"stream_max_retries","流式重试次数","0–10，留空跟随官方",false,false);
            field(advanced,"stream_idle_timeout_ms","流式空闲超时（毫秒）","1000–3600000，留空跟随官方",false,false);
            flag(advanced,"ws","声明支持 Responses WebSocket");flag(advanced,"anonymous","仅本机 HTTP 服务：不使用 API Key");flag(advanced,"hidden","非当前接口时从模型选单隐藏");
            page.hint("更换密钥、请求头或查询参数会切换会话及授权记录，恢复原配置可重新访问。");
            if(!active.equals(id))page.addFooterButton(NativeTheme.t("仅保存"),"ghost",()->save(false));
            page.addFooterButton(NativeTheme.t(active.equals(id)?"保存并重连":"保存并启用"),"primary",()->save(true));
            baseline=snapshot().toString();
            page.interceptBack(()->{
                if(saving)return true;
                if(baseline.equals(snapshot().toString()))return false;
                SettingsPage.confirm(host,ctx,theme,"放弃未保存的修改？","选择取消可以继续编辑。","放弃修改",true,page::close);return true;
            });
            page.setOnClose(()->{seq++;fields.get("key").setText("");fields.get("headers").setText("");baseline="";});page.open();
        }
        JSONObject snapshot(){
            JSONObject draft=Wire.obj("id",id);
            try{for(var e:fields.entrySet())draft.put(e.getKey(),e.getValue().getText().toString().trim());for(var e:flags.entrySet())draft.put(e.getKey(),e.getValue().isChecked());}
            catch(Exception e){throw new IllegalStateException();}return draft;
        }
        void save(boolean enable){
            if(saving)return;JSONObject draft=snapshot();seq++;
            try{ProviderConfig.endpoint(draft.optString("url"));}catch(ProviderConfig.Invalid e){toast(e.getMessage());return;}
            if(enable)confirm("启用此接口？",warning(draft.optString("label"),draft.optString("url")),"保存并启用",()->commit(id,draft,"activate",true,page));
            else commit(id,draft,"save",false,page);
        }
        void discover(boolean pick){
            if(saving)return;JSONObject draft=snapshot();final String target;
            try{target=ProviderConfig.endpoint(draft.optString("url"));}catch(Exception e){toast(e.getMessage());return;}
            confirm("查询模型清单？",target+"/models\n将发送该接口的认证信息及附加请求头。不跟随重定向，不发送对话。","查询",()->{
                int cur=++seq;testResult.setText("正在查询模型清单…");
                IO.execute(()->{
                    try{
                        JSONObject merged=merge(current(),draft);if(merged.optString("model").isEmpty())merged.put("model","catalog");
                        if(merged.optString("label").isEmpty())merged.put("label","API");
                        ProviderDiscovery.Result r=ProviderDiscovery.read(new ProviderConfig(merged));
                        main.post(()->{
                            if(!attached||!page.current()||cur!=seq)return;
                            if(!draft.toString().equals(snapshot().toString())){toast("配置已变化，请重新查询");return;}
                            testResult.setText(r.message()+"\n"+(id.equals(active)?"已启用配置："+WorkspaceGateway.providerEvidence(id):"推理与工具调用尚未验证"));
                            if(pick&&r.models().length>0)pick(r.models());
                        });
                    }catch(Exception e){main.post(()->{if(attached&&page.current()&&cur==seq)toast(e instanceof ProviderConfig.Invalid?e.getMessage():"未能读取此接口的认证信息");});}
                });
            });
        }
        void pick(String[] ids){
            SettingsPage picker=new SettingsPage(host,ctx,theme,"选择模型");
            LinkedHashSet<String> selected=new LinkedHashSet<>();
            TextView apply=picker.addFooterButton("选择默认模型及其他型号","primary",()->{
                if(selected.isEmpty())return;
                String primary=selected.iterator().next();selected.remove(primary);fields.get("model").setText(primary);
                String old=fields.get("extra").getText().toString().trim();fields.get("extra").setText((old+"\n"+String.join("\n",selected)).trim());picker.close();
            });
            apply.setEnabled(false);apply.setAlpha(.55f);
            ArrayList<String> matches=new ArrayList<>(Arrays.asList(ids));
            BaseAdapter adapter=new BaseAdapter(){
                public int getCount(){return matches.size();}
                public String getItem(int position){return matches.get(position);}
                public long getItemId(int position){return position;}
                public View getView(int position,View recycled,android.view.ViewGroup parent){
                    CheckBox row=recycled instanceof CheckBox cb?cb:new CheckBox(ctx);
                    String model=getItem(position);row.setOnCheckedChangeListener(null);row.setChecked(selected.contains(model));
                    boolean first=!selected.isEmpty()&&selected.iterator().next().equals(model);
                    row.setText(first?"默认  ·  "+model:model);row.setTextColor(first?theme.accent:theme.fg);
                    row.setTextSize(theme.uiSp(14));row.setMinHeight(theme.dp(54));row.setSaveEnabled(false);
                    row.setOnCheckedChangeListener((v,on)->{
                        if(on)selected.add(model);else selected.remove(model);
                        apply.setEnabled(!selected.isEmpty());apply.setAlpha(selected.isEmpty()?.55f:1f);
                        apply.setText(selected.isEmpty()?"首个勾选项作为默认模型":"添加所选模型  ·  "+selected.size());notifyDataSetChanged();
                    });return row;
                }
            };
            picker.filterableList(adapter,q->{matches.clear();for(String m:ids)if(m.toLowerCase(Locale.ROOT).contains(q))matches.add(m);adapter.notifyDataSetChanged();});
            picker.open();
        }
    }
}
