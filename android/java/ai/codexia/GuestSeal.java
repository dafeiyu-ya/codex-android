package ai.codexia;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/** Private virtio port. One random job ticket, one freeze request, one bounded binary response. */
final class GuestSeal implements Closeable {
    final byte[] ticket=new byte[32];
    final WorkCandidate.Base base;
    private final ServerSocket server=new ServerSocket();
    private final AtomicBoolean consumed=new AtomicBoolean();
    private volatile Socket peer;
    private DataInputStream input;
    GuestSeal(java.nio.file.Path project)throws IOException{
        base=new WorkCandidate.Base(project);new SecureRandom().nextBytes(ticket);
        server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),4);
        server.setSoTimeout(9000);
    }
    int port(){return server.getLocalPort();}
    void connect()throws IOException{
        for(int i=0;i<6;i++){
            Socket s=server.accept();peer=s;
            try{
                s.setSoTimeout(6000);s.setTcpNoDelay(true);DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream(),65536));
                if(in.readInt()==0x504b5437){byte[] nonce=new byte[32];in.readFully(nonce);
                    if(MessageDigest.isEqual(nonce,ticket)){input=in;server.close();return;}}
            }catch(IOException ignored){}s.close();
        }
        throw new IOException("副本通道认证失败");
    }
    WorkCandidate seal(String context)throws IOException{
        if(input==null||!consumed.compareAndSet(false,true))throw new IOException("无可用的副本通道");
        Socket s=peer;s.setSoTimeout(75000);s.getOutputStream().write('S');
        try{return WorkCandidate.read(input,base,ticket,context);}
        finally{try{s.getOutputStream().write('K');}catch(IOException ignored){}}
    }
    public void close(){
        try{server.close();}catch(IOException ignored){}
        try{if(peer!=null)peer.close();}catch(IOException ignored){}
    }
}
