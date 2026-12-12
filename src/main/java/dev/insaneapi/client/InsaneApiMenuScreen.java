package dev.insaneapi.client;

import dev.insaneapi.core.IndexStore;
import dev.insaneapi.core.ModConfig;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else {
/*import net.minecraft.client.gui.GuiGraphics;
*///?}
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * InsaneApi menu (English UI). Opened with the configured keybind
 * (Left Shift or Right Shift by default). All display text is in English.
 */
public final class InsaneApiMenuScreen extends Screen {

    private static final NumberFormat NUM = NumberFormat.getInstance(Locale.US);

    private final RecordEngine engine;
    private final ModConfig config;
    private final IndexStore index;
    private EditBox webhookBox;
    private EditBox serverUrlBox;

    public InsaneApiMenuScreen(RecordEngine engine, ModConfig config, IndexStore index) {
        super(Component.literal("InsaneApi"));
        this.engine = engine;
        this.config = config;
        this.index = index;
    }

    @Override
    protected void init() {
        clearWidgets();
        int bw = 200;
        int x = width / 2 - 204;
        int x2 = width / 2 + 4;
        int rows = 8;
        int availTop = 132;
        int availBottom = height - 28;
        int availH = Math.max(0, availBottom - availTop);
        int step = Math.max(18, Math.min(24, availH / rows));
        int btnH = Math.max(16, step - 4);
        int blockH = rows * step + 6;
        int y = availTop + Math.max(0, (availH - blockH) / 2);
        int y2 = y;

        Button startStop = Button.builder(Component.literal(
                        engine.isRecording() ? "Stop & Save" : "Start Recording"),
                b -> {
                    if (engine.isRecording()) engine.stopRecording();
                    else engine.startRecording();
                    refresh();
                })
                .bounds(x, y, bw, btnH)
                .build();
        startStop.active = engine.isRecording() || minecraft.level != null;
        addRenderableWidget(startStop);
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Mode: " + capitalize(config.mode)),
                b -> {
                    config.mode = switch (config.mode) {
                        case "palette" -> "detailed";
                        case "detailed" -> "filtered";
                        default -> "palette";
                    };
                    config.saveQuietly();
                    refresh();
                }).bounds(x, y, bw, btnH).build());
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Live Feed: " + onOff(config.liveFeed)),
                b -> {
                    config.liveFeed = !config.liveFeed;
                    config.saveQuietly();
                    refresh();
                }).bounds(x, y, bw, btnH).build());
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Re-verify Covered Chunks: " + onOff(config.reverifyCovered)),
                b -> {
                    config.reverifyCovered = !config.reverifyCovered;
                    config.saveQuietly();
                    refresh();
                }).bounds(x, y, bw, btnH).build());
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Include Block Entities: " + onOff(config.includeBlockEntities)),
                b -> {
                    config.includeBlockEntities = !config.includeBlockEntities;
                    config.saveQuietly();
                    refresh();
                }).bounds(x, y, bw, btnH).build());
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Feed Mode: " + feedModeLabel()),
                b -> {
                    config.feedMode = switch (config.feedMode == null ? "all" : config.feedMode) {
                        case "all" -> "chunks";
                        case "chunks" -> "chunks_spawners";
                        default -> "all";
                    };
                    config.saveQuietly();
                    refresh();
                }).bounds(x, y, bw, btnH).build());
        y += step;

        addRenderableWidget(Button.builder(Component.literal("Discord Skeleton Spawners: " + onOff(config.discordSkeleton)),
                b -> {
                    config.discordSkeleton = !config.discordSkeleton;
                    config.saveQuietly();
                    refresh();
                }).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Discord Zombie Spawners: " + onOff(config.discordZombie)),
                b -> {
                    config.discordZombie = !config.discordZombie;
                    config.saveQuietly();
                    refresh();
                }).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Discord Spider Spawners: " + onOff(config.discordSpider)),
                b -> {
                    config.discordSpider = !config.discordSpider;
                    config.saveQuietly();
                    refresh();
                }).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Discord Trial Spawners: " + onOff(config.discordTrial)),
                b -> {
                    config.discordTrial = !config.discordTrial;
                    config.saveQuietly();
                    refresh();
                }).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        webhookBox = new EditBox(font, x2, y2, bw, btnH, Component.literal("Discord webhook"));
        webhookBox.setMaxLength(512);
        webhookBox.setValue(config.discordWebhookUrl == null ? "" : config.discordWebhookUrl);
        webhookBox.setHint(Component.literal("Paste Discord webhook URL"));
        addRenderableWidget(webhookBox);
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Save Discord Webhook"),
                b -> saveWebhook()).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Paste & Save from Clipboard"),
                b -> saveWebhookFromClipboard()).bounds(x2, y2, bw, btnH).build());
        y2 += step;
        // ---- panel / server API (changeable at any time, any server) ----
        serverUrlBox = new EditBox(font, x2, y2, bw, btnH, Component.literal("Server URL"));
        serverUrlBox.setMaxLength(512);
        serverUrlBox.setValue(config.serverUrl == null ? "" : config.serverUrl);
        serverUrlBox.setHint(Component.literal("http://host:3995/api/spawner/report?key=YOUR_KEY"));
        addRenderableWidget(serverUrlBox);
        y2 += step;
        // the API key now travels inside the Server URL (?key=...), no second box
        addRenderableWidget(Button.builder(Component.literal("Save Server URL"),
                b -> saveServer()).bounds(x2, y2, bw, btnH).build());
        y2 += step;
        addRenderableWidget(Button.builder(
                Component.literal("Send Spawners to Server: " + onOff(config.serverSendSpawners)),
                b -> {
                    config.serverSendSpawners = !config.serverSendSpawners;
                    config.saveQuietly();
                    refresh();
                }).bounds(x2, y2, bw, btnH).build());
        y2 += step;
        addRenderableWidget(Button.builder(Component.literal("Test Server Connection"),
                b -> testServer()).bounds(x2, y2, bw, btnH).build());
        y2 += step;

        addRenderableWidget(Button.builder(Component.literal("Export Snapshot"),
                b -> engine.exportSnapshot())
                .bounds(x, y, bw, btnH).build());
        y += step;

        y += 6;
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(x, y, bw, btnH).build());
    }

    private String feedModeLabel() {
        String m = config.feedMode == null ? "all" : config.feedMode;
        return switch (m) {
            case "chunks" -> "Chunks only";
            case "chunks_spawners" -> "Chunks + Spawners";
            default -> "All";
        };
    }

    private void saveWebhookFromClipboard() {
        String v = "";
        try {
            String clip = minecraft.keyboardHandler.getClipboard();
            if (clip != null) v = clip.trim();
        } catch (Throwable ignored) {
        }
        if (v.isEmpty()) {
            chatFeedback("InsaneApi: clipboard is empty — copy the webhook URL first");
            return;
        }
        if (!DiscordSender.isValidWebhook(v)) {
            chatFeedback("InsaneApi: invalid Discord webhook URL in clipboard");
            return;
        }
        config.discordWebhookUrl = v;
        config.saveQuietly();
        if (webhookBox != null) webhookBox.setValue(v);
        engine.testDiscord();
        chatFeedback("InsaneApi: Discord webhook saved");
    }

    private void saveWebhook() {
        String v = webhookBox.getValue() == null ? "" : webhookBox.getValue().trim();
        if (!v.isEmpty() && !DiscordSender.isValidWebhook(v)) {
            chatFeedback("InsaneApi: invalid Discord webhook URL");
            return;
        }
        config.discordWebhookUrl = v;
        config.saveQuietly();
        engine.testDiscord();
        chatFeedback(v.isEmpty()
                ? "InsaneApi: Discord webhook cleared (alerts off)"
                : "InsaneApi: Discord webhook saved");
    }

    private void saveServer() {
        String url = serverUrlBox.getValue() == null ? "" : serverUrlBox.getValue().trim();
        if (!url.isEmpty() && !ServerSender.isValidServerUrl(url)) {
            chatFeedback("InsaneApi: server URL must start with http:// or https://");
            return;
        }
        // the key travels inside the URL: ...?key=YOUR_KEY
        config.serverUrl = url;
        config.serverApiKey = ServerSender.keyFromUrl(url);
        // a saved URL means "yes, talk to this panel" - never leave the send
        // switch silently off, that is what made a correct URL upload nothing
        if (!url.isEmpty()) config.serverSendSpawners = true;
        config.saveQuietly();
        if (serverUrlBox != null) serverUrlBox.setValue(ServerSender.normalise(url));
        chatFeedback(url.isEmpty()
                ? "InsaneApi: server URL cleared (panel sync off)"
                : "InsaneApi: server URL saved -> " + ServerSender.reportUrl(url)
                  + "  [key from URL: " + (config.serverApiKey.isEmpty() ? "none" : "yes") + "]");
    }

    private void testServer() {
        String url = serverUrlBox.getValue() == null ? "" : serverUrlBox.getValue().trim();
        if (!ServerSender.isValidServerUrl(url)) {
            chatFeedback("InsaneApi: enter a server URL first");
            return;
        }
        config.serverUrl = url;
        config.serverApiKey = ServerSender.keyFromUrl(config.serverUrl);
        config.serverSendSpawners = true;
        config.saveQuietly();
        chatFeedback("InsaneApi: testing " + ServerSender.reportUrl(url) + " ...");
        engine.testServer().thenAccept(reply -> {
            try {
                net.minecraft.client.Minecraft.getInstance().execute(
                        () -> chatFeedback("InsaneApi: server -> " + reply));
            } catch (Throwable ignored) {
                chatFeedback("InsaneApi: server -> " + reply);
            }
        });
    }

    private void chatFeedback(String message) {
        if (minecraft.player == null) return;
        //? if >=26.1 {
        minecraft.player.sendSystemMessage(Component.literal(message));
        //?} else {
        /*minecraft.player.displayClientMessage(Component.literal(message), false);
        *///?}
    }

    private void refresh() {
        clearWidgets();
        init();
    }

    private static String onOff(boolean v) {
        return v ? "ON" : "OFF";
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    //? if >=26.1 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        drawTexts(graphics);
    }
    //?} else {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.render(graphics, mouseX, mouseY, delta);
        drawTexts(graphics);
    }
    *///?}

    //? if >=26.1 {
    private void drawTexts(GuiGraphicsExtractor graphics) {
    //?} else {
    /*private void drawTexts(GuiGraphics graphics) {
    *///?}

        centeredAt(graphics, title.getString(), width / 2, 14, 0xFFFFFF);

        // Build status lines first so the panel can be sized to fit them.
        List<String> lines = new java.util.ArrayList<>();
        List<Integer> lineColors = new java.util.ArrayList<>();

        String status;
        int statusColor;
        if (engine.isRecording()) {
            status = "Status: Recording — " + engine.currentFileName();
            statusColor = 0xFFAA00;
        } else if (minecraft.level == null) {
            status = "Status: Join a world or server to start recording.";
            statusColor = 0xAAAAAA;
        } else {
            status = "Status: Idle";
            statusColor = 0xAAAAAA;
        }
        lines.add(status);
        lineColors.add(statusColor);

        if (engine.statChunks() > 0) {
            lines.add("This session: " + NUM.format(engine.statChunks()) + " chunks · "
                    + NUM.format(engine.statBlocks()) + " blocks");
            lineColors.add(0xAAAAAA);
        }

        if (minecraft.level != null) {
            String ident = RecordEngine.serverIdentity(minecraft);
            String dim = RecordEngine.dimensionId(minecraft.level);
            String cov = index.coverageLine(ident, dim);
            lines.add(cov == null ? "Coverage: none yet for this server/dimension." : "Covered: " + cov);
            lineColors.add(0xAAAAAA);
        }

        lines.add(config.discordWebhookUrl != null && DiscordSender.isValidWebhook(config.discordWebhookUrl)
                ? "Discord webhook: saved ✓" : "Discord webhook: not set");
        lineColors.add(0xAAAAAA);

        lines.add("Only server-loaded chunks are recorded. Covered chunks are skipped");
        lineColors.add(0x777777);
        lines.add("unless Re-verify is ON (changed chunks are then re-recorded).");
        lineColors.add(0x777777);

        String identForList = minecraft.level != null ? RecordEngine.serverIdentity(minecraft) : null;
        List<IndexStore.Recording> recs = index.recordingsFor(identForList);
        if (!recs.isEmpty()) {
            lines.add("");
            lineColors.add(0xFFFFFF);
            lines.add("Recent recordings:");
            lineColors.add(0xFFFFFF);
            int shown = 0;
            for (int i = recs.size() - 1; i >= 0 && shown < 3; i--, shown++) {
                IndexStore.Recording r = recs.get(i);
                long chunks = 0;
                if (r.dimensions != null) {
                    for (IndexStore.DimStats ds : r.dimensions.values()) chunks += ds.chunkCount;
                }
                String file = r.file == null ? "?" : r.file;
                if (file.length() > 44) file = "…" + file.substring(file.length() - 43);
                lines.add("• " + file + " — " + r.status + " · " + NUM.format(chunks) + " chunks");
                lineColors.add(0xAAAAAA);
            }
        }

        int panelW = Math.min(480, width - 24);
        int panelX = width / 2 - panelW / 2;
        int panelY = 12;
        int panelH = lines.size() * 11 + 14;

        int ty = panelY + 7;
        for (int i = 0; i < lines.size(); i++) {
            textAt(graphics, lines.get(i), panelX + 12, ty, lineColors.get(i));
            ty += 11;
        }

        centeredAt(graphics, "Left Shift or Right Shift opens this menu (rebindable in Controls).",
                width / 2, height - 16, 0x888888);
    }

    //? if >=26.1 {
    private void textAt(GuiGraphicsExtractor g, String s, int x, int y, int color) {
        g.text(font, s, x, y, color, true);
    }

    private void centeredAt(GuiGraphicsExtractor g, String s, int x, int y, int color) {
        g.centeredText(font, s, x, y, color);
    }
    //?} else {
    /*private void textAt(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color, true);
    }

    private void centeredAt(GuiGraphics g, String s, int x, int y, int color) {
        g.drawCenteredString(font, s, x, y, color);
    }
    *///?}

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
