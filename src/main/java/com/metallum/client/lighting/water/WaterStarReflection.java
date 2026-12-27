package com.metallum.client.lighting.water;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.util.Locale;

/** Static sky-space coverage for the vanilla star quads used by the 26.2 and 26.3 sky renderers. */
public final class WaterStarReflection {
    public static final String SAMPLER = "metallumWaterStars";
    public static final int SLOT = 8;
    private static final int TILE = 512;
    private static final int INTERIOR = TILE - 2;
    public static final int WIDTH = TILE * 3;
    public static final int HEIGHT = TILE * 2;
    private static final float STAR_RADIUS = 100.0f;
    private static final boolean ENABLED = Boolean.parseBoolean(
            System.getProperty("metallum.waterReflection.stars", "true"));

    private WaterStarReflection() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static void validateMsl(String source) {
        if (!source.contains(SAMPLER + " [[texture(" + SLOT + ")]]")
                || !source.contains(SAMPLER + "Smplr [[sampler(" + SLOT + ")]]")) {
            throw new IllegalStateException("Water star reflection sampler has an invalid Metal binding");
        }
    }

    public static String shader() {
        return String.format(Locale.ROOT, """
                layout(binding = %d) uniform sampler2D %s;

                float metallumWaterStarsV1(vec3 flatRay, vec3 incident, vec3 worldNormal, float roughness) {
                    float light = metallumEnvironment.styleLightingAndSss.w;
                    float clarity = 1.0 - smoothstep(0.09, 0.42, roughness);
                    if (light <= 0.001 || clarity <= 0.001 || flatRay.y <= 0.025) return 0.0;
                    vec3 reflected = reflect(incident, worldNormal);
                    vec3 worldRay = metallumSafeNormalV1(mix(flatRay, reflected, 0.38 * clarity));
                    if (worldRay.y <= 0.025) return 0.0;

                    // Undo SkyRenderer's Y(-90 degrees) then X(starAngle) pose.
                    float sine = metallumEnvironment.ambientRadiance.w;
                    float cosine = metallumEnvironment.skyIrradiance.w;
                    vec3 ray = vec3(worldRay.z, cosine * worldRay.y - sine * worldRay.x,
                                    -sine * worldRay.y - cosine * worldRay.x);
                    vec3 axes = abs(ray);
                    vec2 uv;
                    vec2 tile;
                    if (axes.x >= max(axes.y, axes.z)) {
                        bool positive = ray.x >= 0.0;
                        uv = vec2(positive ? -ray.z : ray.z, ray.y) / axes.x;
                        tile = vec2(positive ? 0.0 : 1.0, 0.0);
                    } else if (axes.y >= axes.z) {
                        bool positive = ray.y >= 0.0;
                        uv = vec2(ray.x, positive ? -ray.z : ray.z) / axes.y;
                        tile = positive ? vec2(2.0, 0.0) : vec2(0.0, 1.0);
                    } else {
                        bool positive = ray.z >= 0.0;
                        uv = vec2(positive ? ray.x : -ray.x, ray.y) / axes.z;
                        tile = vec2(positive ? 1.0 : 2.0, 1.0);
                    }
                    // Each face has a one-pixel border rasterized past the cube edge.
                    vec2 atlasUv = (tile * %d.0 + 1.0 + (uv * 0.5 + 0.5) * %d.0)
                            / vec2(%d.0, %d.0);
                    float star = textureLod(%s, atlasUv, 0.0).r;
                    return star * light * clarity * smoothstep(0.025, 0.12, worldRay.y);
                }

                """, SLOT, SAMPLER, TILE, INTERIOR, WIDTH, HEIGHT, SAMPLER);
    }

