package com.airsheep.worldgen;

enum IslandBand {
    GROUND("ground", -1664, -1000, 0x647279),
    LOW("low", -768, -420, 0x70ad69),
    MIDDLE("middle", -48, 320, 0x50ad9c),
    HIGH("high", 672, 1048, 0x789dd0),
    EXTREME("extreme", 1440, 2032, 0xb6a5d2);

    static final int MAX_SURFACE_OFFSET = 176;
    private static final IslandBand[] BANDS = values();
    private static final IslandBand[] SPAWN_ORDER = {MIDDLE, LOW, HIGH, EXTREME};
    final String key;
    final int color;
    private final int center;
    private final int upper;

    IslandBand(String key, int center, int upper, int color) {
        this.key = key;
        this.center = center;
        this.upper = upper;
        this.color = color;
    }

    static IslandBand at(int y) {
        for (IslandBand band : BANDS) {
            if (y < band.upper) {
                return band;
            }
        }
        return EXTREME;
    }

    static IslandBand[] spawnOrder() {
        return SPAWN_ORDER;
    }

    int terrainSampleY() {
        return center - 32;
    }

    int center() {
        return center;
    }
}
