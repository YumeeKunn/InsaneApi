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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * External file index (index.json), stored OUTSIDE the dump files.
 * Lists every session file with its name, covered chunk range and counts,
 * plus a coverage map (ranges + per-chunk hashes) used to skip already
 * recorded chunks on the next dump start.
 *
 * All methods are synchronized; the store is read on the client thread and
 * written from the dump worker thread.
 */
public final class IndexStore {

    public static final class ChunkRange {
        public int minX;
        public int maxX;
        public int minZ;
        public int maxZ;

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        public void expand(int x, int z) {
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }

        public static ChunkRange of(int x, int z) {
            ChunkRange r = new ChunkRange();
            r.minX = r.maxX = x;
            r.minZ = r.maxZ = z;
            return r;
        }
    }

    public static final class DimStats {
        public ChunkRange chunkRange;
        public int[] yRange;
        public long chunkCount;
        public long blockCount;
    }

    public static final class Recording {
        public String id;
        public String file;
        public String server;
        public String mcVersion;
        public String startedAt;
        public String endedAt;
        public String status; // recording | finalized | partial
        public Map<String, DimStats> dimensions = new LinkedHashMap<>();
    }

    public static final class Coverage {
        public List<ChunkRange> ranges = new ArrayList<>();
        public Map<String, String> chunkHashes = new LinkedHashMap<>();
    }

    public static final class IndexData {
        public String format = "insaneapi-index/v1";
        public List<Recording> recordings = new ArrayList<>();
        public Map<String, Coverage> coverage = new LinkedHashMap<>();
    }

    private final Path file;
    private IndexData data = new IndexData();

    public IndexStore(Path file) {
        this.file = file;
    }

    public synchronized void load() {
        try {
            if (file != null && Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    IndexData loaded = new Gson().fromJson(r, IndexData.class);
                    if (loaded != null) {
                        if (loaded.recordings == null) loaded.recordings = new ArrayList<>();
                        if (loaded.coverage == null) loaded.coverage = new LinkedHashMap<>();
                        if (loaded.format == null) loaded.format = "insaneapi-index/v1";
                        data = loaded;
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
            // corrupt/unreadable index -> start fresh (dump files themselves are unaffected)
        }
        data = new IndexData();
        save();
    }

    public synchronized void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Gson gson = new GsonBuilder().setPrettyPrinting().create();
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                gson.toJson(data, w);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {
            // index persistence is best-effort; dump files are rewritten from the journal on finalize
        }
    }

    private static String covKey(String server, String dimension) {
        return server + "|" + dimension;
    }

    public synchronized Recording addRecording(String id, String fileName, String server, String mcVersion, String startedAtIso) {
        Recording rec = new Recording();
        rec.id = id;
        rec.file = fileName;
        rec.server = server;
        rec.mcVersion = mcVersion;
        rec.startedAt = startedAtIso;
        rec.endedAt = null;
        rec.status = "recording";
        data.recordings.add(rec);
        return rec;
    }

    public synchronized Recording findRecording(String id) {
        if (id == null) return null;
        for (Recording r : data.recordings) {
            if (id.equals(r.file) || id.equals(r.id)) return r;
        }
        return null;
    }

    /** Marks a recording finished and stores per-dimension stats. */
    public synchronized void finalizeRecording(String id, String endedAtIso, String status, Map<String, DimStats> dims) {
        Recording rec = findRecording(id);
        if (rec == null) return;
        rec.endedAt = endedAtIso;
        rec.status = status;
        if (dims != null) rec.dimensions = new LinkedHashMap<>(dims);
    }

    public synchronized void markStatus(String id, String status, String endedAtIso) {
        Recording rec = findRecording(id);
        if (rec == null) return;
        rec.status = status;
        if (endedAtIso != null) rec.endedAt = endedAtIso;
    }

    public synchronized boolean isCovered(String server, String dimension, int chunkX, int chunkZ) {
        Coverage cov = data.coverage.get(covKey(server, dimension));
        if (cov == null || cov.ranges == null) return false;
        for (ChunkRange r : cov.ranges) {
            if (r != null && r.contains(chunkX, chunkZ)) return true;
        }
        return false;
    }

    public synchronized String getHash(String server, String dimension, int chunkX, int chunkZ) {
        Coverage cov = data.coverage.get(covKey(server, dimension));
        if (cov == null || cov.chunkHashes == null) return null;
        return cov.chunkHashes.get(chunkX + "," + chunkZ);
    }

    /** Merges one finished session into the coverage map (ranges + hashes). */
    public synchronized void mergeCoverage(String server, String dimension, ChunkRange bbox, Map<String, String> hashes) {
        Coverage cov = data.coverage.computeIfAbsent(covKey(server, dimension), k -> new Coverage());
        if (cov.ranges == null) cov.ranges = new ArrayList<>();
        if (cov.chunkHashes == null) cov.chunkHashes = new LinkedHashMap<>();
        if (bbox != null) cov.ranges.add(bbox);
        if (hashes != null) cov.chunkHashes.putAll(hashes);
    }

    public synchronized List<Recording> recordingsFor(String server) {
        List<Recording> out = new ArrayList<>();
        for (Recording r : data.recordings) {
            if (server == null || server.equals(r.server)) out.add(r);
        }
        return out;
    }

    public synchronized List<Recording> allRecordings() {
        return new ArrayList<>(data.recordings);
    }

    /**
     * Human-readable one-line coverage summary for a server+dimension,
     * used by the menu and the "recording started" screen message.
     * Returns null when nothing is covered yet.
     */
    public synchronized String coverageLine(String server, String dimension) {
        Coverage cov = data.coverage.get(covKey(server, dimension));
        if (cov == null || cov.ranges == null || cov.ranges.isEmpty()) return null;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkRange r : cov.ranges) {
            if (r == null) continue;
            minX = Math.min(minX, r.minX);
            maxX = Math.max(maxX, r.maxX);
            minZ = Math.min(minZ, r.minZ);
            maxZ = Math.max(maxZ, r.maxZ);
        }
        if (minX == Integer.MAX_VALUE) return null;
        long recorded = 0;
        for (Recording rec : data.recordings) {
            if (!server.equals(rec.server)) continue;
            DimStats ds = rec.dimensions == null ? null : rec.dimensions.get(dimension);
            if (ds != null) recorded += ds.chunkCount;
        }
        return "chunks (" + minX + ".." + maxX + ", " + minZ + ".." + maxZ + ") · " + recorded + " chunks";
    }
}
