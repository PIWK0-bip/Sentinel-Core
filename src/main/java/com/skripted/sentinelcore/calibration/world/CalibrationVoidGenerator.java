package com.skripted.sentinelcore.calibration.world;

import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * A completely empty {@link ChunkGenerator}. Every chunk it produces contains
 * no blocks, no structures and no decoration, which keeps world generation
 * cheap (there is nothing to generate) and guarantees the calibration
 * environment can never bias movement/reach heuristics with terrain.
 */
public final class CalibrationVoidGenerator extends ChunkGenerator {

    @Override
    public @NotNull BiomeProvider getDefaultBiomeProvider(@NotNull WorldInfo worldInfo) {
        return new SingleBiomeProvider();
    }

    @Override
    public boolean shouldGenerateNoise() {
        return false;
    }

    @Override
    public boolean shouldGenerateSurface() {
        return false;
    }

    @Override
    public boolean shouldGenerateCaves() {
        return false;
    }

    @Override
    public boolean shouldGenerateDecorations() {
        return false;
    }

    @Override
    public boolean shouldGenerateMobs() {
        return false;
    }

    @Override
    public boolean shouldGenerateStructures() {
        return false;
    }

    /** Locks the whole world to a single, cheap-to-compute biome. */
    private static final class SingleBiomeProvider extends BiomeProvider {
        @Override
        public @NotNull org.bukkit.block.Biome getBiome(@NotNull WorldInfo worldInfo, int x, int y, int z) {
            return org.bukkit.block.Biome.THE_VOID;
        }

        @Override
        public @NotNull List<org.bukkit.block.Biome> getBiomes(@NotNull WorldInfo worldInfo) {
            return List.of(org.bukkit.block.Biome.THE_VOID);
        }
    }
}