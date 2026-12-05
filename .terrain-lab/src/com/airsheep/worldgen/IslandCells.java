package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

record IslandCells(DensityFunction warpX, DensityFunction warpZ, NoiseHolder seed, int band)
    implements DensityFunction.SimpleFunction {

    static final KeyDispatchDataCodec<IslandCells> CODEC = KeyDispatchDataCodec.of(
        RecordCodecBuilder.mapCodec(instance -> instance.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("warp_x").forGetter(IslandCells::warpX),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("warp_z").forGetter(IslandCells::warpZ),
            NoiseHolder.CODEC.fieldOf("seed").forGetter(IslandCells::seed),
            Codec.intRange(0, 3).fieldOf("band").forGetter(IslandCells::band)
        ).apply(instance, IslandCells::new)));

    static final int CELL = 384;
    private static final IslandBand[] TIERS = {IslandBand.LOW, IslandBand.MIDDLE, IslandBand.HIGH, IslandBand.EXTREME};

    record Footprint(IslandBand band, boolean large, List<Center> centers) {}
    record Center(int x, int z) {}

    @Override
    public double compute(FunctionContext context) {
        double x = context.blockX() + warpX.compute(context);
        double z = context.blockZ() + warpZ.compute(context);
        int cx = (int) Math.floor(x / CELL);
        int cz = (int) Math.floor(z / CELL);
        long key = cellKey(cx, cz);
        int owner = owner(key);
        if (owner != band) {
            return -1;
        }
        double lx = x - center(cx, key + 1);
        double lz = z - center(cz, key + 2);
        if (large(key)) {
            return ellipse(lx, lz, 82 + 43 * unit(mix(key + 4)),
                68 + 41 * unit(mix(key + 5)), mix(key + 6));
        }
        int pieces = pieceCount(key);
        int first = firstCorner(key);
        double density = -1;
        for (int i = 0; i < pieces; i++) {
            int corner = first + i & 3;
            long shape = mix(key + 17 + corner * 397L);
            double dx = offset(corner & 1, shape + 1);
            double dz = offset(corner & 2, shape + 2);
            density = Math.max(density, ellipse(lx - dx, lz - dz, 29 + 14 * unit(mix(shape + 3)),
                24 + 15 * unit(mix(shape + 4)), shape));
        }
        return density;
    }

    Footprint footprint(int cx, int cz) {
        long key = cellKey(cx, cz);
        int owner = owner(key);
        if (owner < 0) {
            return null;
        }
        double x = center(cx, key + 1);
        double z = center(cz, key + 2);
        IslandBand tier = TIERS[owner];
        if (large(key)) {
            return new Footprint(tier, true, List.of(unwarp(x, z, tier.center())));
        }
        List<Center> centers = new ArrayList<>(4);
        for (int i = 0; i < pieceCount(key); i++) {
            int corner = firstCorner(key) + i & 3;
            long shape = mix(key + 17 + corner * 397L);
            centers.add(unwarp(x + offset(corner & 1, shape + 1), z + offset(corner & 2, shape + 2), tier.center()));
        }
        return new Footprint(tier, false, List.copyOf(centers));
    }

    private Center unwarp(double x, double z, int y) {
        int wx = (int) Math.round(x);
        int wz = (int) Math.round(z);
        for (int i = 0; i < 6; i++) {
            var context = new DensityFunction.SinglePointContext(wx, y, wz);
            wx = (int) Math.round(x - warpX.compute(context));
            wz = (int) Math.round(z - warpZ.compute(context));
        }
        return new Center(wx, wz);
    }

    private long cellKey(int cx, int cz) {
        return mix(Double.doubleToLongBits(seed.getValue(cx * 211.5 + 37, 0, cz * 191.5 - 53))
            ^ ((long) cx * 341873128712L) ^ ((long) cz * 132897987541L));
    }

    private static int owner(long key) {
        double tier = unit(key);
        return tier < .19 ? 0 : tier < .51 ? 1 : tier < .77 ? 2 : tier < .92 ? 3 : -1;
    }

    private static double center(int cell, long shift) {
        return (cell + .5) * CELL + (unit(mix(shift)) - .5) * 50;
    }

    private static double offset(int bit, long shift) {
        return (bit == 0 ? -68 : 68) + (unit(mix(shift)) - .5) * 18;
    }

    private static boolean large(long key) {
        return unit(mix(key + 3)) < .25;
    }

    private static int pieceCount(long key) {
        return 2 + (int) (unit(mix(key + 7)) * 3);
    }

    private static int firstCorner(long key) {
        return (int) (unit(mix(key + 8)) * 4);
    }

    private static double ellipse(double x, double z, double rx, double rz, long shape) {
        double angle = unit(shape) * Math.PI * 2;
        double u = (x * Math.cos(angle) - z * Math.sin(angle)) / rx;
        double v = (x * Math.sin(angle) + z * Math.cos(angle)) / rz;
        double distance = Math.sqrt(u * u + v * v);
        if (distance > 1.13) {
            return -.10;
        }
        double bearing = Math.atan2(v, u);
        double rim = 1 + .082 * Math.sin(3 * bearing + angle) + .035 * Math.cos(5 * bearing - angle);
        return .008 * Math.min(rx, rz) * (rim - distance);
    }

    private static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }

    private static double unit(long x) {
        return (x >>> 11) * 0x1.0p-53;
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new IslandCells(warpX.mapAll(visitor), warpZ.mapAll(visitor),
            visitor.visitNoise(seed), band));
    }

    @Override
    public double minValue() {
        return -1;
    }

    @Override
    public double maxValue() {
        return 1.2;
    }

    @Override
    public KeyDispatchDataCodec<IslandCells> codec() {
        return CODEC;
    }
}
