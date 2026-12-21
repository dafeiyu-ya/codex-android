package ai.codexia;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.IOException;
import java.nio.file.Path;

/** Android may not expose the nonstandard unix:nlink NIO view. Never waive the check. */
final class AndroidFileOps implements WorkspaceFiles.Platform {
    private static int mode(Path file)throws IOException {
        try{
            StructStat st=Os.lstat(file.toString());
            if(!OsConstants.S_ISREG(st.st_mode)||st.st_nlink!=1)throw new IOException("需要非硬链接的普通文件");
            return st.st_mode&0777;
        }catch(ErrnoException e){throw new IOException("不能确认文件身份",e);}
    }
    public Object directory(Path path)throws IOException {
        try {
            StructStat st=Os.lstat(path.toString());
            return OsConstants.S_ISDIR(st.st_mode)?st.st_dev+":"+st.st_ino:null;
        }catch(ErrnoException e){throw new IOException("项目不可用",e);}
    }
    public void regular(Path path)throws IOException{mode(path);}
    public java.io.InputStream open(Path file)throws IOException{
        java.io.FileDescriptor fd=null;
        try{
            fd=Os.open(file.toString(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_CLOEXEC|OsConstants.O_NONBLOCK,0);
            StructStat actual=Os.fstat(fd),byName=Os.lstat(file.toString());
            if(!OsConstants.S_ISREG(actual.st_mode)||actual.st_nlink!=1||actual.st_dev!=byName.st_dev||actual.st_ino!=byName.st_ino
                    ||!file.toRealPath().equals(file))throw new IOException("打开文件时身份发生变化");
            android.os.ParcelFileDescriptor owner=android.os.ParcelFileDescriptor.dup(fd);
            return new android.os.ParcelFileDescriptor.AutoCloseInputStream(owner);
        }catch(ErrnoException e){throw new IOException("无法安全读取文件",e);}
        finally{if(fd!=null)try{Os.close(fd);}catch(ErrnoException ignored){}}
    }
    @Override public void validateMedia(Path file,boolean audio)throws IOException{
        try(java.io.InputStream stream=open(file)){
            if(!audio){
                android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();
                opts.inJustDecodeBounds=true;
                android.graphics.BitmapFactory.decodeStream(stream,null,opts);
                if(opts.outWidth<=0||opts.outHeight<=0||opts.outWidth*(long)opts.outHeight>64000000L)throw new IOException();
                return;
            }
            if(!(stream instanceof java.io.FileInputStream src))throw new IOException();
            android.media.MediaExtractor media=new android.media.MediaExtractor();
            try{
                media.setDataSource(src.getFD());boolean found=false;
                for(int i=0;i<media.getTrackCount();i++){
                    android.media.MediaFormat track=media.getTrackFormat(i);
                    String mime=track.getString(android.media.MediaFormat.KEY_MIME);
                    if(mime==null||mime.startsWith("video/"))throw new IOException();
                    if(!mime.startsWith("audio/"))continue;
                    if(track.containsKey(android.media.MediaFormat.KEY_DURATION)&&track.getLong(android.media.MediaFormat.KEY_DURATION)>1200000000L)throw new IOException();
                    found=true;
                }
                if(!found)throw new IOException();
            }finally{media.release();}
        }
    }
    @Override public java.util.List<String> pdfImages(Path file,int maxPages,int budget)throws IOException{
        // Android PdfRenderer needs a seekable descriptor. Duplicate the same verified inode, never reopen by name.
        java.util.ArrayList<String> result=new java.util.ArrayList<>();
        try(java.io.InputStream stream=open(file)){
            if(!(stream instanceof java.io.FileInputStream src))throw new IOException("PDF 描述符不可用");
            android.os.ParcelFileDescriptor fd=android.os.ParcelFileDescriptor.dup(src.getFD());
            android.graphics.pdf.PdfRenderer renderer;
            try{renderer=new android.graphics.pdf.PdfRenderer(fd);}catch(Exception e){fd.close();throw new IOException("PDF 受保护或无法打开",e);}
            try(renderer){
                if(renderer.getPageCount()<1||renderer.getPageCount()>maxPages)throw new IOException("PDF 页数超出限制");
                for(int n=0;n<renderer.getPageCount();n++){
                    if(Thread.currentThread().isInterrupted())throw new IOException("已取消");
                    try(android.graphics.pdf.PdfRenderer.Page page=renderer.openPage(n)){
                        int w=page.getWidth(),h=page.getHeight();if(w<1||h<1)throw new IOException("无效 PDF 页面");
                        float scale=Math.min(2f,1440f/Math.max(w,h));
                        android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)),android.graphics.Bitmap.Config.ARGB_8888);
                        try{
                            bmp.eraseColor(android.graphics.Color.WHITE);
                            page.render(bmp,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
                            if(!bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,data))throw new IOException("PDF 编码失败");
                            String url="data:image/jpeg;base64,"+java.util.Base64.getEncoder().encodeToString(data.toByteArray());
                            if((budget-=url.length())<0)throw new IOException("PDF 画面超出限制");result.add(url);
                        }finally{bmp.recycle();}
                    }
                }
            }
        }return result;
    }
    public void copyMode(Path from,Path to)throws IOException{
        try{Os.chmod(to.toString(),mode(from));}catch(ErrnoException e){throw new IOException("不能保留原始权限",e);}
    }
}
