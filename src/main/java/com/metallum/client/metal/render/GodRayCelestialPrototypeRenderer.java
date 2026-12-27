package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.lighting.SunShadowFrame;
import com.metallum.client.lighting.water.WaterCausticsPolicy;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLBlendFactor;
import com.metallum.client.metal.render.mtl.MTLBlendOperation;
import com.metallum.client.metal.render.mtl.MTLColorWriteMask;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLPrimitiveType;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.metal.render.mtl.MTLRenderPipelineDescriptor;
import com.metallum.client.renderer.temporal.FrameState;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.TextureTarget;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import net.minecraft.client.Minecraft;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Celestial scattering in air and water. It owns a low-resolution radiance target and
 * composites additively into the captured scene before HDR exposure/bloom and FI/Spatial consume it.
 */
final class GodRayCelestialPrototypeRenderer implements AutoCloseable {
    static final int UNIFORMS_BYTES = 256;

    private static final int INITIAL_MAX_TARGET_WIDTH = 480;
    private static final int INITIAL_MAX_TARGET_HEIGHT = 300;
    private static final int MAX_SOURCE_PER_TARGET_RATIO = 8;
    private static final int MAX_RAY_SAMPLES = 24;
    private static final float MAX_TRACE_DISTANCE = 32.0f;
    private static final double WORLD_PHASE_GRID_SPACING = MAX_TRACE_DISTANCE / MAX_RAY_SAMPLES;
    private static final float SCATTERING_COEFFICIENT = 0.02f;
    private static final float EXTINCTION_COEFFICIENT = 0.03f;
    private static final int WATER_SHAFT_MAP_SIZE = 640;
    private static final int WATER_SHAFT_GRID_SIZE = 76;
    private static final int ICE_MASK_BYTES = UnderwaterIceOcclusion.WORD_COUNT * Integer.BYTES;
    // Scene-linear artistic radiance scale for the ordinary path (not diagnostics).
    private static final float RADIANCE_SCALE = 0.75f;

    /** Keep the original look at the built-in 30% setting. */
    static float effectiveRadianceScale() {
        return RADIANCE_SCALE * (GodRayVisibilityDiagnostic.appliedIntensity()
                / GodRayVisibilityDiagnostic.DEFAULT_INTENSITY);
    }

    private final MetalDevice device;
    private final MetalGpuBuffer uniformsRing;
    private final UnderwaterIceOcclusion iceOcclusion = new UnderwaterIceOcclusion();
    private @Nullable MetalGpuBuffer iceMaskRing;
    private final float anisotropyG;
    private final boolean depth32FloatFilteringSupported;
    private final float[] projectionElements = new float[16];
    private final float[] depthProjectionElements = new float[16];
    private final float[] viewElements = new float[16];
    private final Matrix4f projectionScratch = new Matrix4f();
    private final Matrix4f depthProjectionScratch = new Matrix4f();
    private final Matrix4f inverseProjectionScratch = new Matrix4f();
    private final Matrix4f inversePostProjectionScratch = new Matrix4f();
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f viewToWorldScratch = new Matrix4f();
    private final Vector4f cameraOriginViewH = new Vector4f();
    private final Vector3f cameraOriginView = new Vector3f();
    private final Vector3f cameraOriginWorld = new Vector3f();
    private final Vector3f lightDirectionView = new Vector3f();

    private MemorySegment integratePipeline = MemorySegment.NULL;
    private MemorySegment compositePipeline = MemorySegment.NULL;
    private MemorySegment waterShaftPipeline = MemorySegment.NULL;
    private @Nullable TextureTarget radianceTarget;
    private @Nullable TextureTarget waterShaftTarget;
    private int radianceWidth;
    private int radianceHeight;
    private boolean disabledAfterFailure;
    private boolean failureLogged;
    private boolean closed;

