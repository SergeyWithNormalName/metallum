package com.metallum.client.metal.render;

import java.util.regex.Pattern;

/** DH 3.4.1 scene-linear composite and the separate full-detail overlap. */
final class DistantWaterShader {
    static final int FOG_SLOT = 16;
    static final int RAYS_SLOT = 15;
    private static final String RAYS = ", texture2d<float> overlapRays [[texture(" + RAYS_SLOT + ")]]";
    private static final String RESTORE = """
            // Fade replaces already lit MC pixels with the raw LOD texture.
            // The two surfaces share the same near segment of the view ray.
            static float4 maclumaRestoreShafts(float4 lod, float2 uv, texture2d<float> rays) {
                if (rays.get_width() > 1u) {
                    constexpr sampler linearRay(coord::normalized, address::clamp_to_edge, filter::linear);
                    lod.rgb += rays.sample(linearRay, uv, level(0.0f)).rgb;
                }
                return lod;
            }
            """;
    private static final String INPUT = " in [[stage_in]]";
    private static final String ARGS = ", constant float4* shore [[buffer(30)]], const device ushort* shoreCells [[buffer(29)]], "
            + "texture2d<float> lodFog [[texture(" + FOG_SLOT + ")]]";
    private static final Pattern UNIFORM = Pattern.compile("constant (?:compositeFragUniformBlock|fragUniformBlock)& (\\w+) \\[\\[buffer");
    private static final String TRACE = """
            static float4 maclumaShore(float4 base, float2 uv, float d, float4x4 inv, uint zeroOne,
                    texture2d<float> depths, texture2d<float> colors,
                    constant float4* params, const device ushort* cells, texture2d<float> fog) {
                float4 water = params[0];
                // DH's atlas, noise and SSAO all precede this linear composite.
                // Match the spherical air fog of the full-detail terrain, even with SSR off.
                float4 mist = params[2];
                if ((water.w <= 0.0f && mist.w <= 0.0f) || d <= 0.0f || d >= 1.0f) return base;
                if (depths.get_width() != colors.get_width() || depths.get_height() != colors.get_height()) return base;
                float2 extent(depths.get_width(), depths.get_height());
                float2 jitter = params[1].zw / extent;
                float2 xy = uv * 2.0f - 1.0f;
                float4 h = inv * float4(xy, zeroOne ? d : d * 2.0f - 1.0f, 1.0f);
                if (!(h.w > 0.0f)) return base;
                float veil = 0.0f;
                if (mist.w > 0.0f) {
                    veil = saturate((length(h.xyz) / h.w - params[3].x) * mist.w);
                    base.rgb = mix(base.rgb, mist.rgb, veil);
                }
                if (water.w <= 0.0f || veil >= 1.0f || h.y >= -0.05f * h.w
                        || dot(h.xyz, h.xyz) >= (480.0f * 480.0f) * h.w * h.w) return base;
                // DH resolves color at pixel centers but shifts the depth raster.
                // Recover the sampled height on its own ray, then intersect the
                // unshifted ray with that horizontal water plane.
                float4 raster = h - inv[0] * jitter.x - inv[1] * jitter.y;
                float denom = inv[2].y * raster.w - inv[2].w * raster.y;
                if (abs(denom) > 1.0e-8f) {
                    h += inv[2] * ((raster.y * h.w - h.y * raster.w) / denom);
                }
                if (!(h.w > 0.0f)) return base;
                float3 p = h.xyz / h.w;
                float2 local = water.xy + p.xz;
                if (!all(local >= 0.0f) || !all(local < 1024.0f)) return base;
                uint2 cell = uint2(int2(local) + int2(params[1].xy)) & 1023u;
                uint page = (cell.y >> 6u) * 16u + (cell.x >> 6u);
                uint column = cells[page * 4096u + (cell.y & 63u) * 64u + (cell.x & 63u)];
                if ((column & 32768u) == 0u) return base;
                float columnTop = float(column & 16383u) - 8192.0f - water.z;
                if (abs(h.y - columnTop * h.w) > 0.32f * h.w) return base;

                float range = length(p);
                // Start at the depth-reconstructed receiver and project its
                // reflected ray into DH screen space for depth intersection.
                // With s = t/(1-t), P + s*R equals (P + t*(R-P))/(1-t).
                // Only the vertical component of R-P changes the projection.
                float3 reflected = reflect(h.xyz, float3(0.0f, 1.0f, 0.0f));
                float3 a = inv[0].xyz, b = inv[1].xyz, c = inv[3].xyz;
                float3 bc = cross(b, c);
                float det = dot(a, bc);
                if (abs(det) < 1.0e-12f) return base;
                float3 shift = float3(bc.y, cross(c, a).y, cross(a, b).y) * ((reflected.y - h.y) / det);
                float limit = 1.0f - range / 480.0f;
                float lo = 0.0f, hi = limit;
                float hitW = 0.0f;
                float hitRange = 0.0f;
                // Up to eight samples to bracket the first hit, then refine
                // within the same fixed budget to subpixel precision.
                for (int i = 1; i <= 12; ++i) {
                    float t = hitRange > 0.0f ? (lo + hi) * 0.5f : limit * float(i*i) / 64.0f;
                    if (i > 8 && hitRange == 0.0f) return base;
                    float divisor = 1.0f + shift.z * t;
                    float2 st = (xy + shift.xy * t) / divisor;
                    if (!(divisor > 0.0f && all(abs(st) < 1.0f))) return base;
                    float2 rasterUv = (st + jitter) * 0.5f + 0.5f;
                    if (any(rasterUv < 0.0f) || any(rasterUv >= 1.0f)) return base;
                    uint2 pixel = min(uint2(rasterUv * extent), uint2(extent) - 1u);
                    float z = depths.read(pixel).r;
                    // Use the sampled texel center. At grazing angles even half a
                    // pixel of error can make the water itself look like a bank.
                    float2 center = (float2(pixel) + 0.5f) * (2.0f / extent) - 1.0f - jitter;
                    float4 q = inv * float4(center, zeroOne ? z : z * 2.0f - 1.0f, 1.0f);
                    if (z > 0.0f && z < 1.0f && q.w * divisor >= h.w * (1.0f - t)
                            && q.y > (p.y + 0.24f) * q.w && q.w <= h.w * 1.02f) {
                        hi = t;
                        hitW = q.w;
                        hitRange = range * h.w / q.w;
                    } else {
                        lo = t;
                    }
                    if (hitRange > 0.0f && (hi - lo) * abs(shift.y) * extent.y < 0.8f) break;
                }
                if (hitRange <= 0.0f) return base;
                float grazing = saturate(1.0f + p.y / range);
                float g2 = grazing * grazing;
                float weight = water.w * (0.04f + 0.96f * g2 * g2 * grazing)
                        * (1.0f - smoothstep(416.0f, 480.0f, hitRange));
                // Intersect the source depth within the final bracket. The
                // discrete search texel follows the DH jitter, resolved color does not.
                float crossing = clamp((h.w - hitW) / max(h.w + shift.z * hitW, 1.0e-8f), lo, hi);
                float2 hitUv = (xy + shift.xy * crossing) / (1.0f + shift.z * crossing) * 0.5f + 0.5f;
                constexpr sampler resolved(coord::normalized, address::clamp_to_edge, filter::linear);
                float4 encoded = colors.sample(resolved, hitUv, level(0.0f));
                float3 reflectedColor = maclumaLodLinear(encoded).rgb;
                if (mist.w > 0.0f) {
                    float reflectedVeil = saturate((hitRange - params[3].x) * mist.w);
                    reflectedColor = mix(reflectedColor, mist.rgb, max(veil, reflectedVeil));
                    weight *= 1.0f - max(veil, reflectedVeil);
                }
                // Fog is already in both colors. A fogged mountain must not
                // replace the reflected sky with an opaque, pale silhouette.
                // Fade only contrast lost along the extra path past the water.
                if (fog.get_width() == colors.get_width() && fog.get_height() == colors.get_height()) {
                    float receiverFog = saturate(fog.sample(resolved, uv, level(0.0f)).a);
                    float hitFog = saturate(fog.sample(resolved, hitUv, level(0.0f)).a);
                    float transmittance = (1.0f - hitFog) / max(1.0f - receiverFog, 0.001f);
                    weight *= smoothstep(0.0f, 1.0f, transmittance);
                }
                return float4(mix(base.rgb, reflectedColor, weight), base.a);
            }
            """;

