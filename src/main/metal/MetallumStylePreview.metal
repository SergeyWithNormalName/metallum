#include <metal_stdlib>
using namespace metal;
#include "MetallumColorGradingCommon.metalh"

// ---------------------------------------------------------------------------
// Strict 16-byte aligned Style Preview ABI (total 864 bytes + 384B atlas UVs)
// ---------------------------------------------------------------------------

struct StylePreviewParamSet {
  float4 sunNormalColorAndIntensity;   // +0: rgb, sunIntensityScale
  float4 sunHorizonColorAndPathTilt;   // +16: rgb, sunPathRotationDeg
  float4 sunTransitionsAndMoonScale;   // +32: minAlt, maxAlt, moonIntensityScale, moonPhaseFloor
  float4 moonColorAndResponse;         // +48: rgb, moonPhaseResponse
  float4 daySkyTintAndScale;           // +64: rgb, skyIntensityScale
  float4 sunsetSkyTintAndWarmth;       // +80: rgb, sunsetAtmosphereWeight
  float4 nightSkyTintAndCool;          // +96: rgb, nightCoolWeight
  float4 dayAmbientTintAndScale;       // +112: rgb, ambientIntensityScale
  float4 nightAmbientTintAndFogStart;  // +128: rgb, fogDistanceStartRatio
  float4 weatherAndFogParams;          // +144: rainDist, thunderDist, weatherDark, fogDensityScale
  float4 dayAtmoTintAndWeight;         // +160: dayAtmoTint.rgb, dayAtmoWeight
  float4 waterOptics0;                 // +176: enhanced, preserve, waveStr, displacementStr
  float4 waterOptics1;                 // +192: refl, refr, reflBody, caustic
  float4 waterOptics2;                 // +208: roughness, transmission, opticalDepth, waveScale
  float4 waterAbsorptionAndSpeed;      // +224: absorption.rgb, waveSpeed
  float4 blocklightColorAndIntensity;  // +240: normalizedBlocklightTint.rgb, blocklightIntensity
  float4 giAndMaterials;               // +256: giDiffuse, giBounceSat, thinSss, emissive
  float4 extraMaterialsAndHdr;         // +272: rainWetness, hdrStr, bloomStr, godRayIntensity
  float4 contextFogTintAndWeight;      // +288: fogColorOverride.rgb, fogColorWeight
  float4 underwaterTintAndWeight;      // +304: underwaterTint.rgb, underwaterTintWeight

  uint tonemapOperator;                // +320
  float exposureEv;                    // +324
  float contrast;                      // +328
  float saturation;                    // +332
  float vibrance;                      // +336
  float whiteBalanceTemp;              // +340
  float whiteBalanceTint;              // +344
  float vignetteStrength;              // +348
  float lutStrength;                   // +352
  float lutSize;                       // +356
  float lutActive;                     // +360
  float waterSkyReflectionControl;     // +364: 1 + strength, or zero in legacy packets
  float4 lutDomainMin;                 // +368
  float4 lutDomainMax;                 // +384
  float4 cloudAppearance;               // +400: thickness, softness, rim, active
};

struct StylePreviewUniforms {
  uint sceneId;                        // +0
  uint conditionMode;                  // +4
  float timeSeconds;                   // +8
  float splitPos;                      // +12
  float width;                         // +16
  float height;                        // +20
  uint compareEnabled;                 // +24
  uint _reserved;                      // +28
  StylePreviewParamSet base;           // +32..447
  StylePreviewParamSet draft;          // +448..863
};

struct StylePreviewAtlasTable {
  float4 rects[24];                    // (minU, minV, maxU, maxV) per sprite tile
};

struct PreviewVertexOut {
  float4 position [[position]];
  float2 uv;
};

vertex PreviewVertexOut metallum_preview_vs(uint vertexId [[vertex_id]]) {
  constexpr float2 positions[3] = {
    float2(-1.0, -1.0),
    float2( 3.0, -1.0),
    float2(-1.0,  3.0)
  };
  constexpr float2 uvs[3] = {
    float2(0.0, 1.0),
    float2(2.0, 1.0),
    float2(0.0, -1.0)
  };
  PreviewVertexOut out;
  out.position = float4(positions[vertexId], 0.0, 1.0);
  out.uv = uvs[vertexId];
  return out;
}

// ---------------------------------------------------------------------------
// Scene IDs, Material IDs & Atlas Tiles
// ---------------------------------------------------------------------------

constant uint SCENE_VALLEY          = 0u;
constant uint SCENE_MOUNTAINS       = 1u;
constant uint SCENE_WATER_SURFACE   = 2u;
constant uint SCENE_WATER_UNDER     = 3u;
constant uint SCENE_COURTYARD       = 4u;
constant uint SCENE_COLOR_CONTRAST  = 5u;
constant uint SCENE_NETHER          = 6u;
constant uint SCENE_END             = 7u;
constant uint SCENE_CAVE            = 8u;
constant uint SCENE_DIM_UNDERWATER  = 9u;

constant uint MAT_AIR         = 0u;
constant uint MAT_GRASS       = 1u;
constant uint MAT_DIRT        = 2u;
constant uint MAT_STONE       = 3u;
constant uint MAT_COBBLESTONE = 4u;
constant uint MAT_LOG         = 5u;
constant uint MAT_LEAVES      = 6u;
constant uint MAT_PLANKS      = 7u;
constant uint MAT_SAND        = 8u;
constant uint MAT_WATER       = 9u;
constant uint MAT_TERRACOTTA  = 10u;
constant uint MAT_WHITE_WALL  = 11u;
constant uint MAT_TORCH       = 12u;
constant uint MAT_LANTERN     = 13u;
constant uint MAT_GLOWSTONE   = 14u;
constant uint MAT_LAVA        = 15u;
constant uint MAT_DEEPSLATE   = 16u;
constant uint MAT_DIAMOND_ORE = 17u;
constant uint MAT_NETHERRACK  = 18u;
constant uint MAT_ENDSTONE    = 19u;
constant uint MAT_OBSIDIAN    = 20u;
constant uint MAT_CORAL_WARM  = 21u;
constant uint MAT_CORAL_CYAN  = 22u;

constant uint TILE_GRASS_TOP     = 0u;
constant uint TILE_GRASS_SIDE    = 1u;
constant uint TILE_GRASS_OVERLAY = 2u;
constant uint TILE_DIRT          = 3u;
constant uint TILE_SAND          = 4u;
constant uint TILE_STONE         = 5u;
constant uint TILE_COBBLESTONE   = 6u;
constant uint TILE_OAK_LOG       = 7u;
constant uint TILE_OAK_LOG_TOP   = 8u;
constant uint TILE_OAK_LEAVES    = 9u;
constant uint TILE_OAK_PLANKS    = 10u;
constant uint TILE_RED_TERRA     = 11u;
constant uint TILE_WHITE_TERRA   = 12u;
constant uint TILE_TORCH         = 13u;
constant uint TILE_LANTERN       = 14u;
constant uint TILE_GLOWSTONE     = 15u;
constant uint TILE_NETHERRACK    = 16u;
constant uint TILE_ENDSTONE      = 17u;
constant uint TILE_OBSIDIAN      = 18u;
constant uint TILE_DEEPSLATE     = 19u;
constant uint TILE_DIAMOND_ORE   = 20u;
constant uint TILE_LAVA_STILL    = 21u;
constant uint TILE_YELLOW_TERRA  = 22u;
constant uint TILE_CYAN_TERRA    = 23u;

constant int GRID_W = 32;
constant int GRID_H = 20;
constant int GRID_D = 32;

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

static inline uint preview_hash_u32(uint x) {
  x ^= x >> 16u;
  x *= 0x7feb352du;
  x ^= x >> 15u;
  x *= 0x846ca68bu;
  x ^= x >> 16u;
  return x;
}

static inline float preview_hash3(int3 p, uint salt) {
  uint h = uint(p.x * 374761393 + p.y * 668265263 + p.z * 2147483647) ^ salt;
  return float(preview_hash_u32(h) & 1023u) / 1023.0;
}

