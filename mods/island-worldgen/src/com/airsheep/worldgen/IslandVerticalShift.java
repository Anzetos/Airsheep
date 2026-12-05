package com.airsheep.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Evaluates the native Overworld profile in one island's local vertical coordinate system. */
record IslandVerticalShift(DensityFunction terrain, int offset) implements DensityFunction.SimpleFunction {
    static final KeyDispatchDataCodec<IslandVerticalShift> CODEC = KeyDispatchDataCodec.of(
        RecordCodecBuilder.mapCodec(instance -> instance.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("terrain").forGetter(IslandVerticalShift::terrain),
            Codec.INT.fieldOf("offset").forGetter(IslandVerticalShift::offset)
        ).apply(instance, IslandVerticalShift::new)));

    @Override
    public double compute(FunctionContext context) {
        return terrain.compute(new DensityFunction.SinglePointContext(context.blockX(), context.blockY() + offset, context.blockZ()));
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new IslandVerticalShift(terrain.mapAll(visitor), offset));
    }

    @Override
    public double minValue() {
        return terrain.minValue();
    }

    @Override
    public double maxValue() {
        return terrain.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<IslandVerticalShift> codec() {
        return CODEC;
    }
}
