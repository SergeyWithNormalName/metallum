package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.lighting.SurfaceMaterialPolicy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** Independent first-hit oracle over decoded fixture triangles and packed escape-index BVH. */
public final class GeometryReflectionTests {
    public static void main(String[] args) {
        com.metallum.client.compat.sodium.mixin.TerrainMeshSubmissionTests.run();
        GeometryReflectionTerrainPageTests.runAll();
        GeometryReflectionTerrainPagePublisherTests.run();
        testV2SourceParity();
        testConductorDiffuseBudget();
        testPackedNodeBoundaryAndStableTies();
        testSectionCoordinatesPackExactly();
        testStableModelPacketOrder();
        testSupplementalSourcesInPackedHierarchy();
        testDenseTreeCompletesAfterOldVisitLimit();
        testGrazingFlatBoundsAndSharedEdge();
        testFloatSharedEdgeRegression();
        testIceReflectionSourceIsNonEmissive();
        testGlowBerryReflectionOverlay();
        testTerrainPassCoverage();
        List<float[]> triangles = new ArrayList<>();
        GeometryReflectionMesh.append(quad(.25f, 0, true), 0, 0, 0, triangles, 32, false, null);
        GeometryReflectionMesh.append(quad(1.5f, 0, false), 0, 0, 0, triangles, 32);
        check(triangles.size() == 4, "stock quad topology");
        check(Math.abs(triangles.get(0)[0] - .25) < 1e-6, "position bits exclude carrier top bits");
        check(triangles.get(0)[3] == .5f, "cutout threshold");
        check(triangles.get(0)[28] == 1f && triangles.get(0)[29] == 1f, "encoded tint/AO");
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS]; Arrays.fill(known,true);
        float[] packed = GeometryReflectionBvh.build(triangles.toArray(float[][]::new), 16777216, -64, -16777216, known, 7);
        check(packed[0] == 16777216 && packed[2] == -16777216, "large integer section origin preserved");
        Hit hole = firstHit(packed, new double[]{-1,.25,.25}, new double[]{1,0,0}, true);
        Hit leaf = firstHit(packed, new double[]{-1,.75,.25}, new double[]{1,0,0}, true);
        check(Math.abs(hole.distance - 2.5) < 1e-5, "alpha hole traverses to rear source");
        check(Math.abs(leaf.distance - 1.25) < 1e-5, "opaque texel chooses front source");
        check(Math.abs(leaf.u - .75) < 5e-5 && Math.abs(leaf.v - .25) < 5e-5, "first-hit original UV");
        check(firstHit(packed,new double[]{-1,1.25,.25},new double[]{1,0,0},false).distance == Double.POSITIVE_INFINITY, "thin geometry neighboring void");
        // Randomly placed actual triangles force interior nodes and escape paths.
        Random random = new Random(19);
        for (int i=0;i<50;i++) GeometryReflectionMesh.append(quad(2 + i*.125f,0,false),0,0,0,triangles,256);
        packed = GeometryReflectionBvh.build(triangles.toArray(float[][]::new),0,0,0,known,9);
        for (int i=0;i<128;i++) {
            double[] o={-2,random.nextDouble()*1.5,random.nextDouble()*1.5}, d={1,0,0};
            Hit accelerated=firstHit(packed,o,d,false), oracle=bruteForce(triangles,o,d,false);
            check(accelerated.distance == oracle.distance || Math.abs(accelerated.distance-oracle.distance)<1e-5,"BVH vs independent linear oracle");
        }
        System.out.println("GEOMETRY_REFLECTION_CPU PASS compact_carrier/topology/uv/alpha_hole/void/large_origin/128_bvh_oracles");
    }

    private static void testIceReflectionSourceIsNonEmissive() {
        var triangles = new ArrayList<float[]>();
        GeometryReflectionMesh.append(quad(.25f, 0x8e, false), 0, 0, 0, triangles, 6);
        GeometryReflectionMesh.append(quad(.50f, 0x96, false), 0, 0, 0, triangles, 6);
        GeometryReflectionMesh.append(quad(.75f, 0xfd, false), 0, 0, 0, triangles, 6);
        for (int index = 0; index < triangles.size(); index++) {
            float expected = index < 4 ? 0.0f : 1.0f;
            check(triangles.get(index)[7] == expected, "ice material tags must not become emitted radiance");
        }
    }

    private static void testTerrainPassCoverage() {
        var triangles = new ArrayList<float[]>();
        for (int material = 0; material <= 255; material++) {
            ByteBuffer mesh = quad(.25f, material, false);
            triangles.clear();
            GeometryReflectionMesh.append(mesh, 0, 0, 0, triangles, 4, false, null);
            GeometryReflectionMesh.append(mesh, 0, 0, 0, triangles, 4, true, null);
            for (int i = 0; i < 2; i++) {
                float[] cutout = triangles.get(i), solid = triangles.get(i + 2);
                check(cutout[3] == .5f && solid[3] == 0f, "pass owns coverage for material " + material);
                check(cutout[7] == solid[7], "pass must not change emission");
            }
        }
    }

    private static void testGlowBerryReflectionOverlay() {
        var triangles = new ArrayList<float[]>();
        GeometryReflectionMesh.append(quad(.25f, SurfaceMaterialPolicy.CAVE_VINE_CARRIER, false),
                0, 0, 0, triangles, 2, false, null);
        GeometryReflectionMesh.associateOverlays(triangles);
        check(triangles.size() == 2, "bare vine needs only a base quad");
        for (float[] t : triangles) {
            check(t[3] == .5f && t[7] == 0 && ((int) t[35] & 1) == 0,
                    "bare vine must retain ordinary cutout coverage and no light source");
        }
        triangles.clear();
        var sources = new ArrayList<GeometryReflectionMesh.QuadSource>();
        for (int material : new int[]{SurfaceMaterialPolicy.CAVE_VINE_CARRIER, SurfaceMaterialPolicy.GLOW_BERRY_CARRIER}) {
            GeometryReflectionMesh.append(quad(.25f, material, false), 0, 0, 0, triangles, 4, false, sources);
        }
        GeometryReflectionMesh.associateOverlays(triangles);
        check(triangles.size() == 4 && sources.size() == 2, "fruiting vine quad pair");
        check(sources.get(0).compactMaterial() == 0x2f && sources.get(1).compactMaterial() == 0xef,
                "preserve original vine and berry carrier bytes");
        for (int i = 0; i < triangles.size(); i++) {
            float[] triangle = triangles.get(i);
            boolean mask = i >= 2;
            check(triangle[3] == .5f, "vine and berry alpha cutoff must match the terrain raster");
            check(triangle[7] == (mask ? 13f / 15f : 0f), "only the fruit mask emits");
            check((((int) triangle[35] & 1) != 0) == mask, "fruit mask must remain a sidecar on its vine");
        }
    }

    private static void testSectionCoordinatesPackExactly() {
        var sources = new ArrayList<GeometryReflectionBvh.SourceMesh>();
        var translated = new ArrayList<float[]>();
        var random = new Random(61);
        for (int section = 0; section < 9; section++) {
            int dx = (section - 4) * 16, dy = (section % 3) * 16, dz = -(section % 2) * 16;
            float[][] triangles = new float[57][36];
            for (float[] triangle : triangles) {
                for (int lane = 0; lane < triangle.length; lane++) triangle[lane] = random.nextFloat();
                triangle[0] = -0.0f;
                triangle[35] = translated.size() % 2 == 0 ? 4096 : 0;
                float[] expected = triangle.clone();
                for (int corner = 0; corner < 12; corner += 4) {
                    expected[corner] += dx;
                    expected[corner + 1] += dy;
                    expected[corner + 2] += dz;
                }
                translated.add(expected);
            }
            sources.add(new GeometryReflectionBvh.SourceMesh(triangles, dx, dy, dz));
        }
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        known[7] = true;
        float[] expected = GeometryReflectionBvh.build(translated.toArray(float[][]::new),
                16, -32, 48, known, 12);
        float[] packed = GeometryReflectionBvh.build(sources, translated.size(), 16, -32, 48, known, 12);
        check(packed.length == expected.length, "section coordinates preserve the packet layout");
        for (int i = 0; i < packed.length; i++) {
            check(Float.floatToRawIntBits(packed[i]) == Float.floatToRawIntBits(expected[i]),
                    "section coordinates preserve every node and triangle lane");
        }
    }

    private static void testStableModelPacketOrder() {
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        Random random = new Random(817);
        for (int count : new int[] {4, 5, 12, 13, 32, 33, 149, 512, 2047, 2048, 2049}) {
            float[][] data = new float[count][36];
            for (int i = 0; i < count; i++) {
                // Quantized coordinates force equal centroids in different branches.
                for (int axis = 0; axis < 3; axis++) {
                    float center = random.nextInt(7) - 3;
                    data[i][axis] = center - 0.25f;
                    data[i][axis + 4] = center + 0.25f;
                    data[i][axis + 8] = center;
                }
                data[i][26] = i;
                data[i][35] = i % 2 == 0 ? 4096 : 0;
            }
            // The local builder retains the original stable object sort.
            float[] expected = GeometryReflectionBvh.build(data, 0, 0, 0, known, 42);
            var mesh = new GeometryReflectionBvh.SourceMesh(data, 0, 0, 0);
            float[] actual = GeometryReflectionBvh.build(List.of(mesh), count, 0, 0, 0, known, 42);
            check(Arrays.equals(actual, expected), "stable model BVH packets differ for count " + count);
        }
    }

    private static void testPackedNodeBoundaryAndStableTies() {
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        for (int count : new int[] {0, 1, 4, 5, 8, 9, 12, 15, 16, 17, 33, 257, 513}) {
            float[][] triangles = new float[count][GeometryReflectionBvh.TRIANGLE_VECTORS * 4];
            for (int i = 0; i < count; i++) {
                triangles[i][0] = -0.0f;
                triangles[i][26] = i;
            }
            float[] packed = GeometryReflectionBvh.build(triangles, 0, 0, 0, known, 31);
            int expectedNodes = recursiveNodeCount(count);
            int triangleOffset = (GeometryReflectionBvh.HEADER_VECTORS
                    + expectedNodes * GeometryReflectionBvh.NODE_VECTORS) * 4;
            check(packed[4] == expectedNodes && packed[5] * 4 == triangleOffset,
                    "packed triangle data follows the exact number of nodes");
            check(packed.length == triangleOffset + count * GeometryReflectionBvh.TRIANGLE_VECTORS * 4,
                    "packed buffer fits metadata, nodes and all primitives");
            for (int i = 0; i < count; i++) {
                int offset = triangleOffset + i * GeometryReflectionBvh.TRIANGLE_VECTORS * 4;
                check(packed[offset + 26] == i, "equal centroids keep the original triangle order");
                check(Float.floatToRawIntBits(packed[offset]) == Float.floatToRawIntBits(-0.0f),
                        "triangle payload preserves signed zero");
            }
        }
    }

    private static void testSupplementalSourcesInPackedHierarchy() {
        // Distinct centroids give four deterministic leaves, including an all-terrain leaf.
        int[] flags = {1, 2, 64, 128, 32, 32 | 8, 8 | 16, 0, 4096, 0, 4, 512 | 4096};
        float[][] triangles = new float[flags.length][GeometryReflectionBvh.TRIANGLE_VECTORS * 4];
        for (int i = 0; i < flags.length; i++) {
            triangles[i][0] = triangles[i][4] = triangles[i][8] = i;
            triangles[i][35] = flags[i];
        }
        float[] packed = GeometryReflectionBvh.build(triangles, 0, 0, 0,
                new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS], 1);
        int root = GeometryReflectionBvh.HEADER_VECTORS * 4;
        check(packed[4] == 7, "supplemental source metadata preserves the node layout");
        int[] expected = {8 | 512 | 4096, 0, 0, 0, 8 | 512 | 4096, 8 | 4096, 512 | 4096};
        for (int i = 0; i < expected.length; i++) {
            int flagsOffset = root + i * GeometryReflectionBvh.NODE_VECTORS * 4 + 9;
            check(packed[flagsOffset] == expected[i],
                    "supplemental source bits must match visible descendants of node " + i);
        }
    }

    private static void testDenseTreeCompletesAfterOldVisitLimit() {
        float[] rejected = triangle(1, 0, 0, 1, 0, 0, 1);
        float[] target = triangle(1, 1, 1, 0, 1, 1, 0);
        float[][] source = new float[12000][];
        Arrays.fill(source, rejected);
        source[source.length - 1] = target;
        float[] packed = GeometryReflectionBvh.build(source, -30_000_000, 0, 29_999_984,
                new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS], 8);
        double[] origin = {0, .8, .8}, direction = {1, 0, 0};
        check(packed[4] > 4096, "fixture must exceed the old packed node ceiling");
        check(firstHit(packed, origin, direction, false, 4096).distance == Double.POSITIVE_INFINITY,
                "overlapping nodes delayed the hit past the fixed truncation");
        Hit oracle = bruteForce(Arrays.asList(source), origin, direction, false);
        check(oracle.distance == 1.0 && firstHit(packed, origin, direction, false).distance == oracle.distance,
                "walking the packed tree proves the exact visible triangle after the old budget");
        check(firstHit(packed, new double[] {0, -.01, .8}, direction, false).distance == Double.POSITIVE_INFINITY,
                "completing the dense traversal does not create a hit outside geometry");
    }

    private static void testGrazingFlatBoundsAndSharedEdge() {
        float[] lower = triangle(0, 0, 0, 4, 0, 0, 1);
        float[] upper = triangle(0, 4, 1, 0, 1, 4, 0);
        List<float[]> sources = List.of(lower, upper);
        float[] packed = GeometryReflectionBvh.build(sources.toArray(float[][]::new),
                -30_000_000, -64, 29_999_984, new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS], 9);
        for (double dz : new double[] {.49, .5, .51}) {
            // A negative X component below the old 1e-8 slab cutoff reaches a zero-width X box.
            double[] origin = {1.0e-8, 0, dz}, direction = {-5.0e-9, 1, 0};
            Hit oracle = bruteForce(sources, origin, direction, false);
            check(oracle.distance == 2.0 && firstHit(packed, origin, direction, false).distance == oracle.distance,
                    "grazing triangle hit retains coverage on both sides of the shared edge");
        }
        check(firstHit(packed, new double[] {1.0e-8, 0, .5}, new double[] {0, 1, 0}, false).distance
                == Double.POSITIVE_INFINITY, "parallel ray outside a thin box stays a miss");
    }

    private static float[] triangle(float x, float y0, float z0, float y1, float z1, float y2, float z2) {
        float[] result = new float[GeometryReflectionBvh.TRIANGLE_VECTORS * 4];
        result[0] = result[4] = result[8] = x;
        result[1] = y0; result[2] = z0;
        result[5] = y1; result[6] = z1;
        result[9] = y2; result[10] = z2;
        return result;
    }

    private static void testFloatSharedEdgeRegression() {
        // Coordinates are exact on Sodium's terrain position grid. The ray lands near AC.
        float[] a = {97.489013671875f, 23.557113647460938f, 4.5848388671875f};
        float[] b = {97.04537963867188f, 23.270309448242188f, 3.2275390625f};
        float[] c = {95.93667602539062f, 22.261703491210938f, 3.532958984375f};
        float[] d = {96.38031005859375f, 22.548507690429688f, 4.8902587890625f};
        float[] origin = {89.87521362304688f, 20.59657096862793f, 9.27833080291748f};
        float[] direction = {.7429498434066772f, .23015497624874115f, -.6285333037376404f};
        float[] abc = new float[36], acd = new float[36];
        System.arraycopy(a, 0, abc, 0, 3); System.arraycopy(b, 0, abc, 4, 3); System.arraycopy(c, 0, abc, 8, 3);
        System.arraycopy(a, 0, acd, 0, 3); System.arraycopy(c, 0, acd, 4, 3); System.arraycopy(d, 0, acd, 8, 3);
        Hit oracle = bruteForce(List.of(abc, acd), asDouble(origin), asDouble(direction), false);
        check(Math.abs(oracle.distance - 8.70406) < .00001, "double precision oracle intersects the quad");
        check(!legacyFloatInside(origin, direction, a, b, c) && !legacyFloatInside(origin, direction, a, c, d),
                "the old float triangle test loses both halves of the quad near their diagonal");
        // X is the positive dominant direction, so the shader uses YZ as projection axes.
        float[] pa = projectX(a, origin, direction), pb = projectX(b, origin, direction);
        float[] pc = projectX(c, origin, direction), pd = projectX(d, origin, direction);
        check(edge(pa, pc) == -edge(pc, pa), "shared edge evaluations have opposite signs");
        check(projectedInside(pa, pb, pc) || projectedInside(pa, pc, pd),
                "the common ray-oriented projection retains the shared silhouette");
        float[] outside = {origin[0], origin[1] - 2, origin[2]};
        pa = projectX(a, outside, direction); pb = projectX(b, outside, direction);
        pc = projectX(c, outside, direction); pd = projectX(d, outside, direction);
        check(!projectedInside(pa, pb, pc) && !projectedInside(pa, pc, pd),
                "shared edge handling does not fill a ray outside the quad");
    }

    private static double[] asDouble(float[] a) {
        return new double[] {a[0], a[1], a[2]};
    }

    private static boolean legacyFloatInside(float[] o, float[] direction, float[] a, float[] b, float[] c) {
        float[] e1 = subtract(b, a), e2 = subtract(c, a), s = subtract(o, a);
        float[] h = crossFloat(direction, e2), q = crossFloat(s, e1);
        float inverse = 1 / dotFloat(e1, h);
        float u = dotFloat(s, h) * inverse, v = dotFloat(direction, q) * inverse;
        return u >= 0 && v >= 0 && u + v <= 1;
    }

    private static float[] subtract(float[] a, float[] b) {
        return new float[] {a[0]-b[0], a[1]-b[1], a[2]-b[2]};
    }

    private static float[] crossFloat(float[] a, float[] b) {
        return new float[] {a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]};
    }

    private static float dotFloat(float[] a, float[] b) {
        return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
    }

    private static float[] projectX(float[] p, float[] o, float[] direction) {
        float[] v = subtract(p, o);
        return new float[] {Math.fma(-direction[1] / direction[0], v[0], v[1]),
                Math.fma(-direction[2] / direction[0], v[0], v[2])};
    }

    private static boolean projectedInside(float[] a, float[] b, float[] c) {
        float u = edge(c, b), v = edge(a, c), w = edge(b, a);
        return u + v + w != 0 && !(Math.min(u, Math.min(v, w)) < 0 && Math.max(u, Math.max(v, w)) > 0);
    }

    private static float edge(float[] a, float[] b) {
        return a[0] * b[1] - a[1] * b[0];
    }

    private static int recursiveNodeCount(int count) {
        if (count == 0) return 0;
        if (count <= 4) return 1;
        int left = count / 2;
        return 1 + recursiveNodeCount(left) + recursiveNodeCount(count - left);
    }

    /** Independent bounded-energy oracle; shader tests connect these limits to emitted GLSL. */
    private static void testConductorDiffuseBudget() {
        // Fixed energy budgets: residual dielectric fraction receives only unreflected energy.
        double[][] budgets = {{0,0,1},{0,1,0},{1,0,0},{1,1,0},{.92,.6,.032},{.5,.25,.375}};
        for (double[] budget : budgets) {
            double residual = (1 - budget[0]) * (1 - budget[1]);
            check(Math.abs(residual - budget[2]) < 1e-12,"conductor independent energy budget");
        }
        for (double metalness : new double[]{0,.25,.92,1})
            for (double f0 : new double[]{0,.04,.5,.98,1})
                for (double nDotV : new double[]{0,.17715,.5,1}) {
                    double fresnel = f0 + (1-f0)*Math.pow(1-nDotV,5);
                    double diffuse = (1-metalness)*(1-fresnel);
                    check(diffuse >= 0 && diffuse <= 1-metalness+1e-12,"conductor body bounded by nonmetal fraction");
                    for (double roughness : new double[]{.045,.22,.95})
                        for (double scale : new double[]{0,.28,1})
                            for (double coverage : new double[]{0,1}) {
                                double reflected = fresnel*(1-roughness*.48)*scale*coverage;
                                check(diffuse+reflected <= 1+1e-12,"no energy creation at coverage/roughness/scale boundaries");
                                // Missing source/rough lobe energy stays unrepresented; it is not added to diffuse.
                                double lostSpecular = fresnel-reflected;
                                check(Math.abs(diffuse+reflected+lostSpecular-(1-metalness*(1-fresnel)))<1e-12,
                                        "coverage and roughness cannot restore white conductor diffuse");
                            }
                }
        System.out.println("GEOMETRY_CONDUCTOR_ENERGY PASS fixed_budgets/metalness_limits/fresnel_limits/coverage_roughness_scale");
    }
    private static void testV2SourceParity() {
        for (int u=0;u<2;u++) for (int v=0;v<2;v++) for(boolean carrier:new boolean[]{false,true}) {
            List<float[]> ts=new ArrayList<>();
            ByteBuffer base=quad(.25f,0,carrier), overlay=quad(.25f,8,carrier);
            for(int i=0;i<4;i++) {
                int bias=(u<<15)|(v<<31);
                base.putInt(i*20+12,base.getInt(i*20+12)|bias);
                overlay.putInt(i*20+12,overlay.getInt(i*20+12)|bias);
            }
            GeometryReflectionMesh.append(base,0,0,0,ts,8);
            GeometryReflectionMesh.append(overlay,0,0,0,ts,8);
            GeometryReflectionMesh.associateOverlays(ts);
            int flags=(u<<1)|(v<<2);
            for(int i=0;i<ts.size();i++) {
                float[] t=ts.get(i);
                check((int)t[27]==flags && (int)t[31]==flags,"per-vertex UV bias excludes carrier bits");
                check((int)t[35]==(flags|(i>=2?1:0)),"UV bias preserves independent emission sidecar flag");
                check((((int)t[35])&1)==(i>=2?1:0),"biased base is never classified as overlay");
            }
        }
        ByteBuffer source=quad(.25f,0,false);
        source.putInt(8,0xff333333);source.putInt(28,0xffcccccc);
        source.putInt(12,source.getInt(12)|0x80008000);
        List<float[]> ts=new ArrayList<>();GeometryReflectionMesh.append(source,0,0,0,ts,4);
        float[] t=ts.getFirst();
        double a=srgb(.2),b=srgb(.8), midpoint=(t[24]+t[28])*.5;
        check(Math.abs(t[24]-a)<1e-7 && Math.abs(t[28]-b)<1e-7,"actual compact colors decoded per vertex");
        check(Math.abs(midpoint-(a+b)*.5)<1e-7 && Math.abs(midpoint-srgb(.5))>.1,"linear tint interpolation differs from encoded interpolation");
        // Nonuniform bias is interpolated along with each original corner UV.
        double shrink=.0002, u0=t[12]+shrink, u1=t[16]-shrink;
        double biased=.25*u0+.75*u1;
        check(Math.abs(biased-(.25*t[12]+.75*t[16]-.5*shrink))<1e-9,"nonuniform signed UV shrink reference");
        // Analytic ray-plane differential compared to an independent perturbed-ray oracle.
        double[] n={.2,-.4,1},p={0,0,5},o={1,2,0},d={.1,-.2,1},doo={.02,-.03,.01},dd={.002,.004,-.001};
        double distance=dot(n,minus(p,o))/dot(n,d);
        double dt=-dot(n,plus(doo,times(dd,distance)))/dot(n,d);
        double[] analytic=plus(plus(doo,times(dd,distance)),times(d,dt));double eps=1e-4;
        double[] hi=planeHit(plus(o,times(doo,eps)),plus(d,times(dd,eps)),n,p);
        double[] lo=planeHit(plus(o,times(doo,-eps)),plus(d,times(dd,-eps)),n,p);
        for(int axis=0;axis<3;axis++)check(Math.abs(analytic[axis]-(hi[axis]-lo[axis])/(2*eps))<1e-9,"explicit ray-plane derivative vs perturbed oracle");
    }
    private static double srgb(double x){return x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4);}
    private static double[] plus(double[] a,double[] b){return new double[]{a[0]+b[0],a[1]+b[1],a[2]+b[2]};}
    private static double[] minus(double[] a,double[] b){return new double[]{a[0]-b[0],a[1]-b[1],a[2]-b[2]};}
    private static double[] times(double[] a,double k){return new double[]{a[0]*k,a[1]*k,a[2]*k};}
    private static double[] planeHit(double[] o,double[] d,double[] n,double[] p){return plus(o,times(d,dot(n,minus(p,o))/dot(n,d)));}
    private record Hit(double distance,double u,double v) {}
    private static ByteBuffer quad(float x,int material,boolean carrier) {
        ByteBuffer b=ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN);
        float[][] points={{x,0,0},{x,1,0},{x,1,1},{x,0,1}};
        for (int i=0;i<4;i++) {
            int hi=0,lo=0;
            for(int a=0;a<3;a++) { int p=Math.round((points[i][a]+8)*32768); hi|=(p>>>10)<<(a*10);lo|=(p&1023)<<(a*10); }
            if(carrier){hi|=0xc0000000;lo|=0x80000000;}
            b.putInt(hi).putInt(lo).putInt(-1);
            int u=Math.round(points[i][1]*32767),v=Math.round(points[i][2]*32767);
            b.putInt(u|(v<<16)).put((byte)240).put((byte)240).put((byte)material).put((byte)17);
        }
        return b.flip();
    }
    private static Hit firstHit(float[] p,double[] o,double[] d,boolean alpha) {
        return firstHit(p, o, d, alpha, (int)p[4]);
    }

    private static Hit firstHit(float[] p,double[] o,double[] d,boolean alpha,int visitLimit) {
        int count=(int)p[4],triBase=(int)p[5],node=0;Hit nearest=new Hit(Double.POSITIVE_INFINITY,0,0);
        for(int visits=0;visits<visitLimit&&node<count;visits++){
            int n=(GeometryReflectionBvh.HEADER_VECTORS+node*GeometryReflectionBvh.NODE_VECTORS)*4;
            if(!box(p,n,o,d,nearest.distance)){node=(int)p[n+3];continue;}
            int first=(int)p[n+7],leaves=(int)p[n+8];
            if(first>=0)for(int i=0;i<leaves;i++) {int t=(triBase+(first+i)*9)*4;float[] tri=Arrays.copyOfRange(p,t,t+36);Hit hit=intersect(tri,o,d,alpha);if(hit.distance<nearest.distance)nearest=hit;}
            node++;
        }
        return nearest;
    }
    private static Hit bruteForce(List<float[]> triangles,double[] o,double[] d,boolean alpha){Hit nearest=new Hit(Double.POSITIVE_INFINITY,0,0);for(float[] t:triangles){Hit h=intersect(t,o,d,alpha);if(h.distance<nearest.distance)nearest=h;}return nearest;}
    private static boolean box(float[] p,int n,double[] o,double[] d,double limit){double lo=0,hi=limit;for(int a=0;a<3;a++){if(d[a]==0){if(o[a]<p[n+a]||o[a]>p[n+4+a])return false;}else{double x=(p[n+a]-o[a])/d[a],y=(p[n+4+a]-o[a])/d[a];lo=Math.max(lo,Math.min(x,y));hi=Math.min(hi,Math.max(x,y));}}return hi>=lo;}
    private static Hit intersect(float[] t,double[] o,double[] d,boolean alpha){
        double[] e1={t[4]-t[0],t[5]-t[1],t[6]-t[2]},e2={t[8]-t[0],t[9]-t[1],t[10]-t[2]},s={o[0]-t[0],o[1]-t[1],o[2]-t[2]};
        double[] h=cross(d,e2);double det=dot(e1,h);if(det==0.0)return new Hit(Double.POSITIVE_INFINITY,0,0);
        double u=dot(s,h)/det;double[] q=cross(s,e1);double v=dot(d,q)/det,dist=dot(e2,q)/det;
        if(u<0||v<0||u+v>1||dist<=0)return new Hit(Double.POSITIVE_INFINITY,0,0);
        double tu=t[12]*(1-u-v)+t[16]*u+t[20]*v,tv=t[13]*(1-u-v)+t[17]*u+t[21]*v;
        if(alpha&&t[3]>.1&&tu<.5)return new Hit(Double.POSITIVE_INFINITY,0,0);
        return new Hit(dist,tu,tv);
    }
    private static double[] cross(double[] a,double[] b){return new double[]{a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]};}
    private static double dot(double[] a,double[] b){return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];}
    private static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
}
