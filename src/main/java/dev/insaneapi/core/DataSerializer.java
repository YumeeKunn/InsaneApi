package dev.insaneapi.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Serializes one chunk snapshot into the dump file format.
 * Runs on the dump worker thread only.
 *
 * Modes:
 *  - palette:  per-section palette (full block states with properties) +
 *              either a sparse non-air list or packed base64 indices,
 *              whichever text is smaller. Lossless.
 *  - detailed: every non-air block explicit {x,y,z,block,props}. Big.
 *  - filtered: only tracked blocks {lx,ly,lz,block,props}. Small.
 */
public final class DataSerializer {

    public record Result(JsonObject entry, String hash, long nonAir, List<String> notableLines) {
    }

    private DataSerializer() {
    }

    public static Result serialize(ChunkData snap, String mode,
                                   Predicate<String> trackedById, boolean includeBlockEntities) {
        JsonObject entry = new JsonObject();
        entry.addProperty("dimension", snap.dimension);
        entry.addProperty("chunkX", snap.chunkX);
        entry.addProperty("chunkZ", snap.chunkZ);

        JsonArray sectionsArr = new JsonArray();
        long nonAirTotal = 0;
        List<String> notable = new ArrayList<>();
        java.util.Set<String> notableTypes = new HashSet<>();

        for (ChunkData.SectionCopy sec : snap.sections) {
            switch (mode) {
                case "detailed" -> {
                    JsonObject so = new JsonObject();
                    so.addProperty("sectionY", sec.sectionY);
                    so.addProperty("present", true);
                    JsonArray blocks = new JsonArray();
                    long[] counter = {0};
                    iterate(sec, (lx, ly, lz, state, id) -> {
                        if (state.isAir()) return;
                        counter[0]++;
                        JsonObject b = new JsonObject();
                        b.addProperty("x", snap.chunkX * 16 + lx);
                        b.addProperty("y", sec.baseY + ly);
                        b.addProperty("z", snap.chunkZ * 16 + lz);
                        b.addProperty("block", id);
                        JsonObject props = propsJson(state);
                        if (props.size() > 0) b.add("props", props);
                        blocks.add(b);
                        maybeNotable(notable, notableTypes, trackedById, id, state,
                                snap.chunkX * 16 + lx, sec.baseY + ly, snap.chunkZ * 16 + lz);
                    });
                    so.add("blocks", blocks);
                    addBiomes(so, sec);
                    sectionsArr.add(so);
                    nonAirTotal += counter[0];
                }
                case "filtered" -> {
                    JsonArray blocks = new JsonArray();
                    long[] counter = {0};
                    iterate(sec, (lx, ly, lz, state, id) -> {
                        if (!trackedById.test(id)) return;
                        counter[0]++;
                        JsonObject b = new JsonObject();
                        b.addProperty("lx", lx);
                        b.addProperty("ly", ly);
                        b.addProperty("lz", lz);
                        b.addProperty("block", id);
                        JsonObject props = propsJson(state);
                        if (props.size() > 0) b.add("props", props);
                        blocks.add(b);
                        maybeNotable(notable, notableTypes, trackedById, id, state,
                                snap.chunkX * 16 + lx, sec.baseY + ly, snap.chunkZ * 16 + lz);
                    });
                    if (counter[0] > 0) {
                        JsonObject so = new JsonObject();
                        so.addProperty("sectionY", sec.sectionY);
                        so.addProperty("present", true);
                        so.add("blocks", blocks);
                        addBiomes(so, sec);
                        sectionsArr.add(so);
                        nonAirTotal += counter[0];
                    }
                }
                default -> { // palette
                    JsonObject so = new JsonObject();
                    so.addProperty("sectionY", sec.sectionY);
                    so.addProperty("present", true);

                    // Encounter-order palette built from position reads
                    // (version-proof: PalettedContainer.get exists on every version).
                    List<BlockState> palette = new ArrayList<>();
                    List<String> paletteIds = new ArrayList<>();
                    IdentityHashMap<BlockState, Integer> indexOf = new IdentityHashMap<>();
                    int[] indices = new int[4096];
                    JsonArray sparse = new JsonArray();
                    long nonAir = 0;
                    int pos = 0;
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lz = 0; lz < 16; lz++) {
                            for (int lx = 0; lx < 16; lx++) {
                                BlockState st = sec.states.get(lx, ly, lz);
                                Integer idx = indexOf.get(st);
                                if (idx == null) {
                                    idx = palette.size();
                                    palette.add(st);
                                    paletteIds.add(stateId(st));
                                    indexOf.put(st, idx);
                                }
                                indices[pos++] = idx;
                                if (!st.isAir()) {
                                    nonAir++;
                                    JsonObject b = new JsonObject();
                                    b.addProperty("lx", lx);
                                    b.addProperty("ly", ly);
                                    b.addProperty("lz", lz);
                                    b.addProperty("p", idx);
                                    sparse.add(b);
                                    maybeNotable(notable, notableTypes, trackedById, paletteIds.get(idx), st,
                                            snap.chunkX * 16 + lx, sec.baseY + ly, snap.chunkZ * 16 + lz);
                                }
                            }
                        }
                    }
                    nonAirTotal += nonAir;

                    JsonArray palArr = new JsonArray();
                    for (BlockState st : palette) palArr.add(paletteEntry(st));
                    so.add("palette", palArr);
                    addBiomes(so, sec);

                    if (palette.size() > 1) {
                        int bits = Math.max(1, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
                        long sparseLen = (long) nonAir * 26L;
                        long packedLen = ((4096L * bits + 7) / 8) * 4 / 3 + 40;
                        if (sparseLen <= packedLen) {
                            so.add("blocks", sparse);
                        } else {
                            byte[] packed = packIndices(indices, bits);
                            JsonObject pk = new JsonObject();
                            pk.addProperty("bits", bits);
                            pk.addProperty("data", Base64.getEncoder().encodeToString(packed));
                            so.add("packed", pk);
                        }
                    }
                    sectionsArr.add(so);
                }
            }
        }
        entry.add("sections", sectionsArr);

