package com.metallum.client.lighting.shader;

/** Voxel layout validation, proxy intersections and exact shadow traversal. */
final class VoxelTraversalGlsl {
    private VoxelTraversalGlsl() {}

    static void appendTo(StringBuilder source) {
        source.append("""
            bool metallumFiniteVec3V1(vec3 value) {
                return !any(isnan(value)) && !any(isinf(value));
            }

            int metallumPositiveModV1(int value, int modulus) {
                int remainder = value % modulus;
                return remainder < 0 ? remainder + modulus : remainder;
            }

            int metallumFloorDivV1(int value, int divisor) {
                int quotient = value / divisor;
                int remainder = value % divisor;
                return remainder < 0 ? quotient - 1 : quotient;
            }

            bool metallumPowerOfTwoV1(int value) {
                return value > 0 && (value & (value - 1)) == 0;
            }

            ivec3 metallumShiftRightV1(ivec3 value, int shift) {
                return ivec3(
                        value.x >> shift,
                        value.y >> shift,
                        value.z >> shift);
            }

            ivec3 metallumPowerOfTwoModV1(ivec3 value, int mask) {
                return value & ivec3(mask);
            }

            MetallumVoxelLevelV1 metallumVoxelLevelV1(uint level) {
                if (level == 0u) {
                    return MetallumVoxelLevelV1(
                            metallumVoxelShadow.levelOriginAndSpan0,
                            metallumVoxelShadow.levelLayout0);
                }
                if (level == 1u) {
                    return MetallumVoxelLevelV1(
                            metallumVoxelShadow.levelOriginAndSpan1,
                            metallumVoxelShadow.levelLayout1);
                }
                return MetallumVoxelLevelV1(
                        metallumVoxelShadow.levelOriginAndSpan2,
                        metallumVoxelShadow.levelLayout2);
            }

            bool metallumVoxelLevelValidV1(MetallumVoxelLevelV1 level) {
                uint subdivision = level.levelLayout.x;
                uint logicalEdge = level.levelLayout.y;
                uint brickDimension = level.levelLayout.z;
                uint brickBlockEdge = level.levelLayout.w;
                return (subdivision == 1u || subdivision == 2u || subdivision == 4u)
                        && logicalEdge >= 32u && logicalEdge <= 384u
                        && (logicalEdge & 31u) == 0u
                        && brickDimension == logicalEdge / 32u
                        && brickDimension > 0u
                        && brickBlockEdge == 32u / subdivision
                        && level.originAndSpan.w > 0
                        && level.originAndSpan.w <= 384
                        && all(greaterThanEqual(
                        level.originAndSpan.xyz, ivec3(-500000000)))
                        && all(lessThanEqual(
                        level.originAndSpan.xyz, ivec3(500000000)))
                        && uint(level.originAndSpan.w) == logicalEdge / subdivision;
            }

            bool metallumVoxelLevelContainsV1(
                    MetallumVoxelLevelV1 level,
                    vec3 startWorldRelative,
                    vec3 endWorldRelative) {
                vec3 relativeOrigin = vec3(
                        level.originAndSpan.xyz
                                - metallumVoxelShadow.cameraBlockAndFlags.xyz);
                vec3 relativeEnd = relativeOrigin + vec3(level.originAndSpan.w);
                return all(greaterThanEqual(startWorldRelative, relativeOrigin))
                        && all(lessThan(startWorldRelative, relativeEnd))
                        && all(greaterThanEqual(endWorldRelative, relativeOrigin))
                        && all(lessThan(endWorldRelative, relativeEnd));
            }

            uint metallumVoxelOccupancyWordV1(uint level, uint index) {
                if (level == 0u) {
                    return metallumVoxelOccupancy0.words[index];
                }
                if (level == 1u) {
                    return metallumVoxelOccupancy1.words[index];
                }
                return metallumVoxelOccupancy2.words[index];
            }

            uint metallumVoxelOpticalWordV1(uint level, uint index) {
                if (level == 0u) {
                    return metallumVoxelOptical0.words[index];
                }
                if (level == 1u) {
                    return metallumVoxelOptical1.words[index];
                }
                return metallumVoxelOptical2.words[index];
            }

            uvec4 metallumVoxelMetadataV1(uint level, uint index) {
                if (level == 0u) {
                    return metallumVoxelMetadata0.tags[index];
                }
                if (level == 1u) {
                    return metallumVoxelMetadata1.tags[index];
                }
                return metallumVoxelMetadata2.tags[index];
            }

            bool metallumSegmentIntersectsProxyV1(
                    vec3 startWorldRelative,
                    vec3 endWorldRelative,
                    vec3 minimum,
                    vec3 maximum) {
                vec3 delta = endWorldRelative - startWorldRelative;
                float entry = 0.0;
                float exit = 1.0;
                for (int axis = 0; axis < 3; ++axis) {
                    if (abs(delta[axis]) <= 0.000001) {
                        if (startWorldRelative[axis] < minimum[axis]
                                || startWorldRelative[axis] > maximum[axis]) {
                            return false;
                        }
                        continue;
                    }
                    float inverse = 1.0 / delta[axis];
                    float first = (minimum[axis] - startWorldRelative[axis]) * inverse;
                    float second = (maximum[axis] - startWorldRelative[axis]) * inverse;
                    if (first > second) {
                        float swap = first;
                        first = second;
                        second = swap;
                    }
                    entry = max(entry, first);
                    exit = min(exit, second);
                    if (entry > exit) {
                        return false;
                    }
                }
                if (all(greaterThan(startWorldRelative, minimum + vec3(0.01, 0.02, 0.01)))
                        && all(lessThan(startWorldRelative, maximum - vec3(0.01, 0.01, 0.01)))) {
                    return false;
                }
                return exit >= 0.001 && entry < 0.999;
            }

            // Returns false only for a valid, bounded proxy test with no hit. Invalid proxy
            // data sets failOpen so the caller can discard the entire shadow result.
            bool metallumProxyVisibilityV1(
                    vec3 startWorldRelative,
                    vec3 endWorldRelative,
                    uint lightIndex,
                    out bool failOpen) {
                failOpen = false;
                uint proxyCount = metallumVoxelShadow.proxyAndFrame.x;
                uint proxyCapacity = metallumVoxelShadow.proxyAndFrame.y;
                if (proxyCapacity > 32u || proxyCount > proxyCapacity
                        || lightIndex >= metallumVoxelShadow.caps.w) {
                    failOpen = true;
                    return true;
                }
                if (proxyCount == 0u) {
                    return true;
                }
                uint proxyMask = metallumVoxelProxyBuffer.lightMasks[lightIndex];
                if (proxyCount < 32u && (proxyMask >> proxyCount) != 0u) {
                    failOpen = true;
                    return true;
                }
                vec3 segmentMinimum = min(startWorldRelative, endWorldRelative);
                vec3 segmentMaximum = max(startWorldRelative, endWorldRelative);
                while (proxyMask != 0u) {
                    uint proxyIndex = uint(findLSB(proxyMask));
                    proxyMask &= proxyMask - 1u;
                    MetallumVoxelProxyV1 proxy =
                            metallumVoxelProxyBuffer.proxies[proxyIndex];
                    vec3 minimum = proxy.minWorldRelative.xyz;
                    vec3 maximum = proxy.maxWorldRelative.xyz;
                    uvec2 proxyStableId = uvec2(
                            floatBitsToUint(proxy.minWorldRelative.w),
                            floatBitsToUint(proxy.maxWorldRelative.w));
                    if (!metallumFiniteVec3V1(minimum)
                            || !metallumFiniteVec3V1(maximum)
                            || any(greaterThan(minimum, maximum))
                            || all(equal(proxyStableId, uvec2(0u)))) {
                        failOpen = true;
                        return true;
                    }
                    // A segment cannot intersect an AABB outside its own conservative AABB.
                    // Reject those proxies with six comparisons before the exact slab test;
                    // equality remains included, so contact shadows and grazing rays survive.
                    if (any(lessThan(maximum, segmentMinimum))
                            || any(greaterThan(minimum, segmentMaximum))) {
                        continue;
                    }
                    if (metallumSegmentIntersectsProxyV1(
                            startWorldRelative, endWorldRelative, minimum, maximum)) {
                        return false;
                    }
                }
                return true;
            }

            bool metallumVoxelStepBudgetFitsV1(
                    MetallumVoxelLevelV1 level,
                    vec3 startWorldRelative,
                    vec3 endWorldRelative,
                    uint maxSteps) {
                float subdivision = float(level.levelLayout.x);
                vec3 startCellFloat = floor(startWorldRelative * subdivision);
                vec3 endCellFloat = floor(endWorldRelative * subdivision);
                if (any(lessThan(startCellFloat, vec3(-1000000.0)))
                        || any(greaterThan(startCellFloat, vec3(1000000.0)))
                        || any(lessThan(endCellFloat, vec3(-1000000.0)))
                        || any(greaterThan(endCellFloat, vec3(1000000.0)))) {
                    return false;
                }
                uvec3 cellDelta = uvec3(abs(
                        ivec3(endCellFloat) - ivec3(startCellFloat)));
                // Manhattan crossings are conservative when a corner advances multiple axes.
                // Selecting by this bound guarantees that the hard shader loop can finish.
                uint requiredSteps = cellDelta.x + cellDelta.y + cellDelta.z;
                return requiredSteps <= maxSteps;
            }

            // Exact bounded fallback while an atlas page is absent or being rebuilt. Any
            // malformed, stale or uncovered state suppresses the direct term rather than
            // temporarily rendering a visible light without its shadow.
            float metallumVoxelDdaVisibilityV1(
                    vec3 receiverCameraRelative,
                    vec3 receiverWorldRelative,
                    vec3 receiverWorldNormal,
                    vec3 lightViewPosition,
                    uint lightIndex) {
                if (metallumVoxelShadow.caps.x != 5u
                        || metallumVoxelShadow.worldAndFlags.z != 1u
                        || metallumVoxelShadow.caps.y == 0u
                        || metallumVoxelShadow.caps.y > 3u
                        || metallumVoxelShadow.caps.z == 0u
                        || metallumVoxelShadow.caps.z > 96u
                        || metallumVoxelShadow.caps.w > 4096u
                        || any(notEqual(
                        metallumVoxelShadow.contract.xy,
                        metallumLighting.frameIdAndGeneration.zw))
                        || any(notEqual(
                        metallumVoxelShadow.proxyAndFrame.zw,
                        metallumLighting.frameIdAndGeneration.xy))) {
                    return 0.0;
                }
                ivec3 cameraBlock = metallumVoxelShadow.cameraBlockAndFlags.xyz;
                if (any(lessThan(cameraBlock, ivec3(-500000000)))
                        || any(greaterThan(cameraBlock, ivec3(500000000)))) {
                    return 0.0;
                }
                if (!metallumFiniteVec3V1(receiverCameraRelative)
                        || !metallumFiniteVec3V1(receiverWorldRelative)
                        || !metallumFiniteVec3V1(receiverWorldNormal)
                        || !metallumFiniteVec3V1(lightViewPosition)
                        || !metallumFiniteVec3V1(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz)
                        || any(lessThan(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(0.0)))
                        || any(greaterThanEqual(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(1.0)))
                        || isnan(metallumVoxelShadow.cameraFractionAndMinTrans.w)
                        || isinf(metallumVoxelShadow.cameraFractionAndMinTrans.w)
                        || metallumVoxelShadow.cameraFractionAndMinTrans.w < 0.0
                        || metallumVoxelShadow.cameraFractionAndMinTrans.w > 1.0) {
                    return 0.0;
                }

                vec3 lightCameraRelative =
                        mat3(metallumVoxelShadow.worldFromView) * lightViewPosition;
                vec3 lightWorldRelative =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + lightCameraRelative;
                if (!metallumFiniteVec3V1(lightWorldRelative)) {
                    return 0.0;
                }

                vec3 unshortenedDelta = lightWorldRelative - receiverWorldRelative;
                float segmentLength = length(unshortenedDelta);
                if (!(segmentLength > 0.0001) || isnan(segmentLength) || isinf(segmentLength)) {
                    return 0.0;
                }
                vec3 rayDirection = unshortenedDelta / segmentLength;

                uint selectedLevel = 3u;
                uint previousSubdivision = 5u;
                MetallumVoxelLevelV1 level;
                vec3 selectedStartWorldRelative = vec3(0.0);
                vec3 selectedEndWorldRelative = vec3(0.0);
                for (uint levelIndex = 0u; levelIndex < 3u; ++levelIndex) {
                    if (levelIndex >= metallumVoxelShadow.caps.y) {
                        break;
                    }
                    MetallumVoxelLevelV1 candidate = metallumVoxelLevelV1(levelIndex);
                    if (!metallumVoxelLevelValidV1(candidate)
                            || candidate.levelLayout.x >= previousSubdivision) {
                        return 0.0;
                    }
                    previousSubdivision = candidate.levelLayout.x;
                    if (selectedLevel == 3u && metallumVoxelLevelContainsV1(
                            candidate, receiverWorldRelative, lightWorldRelative)) {
                        float candidateVoxelSize = 1.0 / float(candidate.levelLayout.x);
                        vec3 candidateCellFraction = fract(receiverWorldRelative * float(candidate.levelLayout.x));
                        vec3 candidateAdaptiveBias = vec3(
                                receiverWorldNormal.x > 0.5 ? (1.0 - candidateCellFraction.x + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.x < -0.5 ? -(candidateCellFraction.x + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.x * (candidateVoxelSize * 0.08),
                                receiverWorldNormal.y > 0.5 ? (1.0 - candidateCellFraction.y + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.y < -0.5 ? -(candidateCellFraction.y + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.y * (candidateVoxelSize * 0.08),
                                receiverWorldNormal.z > 0.5 ? (1.0 - candidateCellFraction.z + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.z < -0.5 ? -(candidateCellFraction.z + 0.08) * candidateVoxelSize
                                : receiverWorldNormal.z * (candidateVoxelSize * 0.08));
                        vec3 candidateStartWorldRelative = receiverWorldRelative
                                + candidateAdaptiveBias
                                + rayDirection * (candidateVoxelSize * 0.02);
                        vec3 candidateEndWorldRelative = lightWorldRelative
                                - rayDirection * min(
                                candidateVoxelSize * 0.25, segmentLength * 0.25);
                        if (metallumFiniteVec3V1(candidateStartWorldRelative)
                                && metallumFiniteVec3V1(candidateEndWorldRelative)
                                && dot(candidateEndWorldRelative
                                - candidateStartWorldRelative, rayDirection) > 0.0
                                && metallumVoxelLevelContainsV1(
                                candidate,
                                candidateStartWorldRelative,
                                candidateEndWorldRelative)
                                && metallumVoxelStepBudgetFitsV1(
                                candidate,
                                candidateStartWorldRelative,
                                candidateEndWorldRelative,
                                metallumVoxelShadow.caps.z)) {
                            selectedLevel = levelIndex;
                            level = candidate;
                            selectedStartWorldRelative = candidateStartWorldRelative;
                            selectedEndWorldRelative = candidateEndWorldRelative;
                        }
                    }
                }
                if (selectedLevel == 3u) {
                    return 0.0;
                }

                float subdivision = float(level.levelLayout.x);
                vec3 startWorldRelative = selectedStartWorldRelative;
                vec3 endWorldRelative = selectedEndWorldRelative;
                vec3 shortenedDelta = endWorldRelative - startWorldRelative;
                if (!metallumFiniteVec3V1(startWorldRelative)
                        || !metallumFiniteVec3V1(endWorldRelative)
                        || dot(shortenedDelta, rayDirection) <= 0.0
                        || !metallumVoxelLevelContainsV1(
                        level, startWorldRelative, endWorldRelative)) {
                    return 0.0;
                }

                bool proxyFailOpen = false;
#ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                if (!metallumProxyVisibilityV1(
                        receiverCameraRelative,
                        endWorldRelative
                                - metallumVoxelShadow.cameraFractionAndMinTrans.xyz,
                        lightIndex,
                        proxyFailOpen)) {
                    return 0.0;
                }
#else
                if (metallumVoxelProxyBuffer.proxies[0].minWorldRelative.w == -9999.0) {
                    return 0.0;
                }
#endif

                vec3 startBlockOffsetFloat = floor(startWorldRelative);
                vec3 endBlockOffsetFloat = floor(endWorldRelative);
                if (any(lessThan(startBlockOffsetFloat, vec3(-1000000.0)))
                        || any(greaterThan(startBlockOffsetFloat, vec3(1000000.0)))
                        || any(lessThan(endBlockOffsetFloat, vec3(-1000000.0)))
                        || any(greaterThan(endBlockOffsetFloat, vec3(1000000.0)))) {
                    return 0.0;
                }

                int subdivisionInt = int(level.levelLayout.x);
                ivec3 startBlockOffset = ivec3(startBlockOffsetFloat);
                ivec3 endBlockOffset = ivec3(endBlockOffsetFloat);
                vec3 startWithinBlock = startWorldRelative - startBlockOffsetFloat;
                vec3 endWithinBlock = endWorldRelative - endBlockOffsetFloat;
                ivec3 cell = (cameraBlock + startBlockOffset) * subdivisionInt
                        + ivec3(floor(startWithinBlock * subdivision));
                ivec3 endCell = (cameraBlock + endBlockOffset) * subdivisionInt
                        + ivec3(floor(endWithinBlock * subdivision));
                vec3 cellFraction = fract(startWithinBlock * subdivision);
                vec3 gridDelta = shortenedDelta * subdivision;
                ivec3 stepDirection = ivec3(sign(gridDelta));
                vec3 absoluteDelta = abs(gridDelta);
                vec3 tDelta = vec3(
                        absoluteDelta.x > 0.000001 ? 1.0 / absoluteDelta.x : 1.0e30,
                        absoluteDelta.y > 0.000001 ? 1.0 / absoluteDelta.y : 1.0e30,
                        absoluteDelta.z > 0.000001 ? 1.0 / absoluteDelta.z : 1.0e30);
                vec3 tMax = vec3(
                        stepDirection.x > 0 ? (1.0 - cellFraction.x) * tDelta.x
                                : stepDirection.x < 0 ? cellFraction.x * tDelta.x : 1.0e30,
                        stepDirection.y > 0 ? (1.0 - cellFraction.y) * tDelta.y
                                : stepDirection.y < 0 ? cellFraction.y * tDelta.y : 1.0e30,
                        stepDirection.z > 0 ? (1.0 - cellFraction.z) * tDelta.z
                                : stepDirection.z < 0 ? cellFraction.z * tDelta.z : 1.0e30);

                float visibility = 1.0;
                ivec3 lastOpticalBlock = ivec3(0);
                bool hasLastOpticalBlock = false;
                ivec3 lastMetadataBrick = ivec3(0);
                bool hasLastMetadataBrick = false;
                uint maxSteps = metallumVoxelShadow.caps.z;
                int brickBlockEdge = int(level.levelLayout.w);
                int brickDimension = int(level.levelLayout.z);
                int logicalEdge = int(level.levelLayout.y);
                int spanBlocks = level.originAndSpan.w;
                bool powerOfTwoAddressing = metallumPowerOfTwoV1(subdivisionInt)
                        && metallumPowerOfTwoV1(brickBlockEdge)
                        && metallumPowerOfTwoV1(brickDimension)
                        && metallumPowerOfTwoV1(logicalEdge)
                        && metallumPowerOfTwoV1(spanBlocks);
                int subdivisionShift = subdivisionInt == 4
                        ? 2 : subdivisionInt == 2 ? 1 : 0;
                int brickShift = brickBlockEdge == 32
                        ? 5 : brickBlockEdge == 16 ? 4 : 3;
                for (uint hardStep = 0u; hardStep < maxSteps; ++hardStep) {
                    // The light endpoint cell belongs to the emitter and must not
                    // self-occlude. It is intentionally never sampled.
                    if (all(equal(cell, endCell))) {
                        return visibility;
                    }

                    ivec3 worldBlock;
                    ivec3 logicalBrick;
                    if (powerOfTwoAddressing) {
                        worldBlock = metallumShiftRightV1(cell, subdivisionShift);
                        logicalBrick = metallumShiftRightV1(worldBlock, brickShift);
                    } else {
                        worldBlock = ivec3(
                                metallumFloorDivV1(cell.x, subdivisionInt),
                                metallumFloorDivV1(cell.y, subdivisionInt),
                                metallumFloorDivV1(cell.z, subdivisionInt));
                        logicalBrick = ivec3(
                                metallumFloorDivV1(worldBlock.x, brickBlockEdge),
                                metallumFloorDivV1(worldBlock.y, brickBlockEdge),
                                metallumFloorDivV1(worldBlock.z, brickBlockEdge));
                    }
                    if (!hasLastMetadataBrick
                            || any(notEqual(logicalBrick, lastMetadataBrick))) {
                        ivec3 physicalBrick = powerOfTwoAddressing
                                ? metallumPowerOfTwoModV1(
                                logicalBrick, brickDimension - 1)
                                : ivec3(
                                metallumPositiveModV1(logicalBrick.x, brickDimension),
                                metallumPositiveModV1(logicalBrick.y, brickDimension),
                                metallumPositiveModV1(logicalBrick.z, brickDimension));
                        uint metadataIndex = uint(physicalBrick.x
                                + brickDimension * (physicalBrick.y
                                + brickDimension * physicalBrick.z));
                        uvec4 metadata = metallumVoxelMetadataV1(
                                selectedLevel, metadataIndex);
                        if (metadata.w == 0u
                                || any(notEqual(ivec3(metadata.xyz), logicalBrick))) {
                            return 0.0;
                        }
                        lastMetadataBrick = logicalBrick;
                        hasLastMetadataBrick = true;
                    }

                    ivec3 physicalCell = powerOfTwoAddressing
                            ? metallumPowerOfTwoModV1(cell, logicalEdge - 1)
                            : ivec3(
                            metallumPositiveModV1(cell.x, logicalEdge),
                            metallumPositiveModV1(cell.y, logicalEdge),
                            metallumPositiveModV1(cell.z, logicalEdge));
                    uint occupancyIndex = uint((physicalCell.z * logicalEdge
                            + physicalCell.y) * (logicalEdge >> 5)
                            + (physicalCell.x >> 5));
                    uint occupancyWord = metallumVoxelOccupancyWordV1(
                            selectedLevel, occupancyIndex);
                    bool occupied = (occupancyWord
                            & (1u << uint(physicalCell.x & 31))) != 0u;
                    if (occupied && (!hasLastOpticalBlock
                            || any(notEqual(worldBlock, lastOpticalBlock)))) {
                        ivec3 physicalBlock = powerOfTwoAddressing
                                ? metallumPowerOfTwoModV1(worldBlock, spanBlocks - 1)
                                : ivec3(
                                metallumPositiveModV1(worldBlock.x, spanBlocks),
                                metallumPositiveModV1(worldBlock.y, spanBlocks),
                                metallumPositiveModV1(worldBlock.z, spanBlocks));
                        uint opticalByteIndex = uint(physicalBlock.x
                                + spanBlocks * (physicalBlock.y
                                + spanBlocks * physicalBlock.z));
                        uint packedWord = metallumVoxelOpticalWordV1(
                                selectedLevel, opticalByteIndex >> 2u);
                        uint packedOptical = (packedWord
                                >> ((opticalByteIndex & 3u) * 8u)) & 255u;
                        uint materialClass = packedOptical >> 5u;
                        uint quantizedTransmittance = packedOptical & 31u;
                        if (materialClass == 0u || materialClass > 7u) {
                            return 0.0;
                        }
                        if (materialClass == 1u || materialClass == 7u
                                || quantizedTransmittance == 0u) {
                            return 0.0;
                        }
                        visibility *= float(quantizedTransmittance) * (1.0 / 31.0);
                        if (isnan(visibility) || isinf(visibility)) {
                            return 0.0;
                        }
                        float minimumTransmittance =
                                metallumVoxelShadow.cameraFractionAndMinTrans.w;
                        if (visibility <= minimumTransmittance) {
                            return 0.0;
                        }
                        lastOpticalBlock = worldBlock;
                        hasLastOpticalBlock = true;
                    }

                    float nextBoundary = min(tMax.x, min(tMax.y, tMax.z));
                    if (nextBoundary > 1.0) {
                        return visibility;
                    }
                    float tieLimit = nextBoundary + 0.0000001;
                    if (tMax.x <= tieLimit) {
                        cell.x += stepDirection.x;
                        tMax.x += tDelta.x;
                    }
                    if (tMax.y <= tieLimit) {
                        cell.y += stepDirection.y;
                        tMax.y += tDelta.y;
                    }
                    if (tMax.z <= tieLimit) {
                        cell.z += stepDirection.z;
                        tMax.z += tDelta.z;
                    }
                    if (all(equal(cell, endCell))) {
                        return visibility;
                    }
                }
                return 0.0;
            }
            """);
    }
}
