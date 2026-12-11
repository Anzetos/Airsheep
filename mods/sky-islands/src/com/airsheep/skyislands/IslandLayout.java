package com.airsheep.skyislands;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;

import static com.airsheep.skyislands.IslandNoise.*;

final class IslandLayout {
    static final int MIN_Y = -256;
    static final int HEIGHT = 832;
    static final int GROUND_LIMIT = -104;
    static final int SKY_LIMIT = MIN_Y + HEIGHT - 6;

    record Vertical(double bottom, double top) {
        double density(int y) {
            return Math.min(y - bottom, top - y);
        }
    }

    record Column(PlateAtlas.Sample plate, long fragment, double base, Vertical main,
                  List<Vertical> satellites, double ground) {
        double density(int y) {
            if (y < GROUND_LIMIT) return ground - y;
            double score = main == null ? -1 : main.density(y);
            for (Vertical satellite : satellites) score = Math.max(score, satellite.density(y));
            return score;
        }

        String surface(int y) {
            if (y < GROUND_LIMIT) return "ground";
            if (main != null && y >= main.bottom - 4 && y <= main.top + 10) return plate.surface();
            for (Vertical satellite : satellites) {
                if (y >= satellite.bottom - 4 && y <= satellite.top + 6) return "satellite";
            }
            return "air";
        }
    }

    private final long seed;
    private final PlateAtlas atlas;
    private final IslandSatellites satellites;
    private record Draft(PlateAtlas.Sample plate, long fragment, double base, int bottom, int top, double clearance) {
        boolean solid() { return top >= bottom; }
    }

    private static final class ChunkColumns {
        final Draft[] drafts = new Draft[256];
        final Column[] columns = new Column[256];
    }

    private final ThreadLocal<LinkedHashMap<Long, ChunkColumns>> columns =
        ThreadLocal.withInitial(() -> new LinkedHashMap<>(8, .75f, true));

    IslandLayout(long seed, BiFunction<Integer, Integer, String> vanilla) {
        this.seed = seed;
        this.atlas = new PlateAtlas(seed, vanilla);
        this.satellites = new IslandSatellites(seed, atlas, (x, z) -> joined(x, z, draft(x, z)));
    }

    Column column(int x, int z) {
        var chunk = chunk(x, z);
        int index = index(x, z);
        if (chunk.columns[index] == null) {
            Draft draft = draft(x, z);
            var main = joined(x, z, draft);
            double ground = -175 + 18 * noise(seed + 20, x, z, 140)
                + 9 * noise(seed + 21, x, z, 36) + 3 * noise(seed + 22, x, z, 12);
            chunk.columns[index] = new Column(draft.plate, draft.fragment, draft.base, main, satellites.at(x, z), ground);
        }
        return chunk.columns[index];
    }

    private ChunkColumns chunk(int x, int z) {
        long chunk = (long) (x >> 4) << 32 | (z >> 4) & 0xffffffffL;
        var cache = columns.get();
        var values = cache.computeIfAbsent(chunk, ignored -> new ChunkColumns());
        if (cache.size() > 32) cache.pollFirstEntry();
        return values;
    }

    private static int index(int x, int z) {
        return (z & 15) * 16 + (x & 15);
    }

    private Draft draft(int x, int z) {
        var values = chunk(x, z).drafts;
        int index = index(x, z);
        if (values[index] == null) values[index] = main(x, z, atlas.sample(x, z));
        return values[index];
    }

    private Draft main(int x, int z, PlateAtlas.Sample plate) {
        if (plate.plate() == null || plate.edge() <= 0 || plate.sectorEdge() <= 0) return empty(plate);
        var owner = plate.plate();
        var rim = new IslandFractures.Rim();
        var fragment = owner.fracture().locate(plate.warpedX(), plate.warpedZ(), rim);
        rim.add(plate.edge(), IslandFractures.shape(mix(owner.id() ^ 1823) ^ fragment.id()));
        if (Double.isFinite(plate.sectorEdge())) rim.add(plate.sectorEdge(), IslandFractures.shape(plate.sectorSeam()));
        if (rim.clearance <= 0 || fragment.samples() == 0) return empty(plate);
        double base = owner.mean() + owner.deviation() * fragmentHeight(mix(owner.id() + 3167) ^ fragment.id());
        Vertical planned = island(x, z, plate, base, fragment, rim);
        int top = (int) Math.floor(planned.top());
        int bottom = Math.min(top, (int) Math.ceil(planned.bottom()));
        return new Draft(plate, fragment.id(), base, bottom, top, rim.clearance);
    }

    private static Draft empty(PlateAtlas.Sample plate) {
        return new Draft(plate, 0, Double.NaN, 1, 0, 0);
    }

    private Vertical joined(int x, int z, Draft own) {
        if (!own.solid()) return null;
        if (own.clearance < 2 && !hasInterior(x, z, own.fragment)) return null;
        int bottom = own.bottom;
        // Share the lowest roof at each voxel corner. Even steep diagonal banks then have a common solid layer.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                Draft neighbor = draft(x + dx, z + dz);
                if (neighbor.solid() && neighbor.fragment == own.fragment) bottom = Math.min(bottom, neighbor.top);
            }
        }
        return new Vertical(bottom - .5, own.top + .5);
    }

    private boolean hasInterior(int x, int z, long fragment) {
        for (int dz = -4; dz <= 4; dz += 2) {
            for (int dx = -4; dx <= 4; dx += 2) {
                Draft neighbor = draft(x + dx, z + dz);
                if (neighbor.fragment == fragment && neighbor.clearance >= 2) return true;
            }
        }
        return false;
    }

    PlateAtlas.Beach beach(int x, int z) {
        return atlas.beach(x, z);
    }

    long seed() {
        return seed;
    }

    static double fragmentHeight(long key) {
        // Keep the normal tails beyond three standard deviations, within the buildable altitude range.
        double draw = normal(key);
        while (Math.abs(draw) > 4.8) {
            key = mix(key + 1);
            draw = normal(key);
        }
        return draw;
    }

    private Vertical island(int x, int z, PlateAtlas.Sample plate, double base, IslandFractures.Leaf fragment,
                            IslandFractures.Rim rim) {
        String biome = plate.surface();
        boolean mountains = biome.contains("peak") || biome.contains("slope") || biome.equals("grove");
        boolean eroded = biome.contains("badlands") || biome.contains("windswept");
        boolean shallow = biome.contains("swamp") || biome.contains("beach") || biome.contains("plains");
        double relief = (mountains ? 34 : eroded ? 23 : shallow ? 9 : 17)
            * noise(seed + 33, x, z, 56) + (mountains ? 10 : 5) * noise(seed + 34, x, z, 17);
        double thickness = (mountains || eroded ? 48 : shallow ? 26 : 38) + 12 * unit(fragment.id() + 72);
        double scale = clamp(Math.sqrt(fragment.samples()) / 8, .18, 1);
        double crest = base + relief - rim.topCut;
        double rootNoise = 6 * noise(seed + biome.hashCode(), x, z, 21) + 2 * noise(seed + 43, x, z, 7);
        double interiorDepth = Math.max(4, relief + thickness * scale - rootNoise);
        double depth = (interiorDepth - rim.topCut * .34) * rim.rootSupport;
        return new Vertical(crest - depth, crest);
    }
}
