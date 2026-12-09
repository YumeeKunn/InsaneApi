package dev.insaneapi.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * User settings, persisted as JSON in config/insaneapi.json.
 * All keys and UI strings are English.
 */
public final class ModConfig {
    /** Show the scrolling live feed overlay while recording. Default ON. */
    public boolean liveFeed = true;
    /** Feed panel side: true = right, false = left. */
    public boolean feedOnRight = true;
    /**
     * When ON, chunks that are already covered by previous recordings are
     * hash-checked again; changed ones are recorded into the new file.
     * When OFF, covered chunks are skipped by range only (faster).
     */
    public boolean reverifyCovered = true;
    /** Include block entities (chests, signs, spawners...) with their client-side NBT. */
    public boolean includeBlockEntities = true;
    /** Dump format: "palette" (compact, lossless), "detailed" (explicit per-block list), "filtered" (tracked blocks only). */
    public String mode = "palette";
    /** Discord webhook alerts: paste your webhook URL in the menu (saved here). Empty = off. */
    public String discordWebhookUrl = "";
    /**
     * Panel/server API that receives spawner + chunk data (same idea as the
     * Discord webhook, but for your own server). Paste the base URL in the
     * menu, e.g. http://127.0.0.1:3995 or https://panel.example.com.
     * Empty = off. The mod POSTs to {serverUrl}/api/spawner/report.
     */
    public String serverUrl = "";
    /** Optional API token sent as the X-Api-Key header. Empty = no auth. */
    public String serverApiKey = "";
    /** Send the spawner alert to serverUrl (independent of the Discord toggles). */
    public boolean serverSendSpawners = true;
    /** Per-type Discord alert toggles (filtered types are never sent). */
    public boolean discordSkeleton = true;
    public boolean discordZombie = true;
    public boolean discordSpider = true;
    public boolean discordTrial = true;
    /** Live feed mode: "all" | "chunks" | "chunks_spawners". */
    public String feedMode = "all";
    /** Block ids (minecraft:...) highlighted in the live feed; also used by "filtered" mode. */
    public List<String> trackedBlocks = defaultTrackedBlocks();

    private transient Path file;

    public static List<String> defaultTrackedBlocks() {
        List<String> list = new ArrayList<>(List.of(
                "minecraft:coal_ore",
                "minecraft:deepslate_coal_ore",
                "minecraft:iron_ore",
                "minecraft:deepslate_iron_ore",
                "minecraft:gold_ore",
                "minecraft:deepslate_gold_ore",
                "minecraft:copper_ore",
                "minecraft:deepslate_copper_ore",
                "minecraft:lapis_ore",
                "minecraft:deepslate_lapis_ore",
                "minecraft:redstone_ore",
                "minecraft:deepslate_redstone_ore",
                "minecraft:diamond_ore",
                "minecraft:deepslate_diamond_ore",
                "minecraft:emerald_ore",
                "minecraft:deepslate_emerald_ore",
                "minecraft:nether_gold_ore",
                "minecraft:nether_quartz_ore",
                "minecraft:ancient_debris",
                "minecraft:netherite_block",
                "minecraft:gold_block",
                "minecraft:raw_iron_block",
                "minecraft:raw_gold_block",
                "minecraft:raw_copper_block",
                "minecraft:spawner",
                "minecraft:chest",
                "minecraft:trapped_chest",
                "minecraft:ender_chest",
                "minecraft:beacon",
                "minecraft:enchanting_table",
                "minecraft:dragon_egg",
                "minecraft:budding_amethyst",
                "minecraft:amethyst_block"
        ));
        return list;
    }

    /** True if this block id is tracked (exact match, or any shulker box / bed variant). */
    public boolean isTracked(String blockId) {
        if (blockId == null) return false;
        if (trackedBlocks != null && trackedBlocks.contains(blockId)) return true;
        return blockId.endsWith("_shulker_box") || blockId.endsWith("_bed");
    }

    public Set<String> trackedSet() {
        return trackedBlocks == null ? new HashSet<>() : new LinkedHashSet<>(trackedBlocks);
    }

    private static boolean isOldDefaultTracked(List<String> l) {
        // v1.0.0 default tracked set (before all-ores expansion); migrate those configs to the new defaults.
        return l.size() == 18 && l.contains("minecraft:diamond_ore")
                && !l.contains("minecraft:iron_ore") && !l.contains("minecraft:coal_ore");
    }

    public static ModConfig load(Path file) {
        ModConfig cfg = new ModConfig();
        cfg.file = file;
        try {
            if (file != null && Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    ModConfig loaded = new Gson().fromJson(r, ModConfig.class);
                    if (loaded != null) {
                        loaded.file = file;
                        if (loaded.trackedBlocks == null) loaded.trackedBlocks = defaultTrackedBlocks();
                        else if (isOldDefaultTracked(loaded.trackedBlocks)) loaded.trackedBlocks = defaultTrackedBlocks();
                        if (loaded.mode == null) loaded.mode = "palette";
                        return loaded;
                    }
                }
            }
        } catch (Throwable ignored) {
            // fall through to defaults
        }
        cfg.saveQuietly();
        return cfg;
    }

    public void saveQuietly() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Gson gson = new GsonBuilder().setPrettyPrinting().create();
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(this, w);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {
            // settings persistence is best-effort
        }
    }
}
