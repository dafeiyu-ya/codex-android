package dev.pocket.cli;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.pocket.cli.Wire.obj;

/** One disposable, app-generated test file. Neither the model nor a prompt can choose a path. */
final class SampleRead implements AutoCloseable {
    static final String NAME = "pocket_read_sample";
    private final Path path;
    private final String expected;
    private boolean requested, delivered, matched;

    static JSONObject spec() {
        return obj("type", "function", "name", NAME, "deferLoading", false,
            "description", "Read the Android app's temporary test file. Only use when the user explicitly requests pocket_read_sample. No arguments.",
            "inputSchema", obj("type", "object", "properties", obj(), "additionalProperties", false, "required", new JSONArray()));
    }

    SampleRead(File demo) throws IOException {
        expected = "POCKET-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        path = Files.createTempFile(demo.toPath(), "read-check-", ".txt");
        try {
            Files.write(path, expected.getBytes(StandardCharsets.US_ASCII), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) { close(); throw ex; }
    }

    boolean accept(JSONObject p, String thread, String turn) {
        if (requested || p == null || turn.isEmpty() || thread.isEmpty()) return false;
        JSONObject args = p.optJSONObject("arguments");
        if (!NAME.equals(p.optString("tool")) || !p.isNull("namespace") || args == null || args.length() != 0
                || !thread.equals(p.optString("threadId")) || !turn.equals(p.optString("turnId"))
                || p.optString("callId", "").isEmpty() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
        requested = true;
        return true;
    }

    JSONObject readParams() { return obj("path", path.toAbsolutePath().toString()); }

    // Only return bytes actually read by the original App Server, never the expected text as a fallback.
    String validate(JSONObject result) {
        if (!requested || delivered || result == null) return null;
        String encoded = result.optString("dataBase64", "");
        if (encoded.length() > 64) return null;
        try {
            String actual = new String(Base64.getDecoder().decode(encoded), StandardCharsets.US_ASCII);
            if (!expected.equals(actual)) return null;
            delivered = true;
            return actual;
        } catch (IllegalArgumentException malformed) { return null; }
    }

    static JSONObject response(Object id, String text) {
        JSONObject body = obj("type", "inputText", "text", text == null ? "Test file unavailable for this request." : text);
        return obj("id", id, "result", obj("success", text != null, "contentItems", new JSONArray().put(body)));
    }

    void observe(JSONObject item) {
        if (delivered && item != null && "agentMessage".equals(item.optString("type")))
            matched = expected.equals(item.optString("text").trim());
    }

    boolean verified() { return requested && delivered && matched; }

    String outcome() {
        if (!requested) return "未收到有效的工具调用";
        if (!delivered) return "文件读取未成功";
        return matched ? "本机文件与模型回复一致" : "已读取文件，模型未原样返回";
    }
    @Override public void close() {
        try { Files.deleteIfExists(path); } catch (IOException ignored) { /* Non-sensitive test fixture, private app storage only. */ }
    }
}