    private DistantWaterShader() {}

    static boolean patched(String source) {
        return source.contains(ARGS);
    }

    static String adapt(String path, String source) {
        boolean fade = "vanilla_fade".equals(path);
        if (!fade && !"mc_composite_reverse_z".equals(path)) return source;
        int entry = source.indexOf("fragment main0_out main0(");
        int input = source.indexOf(INPUT, entry);
        int start = source.indexOf(fade ? "float weight = smoothstep(beginLod" : "float coverage;", input);
        int call = source.indexOf("maclumaLodLinear(", start);
        var uniform = UNIFORM.matcher(source);
        if (entry < 0 || input < entry || start < input || !uniform.find(entry)
                || !source.contains("float4 maclumaLodLinear(") || !source.contains("float4x4 uDhInvMvmProj;")
                || !source.contains("uint uDepthIsZeroToPositiveOne;") || !source.contains("float2 texCoord")
                || !source.contains("texture2d<float> uDhDepthTexture ") || !source.contains("texture2d<float> uDhColorTexture ")
                || source.contains("[[texture(" + FOG_SLOT + ")]]")
                || source.contains("[[buffer(29)]]") || source.contains("[[buffer(30)]]")) return source;
        String block = uniform.group(1);
        String args = ", in.texCoord, " + (fade ? "dhFragmentDepth" : "dhDepth") + ", " + block
                + ".uDhInvMvmProj, " + block + ".uDepthIsZeroToPositiveOne, uDhDepthTexture, uDhColorTexture, shore, shoreCells, lodFog)";
        if (fade) {
            if (call < start || !source.contains("float dhFragmentDepth = ")
                    || source.contains("[[texture(" + RAYS_SLOT + ")]]")) return source;
            int end = source.indexOf(')', call);
            if (end < call) return source;
            source = source.substring(0, call) + "maclumaRestoreShafts(maclumaShore("
                    + source.substring(call, end + 1) + args + ", in.texCoord, overlapRays)" + source.substring(end + 1);
        } else {
            if (!source.contains("float4 dhColor = maclumaLodLinear(") || !source.contains("float dhDepth = ")) return source;
            source = source.substring(0, start) + "dhColor = maclumaShore(dhColor" + args + ";\n    " + source.substring(start);
        }
        int end = input + INPUT.length();
        return source.substring(0, entry) + TRACE + (fade ? RESTORE : "") + source.substring(entry, end)
                + ARGS + (fade ? RAYS : "") + source.substring(end);
    }
}
