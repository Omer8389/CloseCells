package com.closecells.app;

import java.util.Arrays;

/** Detects a four-sided sheet in a small grayscale camera frame. */
final class DocumentCorners {
    static final int ANALYSIS_EDGE = 192;
    private static final int EDGE_THRESHOLD = 21;
    private static final int BRIGHT_REGION = 1;
    private static final int DARK_REGION = 2;
    private static final int EDGES = 3;

    private final int width;
    private final int height;
    private final int[] gray;
    private final int[] gradient;
    private final byte[] mask;
    private final int[] queue;
    private final int[] rowLeft;
    private final int[] rowRight;
    private Quad best;
    private double bestScore;

    static Quad detect(byte[] luma, int width, int height) {
        if (width < 24 || height < 24 || luma.length < width * height) return null;
        return new DocumentCorners(luma, width, height).find();
    }

    private DocumentCorners(byte[] luma, int width, int height) {
        this.width = width;
        this.height = height;
        int size = width * height;
        gray = new int[size];
        gradient = new int[size];
        mask = new byte[size];
        queue = new int[size];
        rowLeft = new int[height];
        rowRight = new int[height];
        for (int i = 0; i < size; i++) gray[i] = luma[i] & 255;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int i = y * width + x;
                gray[i] = ((luma[i] & 255) * 4 + (luma[i - 1] & 255) + (luma[i + 1] & 255)
                        + (luma[i - width] & 255) + (luma[i + width] & 255)) / 8;
            }
        }
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int i = y * width + x;
                int dx = gray[i + 1] - gray[i - 1];
                int dy = gray[i + width] - gray[i - width];
                gradient[i] = Math.max(Math.abs(dx), Math.abs(dy));
            }
        }
    }

    private Quad find() {
        int cut = threshold();
        scan(BRIGHT_REGION, cut);
        scan(DARK_REGION, cut);
        scan(EDGES, cut);
        return best;
    }

    private int threshold() {
        int[] counts = new int[256];
        long total = 0;
        for (int value : gray) {
            counts[value]++;
            total += value;
        }
        int darkCount = 0;
        long darkSum = 0;
        double strongest = 0;
        int cut = 127;
        for (int i = 0; i < counts.length; i++) {
            darkCount += counts[i];
            darkSum += (long) i * counts[i];
            int lightCount = gray.length - darkCount;
            if (darkCount == 0 || lightCount == 0) continue;
            double difference = (double) darkSum / darkCount - (double) (total - darkSum) / lightCount;
            double separation = (double) darkCount * lightCount * difference * difference;
            if (separation > strongest) {
                strongest = separation;
                cut = i;
            }
        }
        return cut;
    }

    private void scan(int kind, int cut) {
        Arrays.fill(mask, (byte) 0);
        // Leave a clean outer border so the flood fill can visit adjacent pixels safely.
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int i = y * width + x;
                boolean selected = switch (kind) {
                    case BRIGHT_REGION -> gray[i] > cut;
                    case DARK_REGION -> gray[i] <= cut;
                    default -> nearbyEdge(i);
                };
                if (selected) mask[i] = 1;
            }
        }
        for (int i = width + 1; i < mask.length - width; i++) {
            if (mask[i] == 0) continue;
            int count = component(i);
            if (count >= Math.min(width, height) * 2) evaluateComponent(count);
        }
    }

    private boolean nearbyEdge(int i) {
        return gradient[i] >= EDGE_THRESHOLD || gradient[i - 1] >= EDGE_THRESHOLD
                || gradient[i + 1] >= EDGE_THRESHOLD || gradient[i - width] >= EDGE_THRESHOLD
                || gradient[i + width] >= EDGE_THRESHOLD;
    }

    private int component(int start) {
        int tail = 1;
        queue[0] = start;
        mask[start] = 0;
        for (int head = 0; head < tail; head++) {
            int pixel = queue[head];
            for (int dy = -width; dy <= width; dy += width) {
                for (int dx = -1; dx <= 1; dx++) {
                    int neighbor = pixel + dy + dx;
                    if (mask[neighbor] == 0) continue;
                    mask[neighbor] = 0;
                    queue[tail++] = neighbor;
                }
            }
        }
        return tail;
    }

    private void evaluateComponent(int count) {
        Arrays.fill(rowLeft, width);
        Arrays.fill(rowRight, -1);
        int top = height;
        int bottom = -1;
        for (int i = 0; i < count; i++) {
            int y = queue[i] / width;
            int x = queue[i] % width;
            rowLeft[y] = Math.min(rowLeft[y], x);
            rowRight[y] = Math.max(rowRight[y], x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        if (bottom - top < height * .26) return;
        int[] points = new int[(bottom - top + 1) * 2];
        int size = 0;
        for (int y = top; y <= bottom; y++) {
            if (rowRight[y] < 0) continue;
            points[size++] = rowLeft[y] * height + y;
            if (rowLeft[y] != rowRight[y]) points[size++] = rowRight[y] * height + y;
        }
        Arrays.sort(points, 0, size);
        if (points[size - 1] / height - points[0] / height < width * .26) return;
        int[] hull = new int[size * 2];
        int length = hull(points, size, hull);
        if (length < 4) return;
        double componentArea = area(hull, length);
        if (componentArea < width * height * .14) return;
        while (length > 4) {
            int remove = 0;
            int smallest = Integer.MAX_VALUE;
            for (int i = 0; i < length; i++) {
                int corner = cross(hull[(i + length - 1) % length], hull[i], hull[(i + 1) % length]);
                if (corner < smallest) {
                    smallest = corner;
                    remove = i;
                }
            }
            System.arraycopy(hull, remove + 1, hull, remove, --length - remove);
        }
        double area = area(hull, 4);
        if (area < componentArea * .86) return;
        evaluate(hull, area);
    }

    private int hull(int[] points, int size, int[] hull) {
        int length = 0;
        for (int i = 0; i < size; i++) {
            while (length >= 2 && cross(hull[length - 2], hull[length - 1], points[i]) <= 0) length--;
            hull[length++] = points[i];
        }
        int upperStart = length + 1;
        for (int i = size - 2; i >= 0; i--) {
            while (length >= upperStart && cross(hull[length - 2], hull[length - 1], points[i]) <= 0) length--;
            hull[length++] = points[i];
        }
        return length - 1;
    }

    private double area(int[] points, int length) {
        int twice = 0;
        for (int i = 0; i < length; i++) {
            int a = points[i];
            int b = points[(i + 1) % length];
            twice += a / height * (b % height) - b / height * (a % height);
        }
        return twice / 2.0;
    }

    private int cross(int a, int b, int c) {
        return (b / height - a / height) * (c % height - a % height)
                - (b % height - a % height) * (c / height - a / height);
    }

    private void evaluate(int[] corners, double area) {
        double coverage = area / (width * height);
        if (coverage < .14 || coverage > .93) return;
        int start = 0;
        double support = 0;
        double contrast = 0;
        for (int i = 0; i < 4; i++) {
            int a = corners[i];
            int b = corners[(i + 1) % 4];
            int c = corners[(i + 2) % 4];
            int x = a / height;
            int y = a % height;
            if (x + y < corners[start] / height + corners[start] % height) start = i;
            int dx = b / height - x;
            int dy = b % height - y;
            double length = Math.hypot(dx, dy);
            int nextDx = c / height - b / height;
            int nextDy = c % height - b % height;
            double angle = Math.abs(dx * nextDx + dy * nextDy) / (length * Math.hypot(nextDx, nextDy));
            if (length < Math.min(width, height) * .17 || angle > .82) return;

            int hits = 0;
            double sideContrast = 0;
            double nx = -dy / length;
            double ny = dx / length;
            for (int sample = 1; sample <= 20; sample++) {
                double t = sample / 21.0;
                double px = x + dx * t;
                double py = y + dy * t;
                int strongest = 0;
                for (int distance = -3; distance <= 3; distance++) {
                    strongest = Math.max(strongest, sample(gradient, px + nx * distance, py + ny * distance));
                }
                if (strongest >= EDGE_THRESHOLD) hits++;
                sideContrast += sample(gray, px + nx * 5, py + ny * 5)
                        - sample(gray, px - nx * 5, py - ny * 5);
            }
            if (hits < 11) return;
            support += hits / 20.0;
            contrast += Math.abs(sideContrast / 20.0);
        }
        double meanContrast = contrast / 4;
        if (support < 2.8 || meanContrast < 13) return;
        double quality = support / 4 * .55 + Math.min(meanContrast / 90, 1) * .20 + coverage * .45;
        if (quality <= bestScore) return;
        float[] points = new float[8];
        for (int i = 0; i < 4; i++) {
            int p = corners[(start + i) % 4];
            points[2 * i] = (float) (p / height) / (width - 1);
            points[2 * i + 1] = (float) (p % height) / (height - 1);
        }
        bestScore = quality;
        best = new Quad(points);
    }

    private int sample(int[] data, double x, double y) {
        int col = Math.max(0, Math.min(width - 1, (int) Math.round(x)));
        int row = Math.max(0, Math.min(height - 1, (int) Math.round(y)));
        return data[row * width + col];
    }

    static final class Quad {
        private final float[] points;

        private Quad(float[] points) { this.points = points; }

        float x(int corner) { return points[2 * corner]; }
        float y(int corner) { return points[2 * corner + 1]; }

        float x(int corner, int rotation) {
            return switch (rotation) {
                case 90 -> 1 - y(corner);
                case 180 -> 1 - x(corner);
                case 270 -> y(corner);
                default -> x(corner);
            };
        }

        float y(int corner, int rotation) {
            return switch (rotation) {
                case 90 -> x(corner);
                case 180 -> 1 - y(corner);
                case 270 -> 1 - x(corner);
                default -> y(corner);
            };
        }

        boolean closeTo(Quad other, float tolerance) {
            if (other == null) return false;
            for (int i = 0; i < 4; i++) {
                if (Math.abs(x(i) - other.x(i)) > tolerance || Math.abs(y(i) - other.y(i)) > tolerance) return false;
            }
            return true;
        }
    }

    static final class Stability {
        private Quad reference;
        private long since;
        private long lastObserved;
        private int observations;

        boolean observe(Quad corners, long now) {
            if (!cornersClose(corners) || now - lastObserved > 500) {
                reference = corners;
                since = now;
                observations = 0;
            }
            lastObserved = now;
            if (corners == null) return false;
            return ++observations >= 4 && now - since >= 750;
        }

        private boolean cornersClose(Quad corners) {
            return corners != null && corners.closeTo(reference, .023f);
        }

        void reset() {
            reference = null;
            observations = 0;
        }
    }
}