    GodRayCelestialPrototypeRenderer(final MetalDevice device) {
        this.device = Objects.requireNonNull(device, "device");
        this.anisotropyG = GodRayCelestialPrototypeConfig.anisotropyG();
        this.depth32FloatFilteringSupported = MetalNativeBridge.MTLDevice_supports32BitFloatFiltering(
                device.metalDeviceHandle()
        );
        this.uniformsRing = new MetalGpuBuffer(
                device,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                (long) UNIFORMS_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
        );
    }

    boolean render(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture sceneDepth,
            final @Nullable SunShadowGpuResources sunShadowResources,
            final @Nullable FrameState frameState,
            final int inFlightSlot
    ) {
        if (this.closed || this.disabledAfterFailure
                || source.isClosed()
                || source.getFormat() != GpuFormat.RGBA16_FLOAT
                || sceneDepth == null || sceneDepth.isClosed()
                || sceneDepth.getWidth(0) != source.getWidth(0)
                || sceneDepth.getHeight(0) != source.getHeight(0)
                || sunShadowResources == null
                || frameState == null
                || inFlightSlot < 0
                || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) {
            return false;
        }

        float radianceScale = effectiveRadianceScale();
        if (radianceScale <= 0.0f) return false;
        SunShadowFrame shadowFrame = sunShadowResources.frameForSubmit(this.device.currentSubmitIndex());
        if (shadowFrame == null) {
            return false;
        }
        if (!shadowFrame.needsShadowPass()) {
            return false;
        }
        var environment = shadowFrame.environment();
        boolean underwater = environment.medium() == EnvironmentDescriptor.Medium.WATER;
        if (underwater && (VisualStyleRuntime.activeResolvedProfile().water().causticStrength() <= 0.0f
                || environment.waterSurfaceY() - frameState.currentCameraPosition().y() >= WaterCausticsPolicy.FOCUS_END_DEPTH
                || Math.max(environment.rain(), environment.thunder()) >= 0.98f)) {
            return false;
        }
        float csmMaxDistance = Math.min(
                sunShadowResources.budget().maximumDistance(),
                shadowFrame.cascadeSplit(shadowFrame.cascadeCount() - 1)
        );

        int sourceWidth = source.getWidth(0);
        int sourceHeight = source.getHeight(0);
        double scale = Math.min(
                0.5,
                Math.min(
                        (double) INITIAL_MAX_TARGET_WIDTH / sourceWidth,
                        (double) INITIAL_MAX_TARGET_HEIGHT / sourceHeight
                )
        );
        int targetWidth = Math.max(1, (int) Math.floor(sourceWidth * scale + 0.5));
        int targetHeight = Math.max(1, (int) Math.floor(sourceHeight * scale + 0.5));
        targetWidth = Math.max(targetWidth, minimumCoveredTargetDimension(sourceWidth));
        targetHeight = Math.max(targetHeight, minimumCoveredTargetDimension(sourceHeight));

        try {
            this.ensureRadianceTarget(targetWidth, targetHeight);
            this.writeUniforms(frameState, shadowFrame, sourceWidth, sourceHeight,
                    targetWidth, targetHeight, csmMaxDistance, radianceScale, inFlightSlot);
            MemorySegment integrate = this.ensureIntegratePipeline();
            MemorySegment composite = this.ensureCompositePipeline();
            MetalGpuTexture radiance = (MetalGpuTexture) Objects.requireNonNull(this.radianceTarget)
                    .getColorTexture();
            long uniformOffset = (long) inFlightSlot * UNIFORMS_BYTES;

            this.device.commandEncoder.prepareTextureForRead(sceneDepth);
            this.device.commandEncoder.endEncoder();
            MetalGpuTexture shafts = underwater
                    ? this.renderWaterShafts(sunShadowResources, inFlightSlot, uniformOffset)
                    : source;

            MTLRenderCommandEncoder integrateEncoder = this.device.commandEncoder.commandBuffer()
                    .makeRenderCommandEncoder(
                            radiance.nativeHandle(), null, null,
                            targetWidth, targetHeight,
                            2, 0.0f, 0.0f, 0.0f, 0.0f,
                            0, 0, 1.0,
                            MetalGpuTimingStage.NONE.nativeId()
                    );
            try {
                this.device.commandEncoder.waitForExternalRenderEncoder(integrateEncoder);
                integrateEncoder.setRenderPipelineState(integrate);
                integrateEncoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                integrateEncoder.setTexture(sceneDepth.nativeHandle(), 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                integrateEncoder.setTexture(shafts.nativeHandle(), 1,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                sunShadowResources.bindCelestialGodRayVisibility(
                        integrateEncoder, inFlightSlot, this.depth32FloatFilteringSupported
                );
                integrateEncoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
            } finally {
                this.device.commandEncoder.endExternalRenderEncoder(integrateEncoder);
            }

            MTLRenderCommandEncoder compositeEncoder = this.device.commandEncoder.commandBuffer()
                    .makeRenderCommandEncoder(
                            source.nativeHandle(), null, null,
                            sourceWidth, sourceHeight,
                            0, 0.0f, 0.0f, 0.0f, 0.0f,
                            0, 0, 1.0,
                            MetalGpuTimingStage.NONE.nativeId()
                    );
            try {
                this.device.commandEncoder.waitForExternalRenderEncoder(compositeEncoder);
                compositeEncoder.setRenderPipelineState(composite);
                compositeEncoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(radiance.nativeHandle(), 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(sceneDepth.nativeHandle(), 1,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
            } finally {
                this.device.commandEncoder.endExternalRenderEncoder(compositeEncoder);
            }
            return true;
        } catch (RuntimeException exception) {
            this.disabledAfterFailure = true;
            if (!this.failureLogged) {
                this.failureLogged = true;
                Metallum.LOGGER.warn(
                        "Celestial God-Rays prototype failed open and was disabled for this renderer instance",
                        exception
                );
            }
            this.device.commandEncoder.endEncoder();
            return false;
        }
    }

    private void ensureRadianceTarget(final int width, final int height) {
        if (this.radianceTarget != null
                && this.radianceWidth == width
                && this.radianceHeight == height) {
            return;
        }
        if (this.radianceTarget != null) {
            this.radianceTarget.destroyBuffers();
            this.radianceTarget = null;
        }
        this.radianceTarget = this.device.createTrackedTextureTarget(
                "Metallum celestial God-Rays radiance prototype",
                width,
                height,
                false,
                GpuFormat.RGBA16_FLOAT
        );
        this.radianceWidth = width;
        this.radianceHeight = height;
    }

    // Borrowed only during the same submit as a successful pre-glass composite.
    @Nullable MetalGpuTexture integratedRadiance() {
        return radianceTarget == null ? null : (MetalGpuTexture) radianceTarget.getColorTexture();
    }

    private MetalGpuTexture renderWaterShafts(
            final SunShadowGpuResources sunShadowResources,
            final int inFlightSlot,
            final long uniformOffset
    ) {
        if (this.waterShaftTarget == null) {
            this.waterShaftTarget = this.device.createTrackedTextureTarget(
                    "Metallum underwater shafts",
                    WATER_SHAFT_MAP_SIZE, WATER_SHAFT_MAP_SIZE, false, GpuFormat.R16_FLOAT
            );
        }
        if (MetalNativeBridge.isNullHandle(this.waterShaftPipeline)) {
            this.waterShaftPipeline = this.createPipeline(
                    "metallum_god_ray_water_shaft_vs", "metallum_god_ray_water_shaft_fs",
                    MTLPixelFormat.R16Float, true
            );
        }
        if (this.iceMaskRing == null) {
            this.iceMaskRing = new MetalGpuBuffer(this.device, GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                    (long) ICE_MASK_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT);
        }
        int iceMaskOffset = inFlightSlot * ICE_MASK_BYTES;
        this.iceOcclusion.writeColumns(this.iceMaskRing.currentStorage(), iceMaskOffset);
        MetalGpuTexture target = (MetalGpuTexture) this.waterShaftTarget.getColorTexture();
        MTLRenderCommandEncoder encoder = this.device.commandEncoder.commandBuffer().makeRenderCommandEncoder(
                target.nativeHandle(), null, null,
                WATER_SHAFT_MAP_SIZE, WATER_SHAFT_MAP_SIZE,
                1, 0.0f, 0.0f, 0.0f, 0.0f,
                0, 0, 1.0, MetalGpuTimingStage.NONE.nativeId()
        );
        try {
            this.device.commandEncoder.waitForExternalRenderEncoder(encoder);
            encoder.setRenderPipelineState(this.waterShaftPipeline);
            encoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                    MetalCompiledRenderPipeline.STAGE_VERTEX);
            sunShadowResources.bindGodRayEnvironment(encoder, inFlightSlot, MetalCompiledRenderPipeline.STAGE_VERTEX);
            encoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.setBuffer(this.iceMaskRing.nativeHandle(), iceMaskOffset, 1,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 6,
                    WATER_SHAFT_GRID_SIZE * WATER_SHAFT_GRID_SIZE, 0);
        } finally {
            this.device.commandEncoder.endExternalRenderEncoder(encoder);
        }
        return target;
    }

    private MemorySegment ensureIntegratePipeline() {
        if (MetalNativeBridge.isNullHandle(this.integratePipeline)) {
            this.integratePipeline = this.createPipeline(
                    "metallum_hdr_vs", "metallum_god_ray_celestial_integrate_fs",
                    MTLPixelFormat.RGBA16Float, false
            );
        }
        return this.integratePipeline;
    }

    private MemorySegment ensureCompositePipeline() {
        if (MetalNativeBridge.isNullHandle(this.compositePipeline)) {
            this.compositePipeline = this.createPipeline(
                    "metallum_hdr_vs", "metallum_god_ray_celestial_composite_fs",
                    MTLPixelFormat.RGBA16Float, true
            );
        }
        return this.compositePipeline;
    }

    private MemorySegment createPipeline(
            final String vertexEntry, final String fragmentEntry,
            final MTLPixelFormat format, final boolean additive
    ) {
        MemorySegment vertex = this.device.getOrCompileFunction("", vertexEntry);
        MemorySegment fragment = this.device.getOrCompileFunction("", fragmentEntry);
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Celestial God-Rays shader is unavailable: " + fragmentEntry);
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    format, MTLPixelFormat.Invalid, MTLPixelFormat.Invalid, MTLPixelFormat.Invalid
            );
            if (additive) {
                descriptor.setBlendState(
                        0,
                        MTLBlendFactor.One, MTLBlendFactor.One, MTLBlendOperation.Add,
                        MTLBlendFactor.One, MTLBlendFactor.One, MTLBlendOperation.Add,
                        MTLColorWriteMask.All.value
                );
            } else {
                descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            }
            MemorySegment pipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(pipeline)) {
                throw new IllegalStateException("Failed to create celestial God-Rays pipeline: " + fragmentEntry);
            }
            return pipeline;
        }
    }

