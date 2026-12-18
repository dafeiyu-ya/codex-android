package ai.codexia;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/** One local connection from the official app-server to the guest's official exec-server.
 * The guest verifies the capability again. The pipe forwards bytes, never JSON-RPC commands or model traffic. */
final class GuestChannel implements Closeable {
    private final ServerSocket listener=new ServerSocket();
    private final Process vm;
    private final String token;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile Socket connection;
    private volatile boolean freezing;
    synchronized void freeze()throws IOException{
        if(!alive()||connection==null)throw new IOException("执行器提前断开");
        freezing=true;
    }
    GuestChannel(Process vm,String token)throws IOException{
        this.vm=vm;this.token=token;
        listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),2);
        listener.setSoTimeout(22000);
        new Thread(this::accept,"sandbox-link").start();
    }
    int port(){return listener.getLocalPort();}
    boolean alive(){return !closed.get()&&vm.isAlive();}
    private void accept(){
        try{
            for(int i=0;i<12&&!closed.get();i++){
                Socket s=listener.accept();
                try{
                    s.setSoTimeout(1000);s.setTcpNoDelay(true);
                    byte[] handshake=upgrade(s.getInputStream());
                    if(handshake==null){s.close();continue;}
                    s.setSoTimeout(0);connection=s;listener.close();
                    OutputStream toVm=vm.getOutputStream();toVm.write(handshake);toVm.flush();
                    new Thread(()->{try{transfer(vm.getInputStream(),s.getOutputStream());}catch(IOException ignored){}finally{close();}},"sandbox-up").start();
                    transfer(s.getInputStream(),toVm);return;
                }catch(IOException denied){try{s.close();}catch(IOException ignored){}if(connection!=null)return;}
            }
        }catch(IOException ignored){}finally{close();}
    }
    private byte[] upgrade(InputStream in)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();int tail=0;
        while(bytes.size()<12288){
            int v=in.read();if(v<0)return null;
            bytes.write(v);tail=(tail<<8)|v;if(tail!=0x0d0a0d0a)continue;
            byte[] raw=bytes.toByteArray();String[] head=new String(raw,StandardCharsets.US_ASCII).split("\\r\\n");
            if(head.length<3||!head[0].startsWith("GET / "))return null;
            boolean found=false;
            for(String line:head){
                int p=line.indexOf(':');if(p<1)continue;
                String key=line.substring(0,p);
                if(key.equalsIgnoreCase("Origin"))return null;
                if(key.equalsIgnoreCase("Authorization")){
                    if(found||!MessageDigest.isEqual(line.substring(p+1).trim().getBytes(StandardCharsets.US_ASCII),("Bearer "+token).getBytes(StandardCharsets.US_ASCII)))return null;
                    found=true;
                }
            }
            return found?raw:null;
        }
        return null;
    }
    private static void transfer(InputStream in,OutputStream out)throws IOException{
        byte[] buf=new byte[32768];int n;
        while((n=in.read(buf))!=-1){out.write(buf,0,n);out.flush();}
    }
    public synchronized void close(){
        if(!closed.compareAndSet(false,true))return;
        try{listener.close();}catch(IOException ignored){}
        try{if(connection!=null)connection.close();}catch(IOException ignored){}
        if(!freezing&&vm.isAlive())vm.destroyForcibly();
    }
}
