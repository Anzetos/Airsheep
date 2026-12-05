package com.airsheep.worldgen;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;

/** Fixed world-space tiles, shared by ordinary and debug chart views. */
record IslandMapTile(int x, int z) {
    static final int SIZE = 2048;
    static final int MAX_PAN = 16384;
    static final int ROUTE_MARGIN = 3072;

    static IslandMapTile at(int x, int z) {
        return new IslandMapTile(Math.floorDiv(x, SIZE), Math.floorDiv(z, SIZE));
    }

    long centerX() {
        return (long) x * SIZE + SIZE / 2;
    }

    long centerZ() {
        return (long) z * SIZE + SIZE / 2;
    }

    boolean contains(BlockPos pos) {
        return equals(at(pos.getX(), pos.getZ()));
    }

    long distanceSquared(BlockPos origin) {
        long dx = centerX() - origin.getX();
        long dz = centerZ() - origin.getZ();
        return dx * dx + dz * dz;
    }

    record Window(IslandMapTile low, IslandMapTile high) {
        static Window around(BlockPos center, int radius) {
            return new Window(at(center.getX() - radius, center.getZ() - radius),
                at(center.getX() + radius - 1, center.getZ() + radius - 1));
        }

        List<IslandMapTile> tiles() {
            var tiles = new ArrayList<IslandMapTile>();
            for (int z = low.z; z <= high.z; z++) {
                for (int x = low.x; x <= high.x; x++) {
                    tiles.add(new IslandMapTile(x, z));
                }
            }
            return tiles;
        }

        int count() {
            return (high.x - low.x + 1) * (high.z - low.z + 1);
        }
    }
}
