package dev.insaneapi.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.insaneapi.core.IndexStore;
import dev.insaneapi.core.ModConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
//? if >=26.1 {
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
//?} else {
/*import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
*///?}
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class InsaneApiClient implements ClientModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("InsaneApi");

    public static ModConfig CONFIG;
    public static IndexStore INDEX;
    public static LiveFeed FEED;
    public static RecordEngine ENGINE;

    private static KeyMapping openKeyL;
    private static KeyMapping openKeyR;

    @Override
    public void onInitializeClient() {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        Path dumpDir = gameDir.resolve("insane-api");
        // Migrate data recorded by older builds (pre-rename folder) when present
        try {
            Path legacy = gameDir.resolve("chunkdumps");
            if (!Files.exists(dumpDir.resolve("index.json")) && Files.exists(legacy.resolve("index.json"))) {
                Files.move(legacy, dumpDir);
            }
        } catch (Throwable ignored) {
        }
        try {
            Files.createDirectories(dumpDir);
        } catch (Throwable ignored) {
        }

        Path configPath = FabricLoader.getInstance().getConfigDir().resolve("insaneapi.json");
        CONFIG = ModConfig.load(configPath);
        INDEX = new IndexStore(dumpDir.resolve("index.json"));
        INDEX.load();
        FEED = new LiveFeed(CONFIG);
        DiscordSender discord = new DiscordSender(CONFIG);
        ServerSender server = new ServerSender(CONFIG);
        ENGINE = new RecordEngine(CONFIG, INDEX, FEED, discord, server, dumpDir);
        ENGINE.recoverPartials();

        //? if >=26.3 {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("insaneapi", "main"));
        openKeyL = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.insaneapi.open", InputConstants.Type.KEYBOARD, 340, category));
        openKeyR = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.insaneapi.open_right", InputConstants.Type.KEYBOARD, 344, category));
        //?} else {
        /*//? if >=26.1 {
        KeyMapping.Category category2 = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("insaneapi", "main"));
        openKeyL = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.insaneapi.open", InputConstants.Type.KEYSYM, 340, category2));
        openKeyR = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.insaneapi.open_right", InputConstants.Type.KEYSYM, 344, category2));
        //?} else {
        /^KeyMapping.Category category3 = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("insaneapi", "main"));
        openKeyL = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.insaneapi.open", InputConstants.Type.KEYSYM, 340, category3));
        openKeyR = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.insaneapi.open_right", InputConstants.Type.KEYSYM, 344, category3));
        ^///?}
        *///?}

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            boolean clicked = openKeyL.consumeClick() | openKeyR.consumeClick();
            while (clicked) {
                //? if >=26.1 {
                if (client.gui.screen() == null) {
                //?} else {
                /*if (client.screen == null) {
                *///?}
                    client.setScreenAndShow(new InsaneApiMenuScreen(ENGINE, CONFIG, INDEX));
                }
                clicked = openKeyL.consumeClick() | openKeyR.consumeClick();
            }
            ENGINE.tick(client);
        });

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> ENGINE.onChunkLoad(level, chunk));
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> ENGINE.onChunkUnload(level, chunk));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ENGINE.onDisconnect());

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("insaneapi", "live_feed"), FEED);

        LOGGER.info("InsaneApi initialized (dump dir: {})", dumpDir);
    }
}

