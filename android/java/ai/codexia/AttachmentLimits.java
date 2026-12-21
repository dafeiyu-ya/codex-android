package ai.codexia;

import java.util.Locale;

/** Common composer preflight and final reader limits. Checking size never authorizes file access. */
public final class AttachmentLimits {
    private AttachmentLimits() {}
    public static final int COUNT=8, SINGLE=8<<20, TOTAL=12<<20, TEXT=256<<10, CHARS=512<<10;
    public static boolean image(String path){
        String s=path.toLowerCase(Locale.ROOT);
        return s.endsWith(".png")||s.endsWith(".jpeg")||s.endsWith(".jpg")||s.endsWith(".webp")||s.endsWith(".gif");
    }
    public static boolean audio(String path){
        String s=path.toLowerCase(Locale.ROOT);
        return s.endsWith(".wav")||s.endsWith(".mp3")||s.endsWith(".m4a")||s.endsWith(".ogg")||s.endsWith(".webm");
    }
    public static boolean pdf(String path){return path.toLowerCase(Locale.ROOT).endsWith(".pdf");}
    public static String problem(String path,long size,long prior){
        if(path==null||path.isEmpty()||path.length()>1200||size<0)return "附件信息无效，请重新选择";
        if(size>SINGLE)return "单个附件不能超过 8 MiB";
        if(path.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov|avi|mkv|m4v|3gp|flv|wmv|flac|aac|opus|wma|amr|zip|rar|7z|gz|tar|apk|jar|docx?|xlsx?|pptx?|heic|heif|avif|bmp|tiff?)"))
            return "该格式不能直接作为模型输入，可在文件管理器中打开";
        if(!image(path)&&!pdf(path)&&!audio(path)&&size>TEXT)return "单个 UTF-8 文本附件不能超过 256 KiB";
        if(prior>TOTAL-size)return "本轮附件总大小不能超过 12 MiB";
        return "";
    }
}
