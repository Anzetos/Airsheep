package com.airsheep.skyislands;

import java.util.Arrays;
import java.util.List;

import static com.airsheep.skyislands.IslandNoise.*;

/** A hierarchy of shared cracks fitted to samples of the buildable plate. */
final class IslandFractures {
    private static final int MIN_CHILD = 58;
    private static final int TARGET_MIN = 138;
    private static final int TARGET_SPREAD = 252;

    enum Shape {
        CLIFF(6, 2.5, 13, .53),
        STEEP_SLOPE(16, 15, 19, .12),
        POLYNOMIAL(27, 21, 26, .06);

        final double reach;
        final double drop;
        final double rootReach;
        final double rimDepth;

        Shape(double reach, double drop, double rootReach, double rimDepth) {
            this.reach = reach;
            this.drop = drop;
            this.rootReach = rootReach;
            this.rimDepth = rimDepth;
        }

        double topCut(double distance) {
            double rim = 1 - clamp(distance / reach, 0, 1);
            return drop * switch (this) {
                case CLIFF -> rim * rim;
                case STEEP_SLOPE -> rim;
                case POLYNOMIAL -> rim * rim * rim;
            };
        }

        double rootSupport(double distance) {
            double inside = clamp(distance / rootReach, 0, 1);
            double smooth = inside * inside * (3 - 2 * inside);
            return rimDepth + (1 - rimDepth) * smooth;
        }
    }

    static final class Rim {
        double clearance = Double.POSITIVE_INFINITY;
        double topCut;
        double rootSupport = 1;

        void add(double distance, Shape shape) {
            clearance = Math.min(clearance, distance);
            topCut = Math.max(topCut, shape.topCut(distance));
            rootSupport = Math.min(rootSupport, shape.rootSupport(distance));
        }
    }

    record Point(double x, double z) {}

    sealed interface Fragment permits Leaf, Split {
        Leaf locate(double x, double z, Rim rim);
    }

    record Leaf(long id, int samples) implements Fragment {
        @Override
        public Leaf locate(double x, double z, Rim rim) {
            return this;
        }
    }

    private record Split(Crack crack, Shape shape, Fragment left, Fragment right) implements Fragment {
        @Override
        public Leaf locate(double x, double z, Rim rim) {
            double tangent = crack.tangent(x, z);
            double side = crack.side(x, z, tangent);
            double gap = Math.max(1.9, 4.3 + 2.7 * noise(crack.id + 9, tangent, 0, 31)
                + 1.1 * (2 * unit(crack.id + 10) - 1));
            rim.add(Math.abs(side) - gap, shape);
            return (side < 0 ? left : right).locate(x, z, rim);
        }
    }

    private record Crack(long id, double x, double z, double nx, double nz,
                         double bend, double amplitude, double wavelength, double offset) {
        double tangent(double bx, double bz) {
            return (bz - z) * nx - (bx - x) * nz;
        }

        double side(double bx, double bz, double along) {
            double kink = bend * Math.min(Math.abs(along), wavelength);
            return (bx - x) * nx + (bz - z) * nz + kink
                + amplitude * noise(id + 5, along, 0, wavelength)
                + 2 * noise(id + 6, along, 0, 22) - offset;
        }
    }

    static Fragment split(long id, List<Point> points) {
        return split(id, points.toArray(Point[]::new));
    }

    private static Fragment split(long id, Point[] points) {
        int count = points.length;
        int target = TARGET_MIN + (int) (TARGET_SPREAD * unit(id + 18));
        if (count < 2 * MIN_CHILD || count <= target) return new Leaf(id, count);

        double x = 0;
        double z = 0;
        for (Point point : points) {
            x += point.x;
            z += point.z;
        }
        x /= count;
        z /= count;

        double xx = 0, xz = 0, zz = 0;
        for (Point point : points) {
            double dx = point.x - x;
            double dz = point.z - z;
            xx += dx * dx;
            xz += dx * dz;
            zz += dz * dz;
        }
        double angle = .5 * Math.atan2(2 * xz, xx - zz) + 2.1 * (unit(id + 19) - .5);
        double nx = Math.cos(angle);
        double nz = Math.sin(angle);
        double extent = Math.sqrt(Math.max(xx, zz) / count);
        double bend = .48 * (unit(id + 20) - .5);
        double amplitude = clamp(extent * .24, 4, 14);
        double wavelength = clamp(extent * .88, 32, 88);
        Crack draft = new Crack(id, x, z, nx, nz, bend, amplitude, wavelength, 0);

        double[] sides = new double[count];
        for (int i = 0; i < count; i++) {
            Point point = points[i];
            sides[i] = draft.side(point.x, point.z, draft.tangent(point.x, point.z));
        }
        double[] sorted = sides.clone();
        Arrays.sort(sorted);
        int leftCount = (int) (count * (.30 + .40 * unit(id + 21)));
        leftCount = Math.max(MIN_CHILD, Math.min(count - MIN_CHILD, leftCount));
        if (sorted[leftCount - 1] == sorted[leftCount]) return new Leaf(id, count);
        double offset = (sorted[leftCount - 1] + sorted[leftCount]) * .5;
        Point[] left = new Point[leftCount];
        Point[] right = new Point[count - leftCount];
        int a = 0;
        int b = 0;
        for (int i = 0; i < count; i++) {
            if (sides[i] < offset) left[a++] = points[i];
            else right[b++] = points[i];
        }
        Crack crack = new Crack(id, x, z, nx, nz, bend, amplitude, wavelength, offset);
        return new Split(crack, shape(id), split(mix(id + 22), left), split(mix(id + 23), right));
    }

    static Shape shape(long key) {
        double roll = unit(key + 81);
        if (roll < .24) return Shape.CLIFF;
        return roll < .60 ? Shape.STEEP_SLOPE : Shape.POLYNOMIAL;
    }
}
