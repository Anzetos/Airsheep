package com.airsheep.skyislands;

import static com.airsheep.skyislands.IslandNoise.*;

/** Irregular planning regions for plates that are too large to fracture in one pass. */
final class IslandSectors {
    static final int SPACING = 54;

    record Site(int x, int z, long id, double sx, double sz) {
        double distance(double px, double pz) {
            double dx = px - sx;
            double dz = pz - sz;
            return dx * dx + dz * dz;
        }
    }

    record Sample(Site site, double edge, long seam) {}
    private record Neighborhood(int x, int z, Site[] sites) {}

    private final long seed;
    private final ThreadLocal<Neighborhood> recent = new ThreadLocal<>();

    IslandSectors(long seed) {
        this.seed = seed;
    }

    Sample sample(double x, double z) {
        // Coordinates are in climate samples. A broad warp keeps planning boundaries off straight world axes.
        double px = x + 7 * noise(seed + 91, x, z, 29) + 2.3 * noise(seed + 95, x, z, 9);
        double pz = z + 7 * noise(seed + 92, x, z, 29) + 2.3 * noise(seed + 96, x, z, 9);
        int cx = (int) Math.floor(px / SPACING);
        int cz = (int) Math.floor(pz / SPACING);
        Neighborhood cells = recent.get();
        if (cells == null || cells.x != cx || cells.z != cz) {
            Site[] nearby = new Site[9];
            int index = 0;
            for (int j = cz - 1; j <= cz + 1; j++) {
                for (int i = cx - 1; i <= cx + 1; i++) nearby[index++] = site(i, j);
            }
            cells = new Neighborhood(cx, cz, nearby);
            recent.set(cells);
        }

        Site first = cells.sites[4];
        double nearest = first.distance(px, pz);
        for (Site other : cells.sites) {
            double distance = other.distance(px, pz);
            if (distance < nearest) {
                first = other;
                nearest = distance;
            }
        }

        double edge = Double.POSITIVE_INFINITY;
        long seam = 0;
        for (Site other : cells.sites) {
            if (other == first) continue;
            double dx = other.sx - first.sx;
            double dz = other.sz - first.sz;
            double separation = Math.hypot(dx, dz);
            double distance = (other.distance(px, pz) - nearest) / (2 * separation);
            if (distance > .35 + edge) continue;
            long shared = mix(Math.min(first.id, other.id) ^ Long.rotateLeft(Math.max(first.id, other.id), 23));
            double width = .32 + .13 * noise(shared, px + distance * dx / separation,
                pz + distance * dz / separation, 3.6);
            double bank = distance - width;
            if (bank < edge) {
                edge = bank;
                seam = shared;
            }
        }
        return new Sample(first, edge, seam);
    }

    private Site site(int x, int z) {
        long id = at(seed + 93, x, z);
        return new Site(x, z, id, (x + .2 + .6 * unit(id)) * SPACING, (z + .2 + .6 * unit(id + 1)) * SPACING);
    }
}