    private void writeUniforms(
            final FrameState frameState,
            final SunShadowFrame shadowFrame,
            final int sourceWidth,
            final int sourceHeight,
            final int targetWidth,
            final int targetHeight,
            final float csmMaxDistance,
            final float radianceScale,
            final int inFlightSlot
    ) {
        // Scene depth was rasterized with projection(), which includes vanilla's post-projection
        // camera transform (view bob/portal) and any active raster jitter. The base unjittered
        // projection is retained separately so we can recover the transformed camera origin.
        copyElements(frameState.currentTransforms().unjitteredProjection(), this.projectionElements);
        copyElements(frameState.currentTransforms().projection(), this.depthProjectionElements);
        copyElements(frameState.currentTransforms().view(), this.viewElements);
        this.projectionScratch.set(this.projectionElements);
        this.depthProjectionScratch.set(this.depthProjectionElements);
        this.inverseProjectionScratch.set(this.depthProjectionScratch).invert();
        this.inversePostProjectionScratch.set(this.projectionScratch).invert()
                .mul(this.depthProjectionScratch).invert();
        this.viewToWorldScratch.set(this.viewElements).invert();
        if (!this.inverseProjectionScratch.isFinite()
                || !this.inversePostProjectionScratch.isFinite()
                || !this.viewToWorldScratch.isFinite()) {
            throw new IllegalStateException("Celestial God-Rays frame matrices are not finite");
        }
        this.inversePostProjectionScratch.transform(
                this.cameraOriginViewH.set(0.0f, 0.0f, 0.0f, 1.0f)
        );
        if (!Float.isFinite(this.cameraOriginViewH.x)
                || !Float.isFinite(this.cameraOriginViewH.y)
                || !Float.isFinite(this.cameraOriginViewH.z)
                || !Float.isFinite(this.cameraOriginViewH.w)
                || Math.abs(this.cameraOriginViewH.w) < 1.0e-7f) {
            throw new IllegalStateException("Celestial God-Rays camera origin is not finite");
        }
        this.cameraOriginView.set(
                this.cameraOriginViewH.x / this.cameraOriginViewH.w,
                this.cameraOriginViewH.y / this.cameraOriginViewH.w,
                this.cameraOriginViewH.z / this.cameraOriginViewH.w
        );
        if (!Float.isFinite(this.cameraOriginView.x)
                || !Float.isFinite(this.cameraOriginView.y)
                || !Float.isFinite(this.cameraOriginView.z)) {
            throw new IllegalStateException("Celestial God-Rays camera origin is not finite");
        }
        this.viewToWorldScratch.transformDirection(this.cameraOriginWorld.set(this.cameraOriginView));
        if (!Float.isFinite(this.cameraOriginWorld.x)
                || !Float.isFinite(this.cameraOriginWorld.y)
                || !Float.isFinite(this.cameraOriginWorld.z)) {
            throw new IllegalStateException("Celestial God-Rays world camera origin is not finite");
        }

        // The scattering phase compares vectors in a common frame. EnvironmentDescriptor stores
        // the direction from a surface toward the celestial source in world space; the view ray
        // below is in camera space, so transform the source direction before packing it.
        var environment = shadowFrame.environment();
        this.viewScratch.set(this.viewElements).transformDirection(this.lightDirectionView.set(
                environment.toLightX(), environment.toLightY(), environment.toLightZ()
        ));
        float lightDirectionLengthSquared = this.lightDirectionView.lengthSquared();
        if (!Float.isFinite(this.lightDirectionView.x)
                || !Float.isFinite(this.lightDirectionView.y)
                || !Float.isFinite(this.lightDirectionView.z)
                || !Float.isFinite(lightDirectionLengthSquared)
                || lightDirectionLengthSquared <= 1.0e-12f) {
            throw new IllegalStateException("Celestial God-Rays view-space light direction is not finite");
        }
        this.lightDirectionView.mul((float) (1.0 / Math.sqrt(lightDirectionLengthSquared)));

        double originWorldX = frameState.currentCameraPosition().x() + this.cameraOriginWorld.x;
        double originWorldY = frameState.currentCameraPosition().y() + this.cameraOriginWorld.y;
        double originWorldZ = frameState.currentCameraPosition().z() + this.cameraOriginWorld.z;
        boolean underwater = environment.medium() == EnvironmentDescriptor.Medium.WATER;
        float waterDepth = underwater ? (float) (environment.waterSurfaceY() - originWorldY) : 0.0f;
        float nearPlane = (float) frameState.nearPlane();
        float farPlane = (float) frameState.farPlane();
        float safeCsmDistance = Float.isFinite(csmMaxDistance) && csmMaxDistance > 0.0f
                ? csmMaxDistance : MAX_TRACE_DISTANCE;

        long uniformOffset = (long) inFlightSlot * UNIFORMS_BYTES;
        ByteBuffer packet = this.uniformsRing.sliceStorage(uniformOffset, UNIFORMS_BYTES);
        packet.clear();
        putMatrix(packet, this.inverseProjectionScratch);
        putMatrix(packet, this.viewToWorldScratch);
        packet.putFloat(this.cameraOriginView.x).putFloat(this.cameraOriginView.y)
                .putFloat(this.cameraOriginView.z).putFloat(0.0f);
        packet.putFloat(this.lightDirectionView.x).putFloat(this.lightDirectionView.y)
                .putFloat(this.lightDirectionView.z).putFloat(0.0f);
        packet.putFloat(cameraPhaseModulo(originWorldX)).putFloat(cameraPhaseModulo(originWorldY))
                .putFloat(cameraPhaseModulo(originWorldZ))
                .putFloat((float) WORLD_PHASE_GRID_SPACING);
        packet.putInt(sourceWidth).putInt(sourceHeight).putInt(targetWidth).putInt(targetHeight);
        packet.putFloat(nearPlane).putFloat(farPlane).putFloat(safeCsmDistance).putFloat(MAX_TRACE_DISTANCE);
        packet.putFloat(SCATTERING_COEFFICIENT).putFloat(EXTINCTION_COEFFICIENT)
                .putFloat(this.anisotropyG)
                .putFloat(radianceScale * this.device.cloudSolarTransmission(frameState.currentCameraPosition()));
        // The field and terrain caustics share absolute world XZ. Keep depth relative
        // to the reconstructed camera origin for the ray clipping and projection.
        packet.putFloat(underwater ? (float) originWorldX : 0.0f)
                .putFloat(underwater ? (float) originWorldZ : 0.0f)
                .putFloat(waterDepth).putFloat(WATER_SHAFT_MAP_SIZE);
        packet.putFloat(WATER_SHAFT_GRID_SIZE);
        var level = Minecraft.getInstance().level;
        if (underwater && level != null) {
            this.iceOcclusion.refresh(level, originWorldX, originWorldZ, environment.waterSurfaceY());
            this.iceOcclusion.writeUniforms(packet);
        } else {
            packet.putFloat(0.0f).putLong(0L);
        }
        if (packet.position() != UNIFORMS_BYTES) {
            throw new IllegalStateException("Celestial God-Rays uniform packet size mismatch");
        }
    }

