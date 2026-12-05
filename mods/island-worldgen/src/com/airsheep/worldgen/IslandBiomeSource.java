package com.airsheep.worldgen;

import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.TreeMap;
import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;

/** Runs the standard Overworld biome selector at island-relative height. */
final class IslandBiomeSource extends BiomeSource {
    private static final int NATIVE_DATUM = 48;
    private static final long LAND = Climate.quantizeCoord(-.08f);
    private static final long VALLEY = Climate.quantizeCoord(.40f);
    private static final Codec<Map<ResourceLocation, List<Holder<Biome>>>> BANDS =
        Codec.unboundedMap(ResourceLocation.CODEC, Biome.CODEC.listOf(4, 4));

    static final MapCodec<IslandBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        MultiNoiseBiomeSource.CODEC.fieldOf("overworld").forGetter(source -> source.overworld),
        Biome.CODEC.fieldOf("ground").forGetter(source -> source.ground),
        BANDS.fieldOf("bands").forGetter(source -> source.bands)
    ).apply(instance, IslandBiomeSource::new));

    private final MultiNoiseBiomeSource overworld;
    private final Holder<Biome> ground;
    private final Map<ResourceLocation, List<Holder<Biome>>> bands;

    private IslandBiomeSource(MultiNoiseBiomeSource overworld, Holder<Biome> ground,
                              Map<ResourceLocation, List<Holder<Biome>>> bands) {
        this.overworld = overworld;
        this.ground = ground;
        this.bands = Collections.unmodifiableMap(new TreeMap<>(bands));
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.concat(Stream.of(ground), bands.values().stream().flatMap(List::stream));
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
        int height = QuartPos.toBlock(y);
        IslandBand band = IslandBand.at(height);
        if (band == IslandBand.GROUND) {
            return ground;
        }
        var climate = sampler.sample(x, QuartPos.fromBlock(height - band.center() + NATIVE_DATUM), z);
        var selected = resolve(overworld.getNoiseBiome(climate));
        if (selected == null) {
            // Where the native map calls for an ocean or river, keep its climate but sample nearby dry terrain.
            long ridges = climate.weirdness();
            if (Math.abs(ridges) < VALLEY) {
                ridges = ridges < 0 ? -VALLEY : VALLEY;
            }
            selected = resolve(overworld.getNoiseBiome(new Climate.TargetPoint(climate.temperature(), climate.humidity(),
                Math.max(climate.continentalness(), LAND), climate.erosion(), climate.depth(), ridges)));
        }
        if (selected == null) {
            selected = bands.get(ResourceLocation.withDefaultNamespace("plains"));
        }
        return selected.get(band.ordinal() - 1);
    }

    private List<Holder<Biome>> resolve(Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> bands.get(key.location())).orElse(null);
    }
}
