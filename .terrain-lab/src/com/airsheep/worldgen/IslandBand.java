package com.airsheep.worldgen;

enum IslandBand {
    GROUND("ground", -1664, -1000, 0x647279),
    LOW("low", -788, -683, 0x70ad69),
    MIDDLE("middle", -614, -125, 0x50ad9c),
    HIGH("high", 386, 986, 0x789dd0),
    EXTREME("extreme", 1586, 2032, 0xb6a5d2);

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

    int center() {
        return center;
    }
}
