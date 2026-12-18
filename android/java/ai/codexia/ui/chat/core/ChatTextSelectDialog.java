package ai.codexia.ui.chat.core;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Selection;
import android.text.method.ArrowKeyMovementMethod;
import android.text.method.KeyListener;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ai.codexia.ui.model.DividerBlock;
import ai.codexia.ui.model.MsgFooterBlock;
import ai.codexia.ui.model.MsgHeaderBlock;
import ai.codexia.ui.model.ToolPageBlock;
import ai.codexia.ui.model.UiBlock;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.ThemeDialogHelper;
import ai.codexia.ui.theme.ThemeIcons;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * 原生自由选择文本弹层（方案 1）：
 * - 按需创建、关闭即释放，不改动聊天列表 RecyclerView 与 ParagraphTextView，对 144Hz 滚动零开销；
 * - 通过只读可拖选 EditText（禁软键盘、锁文本变更、裁切剪切/粘贴菜单）原生提供系统水滴拖柄、放大镜与 ActionMode。
 */
public final class ChatTextSelectDialog {
    private static final int READ_ONLY_INPUT_TYPE = InputType.TYPE_CLASS_TEXT
        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;

    private ChatTextSelectDialog() {}

    /** 按 msgId 提取完整可选正文：优先取对应 MsgFooterBlock.copyText()，否则拼接同消息内容块兜底。 */
    public static String extractMessageText(List<UiBlock> blocks, String msgId) {
        if (blocks == null || msgId == null || msgId.isEmpty()) return "";
        for (int i = blocks.size() - 1; i >= 0; i--) {
            UiBlock b = blocks.get(i);
            if (b instanceof MsgFooterBlock fb && msgId.equals(fb.msgId()) && !fb.copyText().isEmpty()) {
                return fb.copyText();
            }
        }
        StringBuilder sb = new StringBuilder();
        for (UiBlock b : blocks) {
            if (b == null || !msgId.equals(b.msgId())) continue;
            if (b instanceof MsgHeaderBlock || b instanceof MsgFooterBlock
                || b instanceof DividerBlock || b instanceof ToolPageBlock) {
                continue;
            }
            String part = b.fallbackPlainText();
            if (part == null || part.isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(part);
        }
        return sb.toString();
    }

    /** 规范化选区截取：有有效选区返回选中片段，否则返回全文。 */
    public static String extractSelectedOrFull(CharSequence text, int selStart, int selEnd) {
        if (text == null || text.length() == 0) return "";
        int len = text.length();
        int s = Math.max(0, Math.min(len, Math.min(selStart, selEnd)));
        int e = Math.max(0, Math.min(len, Math.max(selStart, selEnd)));
        if (e > s) return text.subSequence(s, e).toString();
        return text.toString();
    }

    public static void show(Context ctx, String text, NativeTheme theme, BiConsumer<String, String> onCopy) {
        if (ctx == null || theme == null || text == null || text.isEmpty()) return;
        Dialog dialog = new Dialog(ctx, ThemeDialogHelper.resolveNoAnimDialogTheme(ctx, theme.dark));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(theme.tokens.surface != 0 ? theme.tokens.surface : theme.tokens.bg);
        float r = theme.dpF(16f);
        sheetBg.setCornerRadii(new float[] { r, r, r, r, 0f, 0f, 0f, 0f });
        sheet.setBackground(sheetBg);

        LinearLayout header = buildHeader(ctx, theme, dialog);
        sheet.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(buildDivider(ctx, theme));

        int maxBodyH = Math.max(theme.dp(220), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.62f));
        ScrollView scroll = new ScrollView(ctx) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int capped = MeasureSpec.makeMeasureSpec(maxBodyH, MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, capped);
            }
        };
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(false);

        TextView copyBtn = buildActionButton(ctx, theme, NativeTheme.t("复制全文"), true);
        ReadOnlySelectEditText editor = new ReadOnlySelectEditText(ctx, theme, hasSel -> {
            copyBtn.setText(NativeTheme.t(hasSel ? "复制已选" : "复制全文"));
        });
        editor.setReadOnlyContent(text);
        scroll.addView(editor, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sheet.addView(buildDivider(ctx, theme));
        LinearLayout footer = buildFooter(ctx, theme, editor, copyBtn, text, onCopy, dialog);
        sheet.addView(footer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(sheet);
        dialog.setCanceledOnTouchOutside(true);
        ThemeDialogHelper.prepareBottomSheetDialog(dialog, 0.28f);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        }
        ThemeDialogHelper.applyBottomSheetInsets(sheet);
        ThemeDialogHelper.showZeroAnim(dialog);
    }

    private static LinearLayout buildHeader(Context ctx, NativeTheme theme, Dialog dialog) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(theme.dp(16), theme.dp(12), theme.dp(10), theme.dp(10));

        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(ctx);
        title.setText(NativeTheme.t("选择文字"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(15f));
        title.setTypeface(theme.uiTypeface, android.graphics.Typeface.BOLD);
        title.setTextColor(theme.tokens.fg);
        title.setIncludeFontPadding(false);
        titles.addView(title);

        TextView hint = new TextView(ctx);
        hint.setText(NativeTheme.t("长按或双击文字即可自由拖选"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
        hint.setTypeface(theme.uiTypeface);
        hint.setTextColor(theme.tokens.fg3Decor);
        hint.setIncludeFontPadding(false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = theme.dp(2);
        titles.addView(hint, hlp);

        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView closeBtn = new ImageView(ctx);
        int pad = theme.dp(8);
        closeBtn.setPadding(pad, pad, pad, pad);
        closeBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        closeBtn.setContentDescription(NativeTheme.t("关闭"));
        ThemeIcons.applyTo(closeBtn, "ic_close", theme.tokens.fg3Decor);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        bar.addView(closeBtn, new LinearLayout.LayoutParams(theme.dp(36), theme.dp(36)));
        return bar;
    }

    private static LinearLayout buildFooter(
        Context ctx,
        NativeTheme theme,
        ReadOnlySelectEditText editor,
        TextView copyBtn,
        String fullText,
        BiConsumer<String, String> onCopy,
        Dialog dialog
    ) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(theme.dp(16), theme.dp(10), theme.dp(16), theme.dp(12));

        TextView selectAllBtn = buildActionButton(ctx, theme, NativeTheme.t("全选"), false);
        selectAllBtn.setOnClickListener(v -> {
            editor.requestFocus();
            Editable ed = editor.getText();
            if (ed != null && ed.length() > 0) {
                Selection.selectAll(ed);
            }
        });
        bar.addView(selectAllBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View spacer = new View(ctx);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        copyBtn.setOnClickListener(v -> {
            int s = editor.getSelectionStart();
            int e = editor.getSelectionEnd();
            boolean hasSel = s >= 0 && e >= 0 && s != e;
            String out = hasSel ? extractSelectedOrFull(editor.getText(), s, e) : fullText;
            if (onCopy != null && !out.isEmpty()) {
                onCopy.accept(out, NativeTheme.t(hasSel ? "已选文字" : "消息正文"));
            }
            dialog.dismiss();
        });
        bar.addView(copyBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return bar;
    }

    private static TextView buildActionButton(Context ctx, NativeTheme theme, String label, boolean primary) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13.5f));
        btn.setTypeface(theme.uiTypeface, primary ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        btn.setIncludeFontPadding(false);
        btn.setPadding(theme.dp(16), theme.dp(9), theme.dp(16), theme.dp(9));
        btn.setTextColor(primary ? theme.tokens.onAccent : theme.tokens.fg);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(theme.dpF(18f));
        if (primary) {
            bg.setColor(theme.tokens.accentBtn != 0 ? theme.tokens.accentBtn : theme.tokens.accent);
        } else {
            bg.setColor(theme.tokens.surfaceAlt != 0 ? theme.tokens.surfaceAlt : theme.tokens.bg2);
            bg.setStroke(Math.max(1, theme.dp(1)), theme.tokens.border);
        }
        btn.setBackground(bg);
        btn.setStateListAnimator(null);
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private static View buildDivider(Context ctx, NativeTheme theme) {
        View v = new View(ctx);
        v.setBackgroundColor(theme.tokens.divider);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    /** 只读但保留系统原生水滴拖柄、放大镜与 ActionMode 的 EditText。 */
    private static final class ReadOnlySelectEditText extends EditText {
        interface SelectionListener {
            void onSelectionState(boolean hasSelection);
        }

        private final SelectionListener listener;
        private boolean locked;

        ReadOnlySelectEditText(Context ctx, NativeTheme theme, SelectionListener listener) {
            super(ctx);
            this.listener = listener;
            setBackground(null);
            setPadding(theme.dp(16), theme.dp(14), theme.dp(16), theme.dp(16));
            setGravity(Gravity.TOP | Gravity.START);
            setTextColor(theme.tokens.fg);
            setHighlightColor(theme.tokens.selectionBg != 0
                ? theme.tokens.selectionBg
                : ((theme.tokens.accent & 0x00FFFFFF) | 0x44000000));
            setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.bodySp);
            setTypeface(theme.readTypeface);
            setLineSpacing(0f, 1.45f);
            setIncludeFontPadding(false);
            setShowSoftInputOnFocus(false);
            setCursorVisible(false);
            setLongClickable(true);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setMovementMethod(ArrowKeyMovementMethod.getInstance());
            setKeyListener(new ReadOnlyKeyListener());
            setFilters(new InputFilter[] {
                (source, start, end, dest, dstart, dend) -> locked ? dest.subSequence(dstart, dend) : null
            });
            setCustomSelectionActionModeCallback(new ReadOnlySelectionCallback());
            if (Build.VERSION.SDK_INT >= 23) {
                setCustomInsertionActionModeCallback(new NoOpInsertionCallback());
            }
        }

        void setReadOnlyContent(String text) {
            locked = false;
            setText(text, BufferType.EDITABLE);
            locked = true;
            Selection.removeSelection(getText());
        }

        @Override
        protected void onSelectionChanged(int selStart, int selEnd) {
            super.onSelectionChanged(selStart, selEnd);
            if (listener != null) {
                listener.onSelectionState(selStart >= 0 && selEnd >= 0 && selStart != selEnd);
            }
        }
    }

    /** 保持非空 InputType 使系统保留原生选字手柄，同时拦截一切键盘修改输入。 */
    private static final class ReadOnlyKeyListener implements KeyListener {
        @Override public int getInputType() { return READ_ONLY_INPUT_TYPE; }
        @Override public boolean onKeyDown(View view, Editable text, int keyCode, KeyEvent event) { return false; }
        @Override public boolean onKeyUp(View view, Editable text, int keyCode, KeyEvent event) { return false; }
        @Override public boolean onKeyOther(View view, Editable text, KeyEvent event) { return false; }
        @Override public void clearMetaKeyState(View view, Editable content, int states) {}
    }

    /** 保留复制、全选、分享、翻译等系统菜单，移除剪切/粘贴/替换等写操作项。 */
    private static final class ReadOnlySelectionCallback implements ActionMode.Callback {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            stripMutatingItems(menu);
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            stripMutatingItems(menu);
            return false;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {}

        private static void stripMutatingItems(Menu menu) {
            if (menu == null) return;
            menu.removeItem(android.R.id.cut);
            menu.removeItem(android.R.id.paste);
            if (Build.VERSION.SDK_INT >= 23) {
                menu.removeItem(android.R.id.pasteAsPlainText);
            }
            if (Build.VERSION.SDK_INT >= 26) {
                menu.removeItem(android.R.id.autofill);
            }
        }
    }

    /** 禁用单击光标处的粘贴/自动填充气泡。 */
    private static final class NoOpInsertionCallback implements ActionMode.Callback {
        @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) { return false; }
        @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
        @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) { return false; }
        @Override public void onDestroyActionMode(ActionMode mode) {}
    }
}
