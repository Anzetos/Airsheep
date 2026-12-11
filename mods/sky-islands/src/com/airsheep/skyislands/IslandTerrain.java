package com.airsheep.skyislands;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

final class IslandTerrain implements DensityFunction.SimpleFunction {
    static final KeyDispatchDataCodec<IslandTerrain> CODEC = KeyDispatchDataCodec.of(
        RecordCodecBuilder.mapCodec(instance -> instance.group(
            MultiNoiseBiomeSource.CODEC.fieldOf("overworld").forGetter(d -> d.overworld),
            NoiseHolder.CODEC.fieldOf("seed").forGetter(d -> d.seed),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("temperature").forGetter(d -> d.temperature),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("vegetation").forGetter(d -> d.vegetation),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("continents").forGetter(d -> d.continents),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("erosion").forGetter(d -> d.erosion),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("ridges").forGetter(d -> d.ridges)
        ).apply(instance, IslandTerrain::new)));

    private final MultiNoiseBiomeSource overworld;
    private final NoiseHolder seed;
    private final DensityFunction temperature;
    private final DensityFunction vegetation;
    private final DensityFunction continents;
    private final DensityFunction erosion;
    private final DensityFunction ridges;
    private final IslandLayout layout;

    private IslandTerrain(MultiNoiseBiomeSource overworld, NoiseHolder seed, DensityFunction temperature,
                          DensityFunction vegetation, DensityFunction continents, DensityFunction erosion,
                          DensityFunction ridges) {
        this(overworld, seed, temperature, vegetation, continents, erosion, ridges, null);
    }

    private IslandTerrain(MultiNoiseBiomeSource overworld, NoiseHolder seed, DensityFunction temperature,
                          DensityFunction vegetation, DensityFunction continents, DensityFunction erosion,
                          DensityFunction ridges, IslandLayout shared) {
        this.overworld = overworld;
        this.seed = seed;
        this.temperature = temperature;
        this.vegetation = vegetation;
        this.continents = continents;
        this.erosion = erosion;
        this.ridges = ridges;
        long identity = Double.doubleToLongBits(seed.getValue(137, 11, -89))
            ^ Long.rotateLeft(Double.doubleToLongBits(seed.getValue(-291, 23, 577)), 29);
        layout = shared != null ? shared : new IslandLayout(identity, this::nativeBiome);
    }

    private String nativeBiome(int x, int z) {
        var point = new SinglePointContext(x, 0, z);
        var climate = Climate.target((float) temperature.compute(point), (float) vegetation.compute(point),
            (float) continents.compute(point), (float) erosion.compute(point), 0, (float) ridges.compute(point));
        return overworld.getNoiseBiome(climate).unwrapKey().orElseThrow().location().getPath();
    }

    IslandLayout layout() {
        return layout;
    }

    static IslandTerrain unwrap(DensityFunction function) {
        while (function instanceof DensityFunctions.HolderHolder holder) {
            function = holder.function().value();
        }
        return function instanceof IslandTerrain terrain ? terrain : null;
    }

    @Override
    public double compute(FunctionContext context) {
        int y = context.blockY();
        return y >= IslandLayout.SKY_LIMIT ? -1 : layout.column(context.blockX(), context.blockZ()).density(y);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        var wired = visitor.visitNoise(seed);
        if (seed.noise() != null && seed.noise() == wired.noise()) {
            // Keep one layout for terrain, surface-height queries and biome selection per seeded router.
            return visitor.apply(this);
        }
        return visitor.apply(new IslandTerrain(overworld, wired, temperature.mapAll(visitor),
            vegetation.mapAll(visitor), continents.mapAll(visitor), erosion.mapAll(visitor), ridges.mapAll(visitor), null));
    }

    @Override public double minValue() { return -1024; }
    @Override public double maxValue() { return 1024; }
    @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }
}
