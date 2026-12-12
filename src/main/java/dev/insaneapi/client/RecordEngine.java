package dev.insaneapi.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.insaneapi.core.DataSerializer;
import dev.insaneapi.core.ChunkData;
import dev.insaneapi.core.IndexStore;
import dev.insaneapi.core.ModConfig;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dump session lifecycle + chunk capture + background writer.
 *
 * Threading model:
 *  - Client (main) thread: chunk load/unload events, menu calls, tick.
 *    Captures deep-copy paletted containers there, then enqueues them.
 *  - Single worker thread: serialization, gzip file IO, index saves.
 *    All writer/stream state is confined to this thread.
 */
public final class RecordEngine {

    private static final Logger LOGGER = LoggerFactory.getLogger("InsaneApi");
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final ModConfig config;
    private final IndexStore index;
    private final LiveFeed feed;
    private final DiscordSender discord;
    private final ServerSender server;
    private final Path dumpDir;
    private final ExecutorService worker;

    private volatile boolean recording = false;
    private volatile long statChunks = 0;
    private volatile long statBlocks = 0;
    private volatile String currentFile = null; // display name, incl .part while recording
    private volatile String pendingChat = null;

    private volatile String identity;
    private volatile String recordingId;
    private volatile String recordingFileName;

    // keys "dimension|x|z" already written this session (read on client thread, written by worker)
    private final Set<String> sessionSeen = ConcurrentHashMap.newKeySet();
    // keys currently loaded on the client (client thread only)
    private final java.util.Set<String> loadedNow = new HashSet<>();
    // worker-confined: last write time per chunk key (revision cooldown)
    private final Map<String, Long> lastWriteMsByKey = new HashMap<>();

    // --- worker-confined state ---
    private String sessMode;
    private boolean sessReverify;
    private boolean sessIncludeBE;
    private Predicate<String> sessTracked;
    private BufferedWriter sessWriter;
    private GZIPOutputStream sessGz;
    private Path sessPartPath;
    private Path sessFinalPath;
    private boolean sessOpen = false;
    private boolean sessFirstEntry = true;
    private final Map<String, String> sessHashes = new HashMap<>();
    private final Map<String, DimAcc> sessDims = new HashMap<>();
    // worker-confined: spawner records for the spawners/ export file
    private final Map<String, JsonObject> sessSpawners = new LinkedHashMap<>();

    private long lastRateMs = 0;
    private long lastRateBlocks = 0;
    private long lastCheckpointMs = 0;

    private static final class DimAcc {
        IndexStore.ChunkRange bbox;
        long chunks;
        long blocks;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        final Map<String, String> hashes = new HashMap<>();
    }

