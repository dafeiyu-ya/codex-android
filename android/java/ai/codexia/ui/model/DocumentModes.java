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
            case "fullAccess" -> "直接执行命令、编辑文件和联网。不限于当前项目，首次使用需授权。";
            case "plan" -> "阅读和分析项目，制定计划，不修改文件。";
            case "follow" -> "使用项目或全局设置。";
            default -> "授权后可持续读取项目，修改前审阅差异。";
        };
    }
}