        if (includeBlockEntities && snap.blockEntities != null && !snap.blockEntities.isEmpty()) {
            JsonArray beArr = new JsonArray();
            for (ChunkData.BeRecord be : snap.blockEntities) {
                JsonObject o = new JsonObject();
                o.addProperty("x", be.x);
                o.addProperty("y", be.y);
                o.addProperty("z", be.z);
                o.addProperty("type", be.type);
                if (be.spawn != null) o.addProperty("spawnEntity", be.spawn);
                if (be.nbt != null) o.add("nbt", NbtJson.convert(be.nbt));
                beArr.add(o);
            }
            entry.add("blockEntities", beArr);
        }

        String hash = sha256Hex16(normalizeForHash(entry).toString());
        return new Result(entry, hash, nonAirTotal, notable);
    }

    private interface PosVisitor {
        void visit(int lx, int ly, int lz, BlockState state, String blockId);
    }

    private static void iterate(ChunkData.SectionCopy sec, PosVisitor visitor) {
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    BlockState st = sec.states.get(lx, ly, lz);
                    visitor.visit(lx, ly, lz, st, stateId(st));
                }
            }
        }
    }

    private static void addBiomes(JsonObject sectionObj, ChunkData.SectionCopy sec) {
        if (sec.biomes != null && !sec.biomes.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (String b : sec.biomes) arr.add(b);
            sectionObj.add("biomes", arr);
        }
    }

    private static void maybeNotable(List<String> notable, java.util.Set<String> seenTypes,
                                     Predicate<String> trackedById,
                                     String blockId, BlockState state, int x, int y, int z) {
        if (!trackedById.test(blockId)) return;
        // Spawner lines are emitted by the engine from block-entity data (shows the mob type)
        if (blockId.equals("minecraft:spawner")) return;
        boolean firstOfType = seenTypes.add(blockId);
        if (!firstOfType && notable.size() >= 6) return;
        if (notable.size() >= 12) return;
        String name = state.getBlock().getName().getString();
        notable.add(name + " @ (" + x + ", " + y + ", " + z + ")");
    }

    public static String stateId(BlockState state) {
        Block block = state.getBlock();
        var key = BuiltInRegistries.BLOCK.getKey(block);
        return key == null ? "minecraft:air" : key.toString();
    }

    public static String blockId(Block block) {
        var key = BuiltInRegistries.BLOCK.getKey(block);
        return key == null ? "minecraft:air" : key.toString();
    }

    /** Full property map for a state, sorted by property name. Empty if the state has no properties. */
    public static JsonObject propsJson(BlockState state) {
        JsonObject props = new JsonObject();
        Map<String, String> sorted = new TreeMap<>();
        for (Property<?> prop : state.getProperties()) {
            Object value = state.getValue(prop);
            @SuppressWarnings({"unchecked", "rawtypes"})
            String valueName = ((Property) prop).getName((Comparable) value);
            sorted.put(prop.getName(), valueName);
        }
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            props.addProperty(e.getKey(), e.getValue());
        }
        return props;
    }

    /** Palette entry: plain id string, or {id, props} when the state has properties. */
    public static JsonElement paletteEntry(BlockState state) {
        String id = stateId(state);
        JsonObject props = propsJson(state);
        if (props.size() == 0) {
            return new JsonPrimitive(id);
        }
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.add("props", props);
        return o;
    }

    /** Continuous LSB-first bit packing of palette indices (our own chunkdump packing). */
    public static byte[] packIndices(int[] indices, int bits) {
        byte[] out = new byte[(indices.length * bits + 7) / 8];
        int bitPos = 0;
        for (int v : indices) {
            for (int b = 0; b < bits; b++) {
                if (((v >>> b) & 1) != 0) {
                    out[bitPos >>> 3] |= (byte) (1 << (bitPos & 7));
                }
                bitPos++;
            }
        }
        return out;
    }

    /**
     * Copy of the entry with flowing-fluid states normalized for hashing:
     * water/lava palette entries collapse to the plain block id and the
     * "level" property is dropped, so endless fluid ticks do not look like
     * content changes (which caused duplicate revisions).
     */
    private static JsonObject normalizeForHash(JsonObject entry) {
        JsonObject copy = (JsonObject) entry.deepCopy();
        JsonArray sections = copy.getAsJsonArray("sections");
        if (sections == null) return copy;
        for (JsonElement se : sections) {
            JsonObject sec = se.getAsJsonObject();
            JsonArray palette = sec.getAsJsonArray("palette");
            if (palette != null) {
                for (int i = 0; i < palette.size(); i++) {
                    JsonElement pe = palette.get(i);
                    if (pe.isJsonObject()) {
                        String id = pe.getAsJsonObject().get("id").getAsString();
                        if (id.equals("minecraft:water") || id.equals("minecraft:lava")) {
                            palette.set(i, new JsonPrimitive(id));
                        }
                    }
                }
            }
            JsonArray blocks = sec.getAsJsonArray("blocks");
            if (blocks != null) {
                for (JsonElement be : blocks) {
                    if (!be.isJsonObject()) continue;
                    JsonObject b = be.getAsJsonObject();
                    JsonElement idEl = b.get("block");
                    if (idEl != null && (idEl.getAsString().equals("minecraft:water")
                            || idEl.getAsString().equals("minecraft:lava"))) {
                        JsonObject props = b.getAsJsonObject("props");
                        if (props != null) {
                            props.remove("level");
                            if (props.size() == 0) b.remove("props");
                        }
                    }
                }
            }
        }
        return copy;
    }

    public static String sha256Hex16(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            return "0000000000000000";
        }
    }

    /** Minimal NBT -> JSON converter (numbers, strings, lists, compounds; arrays as SNBT text). */
    public static final class NbtJson {
        private NbtJson() {
        }

        public static JsonElement convert(Tag tag) {
            if (tag == null) return new JsonPrimitive("");
            return switch (tag.getId()) {
                case 1 -> new JsonPrimitive(((ByteTag) tag).value());
                case 2 -> new JsonPrimitive(((ShortTag) tag).value());
                case 3 -> new JsonPrimitive(((IntTag) tag).value());
                case 4 -> new JsonPrimitive(((LongTag) tag).value());
                case 5 -> {
                    float f = ((FloatTag) tag).value();
                    yield (Float.isNaN(f) || Float.isInfinite(f))
                            ? new JsonPrimitive(Float.toString(f))
                            : new JsonPrimitive(f);
                }
                case 6 -> {
                    double d = ((DoubleTag) tag).value();
                    yield (Double.isNaN(d) || Double.isInfinite(d))
                            ? new JsonPrimitive(Double.toString(d))
                            : new JsonPrimitive(d);
                }
                case 8 -> new JsonPrimitive(((StringTag) tag).value());
                case 9 -> {
                    JsonArray arr = new JsonArray();
                    for (Tag child : (ListTag) tag) arr.add(convert(child));
                    yield arr;
                }
                case 10 -> {
                    JsonObject obj = new JsonObject();
                    CompoundTag comp = (CompoundTag) tag;
                    for (String key : comp.keySet()) {
                        obj.add(key, convert(comp.get(key)));
                    }
                    yield obj;
                }
                default -> new JsonPrimitive(tag.toString());
            };
        }
    }

    // kept for potential future use / debugging
    @SuppressWarnings("unused")
    private static final Map<String, String> UNUSED = new HashMap<>();
    @SuppressWarnings("unused")
    private static final Object AIR_REF = Blocks.AIR;
}
