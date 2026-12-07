package com.hall.oreseed.client;

import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Seed se chunks generate karke ore positions nikalta hai, aur JSON me save/load karta hai. */
public final class OreScanner {
    // type index: 0 diamond, 1 emerald, 2 gold, 3 ancient debris
    private static final Map<Block, Integer> TYPES = Map.of(
            Blocks.DIAMOND_ORE, 0, Blocks.DEEPSLATE_DIAMOND_ORE, 0,
            Blocks.EMERALD_ORE, 1, Blocks.DEEPSLATE_EMERALD_ORE, 1,
            Blocks.GOLD_ORE, 2, Blocks.DEEPSLATE_GOLD_ORE, 2,
            Blocks.ANCIENT_DEBRIS, 3
    );

    /** Har entry: {x, y, z, type}. Immutable list, har baar poori replace hoti hai. */
    public static volatile List<int[]> ores = List.of();

    private OreScanner() {}

    /** SERVER THREAD pe chalao (server.execute(...)). */
    public static List<int[]> scan(ServerLevel level, ChunkPos center, int radius) {
        List<int[]> found = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int minY = level.getMinY();
        int maxY = minY + level.getHeight();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = center.x() + dx;
                int cz = center.z() + dz;
                ChunkAccess chunk = level.getChunk(cx, cz, ChunkStatus.FULL, true); // force generate
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = minY; y < maxY; y++) {
                            pos.set(cx * 16 + x, y, cz * 16 + z);
                            Integer type = TYPES.get(chunk.getBlockState(pos).getBlock());
                            if (type != null) {
                                found.add(new int[]{pos.getX(), pos.getY(), pos.getZ(), type});
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    private static Path file(long seed) {
        return FabricLoader.getInstance().getGameDir().resolve("oreseed").resolve(seed + ".json");
    }

    public static void save(long seed, List<int[]> list) throws IOException {
        Path p = file(seed);
        Files.createDirectories(p.getParent());
        Files.writeString(p, new Gson().toJson(list));
    }

    /** @return ore count, ya -1 agar is seed ki file nahi mili. */
    public static int load(long seed) throws IOException {
        Path p = file(seed);
        if (!Files.exists(p)) return -1;
        try (Reader r = Files.newBufferedReader(p)) {
            int[][] arr = new Gson().fromJson(r, int[][].class);
            ores = List.of(arr);
            return arr.length;
        }
    }
}
