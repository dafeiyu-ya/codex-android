package ai.codexia.ui.model;

import java.util.List;

/** Controls document sharing in the Android client, never the CLI's sandbox or approval policy. */
public final class DocumentModes {
    private DocumentModes() {}
    public static final List<String> ALL=List.of("default","turnRead","sessionRead","linux","plan","dontAsk");
    public static String title(String key){
        return switch(key){
            case "turnRead" -> "本轮连读";
            case "sessionRead" -> "会话连读";
            case "linux" -> "Linux 沙箱";
            case "workcopy" -> "隔离开发";
            case "plan" -> "只做计划";
            case "dontAsk" -> "不询问";
            case "follow" -> "跟随默认";
            default -> "逐项确认";
        };
    }
    public static String detail(String key){
        return switch(key){
            case "turnRead" -> "首次确认当前项目，本轮可连续读取和搜索。保存前确认。";
            case "sessionRead" -> "首次确认当前项目，在本会话连续读取和搜索。重启后重新授权，保存前确认。";
            case "workcopy" -> "从项目新对话进入。只改隔离副本，运行测试后审阅整组差异。";
            case "linux" -> "本机 Linux 只读项目快照，运行 Bash、Python、rg 等；每轮确认，禁用网络。";
            case "plan" -> "只分析和给出方案。按次确认读取，不提交修改。";
            case "dontAsk" -> "需要确认的项目工具一律拒绝，不等于全部放行。";
            case "follow" -> "清除本会话选择，使用项目或全局默认模式。";
            default -> "每次读取、列目录和搜索前询问。修改经审核后保存。";
        };
    }
}
