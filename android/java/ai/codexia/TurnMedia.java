package ai.codexia;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Only explicit composer selections. Stage verified bytes outside the workspace so
 * a queued or approval-delayed turn never reopens a changed source by name. */
final class TurnMedia {
    private final List<Path> files=new ArrayList<>();
    private boolean closed;
    static String fingerprint(byte[] bytes)throws Exception{
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static Path folder(File base)throws IOException{
        Path dir=base.getCanonicalFile().toPath().resolve("turn-media");
        try{Files.createDirectory(dir);}catch(FileAlreadyExistsException present){/* verified below */}
        if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)||!dir.toRealPath().equals(dir))throw new IOException();
        return dir;
    }
    static void cleanOrphans(File base){
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(folder(base),"input-*")){
            for(Path entry:entries)if(Files.isRegularFile(entry,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(entry);
        }catch(IOException ignored){/* Staging will repeat all directory checks. */}
    }
    Path stage(File base,Path source,byte[] data)throws IOException{
        String name=source.getFileName().toString();
        String suffix=name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT);
        Path dest=folder(base).resolve("input-"+UUID.randomUUID()+suffix);
        boolean keep=false;
        try{
            Files.write(dest,data,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
            synchronized(this){
                if(closed||Thread.currentThread().isInterrupted())throw new IOException();
                files.add(dest);keep=true;
            }
            return dest;
        }finally{if(!keep)Files.deleteIfExists(dest);}
    }
    synchronized void close(){
        closed=true;
        for(Path p:files)try{Files.deleteIfExists(p);}catch(IOException ignored){}
        files.clear();
    }
}
