package com.airsheep.skyislands;

final class IslandNoise {
    private IslandNoise() {}

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    static long at(long seed, int x, int z) {
        return mix(seed ^ (long) x * 341873128712L ^ (long) z * 132897987541L);
    }

    static double unit(long bits) {
        return (mix(bits) >>> 11) * 0x1.0p-53;
    }

    static double normal(long key) {
        return Math.sqrt(-2 * Math.log(Math.max(0x1.0p-53, unit(key))))
            * Math.cos(Math.PI * 2 * unit(key + 1));
    }

    static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    static double noise(long salt, double x, double z, double wavelength) {
        double gx = x / wavelength;
        double gz = z / wavelength;
        int i = (int) Math.floor(gx);
        int j = (int) Math.floor(gz);
        double u = smooth(gx - i);
        double v = smooth(gz - j);
        double south = lerp(u, unit(at(salt, i, j)), unit(at(salt, i + 1, j)));
        double north = lerp(u, unit(at(salt, i, j + 1)), unit(at(salt, i + 1, j + 1)));
        return lerp(v, south, north) * 2 - 1;
    }

    private static double smooth(double a) {
        return a * a * (3 - 2 * a);
    }

    private static double lerp(double t, double a, double b) {
        return a + t * (b - a);
    }
}
