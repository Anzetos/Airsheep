package com.airsheep.skyislands;

import java.util.Map;
import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

final class IslandBiomes extends BiomeSource {
    static final MapCodec<IslandBiomes> CODEC = Codec.unboundedMap(Codec.STRING, Biome.CODEC)
        .fieldOf("surfaces").xmap(IslandBiomes::new, source -> source.surfaces);
    private final Map<String, Holder<Biome>> surfaces;

    private IslandBiomes(Map<String, Holder<Biome>> surfaces) {
        this.surfaces = Map.copyOf(surfaces);
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return surfaces.values().stream().distinct();
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
        IslandTerrain terrain = IslandTerrain.unwrap(sampler.depth());
        if (terrain == null) return surfaces.get("air");
        String surface = terrain.layout().column(QuartPos.toBlock(x), QuartPos.toBlock(z)).surface(QuartPos.toBlock(y));
        return surfaces.getOrDefault(surface, surfaces.get("plains"));
    }
}
