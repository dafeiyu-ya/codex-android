package ai.codexia.ui.model;

import java.util.List;

/** A preference never substitutes for Android session authorization. */
public final class DocumentModes {
    private DocumentModes() {}
    public static final List<String> ALL=List.of("plan","default","fullAccess");
    public static String title(String key){
        return switch(key){
            case "fullAccess" -> "完全访问";
            case "plan" -> "只读";
            case "dontAsk" -> "仅对话";
            case "follow" -> "跟随默认";
            default -> "默认";
        };
    }
    public static String detail(String key){
        return switch(key){
            case "fullAccess" -> "本机直接执行、编辑和联网，不限当前项目。输入 /full 加任务可仅授权一轮。";
            case "plan" -> "阅读、搜索和分析项目，不修改文件。用 /plan 加任务可单次制定计划。";
            case "follow" -> "使用项目或全局设置。";
            default -> "优先使用受限工作区，额外权限单独询问。设备不支持时使用项目文件工具，无终端。";
        };
    }
}
