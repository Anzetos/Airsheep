package com.airsheep.skyislands;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

import static com.airsheep.skyislands.IslandNoise.*;

/** Sand-topped stones placed at block resolution after the terrain surface pass. */
final class BeachPebbles extends Feature<NoneFeatureConfiguration> {
    private record Pebble(long priority, int x, int y, int z, int width, int length) {
        boolean contains(int bx, int bz) {
            return width != 3 || length != 3 || bx == x + 1 || bz == z + 1;
        }

        boolean touches(Pebble other) {
            return Math.abs(y - other.y) <= 2
                && x <= other.x + other.width && other.x <= x + width
                && z <= other.z + other.length && other.z <= z + length;
        }
    }

    BeachPebbles() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        var level = context.level();
        var terrain = SkyIslands.terrain(level.getLevel());
        if (terrain == null) return false;
        IslandLayout layout = terrain.layout();
        int minX = context.origin().getX() & ~15;
        int minZ = context.origin().getZ() & ~15;
        var position = new BlockPos.MutableBlockPos();
        boolean changed = false;
        // A two-block halo lets each chunk write its own part of a pebble deterministically.
        for (int z = minZ - 2; z < minZ + 16; z++) {
            for (int x = minX - 2; x < minX + 16; x++) {
                Pebble pebble = pick(layout, x, z);
                if (pebble == null || x + pebble.width <= minX || z + pebble.length <= minZ
                    || crowded(layout, pebble) || !clear(layout, pebble)) continue;
                for (int bz = Math.max(z, minZ); bz < Math.min(z + pebble.length, minZ + 16); bz++) {
                    for (int bx = Math.max(x, minX); bx < Math.min(x + pebble.width, minX + 16); bx++) {
                        if (!pebble.contains(bx, bz)) continue;
                        level.setBlock(position.set(bx, pebble.y, bz), Blocks.ANDESITE.defaultBlockState(), 2);
                        level.setBlock(position.set(bx, pebble.y + 1, bz), Blocks.SAND.defaultBlockState(), 2);
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private static Pebble pick(IslandLayout layout, int x, int z) {
        long key = at(layout.seed() + 120, x, z);
        double intensity = unit(key + 1);
        if (intensity >= .18) return null;
        var beach = layout.beach(x, z);
        if (beach == null || intensity >= .18 * (1 - beach.distance() / 32)) return null;
        int y = (int) Math.floor(beach.mean() + 56 * (unit(key + 2) - .5));
        int width = 1 + (int) (3 * unit(key + 3));
        int length = 1 + (int) (3 * unit(key + 4));
        return new Pebble(key, x, y, z, width, length);
    }

    private static boolean crowded(IslandLayout layout, Pebble pebble) {
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                if (dx == 0 && dz == 0) continue;
                Pebble other = pick(layout, pebble.x + dx, pebble.z + dz);
                if (other != null && Long.compareUnsigned(other.priority, pebble.priority) < 0 && pebble.touches(other)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean clear(IslandLayout layout, Pebble pebble) {
        for (int z = pebble.z - 1; z <= pebble.z + pebble.length; z++) {
            for (int x = pebble.x - 1; x <= pebble.x + pebble.width; x++) {
                var column = layout.column(x, z);
                for (int y = pebble.y - 1; y <= pebble.y + 2; y++) {
                    if (column.density(y) > 0) return false;
                }
            }
        }
        return true;
    }
}