static inline float preview_noise2(float2 p) {
  float2 i = floor(p);
  float2 f = fract(p);
  float2 u = f * f * (3.0 - 2.0 * f);
  float a = preview_hash3(int3(int(i.x), int(i.y), 0), 17u);
  float b = preview_hash3(int3(int(i.x) + 1, int(i.y), 0), 17u);
  float c = preview_hash3(int3(int(i.x), int(i.y) + 1, 0), 17u);
  float d = preview_hash3(int3(int(i.x) + 1, int(i.y) + 1, 0), 17u);
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

static inline float smooth_curve(float e0, float e1, float x) {
  float t = clamp((x - e0) / max(e1 - e0, 1.0e-5), 0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}

static inline uint oak_tree_voxel(int3 p, int3 basePos, int trunkH) {
  int dx = p.x - basePos.x;
  int dz = p.z - basePos.z;
  int dy = p.y - basePos.y;
  if (dx == 0 && dz == 0 && dy >= 0 && dy < trunkH) {
    return MAT_LOG;
  }
  int crownMinY = trunkH - 2;
  int crownMaxY = trunkH + 1;
  if (dy >= crownMinY && dy <= crownMaxY) {
    int rel = dy - crownMinY; // 0..3: two 5x5 layers, then 3x3 layer, then 3x3 cross top
    if (rel <= 1) {
      if (abs(dx) <= 2 && abs(dz) <= 2) {
        bool isCorner = (abs(dx) == 2 && abs(dz) == 2);
        if (rel == 1 && isCorner) return MAT_AIR;
        if (rel == 0 && isCorner && ((p.x + p.z) & 1) == 0) return MAT_AIR;
        return MAT_LEAVES;
      }
    } else if (rel == 2) {
      if (abs(dx) <= 1 && abs(dz) <= 1) {
        if (abs(dx) == 1 && abs(dz) == 1 && ((p.x + p.z) & 1) == 0) return MAT_AIR;
        return MAT_LEAVES;
      }
    } else {
      if (abs(dx) + abs(dz) <= 1) return MAT_LEAVES;
    }
  }
  return MAT_AIR;
}

// ---------------------------------------------------------------------------
// Minecraft Block Scenes (32 x 20 x 32)
// ---------------------------------------------------------------------------

static inline uint voxelAt(int3 p, uint sceneId) {
  if (p.x < 0 || p.x >= GRID_W || p.y < 0 || p.y >= GRID_H || p.z < 0 || p.z >= GRID_D) {
    return MAT_AIR;
  }

  switch (sceneId) {
    case SCENE_VALLEY: {
      // Classic plains clearing + gentle creek + cobblestone ledge + oak trees
      float fx = float(p.x);
      float fz = float(p.z);
      float hill = 3.0 * exp(-((fx - 25.0) * (fx - 25.0) + (fz - 23.0) * (fz - 23.0)) / 78.0)
                 + 1.8 * exp(-((fx - 5.5) * (fx - 5.5) + (fz - 20.0) * (fz - 20.0)) / 52.0);
      float creekCenter = 16.0 + 3.0 * sin(fz * 0.22);
      float distCreek = abs(fx - creekCenter);
      int floorH = clamp(int(round(5.0 + hill - 2.3 * exp(-(distCreek * distCreek) / 6.2))), 2, 11);

      if (p.y < floorH) {
        if (distCreek < 2.8 && p.y >= floorH - 1) return MAT_SAND;
        return (p.y >= floorH - 2) ? MAT_DIRT : MAT_STONE;
      }
      if (p.y == floorH) {
        return (floorH <= 5 && distCreek < 3.2) ? MAT_SAND : MAT_GRASS;
      }
      if (p.y == 5 && distCreek < 3.2) {
        return MAT_WATER;
      }
      if (p.x >= 22 && p.x <= 24 && p.z >= 14 && p.z <= 16 && p.y <= 7) {
        return (p.y == 7 && p.x == 23 && p.z == 15) ? MAT_COBBLESTONE : MAT_STONE;
      }
      // Small wooden plank dock step at shore
      if (p.y == 6 && p.x >= 11 && p.x <= 13 && p.z >= 13 && p.z <= 14) {
        return MAT_PLANKS;
      }
      uint t1 = oak_tree_voxel(p, int3(8, 6, 15), 5);
      if (t1 != MAT_AIR) return t1;
      uint t2 = oak_tree_voxel(p, int3(24, 8, 24), 5);
      if (t2 != MAT_AIR) return t2;
      return MAT_AIR;
    }

    case SCENE_MOUNTAINS: {
      // Three layered distance planes so fog gradient and horizon haze stand out
      if (p.z <= 9) {
        int ground = 4 + ((p.x < 11) ? 1 : 0);
        if (p.y < ground) return (p.y <= 1) ? MAT_STONE : MAT_DIRT;
        if (p.y == ground) return MAT_GRASS;
        uint treeNear = oak_tree_voxel(p, int3(8, 6, 7), 4);
        if (treeNear != MAT_AIR) return treeNear;
        return MAT_AIR;
      }
      if (p.z >= 12 && p.z <= 19) {
        float ridge = 7.0 + 4.0 * sin(float(p.x) * 0.25 + 0.6) * exp(-pow(float(p.z - 15), 2.0) / 8.0);
        int ground = int(ridge);
        if (p.y < ground) return MAT_STONE;
        if (p.y == ground) return (ground >= 10 ? MAT_STONE : MAT_GRASS);
        uint midTree = oak_tree_voxel(p, int3(21, ground + 1, 14), 4);
        if (midTree != MAT_AIR) return midTree;
        return MAT_AIR;
      }
      if (p.z >= 22) {
        float peak = 9.0 + 9.2 * exp(-pow(float(p.x - 16), 2.0) / 56.0) * exp(-pow(float(p.z - 28), 2.0) / 14.0);
        int ground = clamp(int(peak), 6, 18);
        if (p.y < ground) return MAT_STONE;
        if (p.y == ground) return (ground >= 15 ? MAT_COBBLESTONE : MAT_STONE);
        return MAT_AIR;
      }
      if (p.y <= 3) return MAT_GRASS;
      return MAT_AIR;
    }

    case SCENE_WATER_SURFACE:
    case SCENE_WATER_UNDER: {
      int waterY = (sceneId == SCENE_WATER_UNDER) ? 9 : 7;
      float slope = (float(p.z) - 6.0) * 0.36 + (float(p.x) - 9.0) * 0.14;
      int seabed = clamp(int(round(9.4 - slope)), 1, 10);
      if (p.y < seabed) return MAT_STONE;
      if (p.y == seabed) return (seabed >= waterY + 1) ? MAT_GRASS : MAT_SAND;
      if (p.y <= waterY) return MAT_WATER;
      // Oak planks pier over water + cobblestone pillar + oak tree
      if (p.y == waterY + 1 && p.x >= 9 && p.x <= 14 && p.z >= 12 && p.z <= 13) {
        return MAT_PLANKS;
      }
      if (p.x >= 20 && p.x <= 22 && p.z >= 19 && p.z <= 21 && p.y <= waterY + 4) {
        if (p.y == waterY + 4 && p.x == 21 && p.z == 20) return MAT_LANTERN;
        return MAT_COBBLESTONE;
      }
      if (sceneId == SCENE_WATER_SURFACE) {
        uint dockTree = oak_tree_voxel(p, int3(25, 4, 24), 7);
        if (dockTree != MAT_AIR) return dockTree;
      } else {
        if (p.x == 14 && p.z == 16 && p.y <= seabed + 2 && p.y > seabed) return MAT_CORAL_WARM;
        if (p.x == 21 && p.z == 19 && p.y <= seabed + 2 && p.y > seabed) return MAT_CORAL_CYAN;
      }
      return MAT_AIR;
    }

    case SCENE_COURTYARD: {
      // Cobblestone & deepslate courtyard, terracotta bounce wall + pale wall, oak planks beam,
      // lantern + torch, diamond ore, and oak leaves for Thin SSS
      if (p.y <= 2) {
        if (p.y == 2 && p.x >= 10 && p.x <= 15 && p.z >= 15 && p.z <= 21) return MAT_WHITE_WALL;
        return ((p.x + p.z) % 3 == 0) ? MAT_DEEPSLATE : MAT_COBBLESTONE;
      }
      if (p.x == 8 && p.z >= 10 && p.z <= 22 && p.y >= 3 && p.y <= 9) {
        return MAT_TERRACOTTA;
      }
      if (p.z == 22 && p.x >= 8 && p.x <= 23 && p.y >= 3 && p.y <= 9) {
        if (p.x == 16 && p.y >= 4 && p.y <= 6) return MAT_AIR;
        return (p.y == 9) ? MAT_PLANKS : MAT_WHITE_WALL;
      }
      if (p.x == 12 && p.z == 16) {
        if (p.y == 3) return MAT_COBBLESTONE;
        if (p.y == 4) return MAT_TORCH;
      }
      if (p.x == 21 && p.z == 18 && (p.y == 3 || p.y == 4)) {
        return (p.y == 4) ? MAT_LANTERN : MAT_DIAMOND_ORE;
      }
      uint archTree = oak_tree_voxel(p, int3(23, 3, 13), 5);
      if (archTree != MAT_AIR) return archTree;
      return MAT_AIR;
    }

    case SCENE_COLOR_CONTRAST: {
      if (p.y <= 2) {
        return (p.x >= 18 && p.x <= 24 && p.z >= 11 && p.z <= 22 && p.y == 2)
            ? MAT_LAVA
            : MAT_DEEPSLATE;
      }
      if (p.x == 21 && p.z == 16 && p.y == 3) return MAT_GLOWSTONE;
      if (p.x >= 7 && p.x <= 15 && p.z >= 13 && p.z <= 19) {
        bool leftPillar = (p.x <= 9 && p.y <= 9);
        bool rightPillar = (p.x >= 13 && p.y <= 9);
        bool roof = (p.y >= 7 && p.y <= 9);
        if (leftPillar || rightPillar) return MAT_COBBLESTONE;
        if (roof) return MAT_STONE;
        if (p.x == 11 && p.z == 16 && p.y == 3) return MAT_GRASS;
      }
      uint roofTree = oak_tree_voxel(p, int3(11, 10, 16), 3);
      if (roofTree != MAT_AIR) return roofTree;
      return MAT_AIR;
    }

    case SCENE_NETHER: {
      if (p.y <= 1) return MAT_NETHERRACK;
      if (p.y == 2) {
        if (p.x >= 7 && p.x <= 25 && p.z >= 10 && p.z <= 24) return MAT_LAVA;
        return MAT_NETHERRACK;
      }
      if (p.y <= 5 && ((p.x >= 9 && p.x <= 12 && p.z >= 14 && p.z <= 18) ||
                       (p.x >= 20 && p.x <= 23 && p.z >= 15 && p.z <= 20))) {
        return MAT_NETHERRACK;
      }
      if (p.y >= 9 && p.y <= 12 && p.z >= 16 && p.z <= 18 && p.x >= 9 && p.x <= 23) {
        if (p.x == 16 && p.y == 9) return MAT_GLOWSTONE;
        return MAT_NETHERRACK;
      }
      if (p.y <= 11 && ((p.x >= 10 && p.x <= 11 && p.z == 17) || (p.x >= 21 && p.x <= 22 && p.z == 17))) {
        return MAT_NETHERRACK;
      }
      if (p.y >= 17) return MAT_NETHERRACK;
      return MAT_AIR;
    }

    case SCENE_END: {
      float r2 = float((p.x - 16) * (p.x - 16) + (p.z - 18) * (p.z - 18));
      if (p.y >= 3 && p.y <= 6 && r2 <= 44.0 - float(6 - p.y) * 5.0) {
        return MAT_ENDSTONE;
      }
      if (p.x >= 18 && p.x <= 20 && p.z >= 19 && p.z <= 21 && p.y >= 6 && p.y <= 14) {
        if (p.y == 14 && p.x == 19 && p.z == 20) return MAT_GLOWSTONE;
        return MAT_OBSIDIAN;
      }
      if (p.x >= 8 && p.x <= 11 && p.z >= 14 && p.z <= 16 && p.y >= 6 && p.y <= 7) {
        return MAT_ENDSTONE;
      }
      return MAT_AIR;
    }

    case SCENE_CAVE: {
      if (p.y <= 2 || p.y >= 15 || p.x <= 3 || p.x >= 28 || p.z >= 27) {
        if (p.x >= 20 && p.x <= 21 && p.z >= 20 && p.z <= 22 && p.y >= 5 && p.y <= 7) {
          return MAT_DIAMOND_ORE;
        }
        return (p.y <= 4) ? MAT_DEEPSLATE : MAT_STONE;
      }
      if (p.z == 19 && ((p.x == 10 && p.y <= 11) || (p.x == 21 && p.y <= 11) || (p.y == 11 && p.x >= 10 && p.x <= 21))) {
        return (p.y == 11) ? MAT_PLANKS : MAT_LOG;
      }
      if (p.x == 16 && p.z == 22 && p.y >= 12) return MAT_COBBLESTONE;
      if (p.x == 12 && p.z == 18 && p.y == 3) return MAT_TORCH;
      return MAT_AIR;
    }

    case SCENE_DIM_UNDERWATER:
    default: {
      int waterY = 12;
      float slope = (float(p.z) - 8.0) * 0.28;
      int floorH = clamp(int(round(6.5 - slope)), 2, 7);
      if (p.y < floorH) return MAT_STONE;
      if (p.y == floorH) return MAT_SAND;
      if (p.x == 12 && p.z == 16 && p.y > floorH && p.y <= floorH + 2) return MAT_CORAL_WARM;
      if (p.x == 20 && p.z == 18 && p.y > floorH && p.y <= floorH + 3) return MAT_CORAL_CYAN;
      if (p.y <= waterY) return MAT_WATER;
      return MAT_AIR;
    }
  }
}

static inline bool is_solid_for_ao(int3 p, uint sceneId) {
  uint m = voxelAt(p, sceneId);
  return m != MAT_AIR && m != MAT_WATER && m != MAT_LEAVES && m != MAT_TORCH && m != MAT_LANTERN;
}

// ---------------------------------------------------------------------------
// 3D Amanatides-Woo DDA Raycaster (with 2/16 recessed Minecraft water surface)
// ---------------------------------------------------------------------------

struct RayHit {
  bool hit;
  float dist;
  float3 pos;
  float3 normal;
  uint matId;
  int3 voxel;
};

static inline RayHit trace_voxels(float3 ro, float3 rd, uint sceneId, bool treatWaterAsSolid, int maxSteps) {
  RayHit res;
  res.hit = false;
  res.dist = 1.0e6;
  res.pos = ro;
  res.normal = float3(0.0, 1.0, 0.0);
  res.matId = MAT_AIR;
  res.voxel = int3(0);

  float3 boxMin = float3(0.0);
  float3 boxMax = float3(float(GRID_W), float(GRID_H), float(GRID_D));
  float3 safeRd = select(rd, float3(1.0e-6), abs(rd) < 1.0e-6);
  float3 invRd = 1.0 / safeRd;
  float3 t0s = (boxMin - ro) * invRd;
  float3 t1s = (boxMax - ro) * invRd;
  float3 tSmall = min(t0s, t1s);
  float3 tBig = max(t0s, t1s);
  float tEnter = max(max(tSmall.x, tSmall.y), max(tSmall.z, 0.0));
  float tExit = min(min(tBig.x, tBig.y), tBig.z);
  if (tExit <= tEnter) {
    return res;
  }

  float tStart = tEnter + 0.0005;
  float3 pStart = ro + rd * tStart;
  int3 cell = clamp(int3(floor(pStart)), int3(0), int3(GRID_W - 1, GRID_H - 1, GRID_D - 1));

  float3 entryNormal = float3(0.0, 1.0, 0.0);
  if (tEnter > 0.0) {
    if (tSmall.x >= tSmall.y && tSmall.x >= tSmall.z) entryNormal = float3(-sign(safeRd.x), 0.0, 0.0);
    else if (tSmall.y >= tSmall.z) entryNormal = float3(0.0, -sign(safeRd.y), 0.0);
    else entryNormal = float3(0.0, 0.0, -sign(safeRd.z));
  }

  uint startMat = voxelAt(cell, sceneId);
  if (startMat != MAT_AIR && (treatWaterAsSolid || startMat != MAT_WATER)) {
    res.hit = true;
    res.dist = tStart;
    res.pos = pStart;
    res.normal = entryNormal;
    res.matId = startMat;
    res.voxel = cell;
    return res;
  }

  int3 stepDir = int3(sign(safeRd));
  float3 tDelta = abs(invRd);
  float3 nextBound = float3(cell) + select(float3(0.0), float3(1.0), stepDir > 0);
  float3 tMax = tStart + (nextBound - pStart) * invRd;

  float tCurr = tStart;
  float3 hitNormal = entryNormal;
  for (int i = 0; i < maxSteps; ++i) {
    if (tMax.x < tMax.y) {
      if (tMax.x < tMax.z) {
        tCurr = tMax.x;
        cell.x += stepDir.x;
        tMax.x += tDelta.x;
        hitNormal = float3(-float(stepDir.x), 0.0, 0.0);
      } else {
        tCurr = tMax.z;
        cell.z += stepDir.z;
        tMax.z += tDelta.z;
        hitNormal = float3(0.0, 0.0, -float(stepDir.z));
      }
    } else {
      if (tMax.y < tMax.z) {
        tCurr = tMax.y;
        cell.y += stepDir.y;
        tMax.y += tDelta.y;
        hitNormal = float3(0.0, -float(stepDir.y), 0.0);
      } else {
        tCurr = tMax.z;
        cell.z += stepDir.z;
        tMax.z += tDelta.z;
        hitNormal = float3(0.0, 0.0, -float(stepDir.z));
      }
    }
    if (cell.x < 0 || cell.x >= GRID_W || cell.y < 0 || cell.y >= GRID_H || cell.z < 0 || cell.z >= GRID_D) {
      break;
    }
    uint m = voxelAt(cell, sceneId);
    if (m == MAT_AIR) {
      continue;
    }
    if (m == MAT_WATER) {
      if (!treatWaterAsSolid) {
        continue;
      }
      // Minecraft water surface sits 2/16 block lower when open sky/air is above
      uint above = voxelAt(cell + int3(0, 1, 0), sceneId);
      if (above == MAT_AIR) {
        float3 hitP = ro + rd * tCurr;
        float topY = float(cell.y) + 0.875;
        if (hitP.y > topY && rd.y < -1.0e-5) {
          float tTop = (topY - ro.y) / rd.y;
          float3 topP = ro + rd * tTop;
          bool insideCell = (topP.x >= float(cell.x) - 0.001 && topP.x <= float(cell.x + 1) + 0.001 &&
                             topP.z >= float(cell.z) - 0.001 && topP.z <= float(cell.z + 1) + 0.001);
          if (insideCell && tTop >= tCurr) {
            res.hit = true;
            res.dist = tTop;
            res.pos = topP;
            res.normal = float3(0.0, 1.0, 0.0);
            res.matId = MAT_WATER;
            res.voxel = cell;
            return res;
          }
          // Ray skimmed above the lowered 2/16 surface and exited into neighboring cell
          continue;
        }
      }
    }
    res.hit = true;
    res.dist = tCurr;
    res.pos = ro + rd * tCurr;
    res.normal = hitNormal;
    res.matId = m;
    res.voxel = cell;
    return res;
  }
  return res;
}

// ---------------------------------------------------------------------------
// Minecraft Block Atlas Sampling (nearest pixels + sRGB -> Linear + Plains Tint)
// ---------------------------------------------------------------------------

struct MaterialEval {
  float3 albedo;
  float roughness;
  float emissive;
  float sssWeight;
  bool isWater;
};

static inline float4 sample_atlas_tile(
    uint tileId,
    float2 faceUv,
    texture2d<float> blockAtlas,
    constant StylePreviewAtlasTable& atlasTable
) {
  constexpr sampler atlasSampler(coord::normalized, address::clamp_to_edge, filter::nearest);
  float4 rect = atlasTable.rects[min(tileId, 23u)];
  float2 safeUv = clamp(faceUv, float2(0.002), float2(0.998));
  float2 uv = mix(rect.xy, rect.zw, safeUv);
  float4 raw = blockAtlas.sample(atlasSampler, uv);
  return float4(metallum_srgb_to_linear(clamp(raw.rgb, 0.0, 1.0), false), raw.a);
}

static inline float2 block_face_uv(float3 pos, float3 normal) {
  if (abs(normal.y) > 0.5) {
    return fract(pos.xz);
  }
  if (abs(normal.x) > 0.5) {
    return float2(fract(pos.z), 1.0 - fract(pos.y));
  }
  return float2(fract(pos.x), 1.0 - fract(pos.y));
}

static inline MaterialEval eval_material(
    uint matId,
    float3 pos,
    float3 normal,
    texture2d<float> blockAtlas,
    constant StylePreviewAtlasTable& atlasTable
) {
  MaterialEval me;
  me.albedo = float3(0.45);
  me.roughness = 0.78;
  me.emissive = 0.0;
  me.sssWeight = 0.0;
  me.isWater = (matId == MAT_WATER);

  float2 uv = block_face_uv(pos, normal);
  // Subtle linear plains biome tint (natural meadow grass & oak foliage, non-neon)
  float3 plainsGrass = metallum_srgb_to_linear(float3(0.49, 0.74, 0.34), false);
  float3 plainsLeaves = metallum_srgb_to_linear(float3(0.42, 0.65, 0.25), false);

  switch (matId) {
    case MAT_GRASS:
      if (normal.y > 0.5) {
        me.albedo = sample_atlas_tile(TILE_GRASS_TOP, uv, blockAtlas, atlasTable).rgb * plainsGrass;
      } else if (normal.y < -0.5) {
        me.albedo = sample_atlas_tile(TILE_DIRT, uv, blockAtlas, atlasTable).rgb;
      } else {
        float4 side = sample_atlas_tile(TILE_GRASS_SIDE, uv, blockAtlas, atlasTable);
        float4 overlay = sample_atlas_tile(TILE_GRASS_OVERLAY, uv, blockAtlas, atlasTable);
        me.albedo = mix(side.rgb, overlay.rgb * plainsGrass, step(0.15, overlay.a));
      }
      me.roughness = 0.82;
      break;
    case MAT_DIRT:
      me.albedo = sample_atlas_tile(TILE_DIRT, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.86;
      break;
    case MAT_STONE:
      me.albedo = sample_atlas_tile(TILE_STONE, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.72;
      break;
    case MAT_COBBLESTONE:
      me.albedo = sample_atlas_tile(TILE_COBBLESTONE, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.74;
      break;
    case MAT_DEEPSLATE:
      me.albedo = sample_atlas_tile(TILE_DEEPSLATE, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.34;
      break;
    case MAT_LOG: {
      uint tile = (abs(normal.y) > 0.5) ? TILE_OAK_LOG_TOP : TILE_OAK_LOG;
      me.albedo = sample_atlas_tile(tile, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.80;
      break;
    }
    case MAT_LEAVES:
      me.albedo = sample_atlas_tile(TILE_OAK_LEAVES, uv, blockAtlas, atlasTable).rgb * plainsLeaves;
      me.roughness = 0.68;
      me.sssWeight = 1.0;
      break;
    case MAT_PLANKS:
      me.albedo = sample_atlas_tile(TILE_OAK_PLANKS, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.66;
      break;
    case MAT_SAND:
      me.albedo = sample_atlas_tile(TILE_SAND, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.76;
      break;
    case MAT_WATER:
      me.albedo = float3(0.04, 0.19, 0.34);
      me.roughness = 0.04;
      break;
    case MAT_TERRACOTTA:
      me.albedo = sample_atlas_tile(TILE_RED_TERRA, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.72;
      break;
    case MAT_WHITE_WALL:
      me.albedo = sample_atlas_tile(TILE_WHITE_TERRA, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.64;
      break;
    case MAT_TORCH: {
      float4 tex = sample_atlas_tile(TILE_TORCH, uv, blockAtlas, atlasTable);
      me.albedo = mix(float3(0.45, 0.25, 0.10), tex.rgb, step(0.15, tex.a));
      float l = metallum_luminance(me.albedo);
      me.emissive = smooth_curve(0.18, 0.55, l) * 4.2 + 0.5;
      me.roughness = 0.55;
      break;
    }
    case MAT_LANTERN: {
      float4 tex = sample_atlas_tile(TILE_LANTERN, uv, blockAtlas, atlasTable);
      me.albedo = mix(float3(0.18, 0.19, 0.22), tex.rgb, step(0.15, tex.a));
      me.emissive = 3.2;
      me.roughness = 0.40;
      break;
    }
    case MAT_GLOWSTONE:
      me.albedo = sample_atlas_tile(TILE_GLOWSTONE, uv, blockAtlas, atlasTable).rgb;
      me.emissive = 2.8 + metallum_luminance(me.albedo) * 2.4;
      me.roughness = 0.45;
      break;
    case MAT_LAVA:
      me.albedo = sample_atlas_tile(TILE_LAVA_STILL, uv, blockAtlas, atlasTable).rgb;
      me.emissive = 6.2;
      me.roughness = 0.45;
      break;
    case MAT_DIAMOND_ORE: {
      me.albedo = sample_atlas_tile(TILE_DIAMOND_ORE, uv, blockAtlas, atlasTable).rgb;
      float cyanMask = smooth_curve(0.08, 0.25, me.albedo.b - me.albedo.r);
      me.emissive = cyanMask * 2.6;
      me.roughness = mix(0.68, 0.25, cyanMask);
      break;
    }
    case MAT_NETHERRACK:
      me.albedo = sample_atlas_tile(TILE_NETHERRACK, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.80;
      break;
    case MAT_ENDSTONE:
      me.albedo = sample_atlas_tile(TILE_ENDSTONE, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.74;
      break;
    case MAT_OBSIDIAN:
      me.albedo = sample_atlas_tile(TILE_OBSIDIAN, uv, blockAtlas, atlasTable).rgb;
      me.roughness = 0.26;
      break;
    case MAT_CORAL_WARM:
      me.albedo = sample_atlas_tile(TILE_YELLOW_TERRA, uv, blockAtlas, atlasTable).rgb * float3(1.15, 0.55, 0.65);
      me.roughness = 0.76;
      break;
    case MAT_CORAL_CYAN:
      me.albedo = sample_atlas_tile(TILE_CYAN_TERRA, uv, blockAtlas, atlasTable).rgb * float3(0.55, 1.05, 1.15);
      me.roughness = 0.76;
      break;
  }
  return me;
}

// ---------------------------------------------------------------------------
// Classic Minecraft Voxel Ambient Occlusion
// ---------------------------------------------------------------------------

static inline float corner_ao(bool side1, bool side2, bool corner) {
  float occ = (side1 && side2) ? 3.0 : (float(side1) + float(side2) + float(corner));
  return 1.0 - occ * 0.21;
}

static inline float compute_voxel_ao(int3 voxel, float3 pos, float3 normal, uint sceneId) {
  int3 nInt = int3(round(normal));
  int3 planeCell = voxel + nInt;
  float2 uv = fract((abs(normal.y) > 0.5) ? pos.xz : ((abs(normal.x) > 0.5) ? pos.zy : pos.xy));

  int3 axisU = (abs(normal.y) > 0.5) ? int3(1, 0, 0) : ((abs(normal.x) > 0.5) ? int3(0, 0, 1) : int3(1, 0, 0));
  int3 axisV = (abs(normal.y) > 0.5) ? int3(0, 0, 1) : int3(0, 1, 0);

  bool negU = is_solid_for_ao(planeCell - axisU, sceneId);
  bool posU = is_solid_for_ao(planeCell + axisU, sceneId);
  bool negV = is_solid_for_ao(planeCell - axisV, sceneId);
  bool posV = is_solid_for_ao(planeCell + axisV, sceneId);

  float a00 = corner_ao(negU, negV, is_solid_for_ao(planeCell - axisU - axisV, sceneId));
  float a10 = corner_ao(posU, negV, is_solid_for_ao(planeCell + axisU - axisV, sceneId));
  float a01 = corner_ao(negU, posV, is_solid_for_ao(planeCell - axisU + axisV, sceneId));
  float a11 = corner_ao(posU, posV, is_solid_for_ao(planeCell + axisU + axisV, sceneId));

  return mix(mix(a00, a10, uv.x), mix(a01, a11, uv.x), uv.y);
}

// ---------------------------------------------------------------------------
// Calm Realistic Directional Water Swells & Soft Caustics
// ---------------------------------------------------------------------------

static inline float evaluate_water_waves(float2 wp, float time, constant StylePreviewParamSet& p, thread float3& outNormal) {
  float waveStrength = p.waterOptics0.z;
  float waveScale = clamp(p.waterOptics2.w, 0.35, 3.0);
  float waveSpeed = max(p.waterAbsorptionAndSpeed.w, 0.0);
  if (waveStrength <= 1.0e-4) {
    outNormal = float3(0.0, 1.0, 0.0);
    return 0.0;
  }
  float2 sp = wp * waveScale;
  float t = time * waveSpeed;
  float ph1 = dot(sp, float2(0.82, 0.57)) * 1.15 + t * 1.6;
  float ph2 = dot(sp, float2(-0.46, 0.89)) * 1.65 - t * 1.3;
  float ph3 = dot(sp, float2(0.95, -0.31)) * 2.15 + t * 1.9;
  float c1 = cos(ph1), c2 = cos(ph2), c3 = cos(ph3);
  float amplitude = 0.036 * waveStrength * (1.0 + clamp(p.waterOptics0.w, 0.0, 1.0) * 0.45);
  float2 slope = (float2(0.82, 0.57) * c1 * 0.50
                + float2(-0.46, 0.89) * c2 * 0.34
                + float2(0.95, -0.31) * c3 * 0.16) * amplitude;
  outNormal = normalize(float3(-slope.x, 1.0, -slope.y));

  float r1 = 0.5 + 0.5 * sin(ph1 + cos(ph2) * 0.4);
  float r2 = 0.5 + 0.5 * sin(ph2 + cos(ph3) * 0.4);
  return clamp(pow(r1 * r2, 1.6) * 1.85, 0.0, 1.3);
}

// ---------------------------------------------------------------------------
// Celestial Sun/Moon, Square Celestial Bodies, Voxel Clouds, Sky & Lighting
// ---------------------------------------------------------------------------

struct EnvEval {
  float3 toLight;
  float3 directionalColor;
  float3 skyHorizon;
  float3 skyZenith;
  float3 ambientColor;
  float3 fogColor;
  float rain;
  float thunder;
  bool hasSky;
  bool isNight;
  float sunsetWeight;
  float moonPhase;
};

static inline EnvEval eval_environment(uint sceneId, uint cond, constant StylePreviewParamSet& p) {
  EnvEval ev;
  ev.hasSky = (sceneId != SCENE_NETHER && sceneId != SCENE_END && sceneId != SCENE_CAVE);
  ev.rain = 0.0;
  ev.thunder = 0.0;
  ev.isNight = false;
  ev.sunsetWeight = 0.0;
  ev.moonPhase = 1.0;

  float sunAngle = 0.42;
  if (sceneId == SCENE_COLOR_CONTRAST) {
    if (cond == 2u) {
      ev.isNight = true;
      sunAngle = 2.65;
    } else if (cond == 0u) {
      sunAngle = 0.48;
    } else {
      sunAngle = 1.28;
    }
  } else if (cond == 1u) {
    sunAngle = 1.34;
  } else if (cond == 2u) {
    ev.isNight = true;
    sunAngle = 2.65;
  } else if (cond == 3u) {
    ev.rain = 1.0;
    sunAngle = 0.55;
  } else if (cond == 4u) {
    ev.rain = 1.0;
    ev.thunder = 1.0;
    sunAngle = 0.62;
  } else {
    sunAngle = (sceneId == SCENE_COURTYARD) ? 0.48 : 0.44;
  }

  float baseX = -sin(sunAngle);
  float baseY = cos(sunAngle);
  bool moon = baseY < 0.0;
  ev.isNight = moon;
  float cx = moon ? -baseX : baseX;
  float cy = moon ? -baseY : baseY;
  float tiltRad = clamp(p.sunHorizonColorAndPathTilt.w, -90.0, 90.0) * (3.14159265f / 180.0f);
  float3 rotated = normalize(float3(cx, cy * cos(tiltRad), cy * sin(tiltRad)));
  ev.toLight = normalize(float3(rotated.x * 0.85 - rotated.z * 0.35, max(rotated.y, 0.04), rotated.z * 0.92 + 0.25 * (1.0 - abs(rotated.z))));
  if (abs(p.sunHorizonColorAndPathTilt.w) > 1.0e-3) {
    ev.toLight = rotated;
  }

  float altitude = max(ev.toLight.y, 0.0);
  float horizonFade = smooth_curve(0.015, 0.18, altitude);
  float minAlt = p.sunTransitionsAndMoonScale.x;
  float maxAlt = max(p.sunTransitionsAndMoonScale.y, minAlt + 0.01);
  float sunsetTransition = 1.0 - smooth_curve(minAlt, maxAlt, altitude);
  ev.sunsetWeight = moon ? 0.0 : sunsetTransition;

  float3 sunCol = mix(p.sunNormalColorAndIntensity.rgb, p.sunHorizonColorAndPathTilt.rgb, sunsetTransition);
  float weatherTransmission = max(0.14, 1.0 - ev.rain * 0.65 - ev.thunder * 0.22);
  float moonScale = p.sunTransitionsAndMoonScale.z * mix(p.sunTransitionsAndMoonScale.w, 1.0, p.moonColorAndResponse.w * 0.5);
  ev.directionalColor = ev.hasSky
      ? (moon
          ? p.moonColorAndResponse.rgb * moonScale * horizonFade * weatherTransmission
          : sunCol * p.sunNormalColorAndIntensity.w * horizonFade * weatherTransmission)
      : float3(0.0);

  float nightW = ev.isNight ? clamp(p.nightSkyTintAndCool.w * 0.5 + 0.5, 0.0, 1.0) : 0.0;
  float3 baseHorizon = ev.isNight
      ? float3(0.04, 0.07, 0.14) * p.nightSkyTintAndCool.rgb
      : float3(0.46, 0.66, 0.96) * p.daySkyTintAndScale.rgb;
  float3 baseZenith = ev.isNight
      ? float3(0.012, 0.020, 0.055) * p.nightSkyTintAndCool.rgb
      : float3(0.15, 0.36, 0.84) * p.daySkyTintAndScale.rgb;

  if (!ev.isNight && ev.sunsetWeight > 0.01) {
    float w = ev.sunsetWeight * clamp(p.sunsetSkyTintAndWarmth.w, 0.0, 1.0);
    baseHorizon = mix(baseHorizon, p.sunsetSkyTintAndWarmth.rgb * 0.95, clamp(w * 0.85, 0.0, 0.95));
    baseZenith = mix(baseZenith, p.sunsetSkyTintAndWarmth.rgb * 0.35 + float3(0.04, 0.06, 0.16), w * 0.55);
  }
  float darkScale = 1.0 - clamp((ev.rain * 0.45 + ev.thunder * 0.40) * p.weatherAndFogParams.z, 0.0, 0.88);
  ev.skyHorizon = baseHorizon * p.daySkyTintAndScale.w * darkScale;
  ev.skyZenith = baseZenith * p.daySkyTintAndScale.w * darkScale;

  float3 dayAtmoFog = mix(ev.skyHorizon, p.dayAtmoTintAndWeight.rgb, clamp(p.dayAtmoTintAndWeight.w * 0.65, 0.0, 0.90));
  ev.fogColor = ev.isNight
      ? mix(ev.skyHorizon, p.nightSkyTintAndCool.rgb * 0.12, nightW * 0.6)
      : dayAtmoFog;
  if (sceneId == SCENE_NETHER) {
    ev.skyHorizon = float3(0.18, 0.03, 0.02);
    ev.skyZenith = float3(0.12, 0.02, 0.02);
    ev.fogColor = float3(0.20, 0.035, 0.025);
  } else if (sceneId == SCENE_END) {
    ev.skyHorizon = float3(0.05, 0.035, 0.09);
    ev.skyZenith = float3(0.015, 0.010, 0.035);
    ev.fogColor = float3(0.07, 0.045, 0.11);
  } else if (sceneId == SCENE_CAVE) {
    ev.skyHorizon = float3(0.012, 0.014, 0.020);
    ev.skyZenith = float3(0.008, 0.010, 0.015);
    ev.fogColor = float3(0.015, 0.018, 0.025);
  }
  if (p.contextFogTintAndWeight.w > 1.0e-4) {
    ev.fogColor = mix(ev.fogColor, p.contextFogTintAndWeight.rgb, clamp(p.contextFogTintAndWeight.w, 0.0, 1.0));
  }

  float3 dayAmb = float3(0.24, 0.28, 0.35) * p.dayAmbientTintAndScale.rgb;
  float3 nightAmb = float3(0.045, 0.065, 0.12) * p.nightAmbientTintAndFogStart.rgb;
  ev.ambientColor = (ev.isNight ? nightAmb : dayAmb) * p.dayAmbientTintAndScale.w * mix(1.0, 0.65, ev.rain * 0.45 + ev.thunder * 0.45);
  if (!ev.hasSky) {
    ev.ambientColor = p.dayAmbientTintAndScale.rgb * p.dayAmbientTintAndScale.w
        * (sceneId == SCENE_CAVE ? 0.06 : (sceneId == SCENE_NETHER ? 0.18 : 0.14));
  }
  return ev;
}

static inline bool preview_cloud_cell(float2 cell) {
  return preview_hash3(int3(int(cell.x), 0, int(cell.y)), 41u) > 0.62;
}

static inline float3 eval_sky_ray(float3 rd, EnvEval ev, constant StylePreviewParamSet& p, uint sceneId) {
  float y = clamp(rd.y, 0.0, 1.0);
  float3 sky = mix(ev.skyHorizon, ev.skyZenith, pow(y, 0.58));

  if (ev.hasSky && rd.y > -0.15) {
    float3 d = normalize(rd);
    float3 lDir = normalize(ev.toLight);
    float cosTheta = dot(d, lDir);

    // Stars at night when sky is visible
    if (ev.isNight && d.y > 0.04 && ev.rain < 0.7) {
      float2 sc = floor(float2(atan2(d.x, d.z) * 55.0, asin(clamp(d.y, -1.0, 1.0)) * 55.0));
      float starH = preview_hash3(int3(int(sc.x), int(sc.y), 3), 91u);
      if (starH > 0.986) {
        sky += float3(0.65, 0.72, 0.92) * (1.0 - ev.rain) * smooth_curve(0.04, 0.25, d.y);
      }
    }

    // Square Minecraft Sun or Moon aligned with ev.toLight
    if (cosTheta > 0.0) {
      float3 refUp = abs(lDir.y) > 0.96 ? float3(1.0, 0.0, 0.0) : float3(0.0, 1.0, 0.0);
      float3 bRight = normalize(cross(refUp, lDir));
      float3 bUp = cross(lDir, bRight);
      float px = dot(d, bRight);
      float py = dot(d, bUp);
      float halfSize = ev.isNight ? 0.052 : 0.068;
      float sqDist = max(abs(px), abs(py));
      float squareBody = 1.0 - smooth_curve(halfSize * 0.92, halfSize * 1.06, sqDist);
      float halo = pow(max(cosTheta, 0.0), 22.0) * (0.24 + p.extraMaterialsAndHdr.z * 0.40 + p.extraMaterialsAndHdr.w * 0.50);
      float3 bodyCol = ev.isNight
          ? p.moonColorAndResponse.rgb * 2.2
          : mix(p.sunNormalColorAndIntensity.rgb, p.sunHorizonColorAndPathTilt.rgb, ev.sunsetWeight) * (3.2 + p.extraMaterialsAndHdr.z * 1.8);
      sky += bodyCol * (squareBody + halo * 0.42);
    }

    if (d.y > 0.04 && d.y < 0.75) {
      float2 grid = d.xz * (22.0 / d.y) * 0.16;
      float2 cell = floor(grid);
      bool stepped = p.cloudAppearance.w > 0.5;
      bool lowerFace = false;
      if (stepped) {
        float2 lowerGrid = grid * (1.0 - 0.23 * p.cloudAppearance.x);
        float2 lowerCell = floor(lowerGrid);
        // An interior portion of each occupied tile sits below the thin silhouette.
        float2 local = abs(fract(lowerGrid) - 0.5);
        lowerFace = preview_cloud_cell(lowerCell) && max(local.x, local.y) < 0.32;
        if (lowerFace) {
          cell = lowerCell;
          grid = lowerGrid;
        }
      }
      if (preview_cloud_cell(cell)) {
        float fade = smooth_curve(0.04, 0.16, d.y) * smooth_curve(0.75, 0.30, d.y);
        float3 cloudLit = ev.isNight
            ? ev.skyHorizon * 1.45
            : mix(ev.skyHorizon * 1.15 + float3(0.32), ev.directionalColor * 0.45 + float3(0.45), 0.55);
        float opacity = 0.58 - ev.rain * 0.22;
        if (stepped) {
          float thickness = p.cloudAppearance.x;
          float softness = p.cloudAppearance.y;
          float3 daylight = mix(float3(0.43, 0.58, 0.77), float3(0.16, 0.18, 0.29), ev.sunsetWeight);
          cloudLit = ev.isNight ? float3(0.015, 0.028, 0.055) : daylight;

          float source = smooth_curve(0.91, 0.9992, cosTheta);
          source *= source;
          float coreDensity = smooth_curve(0.18, 0.72, thickness);
          float thinSourceGain = mix(0.80, 1.0, source);
          float scatterGain = mix(thinSourceGain, 0.20, coreDensity);
          float broadPhase = mix(0.18, 1.0, source);
          float wet = clamp(ev.rain, 0.0, 1.0);
          wet *= 2.0 - wet;
          float weatherTransmission = (1.0 - wet) * (1.0 - wet)
                  * mix(1.0, 0.30, clamp(ev.thunder, 0.0, 1.0)) + 0.008;
          weatherTransmission /= 1.008;
          float3 scatteringTint = ev.isNight
              ? float3(0.42, 0.60, 0.94)
              : mix(float3(0.78, 0.88, 1.0), float3(1.16, 0.62, 0.30), ev.sunsetWeight);
          float3 sourceEnergy = max(ev.directionalColor, float3(0.0));
          cloudLit += sourceEnergy * scatteringTint
                  * (scatterGain * broadPhase * weatherTransmission * p.cloudAppearance.z);

          float stormAmount = smooth_curve(0.08, 0.88, max(wet, ev.thunder));
          float3 stormSlate = float3(0.11, 0.128, 0.155) * 0.45;
          cloudLit = mix(cloudLit, stormSlate, stormAmount);
          cloudLit *= 1.0 - 0.63 * smooth_curve(0.05, 0.95, ev.thunder);
          // Keep the styled shell opaque; the projected distance/horizon fade below owns
          // its coverage, matching the live shader's silhouette contract.
          opacity = 1.0;
          if (!lowerFace) {
            float2 local = fract(grid);
            float exposed = 1.0;
            if (!preview_cloud_cell(cell + float2(-1.0, 0.0))) exposed = min(exposed, local.x);
            if (!preview_cloud_cell(cell + float2(1.0, 0.0))) exposed = min(exposed, 1.0 - local.x);
            if (!preview_cloud_cell(cell + float2(0.0, -1.0))) exposed = min(exposed, local.y);
            if (!preview_cloud_cell(cell + float2(0.0, 1.0))) exposed = min(exposed, 1.0 - local.y);
            float edge = 1.0 - smooth_curve(0.015, mix(0.065, 0.29, softness), exposed);
            float forward = smooth_curve(0.906, 0.9995, cosTheta);
            float3 rim = ev.isNight ? float3(0.05, 0.10, 0.19)
                : mix(float3(1.1, 1.15, 1.18), float3(1.25, 0.55, 0.26), ev.sunsetWeight);
            cloudLit += rim * (p.cloudAppearance.z * edge * forward * forward * weatherTransmission);
          }
        }
        sky = mix(sky, cloudLit, fade * opacity);
      }
    }
  }

  if (sceneId == SCENE_END) {
    float grid = abs(sin(rd.x * 26.0) * cos(rd.z * 26.0));
    sky += float3(0.08, 0.03, 0.14) * smooth_curve(0.72, 0.98, grid);
  }
  return max(sky, 0.0);
}

// ---------------------------------------------------------------------------
// Full Style Shading for Any Ray
// ---------------------------------------------------------------------------

static inline float3 shade_surface_hit(
    RayHit hit,
    float3 rd,
    uint sceneId,
    EnvEval env,
    constant StylePreviewParamSet& p,
    bool allowSecondaryEffects,
    texture2d<float> blockAtlas,
    constant StylePreviewAtlasTable& atlasTable
) {
  MaterialEval mat = eval_material(hit.matId, hit.pos, hit.normal, blockAtlas, atlasTable);
  float ao = compute_voxel_ao(hit.voxel, hit.pos, hit.normal, sceneId);

  float wetness = 0.0;
  if (env.rain > 0.01 && hit.normal.y > 0.5 && !mat.isWater) {
    wetness = clamp(env.rain * p.extraMaterialsAndHdr.x * 0.55, 0.0, 1.0);
    mat.albedo *= (1.0 - wetness * 0.32);
    mat.roughness = mix(mat.roughness, 0.08, wetness);
  }

  float incidence = dot(hit.normal, env.toLight);
  float sunVis = 1.0;
  if (env.hasSky) {
    if (incidence > 0.0 || mat.sssWeight > 0.0) {
      RayHit shadow = trace_voxels(hit.pos + hit.normal * 0.025 + env.toLight * 0.02, env.toLight, sceneId, false, 44);
      if (shadow.hit) {
        sunVis = (shadow.matId == MAT_LEAVES) ? 0.34 : 0.0;
      }
    } else {
      sunVis = 0.0;
    }
  }

  float nDotL = max(incidence, 0.0);
  float weight = nDotL;
  if (mat.sssWeight > 0.0 && env.hasSky && incidence < 0.0) {
    // Keep the preview's transmission below the matching front diffuse and
    // subject to the same occluders. A lit face needs no extra light.
    float forward = saturate(dot(rd, env.toLight));
    float scatter = max(p.giAndMaterials.z, 0.0) * (1.0 + 1.35 * forward * forward);
    weight = -incidence * 0.80 * scatter / (1.0 + scatter);
  }
  float3 direct = mat.albedo * env.directionalColor * (weight * sunVis * mix(ao, 1.0, 0.72));

  float3 halfVec = normalize(env.toLight - rd);
  float specPow = mix(96.0, 8.0, clamp(mat.roughness, 0.02, 1.0));
  float specGain = mix(0.04, 0.65, 1.0 - mat.roughness) * (1.0 + wetness * 1.35);
  float spec = pow(max(dot(hit.normal, halfVec), 0.0), specPow) * specGain * sunVis * step(0.001, nDotL);
  direct += env.directionalColor * spec;

  float3 blockTint = p.blocklightColorAndIntensity.rgb * p.blocklightColorAndIntensity.w;
  float3 blockLight = float3(0.0);
  if (sceneId == SCENE_COURTYARD || sceneId == SCENE_CAVE || sceneId == SCENE_NETHER || sceneId == SCENE_COLOR_CONTRAST) {
    float3 emitterPos = (sceneId == SCENE_COURTYARD) ? float3(12.5, 4.7, 16.5)
                      : (sceneId == SCENE_CAVE)      ? float3(12.5, 3.7, 18.5)
                      : (sceneId == SCENE_NETHER)    ? float3(16.5, 9.2, 17.5)
                      :                                float3(21.5, 3.6, 16.5);
    float3 toEm = emitterPos - hit.pos;
    float d2 = dot(toEm, toEm);
    float d = sqrt(max(d2, 0.05));
    float att = pow(max(1.0 - d / 13.5, 0.0), 1.8) / (1.0 + 0.14 * d2);
    float bNdotL = max(dot(hit.normal, toEm / d), 0.15);
    blockLight += float3(1.0, 0.62, 0.25) * blockTint * (att * bNdotL * 4.5);
  }
  if (sceneId == SCENE_COURTYARD || sceneId == SCENE_CAVE) {
    float3 orePos = (sceneId == SCENE_COURTYARD) ? float3(21.5, 4.2, 18.5) : float3(20.5, 6.2, 21.0);
    float3 toOre = orePos - hit.pos;
    float d2 = dot(toOre, toOre);
    float att = pow(max(1.0 - sqrt(d2) / 9.0, 0.0), 1.8) / (1.0 + 0.18 * d2);
    blockLight += float3(1.0, 0.72, 0.30) * blockTint * (att * 2.2 * max(p.giAndMaterials.w, 0.1));
  }
  if (sceneId == SCENE_NETHER || sceneId == SCENE_COLOR_CONTRAST) {
    float lavaProx = smooth_curve(8.5, 2.0, hit.pos.y) * ((sceneId == SCENE_COLOR_CONTRAST) ? smooth_curve(13.0, 20.0, hit.pos.x) : 1.0);
    blockLight += float3(1.0, 0.32, 0.05) * blockTint * (lavaProx * 0.95);
  }
  if (sceneId == SCENE_END) {
    float3 toCry = float3(19.5, 14.5, 20.5) - hit.pos;
    float d2 = dot(toCry, toCry);
    blockLight += float3(0.88, 0.45, 1.0) * blockTint * (2.6 / (1.0 + 0.08 * d2));
  }

  float3 bounceRaw = float3(0.0);
  if (sceneId == SCENE_COURTYARD && allowSecondaryEffects) {
    float distTerra = max(hit.pos.x - 9.0, 0.0);
    float terraFacing = clamp(hit.normal.x * -0.5 + 0.5, 0.2, 1.0);
    float warmBounce = exp(-distTerra * 0.26) * smooth_curve(23.0, 12.0, hit.pos.z) * terraFacing;
    float bounceSun = max(env.directionalColor.r * 0.5 + env.ambientColor.r, 0.25);
    bounceRaw += float3(0.92, 0.28, 0.05) * (warmBounce * bounceSun * 0.85);
    bounceRaw += float3(0.14, 0.32, 0.10) * exp(-abs(hit.pos.x - 21.0) * 0.35) * 0.30;
  } else {
    float upBias = 0.5 + 0.5 * hit.normal.y;
    bounceRaw = mix(float3(0.16, 0.22, 0.12), env.skyHorizon * 0.35, upBias) * 0.42;
  }
  float bLum = metallum_luminance(bounceRaw);
  float3 bounceColor = max(mix(float3(bLum), bounceRaw, clamp(p.giAndMaterials.y, 0.0, 2.0)), 0.0);
  float3 indirect = mat.albedo * (env.ambientColor + bounceColor * clamp(p.giAndMaterials.x, 0.0, 1.5)) * ao;

  float3 radiance = direct + mat.albedo * blockLight + indirect;
  if (mat.emissive > 0.0) {
    radiance += mat.albedo * mat.emissive * p.giAndMaterials.w;
  }
  return max(radiance, 0.0);
}

static inline float mat_caustic_gain(float3 n) {
  return clamp(n.y * 0.8 + 0.2, 0.15, 1.0);
}

static inline float3 apply_scene_fog(
    float3 color,
    float dist,
    uint sceneId,
    EnvEval env,
    constant StylePreviewParamSet& p
) {
  float farRange = (sceneId == SCENE_MOUNTAINS) ? 32.0
                 : (sceneId == SCENE_NETHER)    ? 26.0
                 :                                38.0;
  float startRatio = clamp(p.nightAmbientTintAndFogStart.w, 0.05, 1.0);
  float rainScale = 1.0 - clamp((env.rain * p.weatherAndFogParams.x + env.thunder * p.weatherAndFogParams.y) * 0.72, 0.0, 0.88);
  float density = clamp(p.weatherAndFogParams.w, 0.1, 4.0);
  float fogStart = max(2.0, farRange * startRatio * rainScale / density);
  float fogEnd = max(fogStart + 4.0, farRange / density);
  float fogFactor = smooth_curve(fogStart, fogEnd, dist);
  if (sceneId == SCENE_MOUNTAINS) {
    fogFactor = clamp(fogFactor * 1.12, 0.0, 0.96);
  }
  return mix(color, env.fogColor, fogFactor);
}

static inline float3 shade_preview_scene(
    float2 uv,
    uint sceneId,
    uint cond,
    float time,
    constant StylePreviewParamSet& p,
    texture2d<float> blockAtlas,
    constant StylePreviewAtlasTable& atlasTable
) {
  float3 camPos = float3(15.0, 9.2, 2.2);
  float3 lookAt = float3(15.5, 6.8, 20.0);
  float fovDeg = 64.0;

  if (sceneId == SCENE_VALLEY) {
    camPos = float3(14.8, 8.6, 2.5);
    lookAt = float3(15.5, 7.6, 20.0);
    fovDeg = 65.0;
  } else if (sceneId == SCENE_MOUNTAINS) {
    camPos = float3(15.5, 9.6, 1.8);
    lookAt = float3(15.8, 9.2, 20.0);
    fovDeg = 62.0;
  } else if (sceneId == SCENE_WATER_SURFACE) {
    camPos = float3(8.5, 9.8, 4.8);
    lookAt = float3(17.5, 6.8, 18.0);
    fovDeg = 62.0;
  } else if (sceneId == SCENE_WATER_UNDER || sceneId == SCENE_DIM_UNDERWATER) {
    camPos = float3(8.5, 4.4, 5.2);
    lookAt = float3(17.5, 6.6, 18.0);
    fovDeg = 65.0;
  } else if (sceneId == SCENE_COURTYARD) {
    camPos = float3(16.8, 7.2, 6.8);
    lookAt = float3(14.0, 5.2, 18.2);
    fovDeg = 62.0;
  } else if (sceneId == SCENE_COLOR_CONTRAST) {
    camPos = float3(15.8, 6.8, 4.5);
    lookAt = float3(15.4, 5.2, 17.5);
    fovDeg = 64.0;
  } else if (sceneId == SCENE_NETHER) {
    camPos = float3(16.0, 7.4, 3.8);
    lookAt = float3(16.0, 6.2, 18.0);
    fovDeg = 64.0;
  } else if (sceneId == SCENE_END) {
    camPos = float3(5.0, 10.5, 5.0);
    lookAt = float3(16.5, 7.6, 18.5);
    fovDeg = 64.0;
  } else if (sceneId == SCENE_CAVE) {
    camPos = float3(15.8, 6.2, 6.5);
    lookAt = float3(16.0, 5.6, 20.0);
    fovDeg = 64.0;
  }

  float3 forward = normalize(lookAt - camPos);
  float3 right = normalize(cross(forward, float3(0.0, 1.0, 0.0)));
  float3 up = cross(right, forward);
  float aspect = 16.0 / 9.0;
  float tanHalf = tan(fovDeg * 0.5 * (3.14159265f / 180.0f));
  float2 ndc = float2(uv.x * 2.0 - 1.0, 1.0 - uv.y * 2.0);
  float3 rd = normalize(forward + right * (ndc.x * aspect * tanHalf) + up * (ndc.y * tanHalf));

  EnvEval env = eval_environment(sceneId, cond, p);

  bool camUnderwater = (sceneId == SCENE_WATER_UNDER || sceneId == SCENE_DIM_UNDERWATER);
  if (camUnderwater) {
    RayHit seabedHit = trace_voxels(camPos, rd, sceneId, false, 58);
    float travel = seabedHit.hit ? seabedHit.dist : 22.0;
    float waterPlaneY = (sceneId == SCENE_DIM_UNDERWATER) ? 12.875 : 9.875;
    float tSurface = (rd.y > 0.005) ? ((waterPlaneY - camPos.y) / rd.y) : 1.0e6;
    float3 color = float3(0.0);
    if (tSurface > 0.0 && tSurface < travel) {
      float3 surfPos = camPos + rd * tSurface;
      float3 waveN = float3(0.0, 1.0, 0.0);
      float caust = evaluate_water_waves(surfPos.xz, time, p, waveN);
      float3 airRd = refract(rd, -waveN, 1.333);
      if (length(airRd) < 0.01) {
        color = env.skyHorizon * 0.35 + p.waterAbsorptionAndSpeed.rgb * 0.3;
      } else {
        color = eval_sky_ray(airRd, env, p, sceneId) * (0.7 + 0.30 * caust * p.waterOptics1.w);
      }
      travel = tSurface;
    } else if (seabedHit.hit) {
      color = shade_surface_hit(seabedHit, rd, sceneId, env, p, false, blockAtlas, atlasTable);
      float3 waveN = float3(0.0, 1.0, 0.0);
      float caust = evaluate_water_waves(seabedHit.pos.xz, time, p, waveN);
      color += env.directionalColor * mat_caustic_gain(seabedHit.normal) * (caust * p.waterOptics1.w * 0.35);
    } else {
      color = eval_sky_ray(rd, env, p, sceneId);
    }
    float3 absCoeff = max(1.0 - p.waterAbsorptionAndSpeed.rgb, float3(0.06)) * max(p.waterOptics2.z, 0.4) * 0.14;
    float3 trans = exp(-absCoeff * travel);
    float3 uwFog = mix(p.waterAbsorptionAndSpeed.rgb * 0.25, p.underwaterTintAndWeight.rgb, clamp(p.underwaterTintAndWeight.w, 0.0, 1.0));
    return max(mix(uwFog, color * trans, clamp(p.waterOptics2.y, 0.25, 1.0)), 0.0);
  }

  RayHit firstHit = trace_voxels(camPos, rd, sceneId, true, 64);
  if (!firstHit.hit) {
    float3 sky = eval_sky_ray(rd, env, p, sceneId);
    float horizonFog = smooth_curve(0.30, -0.04, rd.y);
    float3 outSky = mix(sky, env.fogColor, horizonFog * 0.55);
    if (env.rain > 0.2) {
      float rainStreak = preview_noise2(float2(uv.x * 110.0 + uv.y * 14.0, uv.y * 22.0 - time * 14.0));
      outSky += float3(0.18, 0.22, 0.28) * smooth_curve(0.84, 0.98, rainStreak) * env.rain * 0.45;
    }
    return outSky;
  }

  float3 outColor;
  if (firstHit.matId == MAT_WATER) {
    bool enhancedWater = p.waterOptics0.x > 0.5;
    bool preserve = p.waterOptics0.y > 0.5;
    float3 waveN = float3(0.0, 1.0, 0.0);
    float caustic = evaluate_water_waves(firstHit.pos.xz, time, p, waveN);

    float3 refrRd = enhancedWater
        ? normalize(mix(rd, refract(rd, waveN, 1.0 / 1.333), clamp(p.waterOptics1.y, 0.0, 1.0)))
        : rd;
    RayHit bedHit = trace_voxels(firstHit.pos + rd * 0.03, refrRd, sceneId, false, 48);
    float thickness = bedHit.hit ? max(bedHit.dist, 0.15) : 6.0;
    float3 bedRadiance = bedHit.hit
        ? shade_surface_hit(bedHit, refrRd, sceneId, env, p, false, blockAtlas, atlasTable)
        : eval_sky_ray(refrRd, env, p, sceneId);
    if (enhancedWater && bedHit.hit) {
      float cStrength = p.waterOptics1.w;
      bedRadiance += env.directionalColor * (caustic * cStrength * 0.42 * exp(-thickness * 0.20));
    }

    if (!enhancedWater) {
      // Flat semi-transparent vanilla Minecraft water
      float3 vanillaWaterTint = float3(0.055, 0.17, 0.40) * max(metallum_luminance(env.skyHorizon) * 0.9 + 0.35, 0.25);
      outColor = mix(bedRadiance, vanillaWaterTint, 0.56);
    } else {
      float opticalScale = max(p.waterOptics2.z, 0.05) * 0.18;
      float3 absorbCoeff = max(1.0 - p.waterAbsorptionAndSpeed.rgb, float3(0.05)) * opticalScale;
      float3 transmittance = exp(-absorbCoeff * thickness) * clamp(p.waterOptics2.y + (preserve ? 0.25 : 0.0), 0.08, 1.0);
      float3 refractedPart = bedRadiance * transmittance + p.waterAbsorptionAndSpeed.rgb * (1.0 - exp(-thickness * 0.22)) * 0.14;
      if (preserve) {
        refractedPart = mix(refractedPart, mix(bedRadiance, float3(0.05, 0.22, 0.45), 0.45), 0.42);
      }

      float cosV = clamp(dot(-rd, waveN), 0.0, 1.0);
      float fresnel = clamp(0.02 + 0.98 * pow(1.0 - cosV, 5.0), 0.0, 1.0);
      float reflWeight = clamp(fresnel * p.waterOptics1.x * (1.0 - p.waterOptics2.x * 0.65), 0.0, 0.94);
      float3 reflRd = reflect(rd, waveN);
      reflRd.y = max(reflRd.y, 0.02);
      float skyStrength = p.waterSkyReflectionControl == 0.0
          ? 1.0 : saturate(p.waterSkyReflectionControl - 1.0);
      if (env.hasSky && env.isNight) {
        // Match the nighttime water-body response to the reflected sky, without
        // including bright moon or star pixels in the ambient sky luminance.
        float skyY = saturate(reflRd.y);
        float3 ambientSky = mix(env.skyHorizon, env.skyZenith, pow(skyY, 0.58)) * 0.28;
        float skyLuma = metallum_luminance(ambientSky);
        float darkness = skyStrength * (1.0 - smoothstep(0.006, 0.10, skyLuma));
        refractedPart = mix(refractedPart, float3(metallum_luminance(refractedPart)), 0.88 * darkness)
            * (1.0 - 0.90 * darkness);
      }
      float3 skyRadiance = eval_sky_ray(reflRd, env, p, sceneId);
      float3 reflCol = refractedPart * (1.0 - skyStrength) + skyRadiance * skyStrength;
      if (p.waterOptics1.z > 0.05) {
        RayHit reflHit = trace_voxels(firstHit.pos + float3(0.0, 0.04, 0.0), reflRd, sceneId, false, 36);
        if (reflHit.hit) {
          float3 voxelRefl = shade_surface_hit(reflHit, reflRd, sceneId, env, p, false, blockAtlas, atlasTable);
          reflCol = mix(reflCol, voxelRefl, clamp(p.waterOptics1.z, 0.0, 1.0));
        }
      }
      float glintPow = mix(220.0, 28.0, clamp(p.waterOptics2.x, 0.005, 0.5));
      float glint = pow(max(dot(reflRd, env.toLight), 0.0), glintPow) * (1.0 - p.waterOptics2.x);
      outColor = mix(refractedPart, reflCol, reflWeight) + env.directionalColor * glint * p.waterOptics1.x * 0.85;
    }
  } else {
    outColor = shade_surface_hit(firstHit, rd, sceneId, env, p, true, blockAtlas, atlasTable);
  }

  if (env.hasSky && p.extraMaterialsAndHdr.w > 0.01) {
    float rayAlign = pow(max(dot(rd, env.toLight), 0.0), 8.0);
    outColor += env.directionalColor * (rayAlign * p.extraMaterialsAndHdr.w * 0.14);
  }

  outColor = apply_scene_fog(outColor, firstHit.dist, sceneId, env, p);

  if (p.extraMaterialsAndHdr.z > 0.01) {
    float lum = metallum_luminance(outColor);
    float bloomMask = smooth_curve(1.0, 4.0, lum);
    outColor += outColor * (bloomMask * p.extraMaterialsAndHdr.z * 0.20);
  }

  if (env.rain > 0.2) {
    float rainStreak = preview_noise2(float2(uv.x * 110.0 + uv.y * 14.0, uv.y * 22.0 - time * 14.0));
    outColor += float3(0.14, 0.18, 0.24) * smooth_curve(0.85, 0.98, rainStreak) * env.rain * 0.35;
  }

  return max(outColor, 0.0);
}

// ---------------------------------------------------------------------------
// Fragment Entrypoint — Split-Screen + Shared Stage 3A Tonemapping & 3D LUT
// ---------------------------------------------------------------------------

fragment float4 metallum_style_preview_fs(
    PreviewVertexOut in [[stage_in]],
    constant StylePreviewUniforms& uniforms [[buffer(0)]],
    constant StylePreviewAtlasTable& atlasTable [[buffer(1)]],
    texture3d<float> baseLut [[texture(0)]],
    texture3d<float> draftLut [[texture(1)]],
    texture2d<float> blockAtlas [[texture(2)]],
    sampler lutSampler [[sampler(0)]]
) {
  bool useBase = (uniforms.compareEnabled != 0u) && (uniforms.splitPos >= 0.0) && (in.uv.x < uniforms.splitPos);
  constant StylePreviewParamSet& params = useBase ? uniforms.base : uniforms.draft;

  float3 linearRadiance = shade_preview_scene(
      in.uv,
      uniforms.sceneId,
      uniforms.conditionMode,
      uniforms.timeSeconds,
      params,
      blockAtlas,
      atlasTable
  );

  float hdrScale = mix(0.82, 1.25, clamp(params.extraMaterialsAndHdr.y * 0.5, 0.0, 1.0));
  float3 gradedLinear = metallum_grade_linear_world_values(
      linearRadiance * hdrScale,
      in.uv,
      1.0,
      params.tonemapOperator,
      params.exposureEv,
      params.contrast,
      params.saturation,
      params.vibrance,
      params.whiteBalanceTemp,
      params.whiteBalanceTint,
      params.vignetteStrength,
      params.lutStrength,
      params.lutSize,
      params.lutDomainMin,
      params.lutDomainMax,
      useBase ? baseLut : draftLut,
      lutSampler
  );

  return float4(metallum_linear_to_srgb(gradedLinear), 1.0);
}
