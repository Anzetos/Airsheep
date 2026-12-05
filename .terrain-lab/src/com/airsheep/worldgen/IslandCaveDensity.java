package com.airsheep.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Applies the native noise caves inside a continuous envelope of island rock. */
record IslandCaveDensity(DensityFunction exterior, DensityFunction caves, int nativeOffset)
    implements DensityFunction.SimpleFunction {

    static final KeyDispatchDataCodec<IslandCaveDensity> CODEC = KeyDispatchDataCodec.of(
        RecordCodecBuilder.mapCodec(instance -> instance.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("exterior").forGetter(IslandCaveDensity::exterior),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("caves").forGetter(IslandCaveDensity::caves),
            Codec.INT.fieldOf("native_offset").forGetter(IslandCaveDensity::nativeOffset)
        ).apply(instance, IslandCaveDensity::new)));

    private static final int SIDE_BUFFER = 8;
    private static final int VERTICAL_BUFFER = 11;
    private static final double PROTECTED_DENSITY = .02;
    private static final double FADE_DENSITY = .13;

    @Override
    public double compute(FunctionContext context) {
        double solid = exterior.compute(context);
        int nativeY = context.blockY() + nativeOffset;
        if (solid <= PROTECTED_DENSITY || nativeY <= -60) {
            return solid;
        }
        int x = context.blockX();
        int y = context.blockY();
        int z = context.blockZ();
        double cover = Math.min(solid, sample(x, y + VERTICAL_BUFFER, z));
        if (cover <= PROTECTED_DENSITY) {
            return solid;
        }
        cover = Math.min(cover, sample(x, y - VERTICAL_BUFFER, z));
        if (cover <= PROTECTED_DENSITY) {
            return solid;
        }
        cover = Math.min(cover, sample(x - SIDE_BUFFER, y, z));
        cover = Math.min(cover, sample(x + SIDE_BUFFER, y, z));
        if (cover <= PROTECTED_DENSITY) {
            return solid;
        }
        cover = Math.min(cover, sample(x, y, z - SIDE_BUFFER));
        cover = Math.min(cover, sample(x, y, z + SIDE_BUFFER));
        if (cover <= PROTECTED_DENSITY) {
            return solid;
        }

        double strength = smooth((cover - PROTECTED_DENSITY) / FADE_DENSITY)
            * smooth((nativeY + 60) / 16.0);
        double hollow = caves.compute(new DensityFunction.SinglePointContext(x, nativeY, z));
        return Mth.lerp(strength, solid, Math.min(solid, hollow));
    }

    private double sample(int x, int y, int z) {
        return exterior.compute(new DensityFunction.SinglePointContext(x, y, z));
    }

    private static double smooth(double value) {
        double fraction = Math.clamp(value, 0.0, 1.0);
        return fraction * fraction * (3.0 - 2.0 * fraction);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new IslandCaveDensity(exterior.mapAll(visitor), caves.mapAll(visitor), nativeOffset));
    }

    @Override
    public double minValue() {
        return Math.min(exterior.minValue(), caves.minValue());
    }

    @Override
    public double maxValue() {
        return exterior.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<IslandCaveDensity> codec() {
        return CODEC;
    }
}
