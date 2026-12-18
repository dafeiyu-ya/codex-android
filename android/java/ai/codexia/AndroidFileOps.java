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
    public void copyMode(Path from,Path to)throws IOException{
        try{Os.chmod(to.toString(),mode(from));}catch(ErrnoException e){throw new IOException("不能保留原始权限",e);}
    }
}
