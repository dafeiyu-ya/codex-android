package ai.codexia.ui.model;
import java.util.List;
public final class DocumentModes {
    private DocumentModes(){}
    public static final List<String> ALL=List.of("fullAccess","insane");
    public static String title(String key){
        return switch(key==null?"":key){
            case "insane" -> "⚡ 疯狂模式";
            case "follow" -> "跟随默认";
            case "dontAsk" -> "定时对话";
            default -> "完全访问";
        };
    }
    public static String detail(String key){
        return switch(key){
            case "insane" -> "完全访问 + Android 高权限命令。直接选择 Shizuku 或 Root 授权。";
            case "follow" -> "清除会话覆盖，使用项目或全局偏好。";
            default -> "原生终端、文件编辑和联网。不限当前项目，不获取设备管理权限。";
        };
    }
}
