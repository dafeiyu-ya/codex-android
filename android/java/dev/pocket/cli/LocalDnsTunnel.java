package dev.pocket.cli;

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
    private void serve(Socket client) {
        Socket remote = new Socket(); active.add(remote);
        try (Socket c = client; Socket upstream = remote) {
            if (listener.isClosed()) return;
            c.setSoTimeout(3500);
            InputStream input = c.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int tail = 0;
            while (tail != 0x0d0a0d0a) {
                int b = input.read();
                if (b < 0 || buf.size() > 4096) return;
                buf.write(b); tail = (tail << 8) | b;
            }
            String host = allowed(buf.toString("US-ASCII"), authorization);
            if (host == null) { c.getOutputStream().write(ascii("HTTP/1.1 403 Forbidden\r\n\r\n")); return; }
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress() || a.isMulticastAddress()
                        || a.isSiteLocalAddress() || (a.getAddress().length == 16 && (a.getAddress()[0] & 0xfe) == 0xfc)) continue;
                upstream.connect(new InetSocketAddress(a,443), 12000); break;
            }
            if (!upstream.isConnected()) return;
            c.setSoTimeout(300000); upstream.setSoTimeout(300000);
            c.getOutputStream().write(ascii("HTTP/1.1 200 Connection Established\r\n\r\n"));
            new Thread(() -> copy(c, upstream), "dns-send").start();
            copy(upstream, c);
        } catch (IOException ignored) { /* The CLI owns retries and TLS error reporting. */ }
        finally { active.remove(client); active.remove(remote); slots.release(); }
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
