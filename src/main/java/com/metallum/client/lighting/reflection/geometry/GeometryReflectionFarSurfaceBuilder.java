package com.metallum.client.lighting.reflection.geometry;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Strict planar union helper for already accepted, paired SOLID source quads.
 * Callers must supply the exact accepted receipt and compact material/pass sidecars.
 */
public final class GeometryReflectionFarSurfaceBuilder {
    /** Prototype work bound only; this does not change any active renderer budget. */
    public static final int MAX_SOURCE_TRIANGLES = 256;
    private static final int SCALE = 32768;
    private static final Integer[] MATERIAL_IDENTITIES = new Integer[256];
    static { for (int i = 0; i < MATERIAL_IDENTITIES.length; i++) MATERIAL_IDENTITIES[i] = i; }
    private static final int[] CHANNELS = {12, 13, 14, 15, 24, 25, 26};
    private static final int[] FIXED = {3, 7, 11};

    public enum Pass { SOLID, CUTOUT, TRANSLUCENT, UNKNOWN }
    public enum Status { COMPLETE, NO_SOURCE, MISSING_PROVENANCE, UNSUPPORTED, INVALID, INPUT_LIMIT, OUTPUT_LIMIT }
    /** Capture before render-pass/material flattening. Receipt identity is supplied, never minted here. */
    public record SourceTag(Object acceptedReceipt, Object materialIdentity, Object atlasIdentity,
            long atlasEpoch, Pass pass, int compactMaterial) {}
    public record Triangle(float[] words, SourceTag tag) {
        public Triangle { words = words == null ? null : words.clone(); }
        @Override public float[] words() { return words == null ? null : words.clone(); }
    }
    /** COMPLETE means a geometry transform completed, never that a world interval is known. */
    public record Result(Status status, List<Triangle> triangles, int inputTriangles, int mergedPairs) {
        public Result { triangles = List.copyOf(triangles); }
        public boolean reduced() { return status == Status.COMPLETE && triangles.size() < inputTriangles; }
    }
    private GeometryReflectionFarSurfaceBuilder() {}

    public static Result build(Object expectedAcceptedReceipt, List<Triangle> input, int outputCap) {
        if (input == null || outputCap < 1 || outputCap > MAX_SOURCE_TRIANGLES) return rejected(Status.INVALID, 0);
        int count = input.size();
        if (count == 0) return rejected(Status.NO_SOURCE, 0); // Cannot manufacture loaded AIR from absent triangles.
        if (count > MAX_SOURCE_TRIANGLES) return rejected(Status.INPUT_LIMIT, count);
        if (expectedAcceptedReceipt == null) return rejected(Status.MISSING_PROVENANCE, count);
        List<Triangle> source = new ArrayList<>(input);
        for (Triangle triangle : source) {
            Status failure = validate(triangle, expectedAcceptedReceipt);
            if (failure != null) return rejected(failure, count);
        }
        SourceTag root = source.getFirst().tag;
        for (Triangle triangle : source) if (triangle.tag.atlasIdentity != root.atlasIdentity
                || triangle.tag.atlasEpoch != root.atlasEpoch) return rejected(Status.MISSING_PROVENANCE, count);
        // First prototype supports the actual Sodium consecutive two-triangle quad recipe only.
        if ((count & 1) != 0) return rejected(Status.UNSUPPORTED, count);
        List<Rectangle> rectangles = new ArrayList<>();
        for (int i = 0; i < count; i += 2) {
            Rectangle rectangle = rectangle(source.get(i), source.get(i + 1));
            if (rectangle == null) return rejected(Status.UNSUPPORTED, count);
            rectangles.add(rectangle);
        }
        // Reject duplicate/overlapping coplanar source coverage, including different material ties.
        // Nonparallel faces are outside this first planar-page experiment.
        for (int i = 0; i < rectangles.size(); i++) for (int j = i + 1; j < rectangles.size(); j++) {
            Rectangle a = rectangles.get(i), b = rectangles.get(j);
            if (a.axis != b.axis || a.plane != b.plane || a.winding != b.winding)
                return rejected(Status.UNSUPPORTED, count);
            if (Math.max(a.u0, b.u0) < Math.min(a.u1, b.u1)
                    && Math.max(a.v0, b.v0) < Math.min(a.v1, b.v1)) return rejected(Status.UNSUPPORTED, count);
            // Inclusive edges/corners are ties too. Retriangulation must not choose a new
            // material/attribute winner after BVH sorting; this prototype rejects that page.
            if (Math.max(a.u0, b.u0) <= Math.min(a.u1, b.u1)
                    && Math.max(a.v0, b.v0) <= Math.min(a.v1, b.v1)
                    && !compatibleFields(a, b)) return rejected(Status.UNSUPPORTED, count);
        }
        int merges = 0;
        boolean changed;
        do {
            changed = false;
            outer: for (int i = 0; i < rectangles.size(); i++) for (int j = i + 1; j < rectangles.size(); j++) {
                Rectangle merged = merge(rectangles.get(i), rectangles.get(j));
                if (merged == null) continue;
                rectangles.set(i, merged); rectangles.remove(j); merges++; changed = true; break outer;
            }
        } while (changed);
        if (rectangles.size() * 2 > outputCap) return rejected(Status.OUTPUT_LIMIT, count);
        List<Triangle> result = new ArrayList<>(rectangles.size() * 2);
        for (Rectangle rectangle : rectangles) { result.add(rectangle.first); result.add(rectangle.second); }
        return new Result(Status.COMPLETE, result, count, merges);
    }

