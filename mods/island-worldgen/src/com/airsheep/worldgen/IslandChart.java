package com.airsheep.worldgen;

import net.minecraft.core.BlockPos;

final class IslandChart {
    private IslandChart() {}

    enum Kind {
        LARGE, GROUP, SINGLE, STATION, STATION_PLANNED;

        boolean isStation() {
            return this == STATION || this == STATION_PLANNED;
        }
    }

    record Node(BlockPos position, IslandBand band, Kind kind, int members, boolean partial, long stationChunk) {
        Node(BlockPos position, IslandBand band, Kind kind, int members, boolean partial) {
            this(position, band, kind, members, partial, 0);
        }
    }
}
