package dev.insaneapi.client;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends spawner alerts to the user's own Discord webhook (URL from config,
 * saved in the menu). Async single-thread sender with pacing for Discord's
 * webhook rate limit (5 requests / 2 seconds per webhook) and one retry
 * on HTTP 429. Deduped per spawner position for the process lifetime.
 */
public final class DiscordSender {

    private static final Logger LOGGER = LoggerFactory.getLogger("InsaneApi");
    private static final Pattern RETRY_AFTER = Pattern.compile("\"retry_after\"\\s*:\\s*([0-9.]+)");

    private final ModConfig config;
    private final HttpClient http;
    private final ExecutorService exec;
    private final Set<String> sent = ConcurrentHashMap.newKeySet();
    private long lastSendMs = 0; // single sender thread only

    public DiscordSender(ModConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "insaneapi-discord");
            t.setDaemon(true);
            return t;
        });
    }

    public static boolean isValidWebhook(String url) {
        return url != null && (url.startsWith("https://discord.com/api/webhooks/")
                || url.startsWith("https://discordapp.com/api/webhooks/"));
    }

    public void spawnerFound(String dimension, int x, int y, int z,
                             String entityId, String entityName, String server) {
        if (!enabled()) return;
        if (!typeEnabled(entityId, entityName)) return;
        String key = dimension + "|" + x + "|" + y + "|" + z;
        if (!sent.add(key)) return;
        String type = entityName != null ? entityName : "Monster";
        String title = entityId != null ? type + " Spawner Detected" : type + " Detected";
        String body = buildEmbed(title, colorFor(entityId, entityName),
                dimension, x, y, z, entityId, type, server);
        exec.execute(() -> sendBody(body));
    }

    /** Sends a one-off test message so the user can confirm the webhook works. */
    public void testMessage() {
        if (!enabled()) return;
        exec.execute(() -> send("InsaneApi: Discord webhook connected ✓"));
    }

    private static int colorFor(String entityId, String entityName) {
        if (entityId != null) {
            String e = entityId.toLowerCase();
            if (e.contains("skeleton")) return 0xFF3333;
            if (e.contains("zombie")) return 0x57F287;
            if (e.contains("spider")) return 0x99AAB5;
        }
        return 0x5865F2;
    }

    private static void embedField(StringBuilder sb, String name, String value) {
        sb.append("{\"name\":\"").append(escape(name))
                .append("\",\"value\":\"").append(escape(value))
                .append("\",\"inline\":true}");
    }

    private static String buildEmbed(String title, int color, String dimension,
                                     int x, int y, int z, String entityId, String type, String server) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"embeds\":[{");
        sb.append("\"title\":\"").append(escape(title)).append("\",");
        sb.append("\"color\":").append(color).append(",");
        sb.append("\"fields\":[");
        embedField(sb, "Type", entityId != null ? type + " (" + entityId + ")" : type);
        sb.append(",");
        embedField(sb, "Dimension", dimension);
        sb.append(",");
        embedField(sb, "Coordinates", x + ", " + y + ", " + z);
        sb.append(",");
        embedField(sb, "Chunk", (x >> 4) + ", " + (z >> 4));
        if (server != null) {
            sb.append(",");
            embedField(sb, "Server", server);
        }
        sb.append("],");
        sb.append("\"footer\":{\"text\":\"InsaneApi\"}");
        sb.append("}]}");
        return sb.toString();
    }

    public void sessionSummary(String server, int spawnerCount, String fileName) {
        if (!enabled()) return;
        String text = "InsaneApi session finished\nServer: " + server
                + "\nSpawners: " + spawnerCount
                + "\nFile: " + fileName;
        exec.execute(() -> send(text));
    }

    private boolean enabled() {
        return isValidWebhook(config.discordWebhookUrl);
    }

    private boolean typeEnabled(String entityId, String entityName) {
        if (entityId == null) {
            boolean trial = entityName != null && entityName.contains("Trial");
            return trial ? config.discordTrial
                    : (config.discordSkeleton || config.discordZombie || config.discordSpider);
        }
        String e = entityId.toLowerCase();
        if (e.contains("skeleton")) return config.discordSkeleton;
        if (e.contains("zombie")) return config.discordZombie;
        if (e.contains("spider")) return config.discordSpider;
        return config.discordSkeleton || config.discordZombie || config.discordSpider
                || config.discordTrial;
    }

    private void send(String text) {
        sendBody("{\"content\":\"" + escape(text) + "\"}");
    }

    private void sendBody(String body) {
        String url = config.discordWebhookUrl == null ? "" : config.discordWebhookUrl.trim();
        if (!isValidWebhook(url)) return;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                pace();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                int code = resp.statusCode();
                if (code == 429 && attempt < 2) {
                    Thread.sleep(Math.min(retryAfterMs(resp.body()), 10000));
                    continue;
                }
                if (code < 200 || code >= 300) {
                    LOGGER.warn("InsaneApi: discord send HTTP {} {}", code, resp.body());
                }
                return;
            } catch (Throwable t) {
                LOGGER.warn("InsaneApi: discord send failed", t);
                return;
            }
        }
    }

    private void pace() throws InterruptedException {
        long now = System.currentTimeMillis();
        long wait = 420L - (now - lastSendMs);
        if (wait > 0) Thread.sleep(wait);
        lastSendMs = System.currentTimeMillis();
    }

    private static long retryAfterMs(String body) {
        try {
            Matcher m = RETRY_AFTER.matcher(body == null ? "" : body);
            if (m.find()) {
                double sec = Double.parseDouble(m.group(1));
                return (long) (sec * 1000) + 100;
            }
        } catch (Throwable ignored) {
        }
        return 2100;
    }

    private static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    public void close() {
        exec.shutdown();
    }
}