    private static Result rejected(Status status, int input) { return new Result(status, List.of(), input, 0); }
    private static Status validate(Triangle triangle, Object expected) {
        if (triangle == null || triangle.tag == null) return Status.MISSING_PROVENANCE;
        SourceTag tag = triangle.tag;
        if (tag.acceptedReceipt != expected || tag.materialIdentity == null || tag.atlasIdentity == null
                || tag.atlasEpoch <= 0 || tag.pass == null) return Status.MISSING_PROVENANCE;
        if (tag.pass != Pass.SOLID || tag.compactMaterial < 0 || tag.compactMaterial > 255
                || ((tag.compactMaterial >>> 1) & 3) != 0) return Status.UNSUPPORTED;
        float[] words = triangle.words;
        if (words == null || words.length != 36) return Status.INVALID;
        for (float word : words) if (!Float.isFinite(word)) return Status.INVALID;
        // Sidecar must agree with the actual decoder, not infer SOLID from a zero cutoff.
        if (!bits(words[3], 0f) || !bits(words[11], 0f)
                || !bits(words[7], ((tag.compactMaterial >>> 3) & 15) / 15f)) return Status.UNSUPPORTED;
        for (int corner = 0; corner < 3; corner++) {
            for (int axis = 0; axis < 3; axis++) {
                float value = words[corner * 4 + axis];
                int quantized = Math.round(value * SCALE);
                if (Math.abs(value) > 64 || !bits(value, quantized / (float) SCALE)) return Status.INVALID;
            }
            int flagIndex = 27 + corner * 4;
            int flags = (int) words[flagIndex];
            if (!bits(words[flagIndex], (float)flags) || (flags & ~6) != 0) return Status.UNSUPPORTED;
            for (int channel : CHANNELS) {
                int index = channel + corner * 4;
                if (words[index] < 0 || words[index] > 1 || (words[index] == 0 && !bits(words[index], 0f))) return Status.INVALID;
            }
        }
        return null;
    }