    public RecordEngine(ModConfig config, IndexStore index, LiveFeed feed, DiscordSender discord,
                        ServerSender server, Path dumpDir) {
        this.config = config;
        this.index = index;
        this.feed = feed;
        this.discord = discord;
        this.server = server;
        this.dumpDir = dumpDir;
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "insaneapi-writer");
            t.setDaemon(true);
            return t;
        });
    }

    // ---------- identity helpers (client thread) ----------

    public static String serverIdentity(Minecraft mc) {
        try {
            ServerData sd = mc.getCurrentServer();
            if (sd != null && sd.ip != null && !sd.ip.isBlank()) {
                return sd.ip.trim();
            }
        } catch (Throwable ignored) {
        }
        try {
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                String name = srv.getWorldData().getLevelName();
                if (name != null && !name.isBlank()) return "singleplayer:" + name;
            }
        } catch (Throwable ignored) {
        }
        return "singleplayer";
    }

    public static String dimensionId(ClientLevel level) {
        return level.dimension().identifier().toString();
    }

    private static String slugify(String s) {
        String slug = s.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^_+|_+$", "");
        if (slug.length() > 48) slug = slug.substring(0, 48);
        return slug.isEmpty() ? "server" : slug;
    }

    private static String timestampNow() {
        return FILE_TS.format(LocalDateTime.now());
    }

    private static String isoNow() {
        return Instant.now().toString();
    }

    private static void chatTo(Minecraft mc, String message) {
        if (mc == null || mc.player == null) return;
        //? if >=26.1 {
        mc.player.sendSystemMessage(Component.literal(message));
        //?} else {
        /*mc.player.displayClientMessage(Component.literal(message), false);
        *///?}
    }

    private static void sendChat(String message) {
        chatTo(Minecraft.getInstance(), message);
    }

    // ---------- accessors for the menu ----------

    public boolean isRecording() {
        return recording;
    }

    public long statChunks() {
        return statChunks;
    }

    public long statBlocks() {
        return statBlocks;
    }

    public String currentFileName() {
        return currentFile;
    }

    // ---------- session control (client thread) ----------

    public void startRecording() {
        if (recording) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) {
            sendChat("InsaneApi: join a world or server first, then start recording.");
            return;
        }
        final String ident = serverIdentity(mc);
        final String dimId = dimensionId(mc.level);
        final String ts = timestampNow();
        final String base = slugify(ident) + "_" + ts;
        final String fileName = base + ".json.gz";
        final String recId = base;
        final int px = (int) Math.floor(mc.player.getX());
        final int py = (int) Math.floor(mc.player.getY());
        final int pz = (int) Math.floor(mc.player.getZ());
        int renderDist = 0;
        try {
            renderDist = mc.options.renderDistance().get();
        } catch (Throwable ignored) {
        }
        final int rd = renderDist;
        final String modeSnap = config.mode;
        final boolean revSnap = config.reverifyCovered;
        final boolean beSnap = config.includeBlockEntities;
        final Set<String> trackedSnap = config.trackedSet();
        final String coveredLine = index.coverageLine(ident, dimId);

        identity = ident;
        recordingId = recId;
        recordingFileName = fileName;
        currentFile = fileName + ".part";
        statChunks = 0;
        statBlocks = 0;
        sessionSeen.clear();
        recording = true;

        sendChat("InsaneApi: recording started · " + currentFile
                + (coveredLine != null
                ? " · already covered: " + coveredLine + " · only new or changed chunks will be recorded"
                : " · no coverage yet for this server/dimension"));
        feed.started(fileName + ".part", coveredLine);

        worker.execute(() -> startSessionWorker(ident, dimId, recId, fileName,
                px, py, pz, rd, modeSnap, revSnap, beSnap, trackedSnap));
    }

    private void startSessionWorker(String ident, String dimId, String recId, String fileName,
                                    int px, int py, int pz, int renderDist,
                                    String modeSnap, boolean revSnap, boolean beSnap, Set<String> trackedSnap) {
        try {
            sessMode = modeSnap;
            sessReverify = revSnap;
            sessIncludeBE = beSnap;
            sessTracked = id -> trackedSnap.contains(id)
                    || id.endsWith("_shulker_box") || id.endsWith("_bed");
            sessHashes.clear();
            lastWriteMsByKey.clear();
            sessDims.clear();
            sessSpawners.clear();

            index.addRecording(recId, fileName, ident, "26.3", isoNow());
            index.save();

            Files.createDirectories(dumpDir);
            sessPartPath = dumpDir.resolve(fileName + ".part");
            sessFinalPath = dumpDir.resolve(fileName);
            OutputStream fos = Files.newOutputStream(sessPartPath);
            sessGz = new GZIPOutputStream(fos);
            sessWriter = new BufferedWriter(new OutputStreamWriter(sessGz, StandardCharsets.UTF_8));

            JsonObject header = new JsonObject();
            header.addProperty("format", "insaneapi/session/v1");
            header.addProperty("modVersion", "1.0.0");
            header.addProperty("minecraftVersion", "26.3");
            header.addProperty("server", ident);
            header.addProperty("startedAt", isoNow());
            header.addProperty("dimension", dimId);
            JsonObject pos = new JsonObject();
            pos.addProperty("x", px);
            pos.addProperty("y", py);
            pos.addProperty("z", pz);
            header.add("playerPos", pos);
            header.addProperty("renderDistance", renderDist);
            header.addProperty("mode", sessMode);

            String headerText = header.toString();
            // strip trailing '}' so chunk entries can be appended, footer closes the object
            sessWriter.write(headerText.substring(0, headerText.length() - 1));
            sessWriter.write(",\"chunks\":[");
            sessWriter.flush();
            sessFirstEntry = true;
            sessOpen = true;
        } catch (Throwable t) {
            LOGGER.error("InsaneApi: failed to start session", t);
            recording = false;
            pendingChat = "InsaneApi: failed to start recording (see log).";
        }
    }

    public void stopRecording() {
        if (!recording) return;
        recording = false;
        chatTo(Minecraft.getInstance(), "InsaneApi: stopping, saving " + currentFile + " ...");
        // Capture the final state of still-loaded recorded chunks (bypasses cooldown)
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                for (String key : new ArrayList<>(loadedNow)) {
                    if (!sessionSeen.contains(key)) continue;
                    String[] parts = key.split("\\|");
                    if (parts.length != 3) continue;
                    int cx;
                    int cz;
                    try {
                        cx = Integer.parseInt(parts[1]);
                        cz = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    if (!mc.level.getChunkSource().hasChunk(cx, cz)) continue;
                    LevelChunk ch = mc.level.getChunk(cx, cz);
                    if (ch == null) continue;
                    ChunkData snap = capture(mc.level, ch, parts[0], cx, cz, true);
                    if (snap != null) worker.execute(() -> processSnapshot(snap));
                }
            }
        } catch (Throwable ignored) {
        }
        worker.execute(this::finalizeSessionWorker);
    }

    public void onDisconnect() {
        stopRecording();
    }

    private void finalizeSessionWorker() {
        if (!sessOpen) return;
        try {
            String endedIso = isoNow();
            JsonObject footer = new JsonObject();
            footer.addProperty("endedAt", endedIso);
            footer.addProperty("chunks", statChunks);
            footer.addProperty("blocks", statBlocks);
            footer.addProperty("file", recordingFileName);
            sessWriter.write("],\"footer\":" + footer.toString() + "}");
            sessWriter.flush();
            sessWriter.close();
            sessOpen = false;

            try {
                Files.move(sessPartPath, sessFinalPath, StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable ignored) {
            }

            Map<String, IndexStore.DimStats> dims = new LinkedHashMap<>();
            for (Map.Entry<String, DimAcc> e : sessDims.entrySet()) {
                IndexStore.DimStats ds = new IndexStore.DimStats();
                ds.chunkRange = e.getValue().bbox;
                ds.yRange = new int[]{e.getValue().minY, e.getValue().maxY};
                ds.chunkCount = e.getValue().chunks;
                ds.blockCount = e.getValue().blocks;
                dims.put(e.getKey(), ds);
            }
            index.finalizeRecording(recordingId, endedIso, "finalized", dims);
            for (Map.Entry<String, DimAcc> e : sessDims.entrySet()) {
                index.mergeCoverage(identity, e.getKey(), e.getValue().bbox, e.getValue().hashes);
            }
            index.save();

            if (!sessSpawners.isEmpty()) {
                try {
                    Path spawnDir = dumpDir.resolve("spawners");
                    Files.createDirectories(spawnDir);
                    JsonObject root = new JsonObject();
                    root.addProperty("format", "insaneapi-spawners/v1");
                    root.addProperty("server", identity);
                    root.addProperty("generatedAt", endedIso);
                    root.addProperty("count", sessSpawners.size());
                    JsonArray arr = new JsonArray();
                    for (JsonObject o : sessSpawners.values()) arr.add(o);
                    root.add("spawners", arr);
                    Path out = spawnDir.resolve(recordingId + "_spawners.json");
                    Gson gson = new GsonBuilder().setPrettyPrinting().create();
                    try (Writer w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
                        gson.toJson(root, w);
                    }
                    feed.push("Spawners saved: " + sessSpawners.size() + " -> spawners/" + out.getFileName(),
                            net.minecraft.ChatFormatting.GOLD);
                } catch (Throwable t) {
                    LOGGER.warn("InsaneApi: spawners file write failed", t);
                }
            }

            if (discord != null && !sessSpawners.isEmpty()) {
                discord.sessionSummary(identity, sessSpawners.size(), recordingFileName);
            }

            feed.ended(statChunks, statBlocks, recordingFileName);
            currentFile = null;
            sessionSeen.clear();
        } catch (Throwable t) {
            LOGGER.error("InsaneApi: finalize failed", t);
            sessOpen = false;
        }
    }

    // ---------- chunk events (client thread) ----------

    public void onChunkLoad(ClientLevel level, LevelChunk chunk) {
        if (!recording) return;
        try {
            handleCapture(level, chunk, false);
        } catch (Throwable t) {
            LOGGER.warn("InsaneApi: load capture failed", t);
        }
    }

    public void onChunkUnload(ClientLevel level, LevelChunk chunk) {
        if (!recording) return;
        try {
            handleCapture(level, chunk, true);
        } catch (Throwable t) {
            LOGGER.warn("InsaneApi: unload capture failed", t);
        }
    }

    private void handleCapture(ClientLevel level, LevelChunk chunk, boolean unload) {
        String dim = dimensionId(level);
        //? if >=26.1 {
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        //?} else {
        /*int cx = chunk.getPos().x;
        int cz = chunk.getPos().z;
        *///?}
        String key = dim + "|" + cx + "|" + cz;
        if (unload) loadedNow.remove(key);
        else loadedNow.add(key);
        boolean inSession = sessionSeen.contains(key);
        boolean coveredIdx = index.isCovered(identity, dim, cx, cz);

        if (!unload) {
            if (coveredIdx && !inSession && !config.reverifyCovered) return;
            if (inSession && !config.reverifyCovered) return; // load of known chunk: skip (unload re-checks)
        } else {
            // unload: capture if we recorded it this session (catch in-session edits),
            // or if re-verify is on (catch changes since previous sessions)
            if (!inSession && !config.reverifyCovered) return;
        }

        ChunkData snap = capture(level, chunk, dim, cx, cz, false);
        if (snap != null) {
            worker.execute(() -> processSnapshot(snap));
        }
    }

    private ChunkData capture(ClientLevel level, LevelChunk chunk, String dim, int cx, int cz, boolean force) {
        LevelChunkSection[] secs = chunk.getSections();
        int minY = chunk.getMinY();
        List<ChunkData.SectionCopy> sections = new ArrayList<>(secs.length);
        for (int i = 0; i < secs.length; i++) {
            LevelChunkSection sec = secs[i];
            PalettedContainer<BlockState> copy = sec.getStates().copy();
            Set<String> biomeSet = new LinkedHashSet<>();
            try {
                // Sample biome cells (PalettedContainerRO.get exists on every version;
                // forEachInPalette does not exist on 1.21.11).
                for (int by = 0; by < 4; by++) {
                    for (int bz = 0; bz < 4; bz++) {
                        for (int bx = 0; bx < 4; bx++) {
                            var h = sec.getBiomes().get(bx * 4, by * 4, bz * 4);
                            if (h != null) {
                                h.unwrapKey().ifPresent(k -> biomeSet.add(k.identifier().toString()));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            sections.add(new ChunkData.SectionCopy(i, minY + i * 16, copy, new ArrayList<>(biomeSet)));
        }

        List<ChunkData.BeRecord> bes = new ArrayList<>();
        if (config.includeBlockEntities) {
            try {
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    CompoundTag tag = null;
                    try {
                        tag = be.saveWithFullMetadata(level.registryAccess());
                    } catch (Throwable ignored) {
                    }
                    var tk = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
                    String spawnEntity = null;
                    try {
                        if (tk != null && tk.toString().equals("minecraft:mob_spawner") && tag != null) {
                            // CompoundTag.get returns null when absent (stable across versions),
                            // unlike getCompound which returns Optional on newer mappings.
                            if (tag.get("SpawnData") instanceof CompoundTag sd
                                    && sd.get("entity") instanceof CompoundTag ent
                                    && ent.get("id") instanceof StringTag idTag) {
                                String eid = idTag.value();
                                if (!eid.isEmpty()) spawnEntity = eid;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    bes.add(new ChunkData.BeRecord(
                            be.getBlockPos().getX(), be.getBlockPos().getY(), be.getBlockPos().getZ(),
                            tk == null ? "minecraft:unknown" : tk.toString(), tag, spawnEntity));
                }
            } catch (Throwable ignored) {
            }
        }
        return new ChunkData(dim, cx, cz, sections, bes, force);
    }

    // ---------- worker: serialize + write ----------

    private boolean discordTypeEnabled(String entityId, String entityName) {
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

    private static String prettyMobName(String entityId) {
        String path = entityId;
        int colon = path.indexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);
        StringBuilder sb = new StringBuilder();
        for (String part : path.split("_")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.length() == 0 ? "Monster" : sb.toString();
    }

    private void processSnapshot(ChunkData snap) {
        if (!sessOpen) return;
        try {
            String key = snap.dimension + "|" + snap.chunkX + "|" + snap.chunkZ;
            DataSerializer.Result r = DataSerializer.serialize(snap, sessMode, sessTracked, sessIncludeBE);

            String prev = sessHashes.get(key);
            if (r.hash().equals(prev)) return;
            if (prev == null && sessReverify) {
                String idxHash = index.getHash(identity, snap.dimension, snap.chunkX, snap.chunkZ);
                if (r.hash().equals(idxHash)) {
                    sessHashes.put(key, r.hash());
                    sessionSeen.add(key);
                    return;
                }
            }

            // Revision cooldown: at most one write per chunk per minute
            // (flowing fluids / border load-unload churn otherwise spam duplicates).
            long nowMs = System.currentTimeMillis();
            if (!snap.forceWrite) {
                Long lastW = lastWriteMsByKey.get(key);
                if (lastW != null && nowMs - lastW < 60_000L) {
                    sessHashes.put(key, r.hash());
                    return;
                }
            }

            if (!sessFirstEntry) sessWriter.write(",");
            sessWriter.write(r.entry().toString());
            sessFirstEntry = false;

            sessHashes.put(key, r.hash());
            sessionSeen.add(key);
            lastWriteMsByKey.put(key, nowMs);
            statChunks++;
            statBlocks += r.nonAir();

            DimAcc acc = sessDims.computeIfAbsent(snap.dimension, d -> new DimAcc());
            if (acc.bbox == null) acc.bbox = IndexStore.ChunkRange.of(snap.chunkX, snap.chunkZ);
            else acc.bbox.expand(snap.chunkX, snap.chunkZ);
            acc.chunks++;
            acc.blocks += r.nonAir();
            acc.hashes.put(snap.chunkX + "," + snap.chunkZ, r.hash());
            for (ChunkData.SectionCopy sec : snap.sections) {
                acc.minY = Math.min(acc.minY, sec.baseY);
                acc.maxY = Math.max(acc.maxY, sec.baseY + 15);
            }

            feed.chunkSaved(snap.chunkX, snap.chunkZ, r.nonAir());
            for (String line : r.notableLines()) {
                feed.notable(line);
            }
            for (ChunkData.BeRecord be : snap.blockEntities) {
                boolean spawnerType = "minecraft:mob_spawner".equals(be.type);
                boolean trial = "minecraft:trial_spawner".equals(be.type);
                if (!spawnerType && !trial) continue;
                String entityName = be.spawn != null ? prettyMobName(be.spawn)
                        : (trial ? "Trial Spawner" : "Monster Spawner");
                String label = be.spawn != null ? entityName + " Spawner" : entityName;
                boolean alertOn = discordTypeEnabled(be.spawn, entityName);
                if (alertOn) {
                    feed.spawner(label + " @ (" + be.x + ", " + be.y + ", " + be.z + ")");
                }
                JsonObject so = new JsonObject();
                so.addProperty("dimension", snap.dimension);
                so.addProperty("x", be.x);
                so.addProperty("y", be.y);
                so.addProperty("z", be.z);
                so.addProperty("entityName", entityName);
                if (be.spawn != null) so.addProperty("entity", be.spawn);
                so.addProperty("chunkX", snap.chunkX);
                so.addProperty("chunkZ", snap.chunkZ);
                JsonObject prevSpawner = sessSpawners.put(snap.dimension + "|" + be.x + "|" + be.y + "|" + be.z, so);
                if (prevSpawner == null) {
                    if (alertOn && discord != null) {
                        discord.spawnerFound(snap.dimension, be.x, be.y, be.z, be.spawn, entityName, identity);
                    }
                    // the panel API has its own on/off switch, so it does not
                    // depend on the Discord alert toggles
                    if (server != null) {
                        server.spawnerFound(snap.dimension, be.x, be.y, be.z, be.spawn, entityName, identity);
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("InsaneApi: chunk serialize/write failed", t);
        }
    }

    private void flushCheckpoint() {
        if (!sessOpen) return;
        try {
            sessWriter.flush();
            if (sessGz != null) sessGz.flush();
        } catch (Throwable ignored) {
        }
    }

    // ---------- tick (client thread) ----------

    public void tick(Minecraft mc) {
        if (pendingChat != null) {
            String m = pendingChat;
            pendingChat = null;
            chatTo(mc, m);
        }
        if (!recording) return;
        if (mc.level == null || mc.player == null) {
            stopRecording();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastRateMs >= 500) {
            double dt = (now - lastRateMs) / 1000.0;
            if (dt > 0 && lastRateMs > 0) {
                double rate = (statBlocks - lastRateBlocks) / dt;
                if (rate >= 0) {
                    long loadedApprox = -1;
                    try {
                        int r = Math.min(16, mc.options.renderDistance().get());
                        int pcx = mc.player.getBlockX() >> 4;
                        int pcz = mc.player.getBlockZ() >> 4;
                        long cnt = 0;
                        var source = mc.level.getChunkSource();
                        for (int dx = -r; dx <= r; dx++) {
                            for (int dz = -r; dz <= r; dz++) {
                                if (source.hasChunk(pcx + dx, pcz + dz)) cnt++;
                            }
                        }
                        loadedApprox = cnt;
                    } catch (Throwable ignored) {
                    }
                    feed.rate(rate, statChunks, loadedApprox);
                }
            }
            lastRateMs = now;
            lastRateBlocks = statBlocks;
        }
        if (now - lastCheckpointMs >= 30000) {
            lastCheckpointMs = now;
            worker.execute(this::flushCheckpoint);
        }
    }

    // ---------- crash recovery (client thread, at init) ----------

    public void recoverPartials() {
        try {
            if (!Files.isDirectory(dumpDir)) return;
            List<Path> parts = new ArrayList<>();
            try (var stream = Files.list(dumpDir)) {
                stream.filter(p -> p.getFileName().toString().endsWith(".part")).forEach(parts::add);
            }
            for (Path p : parts) {
                String fn = p.getFileName().toString();
                String base = fn.substring(0, fn.length() - ".part".length()); // strip .part
                String partialName = base.endsWith(".json.gz")
                        ? base.substring(0, base.length() - ".json.gz".length()) + ".partial.json.gz"
                        : base + ".partial";
                Path partial = dumpDir.resolve(partialName);
                String endedIso;
                try {
                    endedIso = Instant.ofEpochMilli(Files.getLastModifiedTime(p).toMillis()).toString();
                } catch (Throwable ignored) {
                    endedIso = isoNow();
                }
                try {
                    Files.move(p, partial, StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable ignored) {
                }
                IndexStore.Recording rec = index.findRecording(base);
                if (rec != null && "recording".equals(rec.status)) {
                    index.markStatus(rec.file, "partial", endedIso);
                }
                LOGGER.warn("InsaneApi: recovered partial recording {}", partialName);
            }
            index.save();
        } catch (Throwable t) {
            LOGGER.warn("InsaneApi: partial recovery failed", t);
        }
    }

    // ---------- snapshot export (worker) ----------

    public void exportSnapshot() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            sendChat("InsaneApi: join a world or server first to export a snapshot.");
            return;
        }
        final String ident = serverIdentity(mc);
        worker.execute(() -> foldSnapshot(ident));
    }

    private void foldSnapshot(String ident) {
        try {
            List<IndexStore.Recording> recs = new ArrayList<>();
            for (IndexStore.Recording r : index.recordingsFor(ident)) {
                if ("finalized".equals(r.status) || "partial".equals(r.status)) recs.add(r);
            }
            Map<String, JsonObject> folded = new LinkedHashMap<>();
            Gson gson = new GsonBuilder().create();
            for (IndexStore.Recording rec : recs) {
                Path f = dumpDir.resolve(rec.file);
                if (!Files.exists(f)) {
                    String alt = rec.file.endsWith(".json.gz")
                            ? rec.file.substring(0, rec.file.length() - ".json.gz".length()) + ".partial.json.gz"
                            : rec.file + ".partial";
                    Path altPath = dumpDir.resolve(alt);
                    if (Files.exists(altPath)) f = altPath;
                    else continue;
                }
                try (InputStream in = Files.newInputStream(f);
                     InputStream gz = new GZIPInputStream(in);
                     Reader reader = new InputStreamReader(gz, StandardCharsets.UTF_8)) {
                    JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                    JsonArray chunks = root.getAsJsonArray("chunks");
                    if (chunks == null) continue;
                    for (com.google.gson.JsonElement el : chunks) {
                        JsonObject o = el.getAsJsonObject();
                        String key = o.get("dimension").getAsString() + "|"
                                + o.get("chunkX").getAsInt() + "|" + o.get("chunkZ").getAsInt();
                        folded.put(key, o);
                    }
                } catch (Throwable t) {
                    LOGGER.warn("InsaneApi: snapshot fold skipped unreadable file {}", rec.file, t);
                }
            }
            String outName = slugify(ident) + "_snapshot_" + timestampNow() + ".json.gz";
            Path out = dumpDir.resolve(outName);
            JsonObject root = new JsonObject();
            root.addProperty("format", "insaneapi/snapshot/v1");
            root.addProperty("exportedAt", isoNow());
            root.addProperty("server", ident);
            root.addProperty("chunkCount", folded.size());
            JsonArray arr = new JsonArray();
            for (JsonObject o : folded.values()) arr.add(o);
            root.add("chunks", arr);
            try (OutputStream fos = Files.newOutputStream(out);
                 GZIPOutputStream gz = new GZIPOutputStream(fos);
                 Writer w = new BufferedWriter(new OutputStreamWriter(gz, StandardCharsets.UTF_8))) {
                gson.toJson(root, w);
            }
            feed.push("Snapshot exported · " + folded.size() + " chunks · " + outName,
                    net.minecraft.ChatFormatting.AQUA);
            pendingChat = "InsaneApi: snapshot exported · " + folded.size() + " chunks · " + outName;
        } catch (Throwable t) {
            LOGGER.error("InsaneApi: snapshot export failed", t);
            pendingChat = "InsaneApi: snapshot export failed (see log).";
        }
    }

    public void testDiscord() {
        if (discord != null) discord.testMessage();
    }

    /** Pings the configured panel URL once so the user can confirm it works. */
    /** Runs the panel test POST and returns what the server answered. */
    public java.util.concurrent.CompletableFuture<String> testServer() {
        if (server == null) {
            return java.util.concurrent.CompletableFuture.completedFuture("no server sender");
        }
        return server.testMessage();
    }

    public void shutdown() {
        worker.shutdown();
        if (discord != null) discord.close();
        if (server != null) server.close();
    }
}
