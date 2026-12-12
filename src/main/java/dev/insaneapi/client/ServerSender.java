package dev.insaneapi.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.insaneapi.core.ModConfig;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends detected spawners to the user's own panel/server API (the same way
 * {@link DiscordSender} sends them to a Discord webhook, but the URL is the
 * user's panel base URL and can be changed at any time in the menu).
 *
 * <p>Endpoint contract: {@code POST {serverUrl}/api/spawner/report}
 * <pre>
 * {
 *   "source": "insaneapi",
 *   "server": "play.example.net",
 *   "dimension": "overworld",
 *   "spawners": [ { "x": 12, "y": 34, "z": 56, "type": "Zombie",
 *                   "entity": "minecraft:zombie", "chunk": [0, 3] } ]
 * }
 * </pre>
 * Async single-thread sender, batched and paced, one retry on 429.
 */
public final class ServerSender {
    private static final Logger LOGGER = LoggerFactory.getLogger("InsaneApi");
    /** Spawners per request - keeps the body small and the panel happy. */
    private static final int BATCH = 25;

    private final ModConfig config;
    private final HttpClient http;
    private final ExecutorService exec;
    private final Set<String> sent = ConcurrentHashMap.newKeySet();
    private final JsonArray queue = new JsonArray();
    private long lastSendMs = 0; // single sender thread only

    public ServerSender(ModConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "insaneapi-server");
            t.setDaemon(true);
            return t;
        });
    }

    /** True when the user typed something that looks like an http(s) URL. */
    public static boolean isValidServerUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase();
        return u.startsWith("http://") || u.startsWith("https://");
    }

    /** Normalised base URL: no trailing slash, no duplicated /api suffix. */
    public static String normalise(String url) {
        if (!isValidServerUrl(url)) return "";
        String u = url.trim();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);   // drop ?key=... (kept separately)
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/api/spawner/report")) {
            u = u.substring(0, u.length() - "/api/spawner/report".length());
        }
        return u;
    }

    /** Extract ?key=... / &key=... from the URL, so one box holds everything. */
    public static String keyFromUrl(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return "";
        for (String part : url.substring(q + 1).split("&")) {
            if (part.length() > 4 && (part.startsWith("key=") || part.startsWith("apiKey="))) {
                try { return java.net.URLDecoder.decode(part.substring(part.indexOf('=') + 1), "UTF-8"); }
                catch (Exception e) { return part.substring(part.indexOf('=') + 1); }
            }
        }
        return "";
    }

    public static String reportUrl(String url) {
        String base = normalise(url);
        return base.isEmpty() ? "" : base + "/api/spawner/report";
    }

    private boolean enabled() {
        return config.serverSendSpawners && isValidServerUrl(config.serverUrl);
    }

    /**
     * Queue one detected spawner. Deduped per position for the process
     * lifetime, exactly like the Discord alerts.
     */
    public void spawnerFound(String dimension, int x, int y, int z,
                             String entityId, String entityName, String server) {
        if (!enabled()) return;
        String key = dimension + "|" + x + "|" + y + "|" + z;
        if (!sent.add(key)) return;
        JsonObject o = new JsonObject();
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        if (entityId != null) o.addProperty("entity", entityId);
        if (entityName != null) o.addProperty("type", entityName);
        JsonArray chunk = new JsonArray();
        chunk.add(x >> 4);
        chunk.add(z >> 4);
        o.add("chunk", chunk);
        synchronized (queue) {
            queue.add(o);
        }
        exec.execute(this::flush);
    }

    /** POSTs everything queued so far, in batches of {@link #BATCH}. */
    private void flush() {
        while (true) {
            JsonArray batch;
            synchronized (queue) {
                if (queue.isEmpty()) return;
                int take = Math.min(BATCH, queue.size());
                batch = new JsonArray();
                for (int i = 0; i < take; i++) batch.add(queue.remove(0));
            }
            post(batch);
        }
    }

    private void post(JsonArray batch) {
        String url = reportUrl(config.serverUrl);
        if (url.isEmpty()) return;
        JsonObject body = new JsonObject();
        body.addProperty("source", "insaneapi");
        body.addProperty("dimension", "overworld");
        body.add("spawners", batch);
        String json = body.toString();
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                pace();
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(json));
                String key = ServerSender.keyFromUrl(config.serverUrl);
                if (key.isEmpty()) key = config.serverApiKey == null ? "" : config.serverApiKey.trim();
                if (!key.isEmpty()) b.header("X-Api-Key", key);
                HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
                int code = resp.statusCode();
                if (code == 429 && attempt < 2) {
                    Thread.sleep(2100);
                    continue;
                }
                if (code < 200 || code >= 300) {
                    LOGGER.warn("InsaneApi: server report HTTP {} {}", code, resp.body());
                }
                return;
            } catch (Throwable t) {
                LOGGER.warn("InsaneApi: server report failed: {}", t.toString());
                return;
            }
        }
    }

    private void pace() throws InterruptedException {
        long now = System.currentTimeMillis();
        long wait = 250L - (now - lastSendMs);
        if (wait > 0) Thread.sleep(wait);
        lastSendMs = System.currentTimeMillis();
    }

    /**
     * Sends a one-off test POST so the user can confirm the panel URL + key
     * work. Returns a human readable result (the caller prints it in chat):
     * a silent early-return used to make the button look dead.
     */
    public java.util.concurrent.CompletableFuture<String> testMessage() {
        java.util.concurrent.CompletableFuture<String> out = new java.util.concurrent.CompletableFuture<>();
        String url = reportUrl(config.serverUrl);
        if (url.isEmpty()) {
            out.complete("no server URL set - paste one first (it must start with http:// or https://)");
            return out;
        }
        exec.execute(() -> {
            JsonObject body = new JsonObject();
            body.addProperty("source", "insaneapi-test");
            body.add("spawners", new JsonArray());
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
                String key = ServerSender.keyFromUrl(config.serverUrl);
                if (key.isEmpty()) key = config.serverApiKey == null ? "" : config.serverApiKey.trim();
                if (!key.isEmpty()) b.header("X-Api-Key", key);
                HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
                String text = resp.body() == null ? "" : resp.body().trim();
                if (text.length() > 160) text = text.substring(0, 160) + "...";
                String verdict = resp.statusCode() == 200
                        ? "OK"
                        : (resp.statusCode() == 401 ? "WRONG API KEY" : "HTTP " + resp.statusCode());
                String msg = verdict + " - " + url + (text.isEmpty() ? "" : " -> " + text)
                        + (config.serverSendSpawners ? "" : "  [note: 'Send Spawners' is OFF, so nothing else will upload]");
                LOGGER.info("InsaneApi: server test {} -> HTTP {}", url, resp.statusCode());
                out.complete(msg);
            } catch (Throwable t) {
                LOGGER.warn("InsaneApi: server test failed: {}", t.toString());
                out.complete("FAILED - " + t.getClass().getSimpleName() + ": " + t.getMessage() + " (" + url + ")");
            }
        });
        return out;
    }

    public void close() {
        exec.shutdown();
    }
}