    private record Vertex(int[] position, float[] data) {}
    private record Rectangle(int axis, int plane, int winding, int u0, int u1, int v0, int v1,
            Vertex[] corners, Linear[] fields, int flags, Triangle first, Triangle second) {}
    private static Vertex vertex(Triangle triangle, int corner) {
        float[] words = triangle.words;
        int[] position = new int[3]; float[] data = new float[11];
        for (int axis = 0; axis < 3; axis++) {
            data[axis] = words[corner * 4 + axis]; position[axis] = Math.round(data[axis] * SCALE);
        }
        for (int i = 0; i < 4; i++) data[3 + i] = words[12 + corner * 4 + i];
        for (int i = 0; i < 4; i++) data[7 + i] = words[24 + corner * 4 + i];
        return new Vertex(position, data);
    }
    private static Rectangle rectangle(Triangle a, Triangle b) {
        if (!sameTag(a.tag, b.tag)) return null;
        for (int index : FIXED) if (!bits(a.words[index], b.words[index])) return null;
        Vertex[] ordered = {vertex(a, 0), vertex(a, 1), vertex(a, 2), vertex(b, 1)};
        if (!sameVertex(ordered[2], vertex(b, 0)) || !sameVertex(ordered[0], vertex(b, 2))) return null;
        int axis = -1;
        for (int i = 0; i < 3; i++) {
            boolean fixed = true;
            for (int j = 1; j < 4; j++) fixed &= ordered[j].position[i] == ordered[0].position[i];
            if (fixed) { if (axis >= 0) return null; axis = i; }
        }
        if (axis < 0) return null;
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        int u0 = Integer.MAX_VALUE, u1 = Integer.MIN_VALUE, v0 = Integer.MAX_VALUE, v1 = Integer.MIN_VALUE;
        for (Vertex point : ordered) { u0 = Math.min(u0, point.position[u]); u1 = Math.max(u1, point.position[u]);
            v0 = Math.min(v0, point.position[v]); v1 = Math.max(v1, point.position[v]); }
        if (u0 == u1 || v0 == v1) return null;
        Vertex[] corners = new Vertex[4];
        for (int i = 0; i < 4; i++) {
            Vertex point = ordered[i], next = ordered[(i + 1) % 4];
            if ((point.position[u] == next.position[u]) == (point.position[v] == next.position[v])) return null;
            int index = cornerIndex(point, u, v, u0, u1, v0, v1);
            if (index < 0 || corners[index] != null) return null;
            corners[index] = point;
        }
        long cross = (long)(ordered[1].position[u] - ordered[0].position[u]) * (ordered[2].position[v] - ordered[0].position[v])
                - (long)(ordered[1].position[v] - ordered[0].position[v]) * (ordered[2].position[u] - ordered[0].position[u]);
        if (cross == 0) return null;
        long secondCross = (long)(ordered[3].position[u] - ordered[2].position[u]) * (ordered[0].position[v] - ordered[2].position[v])
                - (long)(ordered[3].position[v] - ordered[2].position[v]) * (ordered[0].position[u] - ordered[2].position[u]);
        if (Long.signum(cross) != Long.signum(secondCross)) return null;
        int flags = (int) corners[0].data[10];
        boolean constantFlags = true;
        for (Vertex point : corners) constantFlags &= (int)point.data[10] == flags;
        Linear[] fields = constantFlags ? fields(corners, u0, u1, v0, v1) : null;
        return new Rectangle(axis, ordered[0].position[axis], cross > 0 ? 1 : -1, u0, u1, v0, v1,
                corners, fields, flags, a, b);
    }
    private static int cornerIndex(Vertex point, int u, int v, int u0, int u1, int v0, int v1) {
        int x = point.position[u] == u0 ? 0 : point.position[u] == u1 ? 1 : -1;
        int y = point.position[v] == v0 ? 0 : point.position[v] == v1 ? 1 : -1;
        return x < 0 || y < 0 ? -1 : y == 0 ? x : x == 1 ? 2 : 3;
    }
    private record Linear(Rational u, Rational v, Rational offset) {}
    private static Linear[] fields(Vertex[] corners, int u0, int u1, int v0, int v1) {
        Linear[] fields = new Linear[7];
        for (int channel = 0; channel < 7; channel++) {
            int index = channel + 3;
            Rational origin = Rational.of(corners[0].data[index]);
            Rational u = Rational.of(corners[1].data[index]).minus(origin).divide(Rational.of((long)u1 - u0));
            Rational v = Rational.of(corners[3].data[index]).minus(origin).divide(Rational.of((long)v1 - v0));
            Rational offset = origin.minus(u.times(Rational.of(u0))).minus(v.times(Rational.of(v0)));
            Rational opposite = u.times(Rational.of(u1)).plus(v.times(Rational.of(v1))).plus(offset);
            if (!opposite.equals(Rational.of(corners[2].data[index]))) return null;
            fields[channel] = new Linear(u, v, offset);
        }
        return fields;
    }
    private static boolean compatibleFields(Rectangle a, Rectangle b) {
        if (a.axis != b.axis || a.plane != b.plane || a.winding != b.winding || !sameTag(a.first.tag, b.first.tag)
                || a.fields == null || b.fields == null || a.flags != b.flags) return false;
        for (int index : FIXED) if (!bits(a.first.words[index], b.first.words[index])) return false;
        return java.util.Arrays.equals(a.fields, b.fields);
    }
    private static Rectangle merge(Rectangle a, Rectangle b) {
        if (!compatibleFields(a, b)) return null;
        boolean alongU = a.v0 == b.v0 && a.v1 == b.v1 && (a.u1 == b.u0 || b.u1 == a.u0);
        boolean alongV = a.u0 == b.u0 && a.u1 == b.u1 && (a.v1 == b.v0 || b.v1 == a.v0);
        if (!alongU && !alongV) return null; // Partial edge, T junction, gap and nonrectangular union never merge.
        int u0 = Math.min(a.u0, b.u0), u1 = Math.max(a.u1, b.u1), v0 = Math.min(a.v0, b.v0), v1 = Math.max(a.v1, b.v1);
        int u = (a.axis + 1) % 3, v = (a.axis + 2) % 3;
        Vertex[] corners = new Vertex[4];
        int[][] wanted = {{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}};
        for (int i = 0; i < 4; i++) {
            for (Vertex point : a.corners) if (point.position[u] == wanted[i][0] && point.position[v] == wanted[i][1]) corners[i] = point;
            for (Vertex point : b.corners) if (point.position[u] == wanted[i][0] && point.position[v] == wanted[i][1]) corners[i] = point;
            if (corners[i] == null) return null;
        }
        int[] order = a.winding > 0 ? new int[] {0, 1, 2, 3} : new int[] {0, 3, 2, 1};
        Triangle first = emit(corners[order[0]], corners[order[1]], corners[order[2]], a.first);
        Triangle second = emit(corners[order[2]], corners[order[3]], corners[order[0]], a.first);
        return new Rectangle(a.axis, a.plane, a.winding, u0, u1, v0, v1, corners, a.fields, a.flags, first, second);
    }
    private static Triangle emit(Vertex a, Vertex b, Vertex c, Triangle template) {
        float[] words = new float[36];
        for (int index : FIXED) words[index] = template.words[index];
        Vertex[] points = {a, b, c};
        for (int corner = 0; corner < 3; corner++) {
            System.arraycopy(points[corner].data, 0, words, corner * 4, 3);
            System.arraycopy(points[corner].data, 3, words, 12 + corner * 4, 4);
            System.arraycopy(points[corner].data, 7, words, 24 + corner * 4, 4);
        }
        return new Triangle(words, template.tag);
    }
    private static boolean sameTag(SourceTag a, SourceTag b) {
        return a.acceptedReceipt == b.acceptedReceipt && a.materialIdentity == b.materialIdentity
                && a.atlasIdentity == b.atlasIdentity && a.atlasEpoch == b.atlasEpoch
                && a.pass == b.pass && a.compactMaterial == b.compactMaterial;
    }
    private static boolean sameVertex(Vertex a, Vertex b) {
        for (int i = 0; i < 11; i++) if (!bits(a.data[i], b.data[i])) return false;
        return true;
    }
    private static boolean bits(float a, float b) { return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b); }

    /** Exact float32-as-dyadic arithmetic; no epsilon can make mismatched fields merge. */
    private record Rational(BigInteger numerator, BigInteger denominator) {
        private Rational {
            if (denominator.signum() == 0) throw new ArithmeticException("zero denominator");
            if (denominator.signum() < 0) { numerator = numerator.negate(); denominator = denominator.negate(); }
            BigInteger gcd = numerator.gcd(denominator); numerator = numerator.divide(gcd); denominator = denominator.divide(gcd);
        }
        static Rational of(long value) { return new Rational(BigInteger.valueOf(value), BigInteger.ONE); }
        static Rational of(float value) {
            int bits = Float.floatToRawIntBits(value), exponent = (bits >>> 23) & 255;
            int mantissa = bits & 0x7fffff;
            int power = exponent == 0 ? -149 : exponent - 150;
            if (exponent != 0) mantissa |= 0x800000;
            BigInteger numerator = BigInteger.valueOf((bits & 0x80000000) == 0 ? mantissa : -mantissa);
            return new Rational(power >= 0 ? numerator.shiftLeft(power) : numerator,
                    power >= 0 ? BigInteger.ONE : BigInteger.ONE.shiftLeft(-power));
        }
        Rational plus(Rational b) { return new Rational(numerator.multiply(b.denominator).add(b.numerator.multiply(denominator)), denominator.multiply(b.denominator)); }
        Rational minus(Rational b) { return plus(new Rational(b.numerator.negate(), b.denominator)); }
        Rational times(Rational b) { return new Rational(numerator.multiply(b.numerator), denominator.multiply(b.denominator)); }
        Rational divide(Rational b) { return new Rational(numerator.multiply(b.denominator), denominator.multiply(b.numerator)); }
    }
}
