package ai.codexia.ui.widgets;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import ai.codexia.ui.model.ToolEntry;
import ai.codexia.ui.model.ToolGroupBlock;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.theme.SkinRules;
import ai.codexia.ui.theme.SpinRingDrawable;
import ai.codexia.ui.theme.StepMusicBarsDrawable;
import ai.codexia.ui.theme.StepMusicWaveDrawable;
import ai.codexia.ui.theme.ThemeTokens;
import ai.codexia.ui.theme.ToggleTriangleDrawable;

import java.util.ArrayList;
import java.util.List;

/**
 * ToolGroupBinder 头部卡片主题样式、状态与标题/摘要格式化辅助类（零 ui/chat/* 依赖）。
 */
public final class ToolGroupHeadHelper {
    public static final class LeftLineDrawable extends Drawable {
        private final Paint paint = new Paint();
        private float widthPx = 1f;
        private boolean configured;

        public void configure(int color, float widthPx) {
            float nw = Math.max(1f, widthPx);
            if (configured && this.paint.getColor() == color && Float.compare(this.widthPx, nw) == 0) return;
            configured = true;
            this.paint.setColor(color);
            this.widthPx = nw;
            invalidateSelf();
        }

        @Override public void draw(Canvas c) {
            c.drawRect(0f, 0f, widthPx, getBounds().height(), paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private ToolGroupHeadHelper() {}

    public static boolean isThinkKind(String kind) {
        return "thinking".equals(kind) || "think".equals(kind);
    }

    public static boolean isStandaloneThinking(ToolGroupBlock block) {
        return block != null && block.items().size() == 1 && isThinkKind(block.items().get(0).kind());
    }

    public static int countTools(ToolGroupBlock block) {
        if (block == null) return 0;
        int toolCount = 0;
        for (ToolEntry e : block.items()) {
            if (!isThinkKind(e.kind())) toolCount++;
        }
        return toolCount;
    }

    public static boolean hasRunningChildStep(ToolGroupBlock block) {
        if (block == null) return false;
        for (ToolEntry e : block.items()) {
            if (!isThinkKind(e.kind()) && ("running".equals(e.status()) || "background".equals(e.status()))) return true;
        }
        return false;
    }

    /** 方案 A 下沉规则：收起时动效在组头；展开且内部有运行中子步骤时下沉至子步骤卡，避免双卡同晃。 */
    public static boolean shouldShowGroupHeadMusic(
        String effectiveStatus,
        boolean expanded,
        boolean hasRunningChild,
        boolean bgmPlaying
    ) {
        if (!bgmPlaying) return false;
        if (!"running".equals(effectiveStatus) && !"background".equals(effectiveStatus)) return false;
        return !expanded || !hasRunningChild;
    }

    public static String effectiveGroupStatus(ToolGroupBlock block) {
        if (block == null) return "done";
        if(block.items().size()==1&&!block.items().get(0).isThinking())return block.items().get(0).status();
        boolean anyRun = false;
        boolean anyBg = false;
        boolean anyErr = "error".equals(block.status());
        boolean anyInt = "interrupted".equals(block.status());
        boolean anyUnk = "unknown".equals(block.status());
        for (ToolEntry e : block.items()) {
            if (e.isThinking()) continue;
            if (e.isRunning()) anyRun = true;
            else if (e.isBackground()) anyBg = true;
            else if (e.isError()) anyErr = true;
            else if (e.isInterrupted()) anyInt = true;
            else if (e.isUnknown()) anyUnk = true;
        }
        if (anyRun || "running".equals(block.status())) return "running";
        if (anyBg || "background".equals(block.status())) return "background";
        if (anyErr) return "error";
        if (anyInt) return "interrupted";
        if (anyUnk) return "unknown";
        return block.status();
    }

    public static String formatGroupTitle(ToolGroupBlock block) {
        if (block == null) return NativeTheme.t("执行步骤");
        int toolCount = countTools(block);
        if (toolCount > 0) return NativeTheme.f("{0} 个步骤", toolCount);
        if (!block.items().isEmpty()) return NativeTheme.f("{0} 个步骤", block.items().size());
        String raw = block.title();
        if (raw.startsWith("思考 · ")) raw = raw.substring(5).trim();
        return raw.isEmpty() ? NativeTheme.t("执行步骤") : raw;
    }

    public static String formatGroupSummary(ToolGroupBlock block) {
        if (block == null) return "";
        List<ToolEntry> items = block.items();
        if (!items.isEmpty()) {
            ToolEntry picked = items.get(items.size() - 1);
            for (int i = items.size() - 1; i >= 0; i--) {
                if (!isThinkKind(items.get(i).kind())) { picked = items.get(i); break; }
            }
            if (!isThinkKind(picked.kind())) {
                String verb = ToolStepContentFormatter.actionVerb(picked);
                String arg = picked.summary();
                if (!verb.isEmpty() && !arg.startsWith(verb)) {
                    return arg.isEmpty() ? verb : (verb + " · " + arg);
                }
                return arg.isEmpty() ? block.summary() : arg;
            }
        }
        return block.summary();
    }

    public static String formatGroupSummary(ToolGroupBlock block, boolean expanded, String cwd) {
        if (block == null) return "";
        List<ToolEntry> items = block.items();
        int read = 0, edit = 0, shell = 0, search = 0, other = 0, active = 0, tools = 0;
        int draft=0,review=0,directory=0,device=0;
        for (ToolEntry e : items) {
            if (isThinkKind(e.kind())) continue;
            tools++;
            if (e.isRunning() || e.isBackground()) active++;
            switch (e.category()) {
                case "draft" -> draft++;
                case "review" -> review++;
                case "directory" -> directory++;
                case "device" -> device++;
                case "read" -> read++;
                case "edit" -> edit++;
                case "shell" -> shell++;
                case "search" -> search++;
                default -> other++;
            }
        }
        if (expanded || (active == 0 && tools >= 2)) {
            List<String> allParts = new ArrayList<>(5);
            if (directory>0) allParts.add(NativeTheme.f("查看目录 {0} 次",directory));
            if (read > 0) allParts.add(NativeTheme.f("读取 {0} 次", read));
            if (draft>0) allParts.add(NativeTheme.f("拟议变更 {0} 项",draft));
            if (review>0) allParts.add(NativeTheme.f("提交审核 {0} 次",review));
            if (device>0) allParts.add(NativeTheme.f("设备操作 {0} 次",device));
            if (edit > 0) allParts.add(NativeTheme.f("编辑 {0} 次", edit));
            if (shell > 0) allParts.add(NativeTheme.f("运行 {0} 条命令", shell));
            if (search > 0) allParts.add(NativeTheme.f("搜索 {0} 次", search));
            if (other > 0) allParts.add(NativeTheme.f("其他 {0} 步", other));
            if (!allParts.isEmpty()) return String.join(" · ", allParts);
            if (expanded) return items.isEmpty() ? "" : NativeTheme.t("思考过程");
        }

        if (!items.isEmpty()) {
            ToolEntry picked = items.get(items.size() - 1);
            for (int i = items.size() - 1; i >= 0; i--) {
                ToolEntry candidate = items.get(i);
                if (!isThinkKind(candidate.kind())) {
                    picked = candidate;
                    if (active == 0 || candidate.isRunning() || candidate.isBackground()) break;
                }
            }
            if (!isThinkKind(picked.kind())) {
                String verb = ToolStepContentFormatter.actionVerb(picked);
                String arg = ToolStepContentFormatter.shortToolArg(picked.summary(), cwd);
                if(arg.startsWith("{")||arg.equals("null"))arg="";
                if(picked.name().equals("Bash")&&picked.action().isEmpty()&&(arg.isEmpty()||arg.length()>54||arg.contains(" -lc ")||arg.contains(" -c ")))return NativeTheme.t("运行命令");
                if(picked.name().equals("Edit")&&arg.isEmpty())return NativeTheme.t("编辑文件");
                if(".".equals(arg))arg=NativeTheme.t("项目根目录");
                if (!verb.isEmpty() && !arg.startsWith(verb)) {
                    return arg.isEmpty() ? verb : (verb + " · " + arg);
                }
                return arg.isEmpty() ? block.summary() : arg;
            }
        }
        return ToolStepContentFormatter.shortToolArg(block.summary(), cwd);
    }

    public static void applyHeadTheme(
        LinearLayout headCard,
        ToggleTriangleDrawable chevronBg,
        TextView title,
        TextView summary,
        TextView statusView,
        TextView thinkBody,
        StepMusicWaveDrawable headBg,
        LeftLineDrawable bodyLineBg,
        NativeTheme theme,
        boolean isThinkOnly
    ) {
        SkinRules rules = theme.tokens.rules;
        bodyLineBg.configure(rules.toolCardBorderColor(theme.tokens, theme.dark), theme.borderPx(1f));
        title.setIncludeFontPadding(false);
        summary.setTypeface(theme.uiTypeface);
        summary.setIncludeFontPadding(false);
        statusView.setTypeface(theme.uiTypeface);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
        statusView.setIncludeFontPadding(false);
        thinkBody.setTextColor(theme.fgSub);
        thinkBody.setTypeface(theme.uiTypeface);
        thinkBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
        thinkBody.setIncludeFontPadding(false);

        int wantMinH = isThinkOnly ? 0 : theme.dp(44);
        if (headCard.getMinimumHeight() != wantMinH) headCard.setMinimumHeight(wantMinH);
        LinearLayout.LayoutParams nameLp=(LinearLayout.LayoutParams)title.getLayoutParams();
        LinearLayout.LayoutParams countLp=(LinearLayout.LayoutParams)summary.getLayoutParams();
        nameLp.width=isThinkOnly?-2:0;nameLp.weight=isThinkOnly?0:1;countLp.width=isThinkOnly?0:-2;countLp.weight=isThinkOnly?1:0;
        title.setLayoutParams(nameLp);summary.setLayoutParams(countLp);
        statusView.setMinimumWidth(isThinkOnly?0:theme.dp(54));
        if (isThinkOnly) {
            int thinkInk = rules.standaloneThinkTitleInk(theme.tokens, theme.dark);
            chevronBg.configure(thinkInk, theme.dpF(ToggleTriangleDrawable.sideDp(true)));
            headCard.setPadding(0, theme.dp(6), 0, theme.dp(6));
            thinkBody.setPadding(0, theme.dp(2), 0, theme.dp(8));
            title.setTextColor(thinkInk);
            title.setTypeface(theme.uiTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
            summary.setTextColor(ThemeTokens.withAlpha(theme.tokens.fg3Decor, 179));
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            statusView.setVisibility(View.GONE);
        } else {
            chevronBg.configure(theme.tokens.fg3Decor, theme.dpF(ToggleTriangleDrawable.sideDp(false)));
            headCard.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            headBg.configureCard(theme.tokens.bg2, theme.dpF(rules.toolCardCornerDp()),
                theme.borderPx(1f), rules.toolCardBorderColor(theme.tokens, theme.dark));
            title.setTextColor(theme.fg);
            title.setTypeface(theme.uiBoldTypeface);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13.5f));
            summary.setTextColor(theme.tokens.fg3Decor);
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
            statusView.setVisibility(View.VISIBLE);
        }
    }

    public static void bindStatusView(TextView statusView, String status, NativeTheme theme) {
        bindStatusView(statusView, status, theme, false);
    }

    public static void bindStatusView(TextView statusView, String status, NativeTheme theme, boolean useMusicBars) {
        String stText;
        int stColor;
        boolean spinning = false;
        switch (status) {
            case "running" -> {
                stText = NativeTheme.t("运行中");
                stColor = theme.tokens.rules.runningStatusInk(theme.tokens);
                spinning = true;
            }
            case "background" -> {
                stText = NativeTheme.t("后台运行");
                stColor = theme.tokens.rules.runningStatusInk(theme.tokens);
                spinning = true;
            }
            case "no_match" -> {stText=NativeTheme.t("无匹配");stColor=theme.fgMuted;}
            case "declined" -> {stText=NativeTheme.t("已拒绝");stColor=theme.warnColor;}
            case "error","failed" -> { stText = NativeTheme.t("失败"); stColor = theme.errColor; }
            case "interrupted" -> { stText = NativeTheme.t("已中断"); stColor = theme.errColor; }
            case "stopped" -> { stText = NativeTheme.t("已停止"); stColor = theme.errColor; }
            case "unknown" -> { stText = NativeTheme.t("状态未知"); stColor = theme.warnColor; }
            case "cancelled" -> { stText = NativeTheme.t("已取消"); stColor = theme.fgMuted; }
            default -> { stText = NativeTheme.t("完成"); stColor = theme.okColor; }
        }
        applySpinningIcon(statusView, spinning, stColor, theme, useMusicBars);
        CharSequence curTxt = statusView.getText();
        if (curTxt == null || !stText.contentEquals(curTxt)) statusView.setText(stText);
        if (statusView.getCurrentTextColor() != stColor) statusView.setTextColor(stColor);
    }

    /** 为运行中 / 后台运行状态绑定旋转圆环或背景音乐四柱律动图标，其他状态即刻停转并清空。 */
    public static void applySpinningIcon(TextView tv, boolean spinning, int color, NativeTheme theme) {
        applySpinningIcon(tv, spinning, color, theme, false);
    }

    public static void applySpinningIcon(TextView tv, boolean spinning, int color, NativeTheme theme, boolean useMusicBars) {
        if (tv == null) return;
        Object tag = tv.getTag();
        if (spinning) {
            if (useMusicBars) {
                if (tag instanceof SpinRingDrawable oldRing) oldRing.stop();
                StepMusicBarsDrawable bars = tag instanceof StepMusicBarsDrawable b ? b : new StepMusicBarsDrawable(theme, color);
                bars.setColor(color);
                tv.setTag(bars);
                int pad = theme != null ? theme.dp(5) : 5;
                if (tv.getCompoundDrawablePadding() != pad) tv.setCompoundDrawablePadding(pad);
                if (tv.getCompoundDrawablesRelative()[0] != bars) {
                    tv.setCompoundDrawablesRelative(bars, null, null, null);
                }
                bars.start();
            } else {
                if (tag instanceof StepMusicBarsDrawable oldBars) oldBars.stop();
                SpinRingDrawable ring = tag instanceof SpinRingDrawable d ? d : new SpinRingDrawable(theme, color);
                ring.setColor(color);
                tv.setTag(ring);
                int pad = theme != null ? theme.dp(5) : 5;
                if (tv.getCompoundDrawablePadding() != pad) tv.setCompoundDrawablePadding(pad);
                if (tv.getCompoundDrawablesRelative()[0] != ring) {
                    tv.setCompoundDrawablesRelative(ring, null, null, null);
                }
                ring.start();
            }
        } else {
            if (tag instanceof SpinRingDrawable d) {
                d.stop();
                tv.setTag(null);
            } else if (tag instanceof StepMusicBarsDrawable b) {
                b.stop();
                tv.setTag(null);
            }
            if (tv.getCompoundDrawablesRelative()[0] != null) {
                tv.setCompoundDrawablesRelative(null, null, null, null);
            }
        }
    }
}
