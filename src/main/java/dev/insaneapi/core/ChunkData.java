package dev.insaneapi.core;

import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Immutable main-thread snapshot of one chunk, captured when the chunk
 * loads (or unloads). Paletted containers are copied on the client thread
 * so the dump worker can serialize them safely in the background.
 */
public final class ChunkData {

    public final String dimension;
    public final int chunkX;
    public final int chunkZ;
    public final List<SectionCopy> sections;
    public final List<BeRecord> blockEntities;
    /** True for stop-time final captures (bypass the revision cooldown). */
    public final boolean forceWrite;

    public ChunkData(String dimension, int chunkX, int chunkZ,
                         List<SectionCopy> sections, List<BeRecord> blockEntities, boolean forceWrite) {
        this.dimension = dimension;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.sections = sections;
        this.blockEntities = blockEntities;
        this.forceWrite = forceWrite;
    }

    public static final class SectionCopy {
        public final int sectionY;
        public final int baseY;
        public final PalettedContainer<BlockState> states;
        public final List<String> biomes;

        public SectionCopy(int sectionY, int baseY, PalettedContainer<BlockState> states, List<String> biomes) {
            this.sectionY = sectionY;
            this.baseY = baseY;
            this.states = states;
            this.biomes = biomes;
        }

        @SuppressWarnings("unused")
        public LevelChunkSection unusedRef() {
            return null;
        }
    }

    public static final class BeRecord {
        public final int x;
        public final int y;
        public final int z;
        public final String type;
        public final CompoundTag nbt;
        /** Spawned mob entity id for spawner block entities (e.g. "minecraft:zombie"), else null. */
        public final String spawn;

        public BeRecord(int x, int y, int z, String type, CompoundTag nbt, String spawn) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.type = type;
            this.nbt = nbt;
            this.spawn = spawn;
        }
    }
}
