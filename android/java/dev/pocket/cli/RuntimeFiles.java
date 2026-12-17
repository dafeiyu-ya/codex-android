package dev.pocket.cli;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Enumeration;
import java.security.KeyStore;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Only read executables installed by the package manager. No writable executable copies. */
final class RuntimeFiles {
    final File binary, bwrap, base, home, cwd, tools, tmp;
    final String shell, path;
    private File roots;

    RuntimeFiles(File libs, File data, String sh, String systemPath) {
        binary = new File(libs, "libcodex.so");
        bwrap = new File(libs, "libbwrap.so");
        base = data;
        home = new File(data, "h");
        cwd = new File(data, "demo");
        tools = new File(data, "bin");
        tmp = new File(data, "tmp");
        shell = sh;
        path = systemPath;
    }

    static void verify(File file, String digest) throws Exception {
        if (!file.isFile() || !file.canExecute()) throw new IOException(file.getName() + " 不存在或不可执行");
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file.toPath())) {
            byte[] buf = new byte[131072];
            int n;
            while ((n = in.read(buf)) > 0) h.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : h.digest()) hex.append(Integer.toHexString((b & 255) + 256).substring(1));
        if (!digest.contentEquals(hex)) throw new IOException(file.getName() + " SHA-256 不一致，已拒绝启动");
    }

    void prepare() throws Exception {
        verify(binary, Pins.CODEX);
        verify(bwrap, Pins.BWRAP);
        for (File dir : new File[]{home, new File(home, ".codex"), cwd, tools, tmp}) {
            Files.createDirectories(dir.toPath());
        }
        // Android package updates change the native library directory.
        Path link = new File(tools, "bwrap").toPath();
        Files.deleteIfExists(link);
        Files.createSymbolicLink(link, bwrap.toPath());
        Path sample = new File(cwd, "sample.txt").toPath();
        if (!Files.exists(sample)) {
            Files.write(sample, "Pocket CLI / Android\n2 + 3 = 5\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    // Linux musl cannot discover Android's system roots. Never add user-installed CAs.
    int androidRoots() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidCAStore");
        store.load(null, null);
        Enumeration<String> keys = store.aliases();
        StringBuilder pem = new StringBuilder();
        int count = 0;
        while (keys.hasMoreElements()) {
            String alias = keys.nextElement();
            if (!alias.startsWith("system:")) continue;
            byte[] der = store.getCertificate(alias).getEncoded();
            pem.append("-----BEGIN CERTIFICATE-----\n")
               .append(Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(der))
               .append("\n-----END CERTIFICATE-----\n");
            count++;
        }
        if (count == 0) throw new IOException("未取得 Android 系统根证书");
        roots = new File(base, "system.pem");
        Files.write(roots.toPath(), pem.toString().getBytes(StandardCharsets.US_ASCII));
        return count;
    }

    ProcessBuilder command(String... args) {
        ArrayList<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(cwd);
        Map<String, String> env = pb.environment();
        env.clear();
        env.put("HOME", home.getAbsolutePath());
        env.put("CODEX_HOME", new File(home, ".codex").getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("SHELL", shell);
        env.put("LANG", "C.UTF-8");
        env.put("PATH", tools.getAbsolutePath() + ":" + path);
        if (roots != null) env.put("SSL_CERT_FILE", roots.getAbsolutePath());
        return pb;
    }

    void version() throws Exception {
        Process p = command("--version").start();
        try {
            if (!p.waitFor(12, TimeUnit.SECONDS)) throw new IOException("--version 超时");
            if (p.exitValue() != 0) throw new IOException("--version 退出码 " + p.exitValue());
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[128];
                int n = in.read(buf);
                if (n < 1 || !("codex-cli " + Pins.VERSION).equals(new String(buf, 0, n, StandardCharsets.UTF_8).trim()))
                    throw new IOException("CLI 版本不符");
            }
        } finally {
            if (p.isAlive()) p.destroyForcibly();
        }
    }
}
