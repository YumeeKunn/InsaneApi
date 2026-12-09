package dev.insaneapi.client;

import dev.insaneapi.core.ModConfig;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} else {
/*import net.minecraft.client.gui.GuiGraphics;
*///?}

/**
 * Scrolling live feed drawn with the normal Minecraft font and vanilla
 * text colors (JSON text component style). No custom fonts, no terminal look.
 * Newest line at the bottom, older lines scroll up and fade out.
 * Thread-safe: the dump worker pushes lines, the render thread draws them.
 */
public final class LiveFeed implements HudElement {

    private record Seg(String text, ChatFormatting fmt) {
    }

    private record Line(List<Seg> segs, long bornMs, boolean sticky) {
    }

    private static final NumberFormat NUM = NumberFormat.getInstance(Locale.US);
    private static final int MAX_VISIBLE = 16;
    private static final int MAX_PENDING = 240;

    private final ModConfig config;
    private final ConcurrentLinkedQueue<Line> pending = new ConcurrentLinkedQueue<>();
    private final List<Line> visible = new ArrayList<>(); // render thread only

    public LiveFeed(ModConfig config) {
        this.config = config;
    }

    // ---------- producers (any thread) ----------

    public void push(String text, ChatFormatting fmt) {
        offer(new Line(List.of(new Seg(text, fmt)), System.currentTimeMillis(), false));
    }

    public void push2(String t1, ChatFormatting f1, String t2, ChatFormatting f2) {
        offer(new Line(List.of(new Seg(t1, f1), new Seg(t2, f2)), System.currentTimeMillis(), false));
    }

    public void chunkSaved(int chunkX, int chunkZ, long blocks) {
        push("Chunk " + chunkX + "," + chunkZ + " · +" + fmtShort(blocks), ChatFormatting.WHITE);
    }

    public void notable(String text) {
        if (!"all".equals(config.feedMode)) return;
        push("+ " + text, ChatFormatting.AQUA);
    }

    /** Dungeon spawner lines (with mob type) in light green; sticky so they stay visible longer. */
    public void spawner(String text) {
        if ("chunks".equals(config.feedMode)) return;
        offer(new Line(List.of(new Seg("+ " + text, ChatFormatting.GREEN)), System.currentTimeMillis(), true));
    }

    public void rate(double blocksPerSec, long chunksDone, long loadedApprox) {
        String loaded = loadedApprox >= 0 ? " · ~" + NUM.format(loadedApprox) + " loaded" : "";
        push("RATE " + formatRate(blocksPerSec) + "/s · " + NUM.format(chunksDone) + " chunks" + loaded,
                ChatFormatting.DARK_GRAY);
    }

    public void started(String fileName, String coveredLine) {
        push("Recording started · " + fileName, ChatFormatting.GOLD);
        if (coveredLine != null) {
            push("Already covered: " + coveredLine + " · only new chunks will be recorded", ChatFormatting.GRAY);
        } else {
            push("No coverage yet for this server/dimension", ChatFormatting.GRAY);
        }
    }

    public void ended(long chunks, long blocks, String fileName) {
        push("Recording ended · " + NUM.format(chunks) + " chunks · " + NUM.format(blocks)
                + " blocks saved", ChatFormatting.GOLD);
    }

    private void offer(Line line) {
        pending.offer(line);
        while (pending.size() > MAX_PENDING) {
            pending.poll();
        }
    }

    public void clear() {
        pending.clear();
        synchronized (visible) {
            visible.clear();
        }
    }

    private static String fmtShort(long v) {
        if (v >= 1_000_000) return String.format(Locale.US, "%.1fM", v / 1_000_000.0);
        if (v >= 1_000) return String.format(Locale.US, "%.1fk", v / 1_000.0);
        return Long.toString(v);
    }

    private static String formatRate(double r) {
        if (r >= 1_000_000) return String.format(Locale.US, "%.1fM", r / 1_000_000.0);
        if (r >= 1_000) return String.format(Locale.US, "%.1fk", r / 1_000.0);
        return Long.toString(Math.round(r));
    }

    private static int rgbOf(ChatFormatting fmt) {
        if (fmt == null) return 0xFFFFFF;
        return switch (fmt) {
            case GOLD -> 0xFFAA00;
            case YELLOW -> 0xFFFF55;
            case AQUA -> 0x55FFFF;
            case GREEN -> 0x55FF55;
            case WHITE -> 0xFFFFFF;
            case GRAY -> 0xAAAAAA;
            case DARK_GRAY -> 0x555555;
            default -> 0xFFFFFF;
        };
    }

    // ---------- render (client thread) ----------

    //? if >=26.1 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, net.minecraft.client.DeltaTracker delta) {
        drawFeed(graphics);
    }
    //?} else {
    /*@Override
    public void render(GuiGraphics graphics, net.minecraft.client.DeltaTracker delta) {
        drawFeed(graphics);
    }
    *///?}

    //? if >=26.1 {
    private void drawFeed(GuiGraphicsExtractor graphics) {
    //?} else {
    /*private void drawFeed(GuiGraphics graphics) {
    *///?}
        if (!config.liveFeed) {
            pending.clear();
            synchronized (visible) {
                visible.clear();
            }
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null || mc.getWindow() == null) return;

        Line l;
        while ((l = pending.poll()) != null) {
            synchronized (visible) {
                visible.add(l);
                while (visible.size() > MAX_VISIBLE) visible.remove(0);
            }
        }

        List<Line> snapshot;
        synchronized (visible) {
            // Expire old lines so the feed disappears completely when idle
            long pruneNow = System.currentTimeMillis();
            visible.removeIf(line -> pruneNow - line.bornMs() > (line.sticky() ? 20000 : 8000));
            if (visible.isEmpty()) return;
            snapshot = new ArrayList<>(visible);
        }

        var font = mc.font;
        int guiW = mc.getWindow().getGuiScaledWidth();
        int guiH = mc.getWindow().getGuiScaledHeight();
        int lineH = 11;
        int pad = 5;
        long now = System.currentTimeMillis();

        int maxW = 0;
        int[] widths = new int[snapshot.size()];
        for (int i = 0; i < snapshot.size(); i++) {
            int w = 0;
            for (Seg s : snapshot.get(i).segs()) w += font.width(s.text());
            widths[i] = w;
            maxW = Math.max(maxW, w);
        }

        int totalH = snapshot.size() * lineH;
        int bottomY = guiH - 30;
        int topY = bottomY - totalH;
        int blockX = config.feedOnRight ? (guiW - pad - maxW) : pad;

        graphics.fill(blockX - 4, topY - 3, blockX + maxW + 4, bottomY + 3, 0xB0101010);

        for (int i = 0; i < snapshot.size(); i++) {
            Line line = snapshot.get(i);
            long age = now - line.bornMs();
            int alpha = age < 6000 ? 255 : (int) Math.max(0, 255 - (age - 6000) / 8);
            int y = topY + i * lineH;
            int x = blockX;
            for (Seg s : line.segs()) {
                int rgb = 0xFFFFFF;
                rgb = rgbOf(s.fmt());
                int argb = (alpha << 24) | (rgb & 0xFFFFFF);
                //? if >=26.1 {
                graphics.text(font, s.text(), x, y, argb, true);
                //?} else {
                /*graphics.drawString(font, s.text(), x, y, argb, true);
                *///?}
                x += font.width(s.text());
            }
        }
    }
}
