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
import java.net.UnknownHostException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** Opt-in DNS aid for musl without resolv.conf. Terminate CONNECT, never TLS. No HTTP fallback. */
final class LocalDnsTunnel implements Closeable {
    private final ServerSocket listener;
    private final Semaphore slots = new Semaphore(8);
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final String password;
    private volatile String state="尚无连接";
    String status(){return state;}
    void apply(Map<String,String> env) {
        env.put("HTTPS_PROXY",endpoint());env.put("https_proxy",endpoint());
        env.put("NO_PROXY","localhost,127.0.0.1,::1");env.put("no_proxy",env.get("NO_PROXY"));
    }
    private final byte[] authorization;
    LocalDnsTunnel() throws IOException {
        byte[] secret = new byte[32]; new SecureRandom().nextBytes(secret);
        password = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        String expected = "Basic " + Base64.getEncoder().encodeToString(ascii("app:" + password));
        authorization = ascii(expected);
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        new Thread(this::listen, "dns-accept").start();
    }
    static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }
    String endpoint() { return "http://app:" + password + "@127.0.0.1:" + listener.getLocalPort(); }
    private void listen() {
        try {
            while (!listener.isClosed()) {
                Socket client = listener.accept();
                if (!slots.tryAcquire()) { client.close(); continue; }
                active.add(client);
                new Thread(() -> serve(client), "dns-connect").start();
            }
        } catch (IOException stopped) { close(); }
    }
    static String allowed(String header, byte[] expected) {
        String[] lines = header.split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length != 3 || !first[0].equals("CONNECT") || !first[2].equals("HTTP/1.1")) return null;
        String target = first[1];
        if (!target.equals("auth.openai.com:443") && !target.equals("chatgpt.com:443") && !target.equals("api.openai.com:443")) return null;
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).equalsIgnoreCase("Proxy-Authorization")
                    && MessageDigest.isEqual(ascii(line.substring(colon + 1).trim()), expected))
                return target.substring(0, target.indexOf(':'));
        }
        return null;
    }
    interface Dial { Socket connect(InetAddress address,int timeout) throws IOException; }
    static Socket connectPublic(InetAddress[] answers, Dial dial) throws IOException {
        ArrayDeque<InetAddress> v4=new ArrayDeque<>(), v6=new ArrayDeque<>();
        for(InetAddress a:answers) {
            byte[] bytes=a.getAddress();
            if(a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress() || a.isMulticastAddress()
                    || a.isSiteLocalAddress() || (bytes.length==16 && (bytes[0]&254)==252)
                    || (bytes.length==4 && (bytes[0]==0 || (bytes[0]&255)>=224
                    || (bytes[0]==100 && (bytes[1]&192)==64))))continue;
            (bytes.length==4?v4:v6).add(a);
        }
        if(v4.isEmpty() && v6.isEmpty())throw new UnknownHostException("no public address");
        boolean ipv6=answers[0].getAddress().length==16;
        IOException last=new SocketTimeoutException();
        long deadline=System.nanoTime()+8_000_000_000L;
        while(!v4.isEmpty()||!v6.isEmpty()) {
            int left=(int)((deadline-System.nanoTime())/1_000_000L);
            if(left<=0)break;
            InetAddress address=(v4.isEmpty() || (ipv6&&!v6.isEmpty())) ? v6.remove() : v4.remove();
            ipv6=!ipv6;
            try {return dial.connect(address,v4.isEmpty()&&v6.isEmpty()?left:Math.min(1800,left));}
            catch(IOException e){last=e;}
        }
        throw last;
    }
    private Socket connect(InetAddress a,int timeout) throws IOException {
        Socket s=new Socket();active.add(s);
        try {
            if(listener.isClosed())throw new IOException("closed");
            s.connect(new InetSocketAddress(a,443),timeout);return s;
        }catch(IOException|RuntimeException e){active.remove(s);dispose(s);throw e;}
    }
    private void serve(Socket client) {
        Socket remote=null;
        try(Socket c=client){
            if(listener.isClosed())return;
            c.setSoTimeout(3500);
            InputStream input=c.getInputStream();
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            int tail=0;
            while(tail!=0x0d0a0d0a) {
                int b=input.read();if(b<0||buf.size()>4096)return;
                buf.write(b);tail=(tail<<8)|b;
            }
            String host=allowed(buf.toString("US-ASCII"),authorization);
            if(host==null){c.getOutputStream().write(ascii("HTTP/1.1 403 Forbidden\r\n\r\n"));return;}
            try {
                state="正在解析";
                remote=connectPublic(InetAddress.getAllByName(host),this::connect);
            }catch(IOException | SecurityException ex){
                state=ex instanceof UnknownHostException?"系统未返回可用的公网地址":ex instanceof SocketTimeoutException?"TCP 建连超时":"TCP 建连失败";
                c.getOutputStream().write(ascii("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n"));return;
            }
            Socket upstream=remote;
            state="TCP 已连接，TLS 由 Codex 验证";
            c.setSoTimeout(300000);upstream.setSoTimeout(300000);
            c.getOutputStream().write(ascii("HTTP/1.1 200 Connection Established\r\n\r\n"));
            new Thread(()->copy(c,upstream),"dns-send").start();
            copy(upstream,c);
        }catch(IOException ignored){ /* disconnect */ }
        finally{if(remote!=null){dispose(remote);active.remove(remote);}active.remove(client);slots.release();}
    }
    private static void copy(Socket source, Socket target) {
        try {
            byte[] buf = new byte[16384];
            InputStream in = source.getInputStream(); OutputStream out = target.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            target.shutdownOutput();
        } catch (IOException ignored) { dispose(target); }
    }
    private static void dispose(Closeable c) {
        try { c.close(); } catch (IOException ignored) { /* already closing */ }
    }
    @Override public void close() { dispose(listener); for (Socket s : active) dispose(s); }
}