    private static void copyElements(
            final com.metallum.client.renderer.temporal.Matrix4 matrix,
            final float[] destination
    ) {
        for (int index = 0; index < 16; index++) {
            destination[index] = (float) matrix.element(index);
        }
    }

    private static int minimumCoveredTargetDimension(final int sourceDimension) {
        return Math.toIntExact(((long) sourceDimension + MAX_SOURCE_PER_TARGET_RATIO - 1L)
                / MAX_SOURCE_PER_TARGET_RATIO);
    }

    private static float cameraPhaseModulo(final double value) {
        double modulus = WORLD_PHASE_GRID_SPACING;
        double remainder = value % modulus;
        if (remainder < 0.0) {
            remainder += modulus;
        }
        float packed = (float) remainder;
        float packedModulus = (float) modulus;
        // Keep a value just below the grid plane below the modulus after float packing.
        return packed >= packedModulus ? Math.nextDown(packedModulus) : packed;
    }

    private static void putMatrix(final ByteBuffer packet, final Matrix4f matrix) {
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                packet.putFloat(matrix.get(column, row));
            }
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.uniformsRing.close();
        if (this.iceMaskRing != null) this.iceMaskRing.close();
        if (this.radianceTarget != null) {
            this.radianceTarget.destroyBuffers();
            this.radianceTarget = null;
        }
        if (this.waterShaftTarget != null) {
            this.waterShaftTarget.destroyBuffers();
            this.waterShaftTarget = null;
        }
        if (!MetalNativeBridge.isNullHandle(this.waterShaftPipeline)) {
            MetalNativeBridge.metallum_release_object(this.waterShaftPipeline);
            this.waterShaftPipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.integratePipeline)) {
            MetalNativeBridge.metallum_release_object(this.integratePipeline);
            this.integratePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.compositePipeline)) {
            MetalNativeBridge.metallum_release_object(this.compositePipeline);
            this.compositePipeline = MemorySegment.NULL;
        }
    }
}