    /** Rasterized once per device. Paint each small quad into every neighboring cube face it touches. */
    public static ByteBuffer createCoverage() {
        byte[] pixels = new byte[WIDTH * HEIGHT];
        RandomSource random = RandomSource.createThreadLocalInstance(10842L);
        Vector3f star = new Vector3f();
        Vector3f ray = new Vector3f();
        Vector3f axisX = new Vector3f();
        Vector3f axisY = new Vector3f();
        Vector3f up = new Vector3f(0.0f, 1.0f, 0.0f);
        Matrix3f facing = new Matrix3f();
        for (int attempt = 0; attempt < 1500; attempt++) {
            star.set(random.nextFloat() * 2.0f - 1.0f, random.nextFloat() * 2.0f - 1.0f,
                    random.nextFloat() * 2.0f - 1.0f);
            float halfSize = 0.15f + random.nextFloat() * 0.10f;
            float lengthSquared = Mth.lengthSquared(star.x, star.y, star.z);
            if (lengthSquared <= 0.010000001f || lengthSquared >= 1.0f) {
                continue;
            }
            star.normalize();
            float roll = (float) (random.nextDouble() * (double) Mth.PI * 2.0);
            facing.identity().rotateTowards(ray.set(star).negate(), up).rotateZ(-roll);
            facing.getColumn(0, axisX);
            facing.getColumn(1, axisY);
            for (int face = 0; face < 6; face++) {
                rasterize(pixels, face, star, axisX, axisY, halfSize, ray);
            }
        }
        // The render-thread upload copies from native-addressable staging once.
        return ByteBuffer.allocateDirect(pixels.length).put(pixels).flip();
    }

    private static void rasterize(byte[] pixels, int face, Vector3f star, Vector3f axisX, Vector3f axisY,
                                  float halfSize, Vector3f ray) {
        float forward = switch (face) {
            case 0 -> star.x;
            case 1 -> -star.x;
            case 2 -> star.y;
            case 3 -> -star.y;
            case 4 -> star.z;
            default -> -star.z;
        };
        // An angularly tiny star cannot project onto the square of a side more oblique than this.
        if (forward < 0.55f) {
            return;
        }
        float u = switch (face) {
            case 0 -> -star.z;
            case 1 -> star.z;
            case 5 -> -star.x;
            default -> star.x;
        };
        float v = switch (face) {
            case 2 -> -star.z;
            case 3 -> star.z;
            default -> star.y;
        };
        float centerX = facePixel(u / forward);
        float centerY = facePixel(v / forward);
        int minX = Math.max(0, (int) Math.floor(centerX - 4.0f));
        int maxX = Math.min(TILE - 1, (int) Math.floor(centerX + 4.0f));
        int minY = Math.max(0, (int) Math.floor(centerY - 4.0f));
        int maxY = Math.min(TILE - 1, (int) Math.floor(centerY + 4.0f));
        int atlasX = face % 3 * TILE;
        int atlasY = face / 3 * TILE;
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                int covered = 0;
                for (int sampleY = 0; sampleY < 2; sampleY++) {
                    for (int sampleX = 0; sampleX < 2; sampleX++) {
                        if (covers(face, x + 0.25f + 0.50f * sampleX, y + 0.25f + 0.50f * sampleY,
                                star, axisX, axisY, halfSize, ray)) {
                            covered++;
                        }
                    }
                }
                int index = (atlasY + y) * WIDTH + atlasX + x;
                pixels[index] = (byte) Math.max(Byte.toUnsignedInt(pixels[index]), 255 * covered / 4);
            }
        }
    }

    private static float facePixel(float coordinate) {
        return 1.0f + (coordinate * 0.5f + 0.5f) * INTERIOR;
    }

    private static boolean covers(int face, float pixelX, float pixelY, Vector3f star,
                                  Vector3f axisX, Vector3f axisY, float halfSize, Vector3f ray) {
        float u = 2.0f * (pixelX - 1.0f) / INTERIOR - 1.0f;
        float v = 2.0f * (pixelY - 1.0f) / INTERIOR - 1.0f;
        switch (face) {
            case 0 -> ray.set(1.0f, v, -u);
            case 1 -> ray.set(-1.0f, v, u);
            case 2 -> ray.set(u, 1.0f, -v);
            case 3 -> ray.set(u, -1.0f, v);
            case 4 -> ray.set(u, v, 1.0f);
            default -> ray.set(-u, v, -1.0f);
        }
        // Project the ray onto the same tangent quad plane as the native star mesh.
        float distance = STAR_RADIUS / ray.dot(star);
        float x = distance * ray.dot(axisX);
        float y = distance * ray.dot(axisY);
        return Math.max(Math.abs(x), Math.abs(y)) <= halfSize;
    }
}
