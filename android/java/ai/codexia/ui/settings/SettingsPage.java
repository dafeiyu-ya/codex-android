package ai.codexia.ui.settings;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.ThemeIcons;
import ai.codexia.ui.widgets.PageShellKit;
import java.util.function.BooleanSupplier;

/** A destination within the settings content column. Never creates an Android window. */
public final class SettingsPage {
    private final SettingsHost owner;
    private final Context ctx;
    private final NativeTheme theme;
    final String title;
    final LinearLayout view;
    private final ScrollView scroll;
    private final LinearLayout content,actions;
    private Runnable onClose;
    private BooleanSupplier back;
    private boolean mounted;
    private static final int MP=-1,WC=-2;
    public SettingsPage(SettingsHost owner,Context c,NativeTheme t,String name){
        this.owner=owner;ctx=c;theme=t;title=name;
        view=new LinearLayout(c);view.setOrientation(LinearLayout.VERTICAL);view.setBackgroundColor(t.bg);
        view.setAccessibilityPaneTitle(title);view.setSaveFromParentEnabled(false);
        scroll=new ScrollView(c);scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);view.addView(scroll,new LinearLayout.LayoutParams(MP,0,1));
        PageShellKit.PageWrap wrap=new PageShellKit.PageWrap(c,t,680);
        scroll.addView(wrap,new ScrollView.LayoutParams(MP,WC));
        content=new LinearLayout(c);content.setOrientation(LinearLayout.VERTICAL);
        wrap.content().addView(content,new LinearLayout.LayoutParams(MP,WC));
        actions=new LinearLayout(c);actions.setOrientation(LinearLayout.HORIZONTAL);actions.setGravity(Gravity.END);
        actions.setPadding(t.dp(16),t.dp(9),t.dp(16),t.dp(12));actions.setVisibility(View.GONE);
        FrameLayout bottom=new FrameLayout(c){
            protected void onMeasure(int w,int h){
                actions.getLayoutParams().width=Math.min(t.dp(712),MeasureSpec.getSize(w));super.onMeasure(w,h);
            }
        };
        bottom.addView(actions,new FrameLayout.LayoutParams(MP,WC,Gravity.CENTER_HORIZONTAL));
        view.addView(bottom,new LinearLayout.LayoutParams(MP,WC));
    }
    public LinearLayout body(){return content;}
    public void open(){if(!mounted)owner.push(this);}
    public void close(){if(mounted)owner.pop(this);}
    public boolean isOpen(){return mounted;}
    public boolean current(){return mounted&&view.getVisibility()==View.VISIBLE;}
    public void setOnClose(Runnable r){onClose=r;}
    public void interceptBack(BooleanSupplier r){back=r;}
    void enter(){mounted=true;}
    void leave(){mounted=false;Runnable f=onClose;onClose=null;back=null;if(f!=null)f.run();}
    void navigateBack(){if(back==null||!back.getAsBoolean())close();}
    public TextView addFooterButton(String label,String style,Runnable task){
        TextView b=PageShellKit.StyledButton.makeButton(ctx,theme,label,style,false,()->{if(current())task.run();});
        b.setMinHeight(theme.dp(48));LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(0,WC,1f);
        if(actions.getChildCount()>0)l.setMarginStart(theme.dp(10));actions.setVisibility(View.VISIBLE);actions.addView(b,l);return b;
    }
    public void filterableList(android.widget.BaseAdapter adapter,java.util.function.Consumer<String> filter){
        // Recycle rows for large catalogs. Keep the search field and primary action reachable.
        view.removeView(scroll);content.removeAllViews();
        LinearLayout top=new LinearLayout(ctx);top.setOrientation(LinearLayout.VERTICAL);top.setPadding(theme.dp(16),theme.dp(10),theme.dp(16),theme.dp(8));
        EditText search=new EditText(ctx);search.setSingleLine();search.setSaveEnabled(false);
        search.setTextSize(theme.uiSp(15));search.setHint(NativeTheme.t("搜索模型"));search.setTextColor(theme.fg);search.setHintTextColor(theme.fgMuted);
        search.setBackground(surface(theme,theme.surface,theme.divider));search.setPadding(theme.dp(14),0,theme.dp(14),0);
        top.addView(search,new LinearLayout.LayoutParams(MP,theme.dp(46)));
        view.addView(top,0,new LinearLayout.LayoutParams(MP,WC));
        ListView rows=new ListView(ctx);rows.setDividerHeight(0);rows.setPadding(theme.dp(16),0,theme.dp(16),theme.dp(12));rows.setAdapter(adapter);
        view.addView(rows,1,new LinearLayout.LayoutParams(MP,0,1));
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){filter.accept(s.toString().trim().toLowerCase(java.util.Locale.ROOT));rows.setSelection(0);}
        });
    }
    public TextView paragraph(String text){return text(content,theme,text,15,false,theme.fgSub,10,10);}
    public TextView caption(String text){return text(content,theme,text,13,true,theme.fgMuted,17,7);}
    public TextView hint(String text){return text(content,theme,text,13,false,theme.fgMuted,6,8);}
    public static TextView text(LinearLayout parent,NativeTheme t,String s,float size,boolean strong,int color,int top,int bottom){
        TextView v=new TextView(parent.getContext());v.setText(s);v.setTextColor(color);v.setTextSize(t.uiSp(size));
        v.setTypeface(strong?t.uiBoldTypeface:t.uiTypeface);v.setLineSpacing(t.dp(2),1);v.setPadding(0,t.dp(top),0,t.dp(bottom));
        parent.addView(v,new LinearLayout.LayoutParams(MP,WC));return v;
    }
    public static GradientDrawable surface(NativeTheme t,int color,int stroke){
        GradientDrawable g=new GradientDrawable();g.setCornerRadius(t.dpF(14));g.setColor(color);
        if(stroke!=0)g.setStroke(t.borderPx(1),stroke);return g;
    }
    public static LinearLayout link(LinearLayout parent,NativeTheme t,String label,String sub,boolean checked,Runnable tap){
        Context c=parent.getContext();LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(t.dp(56));row.setClickable(true);row.setFocusable(true);row.setSelected(checked);
        row.setPadding(t.dp(16),t.dp(10),t.dp(14),t.dp(10));
        row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(t.accentSoft),surface(t,checked?t.accentSoft:t.surface,checked?t.accent:t.divider),null));
        LinearLayout labels=new LinearLayout(c);labels.setOrientation(LinearLayout.VERTICAL);
        row.addView(labels,new LinearLayout.LayoutParams(0,WC,1));
        text(labels,t,label,15,true,checked?t.accent:t.fg,0,0);
        if(sub!=null&&!sub.isEmpty())text(labels,t,sub,12.5f,false,t.fgSub,3,0);
        ImageView ic=new ImageView(c);ThemeIcons.applyTo(ic,checked?"ic_check":"ic_chev_right",checked?t.accent:t.fgMuted);
        LinearLayout.LayoutParams il=new LinearLayout.LayoutParams(t.dp(18),t.dp(18));il.setMarginStart(t.dp(10));row.addView(ic,il);
        row.setOnClickListener(v->tap.run());LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MP,WC);p.bottomMargin=t.dp(8);parent.addView(row,p);return row;
    }
    public void link(String label,String sub,boolean checked,Runnable task){link(content,theme,label,sub,checked,task);}
    public static void confirm(SettingsHost owner,Context c,NativeTheme t,String title,String message,String label,boolean danger,Runnable task){
        SettingsPage page=new SettingsPage(owner,c,t,title);
        page.caption(NativeTheme.t(danger?"请确认以下操作":"确认操作"));page.paragraph(message);
        page.addFooterButton(NativeTheme.t("取消"),"ghost",page::close);
        page.addFooterButton(label,danger?"danger":"primary",()->{page.close();task.run();});page.open();
    }
}
