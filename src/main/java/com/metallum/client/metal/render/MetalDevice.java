package com.metallum.client.metal.render;

import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import com.metallum.client.renderer.terrain.TerrainPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.metallum.Metallum;
import com.metallum.client.display.NativeFullscreen;
import com.metallum.client.display.NativeFullscreenStartup;
import com.metallum.client.benchmark.L6DynamicShadowBenchmarkTelemetry;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.receiver.CompactPositionCarrierSafety;
import com.metallum.client.gi.receiver.GiReceiverCompatibility;
import com.metallum.client.gi.receiver.GiReceiverGpuResources;
import com.metallum.client.gi.receiver.GiReceiverLayout;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.gi.live.GiLiveCoordinator;
import com.metallum.client.gi.live.GiLiveGpuResources;
import com.metallum.client.gi.live.GiLiveLayout;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.source.GiDirectDirtyQueue;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.gi.source.GiDirectSourceGpuResources;
import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiDirectSourceRuntime;
import com.metallum.client.gi.source.GiDynamicSourceSnapshot;
import com.metallum.client.gi.transport.GiTransportCoordinator;
import com.metallum.client.gi.transport.GiTransportGpuResources;
import com.metallum.client.gi.transport.GiTransportRuntime;
import com.metallum.client.hdr.EdrCapabilities;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrOutputMode;
import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.HdrSemanticState;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.HdrSourceEncoding;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.hdr.SceneLinearPreflightGate;
import com.metallum.client.lighting.cloud.CloudAppearanceShader;
import com.metallum.client.lighting.cloud.CloudShadowFrameState;
import com.metallum.client.lighting.water.WaterStarReflection;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.LutRegistry;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.renderer.temporal.EntityTransformTracker;
import com.metallum.client.renderer.temporal.EntityVelocityDrawRecorder;
import com.metallum.client.renderer.temporal.EntityVelocityPacketRing;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.DirectLightFrustum;
import com.metallum.client.lighting.EntityShadowProxyRegistry;
import com.metallum.client.lighting.EntityShadowProxySnapshot;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.lighting.DenseStaticShadowGroups;
import com.metallum.client.lighting.LightFrameSnapshot;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.lighting.reflection.FrozenReflectionFieldController;
import com.metallum.client.lighting.reflection.RealWorldReflectionField;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.GlassOpticsShader;
import com.metallum.client.lighting.shader.ReflectionSourceSpecialization;
import com.metallum.client.lighting.shader.L6TemporalShadowExperiment;
import com.metallum.client.lighting.shader.AdvancedLightingBindingAbi;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.framegraph.NativeHdrFrameGraph;
import com.metallum.client.metal.render.framegraph.GiDirectSourceFrameGraph;
import com.metallum.client.metal.render.framegraph.GiTransportFrameGraph;
import com.metallum.client.metal.render.framegraph.TemporalDiagnosticFrameGraph;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxSpatialScaling;
import com.metallum.client.metalfx.MetalFxTemporalScaling;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metalfx.TemporalScalingMode;
import com.metallum.client.metal.render.mtl.MTLCommandQueue;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.MetalCapabilities;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.renderer.DisplayOutputMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.LocalVoxelShadowLayout;
import com.metallum.client.renderer.MetalExecutorKind;
import com.metallum.client.renderer.RenderContractMode;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.RendererFeatureMask;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.RendererGenerationConfig;
import com.metallum.client.renderer.RendererGenerationManifest;
import com.metallum.client.renderer.RendererGenerationPlanner;
import com.metallum.client.renderer.SunShadowLayout;
import com.metallum.client.renderer.temporal.FrameContract;
import com.metallum.client.renderer.temporal.FrameCapture;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.FrameStatePacketRing;
import com.metallum.client.renderer.temporal.FrameStateTracker;
import com.metallum.client.renderer.interpolation.FrameInterpolationCompatibilityProfile;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialSourceRatePolicy;
import com.metallum.client.renderer.interpolation.FrameInterpolationPolicy;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import com.metallum.client.renderer.interpolation.FrameInterpolationRecovery;
import com.metallum.client.renderer.interpolation.FrameInterpolationWarmupWatchdog;
import com.metallum.client.renderer.interpolation.FrameRateProfileSmokeStimulus;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import com.metallum.client.renderer.temporal.TemporalDiagnostics;
import com.metallum.client.radiance.RadianceGpuResources;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.metallum.client.voxel.VoxelClipmapController;
import com.metallum.client.voxel.VoxelClipmapLayout;
import com.metallum.client.voxel.VoxelClipmapSnapshot;
import com.metallum.client.voxel.VoxelPreviewMirror;
import com.metallum.client.voxel.VoxelPreviewMode;
import com.metallum.client.voxel.VoxelPreviewSettings;
import com.metallum.client.voxel.VoxelUploadBatch;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.GpuDebugOptions;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.*;
import com.mojang.blaze3d.textures.*;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import net.fabricmc.loader.api.FabricLoader;
import org.joml.Vector4f;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Environment(EnvType.CLIENT)
public final class MetalDevice implements GpuDeviceBackend {
    /**
     * DRS normally oscillates between one or two neighbouring input extents.
     * Keeping that small set resident avoids allocating the Temporal motion /
     * reactive ring on the render thread at every resolution transition.
     */
    private static final int TEMPORAL_DIAGNOSTIC_CACHE_CAPACITY = 2;
    private static final long GI_G4_ACCOUNTED_BYTES = 22_917_480L;
    private static final long GI_TOTAL_BUDGET_BYTES = 25_165_824L;
    private static final FrameInterpolationCompatibilityProfile.Decision SPATIAL_FI_COMPATIBILITY_BYPASS =
            new FrameInterpolationCompatibilityProfile.Decision(
                    false,
                    FrameInterpolationCompatibilityProfile.Reason.USER_DISABLED
            );

    private record RendererGenerationKey(
            int renderWidth,
            int renderHeight,
            int displayWidth,
            int displayHeight,
            int framebufferWidth,
            int framebufferHeight,
            DisplayOutputMode outputMode,
            boolean spatialActive,
            boolean temporalActive,
            boolean dynamicTemporal,
            boolean frameInterpolationActive,
            long materialCoverageEpoch,
            long advancedAdmissionEpoch
    ) {
    }

    private static GodRayWorldDepthSlot[] createGodRayWorldDepthSlots() {
        GodRayWorldDepthSlot[] slots = new GodRayWorldDepthSlot[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
        for (int index = 0; index < slots.length; index++) {
            slots[index] = new GodRayWorldDepthSlot();
        }
        return slots;
    }

    enum HdrSceneColorState {
        NONE,
        PENDING_REDIRECT,
        SNAPSHOT,
        DIRECT_SAFE
    }

    record SemanticAttachment(MemorySegment texture, boolean clear) {
    }

    record SodiumLightSidecarBindings(
            MetalGpuBuffer dummyData,
            MetalGpuBuffer control
    ) {
        void close() {
            this.control.close();
            this.dummyData.close();
        }
    }

    record HdrSceneInputs(
            MemorySegment scene,
            MemorySegment depth,
            MemorySegment semantic,
            MemorySegment ui,
            boolean spatialHdrPrecomposed
    ) {
        private static final HdrSceneInputs NONE = new HdrSceneInputs(
                MemorySegment.NULL,
                MemorySegment.NULL,
                MemorySegment.NULL,
                MemorySegment.NULL,
                false
        );
    }

    private record RendererAdmissionLogState(
            Set<RendererGenerationConfig.RejectionReason> rejectionReasons,
            RenderContractMode renderContractMode,
            LightingModel lightingModel,
            DisplayOutputMode outputMode,
            boolean spatialActive,
            boolean temporalActive,
            boolean frameInterpolationActive
    ) {
        RendererAdmissionLogState {
            rejectionReasons = Set.copyOf(rejectionReasons);
        }
    }

    private record TemporalDiagnosticResourceKey(int width, int height, boolean needsReactiveMask) {
    }

    private final DenseStaticShadowGroups denseStaticLights =
            new DenseStaticShadowGroups(AdvancedLightRegistry.MAX_FRAME_LIGHTS);

    private static final Pattern BLOCK_COMMENTS = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern LINE_COMMENTS = Pattern.compile("(?m)//[^\\n]*");
    static final long VOXEL_DEBUG_CHECKSUM_CADENCE_FRAMES = 120L;
    private static volatile MetalDevice INSTANCE;
    private final MemorySegment metalDeviceHandle;
    private final MemorySegment metalLayer;
    private final MemorySegment cocoaView;
    private final MemorySegment edrMonitor;
    private volatile HdrConfig hdrConfig;
    private volatile ColorGradingProfile previewColorGrading;
    @Nullable private ColorGradingProfile syncedColorGrading;
    private long syncedLutCacheKey = Long.MIN_VALUE;
    private final GpuDebugOptions debugOptions;
    private final MetalCapabilities rendererCapabilities;
    private final RendererConfig rendererConfig;
    private final SunShadowLayout.Budget terrainSunShadowBudget;
    private final RenderContractMode requestedRenderContract;
    private final boolean spatialScalingSupported;
    private final boolean temporalScalingSupported;
    private boolean temporalScalingActive;
    private final boolean temporalDiagnosticsConfigured;
    private boolean temporalDiagnosticsActive;
    final MetalCommandEncoder commandEncoder;
    @Nullable private SignedMetalLabGenerationOwner signedMetalLabGenerationOwner;
    private final SignedMetalLabGameProbe signedMetalLabGameProbe = new SignedMetalLabGameProbe(this);
    private boolean signedMetalLabPrimaryAllocationSubmission;

    /** Read-only: the current unsubmitted command buffer already captured this generation. */
    public boolean hasOpenCommandBufferForResizeBoundary() {
        return this.commandEncoder.hasOpenCommandBufferForResizeBoundary();
    }

    public FrameState.@Nullable Extent admittedOutputExtent() {
        return this.activeDisplayExtent;
    }

    public boolean matchesAdmittedRenderExtent(final int width, final int height) {
        FrameState.Extent extent = this.activeRenderExtent;
        return extent != null && extent.width() == width && extent.height() == height;
    }

    /** Suppress one frame whose extracted extent has no admitted target. */
    public void invalidateFrameForResizeBoundary() {
        this.commandEncoder.invalidateFrameForResizeBoundary();
    }
    private int trackedTextureAllocationDepth;
    private final DeviceInfo deviceInfo;
    public final MTLCommandQueue commandQueue;
    private final Map<RenderPipeline, MetalCompiledRenderPipeline> compiledPipelines = new IdentityHashMap<>();
    private final Map<ShaderCompilationKey, IntermediaryShaderModule> shaderCache = new HashMap<>();
    private final Map<IntermediaryShaderModule, SignedMetalLabWriterKind> signedMetalLabModuleKinds = new java.util.IdentityHashMap<>();
    private final Map<MslFunctionKey, MemorySegment> functionCache = new HashMap<>();
    private ReflectionSourceSpecialization.@Nullable Owners terrainReflectionOwners;
    private long terrainReflectionCheckedSubmit = Long.MIN_VALUE;
    private boolean terrainAuthoredLabPbr = true;
    private boolean terrainThinSss;
    private Map<RenderPipeline, MetalCompiledRenderPipeline> inactiveTerrain = new IdentityHashMap<>();
    @Nullable
    private GeometryReflectionGpuResources geometryReflectionResources;
    private RadianceGpuResources frozenReflectionResources;
    private long frozenReflectionFieldGeneration = Long.MIN_VALUE;
    @Nullable
    private RadianceGpuResources pendingFrozenReflectionResources;
    private long pendingFrozenReflectionFieldGeneration = Long.MIN_VALUE;
    @Nullable
    private SodiumLightSidecarBindings sodiumLightSidecarBindings;
    private final ShaderSource defaultShaderSource;
    @Nullable
    private MetalGpuTexture hdrSceneSnapshot;
    @Nullable
    private MetalGpuTexture hdrSceneDepthSnapshot;
    @Nullable
    private MetalGpuTexture hdrDirectSceneSource;
    private HdrSceneColorState hdrSceneColorState = HdrSceneColorState.NONE;
    private boolean hdrDirectSceneRequiresSpatialScaling;
    @Nullable
    private MetalGpuTexture hdrSemanticMask;
    private MemorySegment hdrSceneColorHandle = MemorySegment.NULL;
    private MemorySegment hdrSceneDepthHandle = MemorySegment.NULL;
    private int hdrSceneWidth;
    private int hdrSceneHeight;
    private boolean hdrSemanticSceneAvailable;
    private long hdrSemanticMaskClearedSubmitIndex = Long.MIN_VALUE;
    private long hdrSemanticMaskTouchedSubmitIndex = Long.MIN_VALUE;
    private boolean hdrEnhancedActive;
    private HdrOutputMode hdrOutputMode = HdrOutputMode.SDR;
    private float hdrCurrentHeadroom = 1.0f;
    private boolean hdrEnhancementUnavailable;
    private boolean hdrEnhancementActivationLogged;
    private boolean hdrSceneAvailable;
    private boolean hdrWorldSceneAvailable;
    private long hdrSceneSubmitIndex = Long.MIN_VALUE;
    private MemorySegment hdrUiHandle = MemorySegment.NULL;
    private long hdrUiSubmitIndex = Long.MIN_VALUE;
    private boolean hdrUiSuppressSceneEnhancement;
    private final GodRayVisibilityRenderer godRayVisibilityRenderer;
    private final HeatHazeRenderer heatHaze = new HeatHazeRenderer();
    private @Nullable GodRayCelestialPrototypeRenderer godRayCelestialPrototypeRenderer;
    private long glassRaySubmit = Long.MIN_VALUE;
    private @Nullable GodRayLocalPrototypeRenderer godRayLocalPrototypeRenderer;
    private GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame godRayLocalSourceFrame;
    private GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame godRayLocalSourceBatch;
    private @Nullable VoxelOccupancyGpuResources godRayLocalVoxelResources;
    private @Nullable VoxelClipmapSnapshot godRayLocalVoxelSnapshot;
    private final GodRayWorldDepthSlot[] godRayWorldDepthSlots = createGodRayWorldDepthSlots();
    @Nullable
    private TextureTarget godRayVisibilityTarget;
    private boolean materialWorldPassActive;
    private boolean spatialSceneAvailable;
    private long spatialSceneSubmitIndex = Long.MIN_VALUE;
    private long spatialHdrPrecomposedSubmitIndex = Long.MIN_VALUE;
    private boolean spatialHdrPrecomposeLogged;
    private boolean nativeHdrPrecomposeLogged;
    private boolean spatialPerceptualDirectLogged;
    @Nullable
    private RendererGenerationKey publishedRendererGeneration;
    private boolean frameInterpolationLayerModeChanged;
    private LocalVoxelShadowGpuResources.PreparedFrame l6PreparedForPendingSource;
    private SourcePresentationDisposition sourcePresentationDisposition =
            SourcePresentationDisposition.NOT_ATTEMPTED;
    private FrameInterpolationCommitBoundary.Status sourceInterpolationPreparationStatus =
            FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED;
    private long rendererGenerationId;
    private long renderContractGenerationId;
    private long lightingGenerationId;
    private long outputGenerationId;
    @Nullable
    private RendererAdmissionLogState loggedRendererAdmission;
    private boolean frameInterpolationAdmissionLogged;
    private volatile FrameInterpolationCompatibilityProfile.Decision
            frameInterpolationCompatibilityDecision;
    private final FrameInterpolationRecovery frameInterpolationRecovery = new FrameInterpolationRecovery();
    private volatile boolean frameInterpolationRuntimeQuarantined;
    private boolean frameInterpolationOnGlassActive;
    private FrameInterpolationRuntimeStatus.Reason frameInterpolationQuarantineReason =
            FrameInterpolationRuntimeStatus.Reason.NATIVE_STATUS_INVALID;
    private long frameInterpolationSessionId;
    private long frameInterpolationPresentedGeneratedCount;
    private final FrameInterpolationWarmupWatchdog frameInterpolationWarmupWatchdog =
            new FrameInterpolationWarmupWatchdog();
    @Nullable
    private NativeFrameInterpolationCoordinator frameInterpolationCoordinator;
    private MetalGpuTexture firstPersonDepth;
    private MetalGpuTexture alternateFirstPersonDepthSnapshot;
    private MetalGpuTexture firstPersonDepthSnapshot;
    private long firstPersonDepthSubmit = Long.MIN_VALUE;
    private final FrameStatePacketRing frameStatePackets = new FrameStatePacketRing();
    private final EntityVelocityPacketRing entityVelocityPackets = TemporalDiagnostics.trackEntityMotion()
            ? new EntityVelocityPacketRing() : null;
    private final FrameStateTracker frameStateTracker = new FrameStateTracker();
    private final EntityTransformTracker entityTransformTracker = new EntityTransformTracker();
    @Nullable
    private RendererGenerationConfig activeRendererGeneration;
    private FrameState.ResourceBytes activeRendererResourceBytes = FrameState.ResourceBytes.NONE;
    private FrameState.@Nullable Extent activeRenderExtent;
    private FrameState.@Nullable Extent activeDisplayExtent;
    @Nullable
    private TemporalDiagnosticResources temporalDiagnosticResources;
    private long l8ReactiveMaskClearedSubmitIndex = Long.MIN_VALUE;
    private long l8ReactiveMaskTouchedSubmitIndex = Long.MIN_VALUE;
    private long temporalInputsEncodedSubmitIndex = Long.MIN_VALUE;
    private long temporalInputsEncodedFrameId = Long.MIN_VALUE;
    /** Access-ordered so eviction releases the least-recently-used inactive extent. */
    private final LinkedHashMap<TemporalDiagnosticResourceKey, TemporalDiagnosticResources>
            temporalDiagnosticResourceCache = new LinkedHashMap<>(
                    TEMPORAL_DIAGNOSTIC_CACHE_CAPACITY,
                    0.75f,
                    true
            );
    private boolean temporalDiagnosticFailureLogged;
    @Nullable
    private AdvancedLightingGpuResources advancedLightingResources;
    @Nullable
    private L6TemporalHistoryResources l6TemporalHistoryResources;
    private long l6TemporalHistoryClearedSubmitIndex = Long.MIN_VALUE;
    @Nullable
    private SunShadowGpuResources sunShadowResources;
    @Nullable
    private CloudShadowGpuResources cloudShadowResources;
    @Nullable
    private PlantWind plantWind;
    private CloudAppearanceGpuResources cloudAppearanceResources;
    @Nullable
    private WaterStarGpuResources waterStarResources;
    private com.metallum.client.lighting.cloud.CloudShadowSource cloudShadowSource =
            com.metallum.client.lighting.cloud.CloudShadowSource.empty();
    @Nullable
    private VoxelOccupancyGpuResources voxelOccupancyResources;
    @Nullable
    private LocalVoxelShadowGpuResources localVoxelShadowResources;
    @Nullable
    private GiDirectSourceCoordinator giDirectSourceCoordinator;
    private boolean giDirectSourceFailureLogged;
    private long giDirectSourceDebugLogNanos;
    private long giDirectSourceRestartLogNanos;
    private long giDirectSourceRestartCount;
    @Nullable
    private GiTransportCoordinator giTransportCoordinator;
    private boolean giTransportFailureLogged;
    private boolean giTransportDisabled;
    private boolean giTransportAdmissionLogged;
    @Nullable
    private GiReceiverGpuResources giReceiverResources;
    @Nullable
    private GiLiveCoordinator giLiveCoordinator;
    private final long giLiveDeviceGeneration;
    private boolean giLiveFailureLogged;
    private boolean giLiveFrameCompatible;
    private final boolean giUsesVanillaVertexMetadata;
    private boolean giReceiverAdmissionLogged;
    private long lastVanillaGiSubmit = Long.MIN_VALUE;
    private long giReceiverBindingProofSubmitIndex = Long.MIN_VALUE;
    private long giReceiverBindingProofEncoderAddress;
    private int giReceiverBindingProofStatus = GiReceiverLayout.STATUS_INVALID;
    private boolean giReceiverBindingProofCarrierSafe;
    private boolean advancedLightingFrameReady;
    private long advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
    private boolean advancedLightingTransientFallbackLogged;
    private boolean sunShadowFailureLogged;
    private boolean voxelTransientBusyLogged;
    private long observedVoxelNativeRejections;
    private boolean voxelFailureLogged;
    private long voxelRetrySuppressedRendererGeneration = Long.MIN_VALUE;
    private long voxelRetrySuppressedLightingGeneration = Long.MIN_VALUE;
    private long lastVoxelDebugChecksumSubmitIndex = Long.MIN_VALUE;
    private boolean voxelDebugChecksumRuntimeDisabled;
    private boolean voxelDebugChecksumFailureLogged;
    private EnvironmentDescriptor lodEnvironment = EnvironmentDescriptor.NONE;
    private CloudShadowFrameState lodSky = CloudShadowFrameState.DISABLED;
    private boolean reportedLodLighting;
    private DistantHorizonsResources lodResources;
    private @Nullable MetalGpuTexture inactiveColorSample;
    private final DistantFogFrame distantFog = new DistantFogFrame();
    private volatile EnvironmentDescriptor.Profile activeEnvironmentProfile =
            EnvironmentDescriptor.Profile.CELESTIAL;
    private NativeFullscreen nativeFullscreen;

    /** Owns the raw handles until both the backend and game frontend are constructed. */
    static final class Startup implements AutoCloseable {
        final MemorySegment device = MetalNativeBridge.metallum_create_system_default_device();
        MemorySegment layer = MemorySegment.NULL;
        MemorySegment attachedView = MemorySegment.NULL;
        private MetalDevice pending;
        private boolean committed;

        void commit() {
            INSTANCE = java.util.Objects.requireNonNull(pending);
            committed = true;
        }

        @Override
        public void close() {
            if (committed) return;
            try {
                if (pending != null) pending.releaseFailedStartup();
            } finally {
                if (!MetalNativeBridge.isNullHandle(attachedView)) {
                    MetalNativeBridge.metallum_NSView_clearLayer(attachedView);
                }
                if (!MetalNativeBridge.isNullHandle(layer)) MetalNativeBridge.metallum_release_object(layer);
                if (!MetalNativeBridge.isNullHandle(device)) {
                    MetalNativeBridge.metallum_release_device_caches(device);
                    MetalNativeBridge.metallum_release_object(device);
                }
            }
        }
    }

    MetalDevice(
            final ShaderSource defaultShaderSource,
            final GpuDebugOptions debugOptions,
            final Startup owner,
            final String deviceName,
            final MemorySegment cocoaWindow,
            final MemorySegment cocoaView
    ) {
        this.metalDeviceHandle = owner.device;
        this.metalLayer = owner.layer;
        owner.pending = this;
        NativeHdrFrameGraph.initialize();
        this.defaultShaderSource = defaultShaderSource;
        this.debugOptions = debugOptions;
        this.cocoaView = cocoaView;
        try {
            this.nativeFullscreen = new NativeFullscreen(cocoaWindow, metalLayer);
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft != null && minecraft.getWindow() != null) {
                NativeFullscreenStartup.normalizeInitialFullscreen(minecraft.getWindow(), this.nativeFullscreen);
            }
        } catch (Throwable throwable) {
            Metallum.LOGGER.warn("Failed to create NativeFullscreen coordinator", throwable);
            if (this.nativeFullscreen != null) this.nativeFullscreen.close();
            this.nativeFullscreen = null;
        }
        HdrSemanticState.reset();
        HdrSceneState.reset();
        MetallumMaterialState.reset();
        AdvancedLightingRuntime.reset();
        VoxelClipmapController.global().clear();
        com.metallum.client.gui.style.LiveWorldPreviewCapturer.closeIfInitialized();
        this.rendererConfig = RendererConfig.load();
        this.terrainSunShadowBudget = SunShadowLayout.forPreset(this.rendererConfig.lightingPreset());
        VisualStyleRuntime.initialize(this.rendererConfig.visualStyle());
        com.metallum.client.renderer.style.AppearanceSettings.initialize();
        VoxelClipmapController.global().configurePreset(
                voxelPreset(this.rendererConfig.lightingPreset())
        );
        this.hdrConfig = HdrConfig.load();
        HdrMode configuredHdrMode = this.hdrConfig.mode();
        this.edrMonitor = MetalNativeBridge.metallum_create_edr_monitor(cocoaWindow);
        if (MetalNativeBridge.isNullHandle(this.edrMonitor)) {
            Metallum.LOGGER.warn("Failed to create EDR display monitor; HDR will use the safe SDR fallback");
        }
        EdrCapabilities initialEdrCapabilities = EdrCapabilities.SDR;
        if (!MetalNativeBridge.isNullHandle(this.edrMonitor)) {
            try {
                initialEdrCapabilities = MetalNativeBridge.metallum_EDRMonitor_query(this.edrMonitor);
            } catch (RuntimeException exception) {
                Metallum.LOGGER.warn("Failed to query initial EDR capabilities; semantic HDR shaders will remain disabled", exception);
            }
        }
        MetalCapabilities discoveredCapabilities;
        try {
            long nativeCapabilities = MetalNativeBridge.metallum_renderer_capabilities_v1(
                    metalDeviceHandle,
                    this.edrMonitor
            );
            discoveredCapabilities = MetalCapabilities.fromNativeSnapshot(
                    nativeCapabilities,
                    initialEdrCapabilities
            );
        } catch (RuntimeException exception) {
            Metallum.LOGGER.warn(
                    "Renderer capability discovery failed; future Metal 4/MetalFX paths remain unavailable",
                    exception
            );
            discoveredCapabilities = MetalCapabilities.productionMetal3(
                    initialEdrCapabilities.isHdrDisplay()
            );
        }
        this.rendererCapabilities = discoveredCapabilities;
        this.applyFrameInterpolationCompatibilityProfile();
        this.requestedRenderContract = requestedRenderContract();
        AdvancedLightingRuntime.configureRequested(
                this.requestedRenderContract == RenderContractMode.METALLUM
                        && this.rendererConfig.improvedLighting()
        );
        this.temporalDiagnosticsConfigured = TemporalDiagnostics.configured();
        this.temporalScalingSupported = this.rendererCapabilities.canAttemptTemporalWorkspace();
        this.temporalScalingActive = this.temporalScalingSupported
                && MetalFxTemporalScaling.isActive();
        this.temporalDiagnosticsActive = this.temporalDiagnosticsConfigured
                && this.rendererCapabilities.canAttemptTemporalWorkspace();
        if (this.temporalDiagnosticsActive) {
            TemporalDiagnosticFrameGraph.initialize();
        } else if (this.temporalDiagnosticsConfigured) {
            Metallum.LOGGER.warn(
                    "Temporal diagnostics requested but the MetalFX reactive/format/usage profile is unavailable; diagnostics are disabled"
            );
        }
        MetalNativeBridge.metallum_set_debug_labels_enabled(this.useLabels());
        this.spatialScalingSupported = this.rendererCapabilities.supports(
                MetalCapabilities.Feature.METALFX_SPATIAL
        );
        this.commandQueue = MTLCommandQueue.create(metalDeviceHandle, metalLayer);
        int nativePipelineStatus = MetalNativeBridge.metallum_init_pipelines(metalDeviceHandle);
        if (nativePipelineStatus < 0) {
            throw new IllegalStateException("Failed to initialize mandatory Metallum native pipelines");
        }
        if (nativePipelineStatus == 2) {
            Metallum.LOGGER.warn("Using the built-in Metal shader source fallback; startup may be slower");
        }
        if (AdvancedLightingRuntime.isRequested()) {
            boolean advancedNativePreflightSucceeded = false;
            try {
                AdvancedLightingGpuResources.validateNativeAbi();
                AdvancedLightingRuntime.reportNativeAdmission(true, "");
                advancedNativePreflightSucceeded = true;
            } catch (RuntimeException exception) {
                AdvancedLightingRuntime.reportNativeAdmission(
                        false,
                        "native Advanced lighting ABI/preflight failed"
                );
                Metallum.LOGGER.warn(
                        "Advanced Lighting native preflight failed; preserving METALLUM + VANILLA lighting",
                        exception
                );
            }
            if (advancedNativePreflightSucceeded) {
                try {
                    VoxelOccupancyGpuResources.validateNativeAbi();
                } catch (RuntimeException exception) {
                    Metallum.LOGGER.warn(
                            "L5 voxel ABI preflight failed; retaining the established L3/L4 admission",
                            exception
                    );
                }
            }
        }
        this.commandEncoder = new MetalCommandEncoder(this);
        this.giLiveDeviceGeneration = GiLiveRuntime.resetDeviceState();
        GiReceiverRuntime.resetDeviceState();
        GiReceiverRuntime.admission().beginCarrierWriteCensus(
                CompactPositionCarrierSafety.carrierWriteCount()
        );
        var terrainBackend = TerrainBackendBridge.installed();
        boolean terrainBackendPresent = terrainBackend.map(TerrainBackendBridge::usesCompactPositionCarrier).orElse(false);
        this.giUsesVanillaVertexMetadata = GiLiveRuntime.isRequested()
                && terrainBackend.map(TerrainBackendBridge::usesVanillaVertexMetadata).orElse(false);
        if (GiReceiverRuntime.isConfigurationInvalid()) {
            Metallum.LOGGER.warn(
                    "G5 receiver request is invalid: {}",
                    GiReceiverRuntime.admission().invalidReason()
            );
        } else if (this.giUsesVanillaVertexMetadata) {
            GiReceiverRuntime.admission().reportCarrierSafe();
        } else if (GiReceiverRuntime.isRequested() && !terrainBackendPresent) {
            GiReceiverRuntime.admission().reportInvalid("Current terrain backend provides no compact-position receiver");
            Metallum.LOGGER.info("G5 receiver is inactive until a compatible terrain backend is present");
        } else if (GiReceiverRuntime.isRequested()) {
            if (!GiReceiverRuntime.admitCompactPositionCarrier(
                    GiReceiverCompatibility.supportsInstalledCompactPositionCarrier()
            )) {
                throw new IllegalStateException(
                        "G5 receiver rejected the installed Sodium compact-position layout: "
                                + GiReceiverRuntime.admission().invalidReason()
                );
            }
        }
        GiTransportRuntime.resetDeviceState();
        boolean giFieldRequested = GiDirectSourceRuntime.isRequested()
                || GiTransportRuntime.isRequested() || GiLiveRuntime.isRequested();
        if (giFieldRequested && !AdvancedLightingRuntime.isRequested()) {
            Metallum.LOGGER.warn(
                    "G3/G4 field diagnostics require the Advanced lighting contract; "
                            + "keeping their native resources structurally inactive"
            );
        }
        if (giFieldRequested && AdvancedLightingRuntime.isRequested()) {
            try {
                GiDirectSourceFrameGraph.initialize();
                GiDirectSourceGpuResources.validateNativeAbi();
                this.giDirectSourceCoordinator = new GiDirectSourceCoordinator(
                        this.metalDeviceHandle,
                        this.commandQueue.nativeHandle(),
                        GiTransportRuntime.isRequested(),
                        GiTransportRuntime.isDebugPreviewRequested(),
                        handle -> this.commandEncoder.queueForDestroy(
                                () -> MetalNativeBridge.metallum_gi_direct_source_release_context_v1(handle)
                        )
                );
            } catch (RuntimeException exception) {
                Metallum.LOGGER.warn(
                        "G3 direct-source ABI preflight failed; keeping GI structurally inactive",
                        exception
                );
            }
        }
        if (GiTransportRuntime.isRequested()) {
            if (this.giDirectSourceCoordinator == null) {
                GiTransportRuntime.reportInvalid("G3 source admission failed");
                Metallum.LOGGER.warn(
                        "G4 transport requested but its private G3 source failed admission; "
                                + "keeping G4 structurally inactive"
                );
            } else {
                try {
                    GiTransportFrameGraph.initialize();
                    GiTransportGpuResources.validateNativeAbi();
                    this.giTransportCoordinator = new GiTransportCoordinator(
                            this.metalDeviceHandle,
                            this.commandQueue.nativeHandle(),
                            this.giDirectSourceCoordinator.telemetrySource(),
                            handle -> this.commandEncoder.queueForDestroy(
                                    () -> MetalNativeBridge.metallum_gi_transport_release_context_v1(handle)
                            )
                    );
                } catch (RuntimeException exception) {
                    GiTransportRuntime.reportInvalid("G4 native resource admission failed");
                    Metallum.LOGGER.warn(
                            "G4 frozen-transport ABI preflight failed; keeping G4 structurally inactive",
                            exception
                    );
                }
            }
        }
        if (GiReceiverRuntime.isRequested()) {
            if (!AdvancedLightingRuntime.isRequested()) {
                GiReceiverRuntime.admission().reportInvalid(
                        "G5 requires the Advanced lighting contract"
                );
                throw new IllegalStateException(
                        "G5 receiver requested without the Advanced lighting contract"
                );
            }
            if (GiLiveRuntime.isRequested()) {
                if (this.giDirectSourceCoordinator == null) {
                    GiLiveRuntime.reportInvalid("G3 source admission failed");
                    GiReceiverRuntime.admission().reportInvalid(
                            "G6 G3 resource owner failed admission"
                    );
                    throw new IllegalStateException(
                            "G6 receiver requested but its private G3 owner is unavailable"
                    );
                }
                try {
                    GiLiveGpuResources.validateNativeAbi();
                    this.giLiveCoordinator = new GiLiveCoordinator(
                            this.metalDeviceHandle,
                            this.commandQueue.nativeHandle(),
                            this.giDirectSourceCoordinator,
                            this.giLiveDeviceGeneration,
                            handle -> this.commandEncoder.queueForDestroy(
                                    () -> MetalNativeBridge
                                            .metallum_gi_live_release_context_v1(handle)
                            )
                    );
                    GiLiveRuntime.reportReady(this.giLiveDeviceGeneration);
                    GiReceiverRuntime.admission().reportNativeReady();
                } catch (RuntimeException exception) {
                    GiLiveRuntime.reportInvalid("G6 native resource admission failed");
                    GiReceiverRuntime.admission().reportInvalid(
                            "G6 native resource admission failed"
                    );
                    throw new IllegalStateException(
                            "G6 live ABI/resource admission failed",
                            exception
                    );
                }
            } else {
                if (this.giTransportCoordinator == null) {
                    GiReceiverRuntime.admission().reportInvalid(
                            "G4 resource owner failed admission"
                    );
                    throw new IllegalStateException(
                            "G5 receiver requested but its private G4 resource owner is unavailable"
                    );
                }
                try {
                    GiReceiverGpuResources.validateNativeAbi();
                    this.giReceiverResources = GiReceiverGpuResources.create(
                            this.giTransportCoordinator.readToken(),
                            handle -> this.commandEncoder.queueForDestroy(
                                    () -> MetalNativeBridge
                                            .metallum_gi_receiver_release_context_v1(handle)
                            )
                    );
                    if (this.giReceiverResources == null) {
                        throw new IllegalStateException("native G5 context creation returned null");
                    }
                    GiReceiverRuntime.admission().reportNativeReady();
                } catch (RuntimeException exception) {
                    GiReceiverRuntime.admission().reportInvalid(
                            "G5 native resource admission failed"
                    );
                    throw new IllegalStateException(
                            "G5 receiver ABI/resource admission failed",
                            exception
                    );
                }
            }
        }
        this.cloudShadowResources = new CloudShadowGpuResources(this);
        if (WaterStarReflection.enabled()) {
            try {
                this.waterStarResources = new WaterStarGpuResources(this);
            } catch (RuntimeException failure) {
                Metallum.LOGGER.warn("Water star atlas unavailable, using clear-sky water fallback", failure);
            }
        }
        // Persistent fallback binding is created once on the render thread.  The water-only
        // planar target itself is allocated lazily after the first eligible camera frame.
        PlanarReflectionRenderer.init(this);
        if (com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.layoutEnabled())
            this.geometryReflectionResources = new GeometryReflectionGpuResources(this);
        this.deviceInfo = buildDeviceInfo(deviceName);
        HdrSemanticState.configure(configuredHdrMode, initialEdrCapabilities);
        HdrSceneState.configure(this.hdrConfig, initialEdrCapabilities);
        MetallumMaterialState.configure(
                this.requestedRenderContract == RenderContractMode.METALLUM,
                configuredHdrMode.resolve(initialEdrCapabilities) != HdrOutputMode.SDR
        );
        Metallum.LOGGER.info(
                "Semantic HDR shaders: {} (configured mode {}, potential EDR headroom {})",
                HdrSemanticState.isRequested() ? "enabled" : "disabled",
                configuredHdrMode,
                initialEdrCapabilities.potentialHeadroom()
        );
        Metallum.LOGGER.info(
                "Configured HDR mode: {}, FP16 scene path: {}",
                configuredHdrMode,
                HdrSceneState.isRequested() ? "enabled" : "disabled"
        );
        Metallum.LOGGER.info("MetalFX spatial scaling support: {}", this.spatialScalingSupported ? "available" : "unavailable");
        Metallum.LOGGER.info("MetalFX temporal scaling support: {}", this.temporalScalingSupported ? "available" : "unavailable");
        Metallum.LOGGER.info(
                "Temporal camera-motion diagnostics: {}",
                this.temporalDiagnosticsActive ? "enabled (camera/static-depth only)" : "disabled"
        );
        String debugVis = System.getenv("METALLUM_DEBUG_VISUALIZATION");
        if (debugVis != null) {
            Metallum.LOGGER.info("Temporal diagnostics debug visualization active: mode {}", debugVis);
        }
        Metallum.LOGGER.info(
                "Renderer generation request: contract={}, lighting={}, preset={}, frameInterpolation={} (production executor Metal 3)",
                this.requestedRenderContract,
                this.requestedRenderContract == RenderContractMode.METALLUM
                        && this.rendererConfig.improvedLighting() ? "ADVANCED" : "VANILLA",
                this.rendererConfig.lightingPreset(),
                MetalFxUpscaling.savedFrameInterpolation()
        );
        this.godRayVisibilityRenderer = new GodRayVisibilityRenderer(this);
        this.refreshGodRaySettings();
        if (com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                && MetallumMaterialState.requiresFp16Scene()) {
            // MainTarget is allocated before Surface.configure() publishes its output axis.
            // Use the same already-queried startup HDR policy for that sole allocation.
            // Later startup uploads are committed at the validated primary ticket itself.
            // Surface.configure still owns physical layer admission/fallback; the game owner
            // still requires actual direct HDR and every unchanged source/allocation guard.
            HdrOutputMode allocationOutput = this.availableHdrOutputMode(
                    configuredHdrMode.resolve(initialEdrCapabilities));
            if (allocationOutput != HdrOutputMode.SDR) {
                this.hdrOutputMode = allocationOutput;
                Metallum.LOGGER.info(
                        "Signed roughness startup allocation boundary: output={} open_cb={} qualified=false",
                        allocationOutput, this.hasOpenCommandBufferForResizeBoundary());
            }
        }
    }

    /** No frame has been submitted yet. Retire queued resources before releasing the device. */
    private void releaseFailedStartup() {
        if (this.godRayVisibilityRenderer != null) this.godRayVisibilityRenderer.close();
        if (this.geometryReflectionResources != null) this.geometryReflectionResources.close();
        if (this.cloudShadowResources != null) PlanarReflectionRenderer.close();
        if (this.waterStarResources != null) this.waterStarResources.close();
        if (this.cloudShadowResources != null) this.cloudShadowResources.close();
        if (this.giReceiverResources != null) this.giReceiverResources.close();
        if (this.giLiveCoordinator != null) {
            this.giLiveCoordinator.close();
            this.giLiveCoordinator = null;
        }
        if (this.giTransportCoordinator != null) {
            this.giTransportCoordinator.close();
            this.giTransportCoordinator = null;
        }
        if (this.giDirectSourceCoordinator != null) {
            this.giDirectSourceCoordinator.close();
            this.giDirectSourceCoordinator = null;
        }
        if (this.commandEncoder != null) this.commandEncoder.close();
        if (this.commandQueue != null) this.commandQueue.close();
        if (this.entityVelocityPackets != null) this.entityVelocityPackets.close();
        this.frameStatePackets.close();
        if (this.nativeFullscreen != null) {
            this.nativeFullscreen.close();
            this.nativeFullscreen = null;
        }
        if (!MetalNativeBridge.isNullHandle(this.edrMonitor)) {
            MetalNativeBridge.metallum_release_object(this.edrMonitor);
        }
        HdrSemanticState.reset();
        HdrSceneState.reset();
        MetallumMaterialState.reset();
        AdvancedLightingRuntime.reset();
    }

    MetalCapabilities rendererCapabilities() {
        return this.rendererCapabilities;
    }

    @Override
    public @NonNull GpuSurfaceBackend createSurface(final long windowHandle) {
        return new MetalSurface(this, this.metalLayer);
    }

    @Override
    public @NonNull MetalCommandEncoder createCommandEncoder() {
        return this.commandEncoder;
    }

    @Override
    public @NonNull GpuSampler createSampler(
            final @NonNull AddressMode addressModeU,
            final @NonNull AddressMode addressModeV,
            final @NonNull FilterMode minFilter,
            final @NonNull FilterMode magFilter,
            final int maxAnisotropy,
            final @NonNull OptionalDouble maxLod
    ) {
        return new MetalGpuSampler(this, addressModeU, addressModeV, minFilter, magFilter, maxAnisotropy, maxLod);
    }

    /** Full immutable sampler compatibility key used by the opt-in entity texture-array path. */
    public static String geometryReflectionSamplerKey(
            final com.mojang.blaze3d.textures.GpuSampler sampler) {
        if (!(sampler instanceof MetalGpuSampler metalSampler) || metalSampler.isClosed()) return null;
        return metalSampler.geometryReflectionDescriptorKey();
    }

    @Override
    public @NonNull GpuTexture createTexture(
            @Nullable final Supplier<String> label,
            @GpuTexture.Usage final int usage,
            final @NonNull GpuFormat format,
            final int width,
            final int height,
            final int depthOrLayers,
            final int mipLevels
    ) {
        boolean signedPrimary = consumeSignedMetalLabPrimaryAllocation(usage, format, width, height, depthOrLayers, mipLevels);
        String debugLabel = this.resolveDebugLabel(label);
        return new MetalGpuTexture(
                this,
                usage,
                debugLabel == null ? "" : debugLabel,
                format,
                width,
                height,
                depthOrLayers,
                mipLevels,
                signedPrimary || shouldTrackTextureHazards(this.trackedTextureAllocationDepth),
                signedPrimary
        );
    }

    @Override
    public @NonNull GpuTexture createTexture(
            @Nullable final String label,
            @GpuTexture.Usage final int usage,
            final @NonNull GpuFormat format,
            final int width,
            final int height,
            final int depthOrLayers,
            final int mipLevels
    ) {
        boolean signedPrimary = consumeSignedMetalLabPrimaryAllocation(usage, format, width, height, depthOrLayers, mipLevels);
        LodColorTarget lodTarget = lodColorTarget(label, (usage & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0,
                format == GpuFormat.RGBA8_UNORM, depthOrLayers, mipLevels);
        if (lodTarget != LodColorTarget.NONE && !FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            lodTarget = LodColorTarget.NONE;
        }
        var texture = new MetalGpuTexture(
                this,
                usage,
                label == null ? "" : label,
                lodTarget == LodColorTarget.FADE ? GpuFormat.RGBA16_FLOAT : format,
                width,
                height,
                depthOrLayers,
                mipLevels,
                signedPrimary || shouldTrackTextureHazards(this.trackedTextureAllocationDepth),
                signedPrimary
        );
        // DH renders Mojang's sky into its encoded LOD buffer before its own geometry.
        // Keep the sky from turning this shared RGBA8 target into a linear scene.
        if (lodTarget == LodColorTarget.SCENE) texture.markDisplaySdrColorRole();
        // DH 3.4.1 immediately samples one of the two new targets as the previous frame.
        // Its TAA shader treats black as missing history. Defer the clear so the write
        // target can fold it into the first render pass and the read target starts empty.
        if (lodTarget == LodColorTarget.TAA_HISTORY) {
            this.commandEncoder.clearColorTexture(texture, new Vector4f());
        }
        return texture;
    }

    enum LodColorTarget { NONE, SCENE, FADE, TAA_HISTORY }

    static LodColorTarget lodColorTarget(@Nullable String label, boolean attachment, boolean rgba8, int layers, int mipLevels) {
        if (!rgba8 || !attachment || layers != 1 || mipLevels != 1 || label == null) return LodColorTarget.NONE;
        return switch (label) {
            case "DhColorTexture" -> LodColorTarget.SCENE;
            case "DhVanillaFadeColorTexture" -> LodColorTarget.FADE;
            case "dh_taa_color_a", "dh_taa_color_b" -> LodColorTarget.TAA_HISTORY;
            default -> LodColorTarget.NONE;
        };
    }

    /** Select usage BEFORE the sole primary color allocation, after GpuDevice validates its
     * original arguments. Both initial/fallback and inherited resize reach this path. A missing
     * ticket, SDR or unsupported shape preserves ordinary allocation. An admitted primary
     * ticket commits pending work through the normal lifecycle before checking cold admission.
     */
    private boolean consumeSignedMetalLabPrimaryAllocation(final int usage, final GpuFormat format,
            final int width, final int height, final int layers, final int mips) {
        if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                || !MetalHdrFrame.consumeSignedMetalLabPrimaryAllocation(usage, format, width, height, layers, mips)) return false;
        int primaryUsage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
                | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;
        // GpuDevice has validated the original arguments, and the exact sole-primary ticket
        // was consumed before labels. Startup uploads may reopen a CB after device construction.
        // Close them through the ordinary submit/lifetime path immediately before allocation;
        // the unchanged admission below still demands an actually cold boundary and capability.
        if (usage == primaryUsage && format == GpuFormat.RGBA16_FLOAT && layers == 1 && mips == 1
                && width > 0 && height > 0 && MetallumMaterialState.requiresFp16Scene()
                && (this.hdrOutputMode().nativeValue() == 1 || this.hdrOutputMode().nativeValue() == 2)
                && com.metallum.client.metal.render.bridge.SignedMetalLabNative.supportsPrimaryScene(this.metalDeviceHandle())
                && this.hasOpenCommandBufferForResizeBoundary()) {
            // MainTarget is still replacing its attachments. Keep the normal submit and
            // completion/deferred-release path, but defer the probe callback until a later
            // ordinary submit can observe the complete target instead of its old attachments.
            this.signedMetalLabPrimaryAllocationSubmission = true;
            try {
                this.commandEncoder.submit();
            } finally {
                this.signedMetalLabPrimaryAllocationSubmission = false;
            }
        }
        boolean admitted = usage == primaryUsage && format == GpuFormat.RGBA16_FLOAT && layers == 1 && mips == 1
                && width > 0 && height > 0 && MetallumMaterialState.requiresFp16Scene()
                && (this.hdrOutputMode().nativeValue() == 1 || this.hdrOutputMode().nativeValue() == 2)
                && !this.hasOpenCommandBufferForResizeBoundary()
                && com.metallum.client.metal.render.bridge.SignedMetalLabNative.supportsPrimaryScene(this.metalDeviceHandle());
        if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.info(
                "SIGNED_METAL_GAME_PROBE PRIMARY_ALLOCATION_ADMISSION ticket=true admitted={} usage={} expected_usage={} format={} extent={}x{} layers={} mips={} fp16_requested={} output={} open_cb={} qualified=false",
                admitted, usage, primaryUsage, format, width, height, layers, mips,
                MetallumMaterialState.requiresFp16Scene(), this.hdrOutputMode().nativeValue(),
                this.hasOpenCommandBufferForResizeBoundary());
        return admitted;
    }

    TextureTarget createTrackedTextureTarget(
            final String label,
            final int width,
            final int height,
            final boolean useDepth,
            final GpuFormat format
    ) {
        this.trackedTextureAllocationDepth++;
        try {
            return new TextureTarget(label, width, height, useDepth, format);
        } finally {
            this.trackedTextureAllocationDepth--;
        }
    }

    static boolean shouldTrackTextureHazards(final int trackedAllocationDepth) {
        return trackedAllocationDepth > 0;
    }

    @Override
    public @NonNull GpuTextureView createTextureView(final @NonNull GpuTexture texture) {
        return this.createTextureView(texture, 0, texture.getMipLevels());
    }

    @Override
    public @NonNull GpuTextureView createTextureView(final @NonNull GpuTexture texture, final int baseMipLevel, final int mipLevels) {
        return new MetalGpuTextureView(texture, baseMipLevel, mipLevels);
    }

    @Override
    public @NonNull GpuBuffer createBuffer(@Nullable final Supplier<String> label, @GpuBuffer.Usage final int usage, final long size) {
        return this.allocateBuffer(usage, usage, size, false);
    }

    @Override
    public @NonNull GpuBuffer createBuffer(@Nullable final Supplier<String> label, @GpuBuffer.Usage final int usage, final ByteBuffer data) {
        MetalGpuBuffer buffer = this.allocateBuffer(
                usage | GpuBuffer.USAGE_COPY_DST,
                usage,
                data.remaining(),
                true
        );
        this.commandEncoder.writeToBuffer(buffer.slice(), data.duplicate());
        return buffer;
    }

    private MetalGpuBuffer allocateBuffer(
            @GpuBuffer.Usage final int effectiveUsage,
            @GpuBuffer.Usage final int originalUsage,
            final long size,
            final boolean initialData
    ) {
        return new MetalGpuBuffer(
                this,
                effectiveUsage,
                size,
                MetalGpuBuffer.shouldUsePrivateGeometryHeap(originalUsage, initialData)
        );
    }

    @Override
    public @NonNull List<String> getLastDebugMessages() {
        return List.of();
    }

    @Override
    public boolean isDebuggingEnabled() {
        return this.debugOptions.logLevel() > 0 || this.debugOptions.useLabels() || this.debugOptions.useValidationLayers();
    }

    boolean useLabels() {
        return this.debugOptions.useLabels();
    }

    @Override
    public @NonNull CompiledRenderPipeline precompilePipeline(final @NonNull RenderPipeline pipeline, @Nullable final ShaderSource shaderSource) {
        this.refreshTerrainSpecialization();
        ShaderSource effectiveSource = shaderSource == null ? this.defaultShaderSource : shaderSource;
        return this.compiledPipelines.computeIfAbsent(pipeline, p -> MetalCrossShaderCompiler.compile(this, p, effectiveSource));
    }

    @Override
    public void clearPipelineCache() {
        HalfDiffuseRenderer.clearPipelines();
        this.uninstallSignedMetalLabGeneration();
        this.waitForSubmittedGpuWork();
        this.compiledPipelines.values().forEach(MetalCompiledRenderPipeline::close);
        this.compiledPipelines.clear();
        this.inactiveTerrain.values().forEach(MetalCompiledRenderPipeline::close);
        this.inactiveTerrain.clear();
        this.shaderCache.values().forEach(IntermediaryShaderModule::close);
        this.shaderCache.clear();
        this.signedMetalLabModuleKinds.clear();
        synchronized (this.functionCache) {
            for (MemorySegment function : this.functionCache.values()) {
                if (!MetalNativeBridge.isNullHandle(function)) {
                    MetalNativeBridge.metallum_release_object(function);
                }
            }
            this.functionCache.clear();
        }
    }

    @Override
    public void close() {
        com.metallum.client.material.labpbr.LabPbrAtlasRegistry.closeDeviceResources();
        // GI contexts retain completion callbacks. Drain this generation before its release
        // queue is closed so repeated device replacement cannot stack retired GI contexts.
        if (this.giLiveCoordinator != null || this.giDirectSourceCoordinator != null) {
            this.commandEncoder.waitForSubmittedGpuWork();
        }
        this.uninstallSignedMetalLabGeneration();
        MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
        MetalFxTemporalScaling.setFrameInterpolationSessionOverride(null);
        this.entityTransformTracker.clear();
        HdrSemanticState.reset();
        HdrSceneState.reset();
        MetallumMaterialState.reset();
        AdvancedLightingRuntime.reset();
        VoxelClipmapController.global().clear();
        com.metallum.client.gui.style.LiveWorldPreviewCapturer.closeIfInitialized();
        if (this.hdrSceneSnapshot != null) {
            this.hdrSceneSnapshot.close();
            this.hdrSceneSnapshot = null;
        }
        if (this.alternateFirstPersonDepthSnapshot != null) {
            this.alternateFirstPersonDepthSnapshot.close();
            this.alternateFirstPersonDepthSnapshot = null;
        }
        if (this.hdrSceneDepthSnapshot != null) {
            this.hdrSceneDepthSnapshot.close();
            this.hdrSceneDepthSnapshot = null;
        }
        if (this.godRayVisibilityRenderer != null) {
            this.godRayVisibilityRenderer.close();
        }
        if (this.godRayCelestialPrototypeRenderer != null) {
            this.godRayCelestialPrototypeRenderer.close();
        }
        this.heatHaze.close(this);
        if (this.godRayLocalPrototypeRenderer != null) {
            this.godRayLocalPrototypeRenderer.close();
        }
        for (GodRayWorldDepthSlot slot : this.godRayWorldDepthSlots) {
            slot.close();
        }
        if (this.godRayVisibilityTarget != null) {
            this.godRayVisibilityTarget.destroyBuffers();
            this.godRayVisibilityTarget = null;
        }
        this.resetHdrSceneColor();
        this.hdrSceneDepthHandle = MemorySegment.NULL;
        if (this.hdrSemanticMask != null) {
            this.hdrSemanticMask.close();
            this.hdrSemanticMask = null;
        }
        this.clearTemporalDiagnosticResourceCache();
        SodiumLightSidecar.releaseAll();
        if (plantWind != null) {
            plantWind.close();
            plantWind = null;
        }
        this.closeSodiumLightSidecarBindings();
        this.waitForSubmittedGpuWork();
        try {
            this.replaceFrameInterpolationCoordinator(null);
        } catch (RuntimeException | LinkageError failure) {
            Metallum.LOGGER.warn("Failed to drain frame interpolation while closing MetalDevice", failure);
            this.commandEncoder.installFrameInterpolationBridge(null);
            if (this.frameInterpolationCoordinator != null) {
                try {
                    this.frameInterpolationCoordinator.close();
                    this.frameInterpolationCoordinator = null;
                } catch (RuntimeException | LinkageError releaseFailure) {
                    Metallum.LOGGER.warn("Failed to release the frame interpolation coordinator", releaseFailure);
                }
            }
        }
        this.closeFrozenReflectionResources();
        HalfDiffuseRenderer.close(this);
        WaterReducedReflectionRenderer.close(this);
        WaterHiZReflectionRenderer.close(this);
        if (this.geometryReflectionResources != null) {
            this.geometryReflectionResources.close(); this.geometryReflectionResources = null;
        }
        PlanarReflectionRenderer.close();
        if (this.advancedLightingResources != null) {
            this.advancedLightingResources.close();
            this.advancedLightingResources = null;
        }
        if (this.l6TemporalHistoryResources != null) {
            this.l6TemporalHistoryResources.close();
            this.l6TemporalHistoryResources = null;
        }
        if (this.sunShadowResources != null) {
            this.sunShadowResources.close();
            this.sunShadowResources = null;
        }
        if (this.cloudShadowResources != null) {
            this.cloudShadowResources.close();
            this.cloudShadowResources = null;
        }
        if (this.lodResources != null) {
            this.lodResources.close();
            this.lodResources = null;
        }
        if (this.inactiveColorSample != null) {
            this.inactiveColorSample.close();
            this.inactiveColorSample = null;
        }
        if (this.cloudAppearanceResources != null) {
            this.cloudAppearanceResources.close();
            this.cloudAppearanceResources = null;
        }
        if (this.waterStarResources != null) {
            this.waterStarResources.close();
            this.waterStarResources = null;
        }
        if (this.voxelOccupancyResources != null) {
            this.voxelOccupancyResources.close();
            this.voxelOccupancyResources = null;
        }
        if (this.localVoxelShadowResources != null) {
            this.localVoxelShadowResources.close();
            this.localVoxelShadowResources = null;
        }
        if (this.giReceiverResources != null) {
            this.giReceiverResources.close();
            this.giReceiverResources = null;
        }
        if (this.giLiveCoordinator != null) {
            this.giLiveCoordinator.close();
            this.giLiveCoordinator = null;
        }
        if (this.giTransportCoordinator != null) {
            this.giTransportCoordinator.close();
            this.giTransportCoordinator = null;
        }
        if (this.giDirectSourceCoordinator != null) {
            this.giDirectSourceCoordinator.close();
            this.giDirectSourceCoordinator = null;
        }
        GiReceiverRuntime.resetDeviceState();
        GiLiveRuntime.resetDeviceState();
        GiTransportRuntime.resetDeviceState();
        SparseSolidMissCapture.release(this);
        this.clearPipelineCache();
        this.commandEncoder.close();
        if (this.entityVelocityPackets != null) this.entityVelocityPackets.close();
        this.frameStatePackets.close();
        try {
            MetalNativeBridge.metallum_NSView_clearLayer(this.cocoaView);
        } catch (Throwable ignored) {
        }
        MetalNativeBridge.metallum_release_object(this.metalLayer);
        this.commandQueue.close();
        if (this.nativeFullscreen != null) {
            this.nativeFullscreen.close();
            this.nativeFullscreen = null;
        }
        if (!MetalNativeBridge.isNullHandle(this.edrMonitor)) {
            MetalNativeBridge.metallum_release_object(this.edrMonitor);
        }
        MetalNativeBridge.metallum_release_device_caches(this.metalDeviceHandle);
        MetalNativeBridge.metallum_release_object(this.metalDeviceHandle);
        if (INSTANCE == this) {
            INSTANCE = null;
        }
    }

    @Nullable
    public NativeFullscreen nativeFullscreen() {
        return this.nativeFullscreen;
    }

    @Override
    public @NonNull GpuQueryPool createTimestampQueryPool(final int size) {
        return new MetalGpuQueryPool(size);
    }

    @Override
    public long getTimestampNow() {
        return System.nanoTime();
    }

    @Override
    public @NonNull DeviceInfo getDeviceInfo() {
        return this.deviceInfo;
    }

    MemorySegment metalDeviceHandle() {
        return this.metalDeviceHandle;
    }

    synchronized SodiumLightSidecarBindings sodiumLightSidecarBindings() {
        if (this.sodiumLightSidecarBindings != null) {
            return this.sodiumLightSidecarBindings;
        }

        MetalGpuBuffer dummyData = null;
        MetalGpuBuffer control = null;
        try {
            int sharedBindingUsage = GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM;
            dummyData = new MetalGpuBuffer(this, sharedBindingUsage, Short.BYTES);
            control = new MetalGpuBuffer(this, sharedBindingUsage, Integer.BYTES * 2L);
            try (var mapped = dummyData.map(0L, Short.BYTES, false, true)) {
                mapped.data().putShort(0, (short) 0);
            }
            try (var mapped = control.map(0L, Integer.BYTES * 2L, false, true)) {
                mapped.data().putInt(0, 0);
                mapped.data().putInt(Integer.BYTES, 1);
            }
            this.sodiumLightSidecarBindings = new SodiumLightSidecarBindings(dummyData, control);
            return this.sodiumLightSidecarBindings;
        } catch (RuntimeException exception) {
            if (control != null) {
                control.close();
            }
            if (dummyData != null) {
                dummyData.close();
            }
            throw exception;
        }
    }

    private synchronized void closeSodiumLightSidecarBindings() {
        if (this.sodiumLightSidecarBindings == null) {
            return;
        }
        this.sodiumLightSidecarBindings.close();
        this.sodiumLightSidecarBindings = null;
    }

    void recordSourcePresentationDisposition(
            final SourcePresentationDisposition disposition,
            final FrameInterpolationCommitBoundary.Status preparationStatus
    ) {
        this.sourcePresentationDisposition = disposition;
        this.sourceInterpolationPreparationStatus = Objects.requireNonNull(
                preparationStatus, "preparationStatus"
        );
    }

    /** Consumed once by the benchmark's AFTER Surface.present hook, without native polling. */
    public SourcePresentationDisposition consumeSourcePresentationDisposition() {
        SourcePresentationDisposition disposition = this.sourcePresentationDisposition;
        this.sourcePresentationDisposition = SourcePresentationDisposition.NOT_ATTEMPTED;
        return disposition;
    }

    /** Consumed alongside the source disposition by the benchmark-only AFTER-present hook. */
    public FrameInterpolationCommitBoundary.Status consumeSourceInterpolationPreparationStatus() {
        FrameInterpolationCommitBoundary.Status status = this.sourceInterpolationPreparationStatus;
        this.sourceInterpolationPreparationStatus = FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED;
        return status;
    }

    /**
     * Consumes the L6 preparation associated with the source that just crossed Surface.present.
     * L6 coverage is source-frame telemetry, so encoder preparation alone must never advance it.
     */
    public void consumeL6PreparedFrameForPresentedSource(final int measuredFrame) {
        LocalVoxelShadowGpuResources.PreparedFrame prepared = this.l6PreparedForPendingSource;
        this.l6PreparedForPendingSource = null;
        if (measuredFrame <= 0 || prepared == null) {
            return;
        }
        L6DynamicShadowBenchmarkTelemetry.recordFrame(
                measuredFrame,
                prepared.dynamicCandidates(),
                prepared.dynamicSelected(),
                prepared.dynamicDropped(),
                prepared.heldAdmitted(),
                prepared.dynamicDispatches(),
                prepared.dynamicRays(),
                prepared.dynamicReady(),
                prepared.dynamicFallback(),
                prepared.dynamicCoverageMisses(),
                prepared.dynamicAsyncFailures(),
                prepared.dynamicPageBytes()
        );
    }

    void waitForSubmittedGpuWork() {
        this.commandEncoder.waitForSubmittedGpuWork();
    }

    /**
     * Changes drawable ownership only after the prior generation has drained.
     * Generation changes are rare (preset, resize, reload), so this bounded
     * wait is intentionally outside the frame loop.  A coordinator is never
     * destroyed while a generated/real presentation still retains its ring.
     */
    private void replaceFrameInterpolationCoordinator(
            @Nullable final NativeFrameInterpolationCoordinator next
    ) {
        NativeFrameInterpolationCoordinator previous = this.frameInterpolationCoordinator;
        if (previous == next) {
            return;
        }
        if (previous != null) {
            long transitionStart = System.nanoTime();
            if (!this.commandEncoder.waitForSubmittedGpuWork(1_000L)) {
                throw new IllegalStateException("Frame Interpolation generation GPU wait timed out");
            }
            long remainingNanos = Math.max(0L, 1_000_000_000L - (System.nanoTime() - transitionStart));
            FrameInterpolationCommitBoundary.Status drained = previous.drain(remainingNanos);
            if (drained != FrameInterpolationCommitBoundary.Status.PREPARED
                    && drained != FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED) {
                throw new IllegalStateException(
                        "Frame Interpolation generation drain failed: " + drained
                );
            }
            try {
                this.frameInterpolationPresentedGeneratedCount =
                        FrameInterpolationRuntimeStatus.fromPackedNative(
                                previous.runtimeStatusPacked(),
                                this.frameInterpolationSessionId
                        ).presentedGeneratedCount();
            } catch (RuntimeException | LinkageError unavailable) {
                // Preserve the last confirmed session count in the HUD.
            }
            previous.close();
            this.frameInterpolationCoordinator = null;
        }
        this.frameInterpolationCoordinator = next;
        this.frameInterpolationOnGlassActive = false;
        this.commandEncoder.installFrameInterpolationBridge(next);
        if (next != null) {
            this.frameInterpolationSessionId = Math.addExact(
                    this.frameInterpolationSessionId, 1L
            );
            this.frameInterpolationPresentedGeneratedCount = 0L;
            this.frameInterpolationWarmupWatchdog.resetForSession(
                    this.frameInterpolationSessionId, 0L
            );
        } else {
            this.frameInterpolationWarmupWatchdog.reset();
        }
    }

    void waitForPreviouslySubmittedGpuWork() {
        this.commandEncoder.waitForPreviouslySubmittedGpuWork();
    }

    public void setGpuTimingStage(final MetalGpuTimingStage stage) {
        this.commandEncoder.setGpuTimingStage(stage);
    }

    MetalGpuTimingStage gpuTimingStageForTests() {
        return this.commandEncoder.gpuTimingStage();
    }

    public HdrConfig hdrConfig() {
        return this.hdrConfig;
    }

    public static MetalDevice getInstance() {
        return INSTANCE;
    }

    /** One-shot G6 benchmark-boundary diagnostics; exposes no mutable GPU capability. */
    public String giLiveDebugSummary() {
        GiLiveCoordinator live = this.giLiveCoordinator;
        return live == null ? "g6_coordinator=null" : live.debugSummary();
    }

    /**
     * Starts the seven-texel G6 benchmark probe.  It is intentionally unavailable outside the
     * benchmark process and delegates current epoch/source/origin ownership to the live
     * coordinator; callers provide only fixed world-space sample locations.
     */
    public int beginGiLiveDebugProbe(
            final int[] cascades,
            final int[] worldXs,
            final int[] worldYs,
            final int[] worldZs
    ) {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return GiLiveLayout.STATUS_REJECTED;
        }
        GiLiveCoordinator live = this.giLiveCoordinator;
        return live == null ? GiLiveLayout.STATUS_REJECTED
                : live.beginDebugProbe(cascades, worldXs, worldYs, worldZs);
    }

    /** Polls the benchmark probe only; returns {@code null} while native's blit is pending. */
    public GiLiveGpuResources.@Nullable DebugProbeCapture pollGiLiveDebugProbe() {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return null;
        }
        GiLiveCoordinator live = this.giLiveCoordinator;
        return live == null ? null : live.pollDebugProbe();
    }

    /** Status companion for a bounded benchmark retry after an optional probe became stale. */
    public int giLiveDebugProbeLastStatus() {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return GiLiveLayout.STATUS_REJECTED;
        }
        GiLiveCoordinator live = this.giLiveCoordinator;
        return live == null ? GiLiveLayout.STATUS_REJECTED : live.debugProbeLastStatus();
    }

    /** Starts a benchmark-only G3 C0 point probe; it never waits for GPU completion. */
    public int beginGiDirectDebugProbe(
            final int[] worldXs,
            final int[] worldYs,
            final int[] worldZs
    ) {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return GiDirectSourceGpuResources.STATUS_REJECTED;
        }
        GiDirectSourceCoordinator direct = this.giDirectSourceCoordinator;
        return direct == null ? GiDirectSourceGpuResources.STATUS_REJECTED
                : direct.beginDebugProbe(worldXs, worldYs, worldZs);
    }

    public GiDirectSourceGpuResources.@Nullable DebugProbeCapture pollGiDirectDebugProbe() {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return null;
        }
        GiDirectSourceCoordinator direct = this.giDirectSourceCoordinator;
        return direct == null ? null : direct.pollDebugProbe();
    }

    public int giDirectDebugProbeLastStatus() {
        if (!GiLiveRuntime.isBenchmarkActive()) {
            return GiDirectSourceGpuResources.STATUS_REJECTED;
        }
        GiDirectSourceCoordinator direct = this.giDirectSourceCoordinator;
        return direct == null ? GiDirectSourceGpuResources.STATUS_REJECTED
                : direct.debugProbeLastStatus();
    }

    public long currentSubmitIndex() {
        return this.commandEncoder.currentSubmitIndex();
    }

    synchronized @Nullable SunShadowGpuResources sunShadowResourcesForCurrentFrame() {
        RendererGenerationConfig generation = this.activeRendererGeneration;
        SunShadowGpuResources resources = this.sunShadowResources;
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        if (generation == null
                || generation.lightingModel() != LightingModel.ADVANCED
                || resources == null
                || resources.frameForSubmit(submitIndex) == null) {
            return null;
        }
        return resources;
    }

    synchronized void completeSunShadowFrame(final long submitIndex) {
        SunShadowGpuResources resources = this.sunShadowResources;
        if (resources == null
                || submitIndex != this.commandEncoder.currentSubmitIndex()
                || submitIndex != this.advancedLightingFrameSubmitIndex
                || !resources.isReady(submitIndex)) {
            throw new IllegalStateException("Completed sun-shadow frame does not match renderer state");
        }
        this.advancedLightingFrameReady = true;
        this.sunShadowFailureLogged = false;
        if (MetalGpuTiming.isEnabled() && (submitIndex + 1L) % 300L == 0L) {
            var telemetry = resources.cacheTelemetry();
            Metallum.LOGGER.info(
                    "L6 sun cache: staticUpdates={}, staticReuses={}, dynamicUpdates={}, blockInvalidations={}, bytes={}",
                    telemetry.staticUpdates(),
                    telemetry.staticReuses(),
                    telemetry.dynamicUpdates(),
                    telemetry.blockInvalidations(),
                    telemetry.resourceBytes()
            );
        }
    }

    public synchronized void invalidateSunShadowCache() {
        if (this.sunShadowResources != null) {
            this.sunShadowResources.invalidate();
        }
    }

    synchronized void failSunShadowFrame(final RuntimeException failure) {
        this.advancedLightingFrameReady = false;
        this.advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
        AdvancedLightingRuntime.reportNativeAdmission(false, "L4 sun-shadow render pass failed");
        this.publishedRendererGeneration = null;
        if (!this.sunShadowFailureLogged) {
            this.sunShadowFailureLogged = true;
            Metallum.LOGGER.warn(
                    "L4 sun-shadow pass failed; preserving the METALLUM material path with Vanilla lighting",
                    failure
            );
        }
    }

    public boolean supportsSpatialScaling() {
        return this.spatialScalingSupported;
    }

    public boolean supportsTemporalScaling() {
        return this.temporalScalingSupported;
    }

    public boolean supportsTemporalFortyPercent() {
        return this.rendererCapabilities.supports(MetalCapabilities.Feature.METALFX_TEMPORAL_FORTY_PERCENT);
    }

    public boolean supportsRequestedFrameInterpolation() {
        if (this.frameInterpolationRuntimeQuarantined
                || !this.rendererCapabilities.supports(MetalCapabilities.Feature.METALFX_FRAME_INTERPOLATION)) {
            return false;
        }
        TemporalScalingMode temporalMode = MetalFxTemporalScaling.requestedMode();
        if (!temporalMode.enabled()) {
            return this.rendererCapabilities.canAttemptSpatialFrameInterpolation();
        }
        return this.temporalScalingSupported && (temporalMode.isDynamic()
                ? this.rendererCapabilities.canAttemptDynamicTemporalFrameInterpolation()
                : this.rendererCapabilities.canAttemptFixedTemporalFrameInterpolation());
    }

    public boolean canAttemptFrameInterpolationForGameplay() {
        if (!MetalFxUpscaling.isWorldFrameActive() || !this.supportsRequestedFrameInterpolation()) return false;
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.level != null && minecraft.player != null
                && minecraft.isWindowActive() && !minecraft.isPaused() && minecraft.options.enableVsync().get()
                && this.displayRefreshRateHz() >= 60
                && minecraft.getFramerateLimitTracker().getThrottleReason()
                    == FramerateLimitTracker.FramerateThrottleReason.NONE;
    }

    public int displayRefreshRateHz() {
        return com.metallum.client.renderer.interpolation.CurrentDisplayRefreshRate.query(
                this.rendererCapabilities.displayCapabilities().maximumFramesPerSecond());
    }

    public boolean temporalUpscalingActive() {
        return this.temporalScalingActive;
    }

    /** Current Temporal mode for sampler selection; never bias a non-Temporal frame. */
    TemporalScalingMode temporalMipBiasMode() {
        if (!this.temporalScalingActive) {
            return TemporalScalingMode.OFF;
        }
        TemporalScalingMode mode = MetalFxTemporalScaling.requestedMode();
        return mode.enabled() ? mode : TemporalScalingMode.OFF;
    }

    private TemporalScalingMode cachedMipBiasMode = TemporalScalingMode.OFF;
    private int cachedMipRenderWidth, cachedMipRenderHeight, cachedMipDisplayWidth, cachedMipDisplayHeight;
    private int cachedMipBiasUnits;

    int temporalMipBiasUnits() {
        TemporalScalingMode mode = this.temporalMipBiasMode();
        FrameState.Extent render = this.activeRenderExtent;
        FrameState.Extent display = this.activeDisplayExtent;
        if (render == null || display == null) return 0;
        if (mode != this.cachedMipBiasMode || render.width() != this.cachedMipRenderWidth
                || render.height() != this.cachedMipRenderHeight || display.width() != this.cachedMipDisplayWidth
                || display.height() != this.cachedMipDisplayHeight) {
            this.cachedMipBiasMode = mode;
            this.cachedMipRenderWidth = render.width();
            this.cachedMipRenderHeight = render.height();
            this.cachedMipDisplayWidth = display.width();
            this.cachedMipDisplayHeight = display.height();
            this.cachedMipBiasUnits = mode.textureMipBiasUnits(render.width(), render.height(), display.width(), display.height());
        }
        return this.cachedMipBiasUnits;
    }

    private boolean loadingWarmupPending;
    private boolean loadingWarmupAttempted;
    private boolean loadingWorkspaceReady;
    private int scenePixelFormat;

    public boolean requestLoadingWarmup() {
        if (this.loadingWarmupAttempted || !this.temporalScalingSupported || this.scenePixelFormat == 0
                || MetalFxUpscaling.isWorldFrameActive() || MetalFxUpscaling.isBenchmarkScalerOverrideActive()
                || MetalFxTemporalScaling.isRuntimeDisabled() || !MetalFxTemporalScaling.requestedMode().isDynamic()) {
            return false;
        }
        this.loadingWarmupPending = true;
        return true;
    }

    /** Only prepare the cached native workspace. Never publish a world generation during loading. */
    public void afterLoadingPresent() {
        if (!this.loadingWarmupPending) return;
        this.loadingWarmupPending = false;
        var window = Minecraft.getInstance().getWindow();
        int width = window.getWidth(), height = window.getHeight();
        if (width <= 0 || height <= 0 || MetalFxUpscaling.isWorldFrameActive()
                || !MetalFxTemporalScaling.requestedMode().isDynamic()) return;
        this.loadingWarmupAttempted = true;
        double scale = MetalFxUpscaling.outputResolution().scale(width, height);
        try {
            this.prepareDynamicTemporal(this.scenePixelFormat,
                    MetalFxRenderSettings.OutputResolution.scaledDimension(width, scale),
                    MetalFxRenderSettings.OutputResolution.scaledDimension(height, scale), "loading");
            this.loadingWorkspaceReady = true;
        } catch (RuntimeException failure) {
            Metallum.LOGGER.warn("MetalFX loading warmup failed, retrying at world admission", failure);
        }
    }

    private void prepareDynamicTemporal(int format, int width, int height, String phase) {
        long start = System.nanoTime();
        int status = MetalNativeBridge.metallum_preheat_temporal_dynamic_workspace_v2(
                this.metalDeviceHandle, format, width, height, MemorySegment.NULL);
        if (status != 1) {
            throw new IllegalStateException("Native Dynamic Temporal workspace preparation failed with status " + status);
        }
        long elapsed = System.nanoTime() - start;
        if (phase.equals("loading") || elapsed > 10_000_000L || this.activeRendererGeneration == null
                || !this.temporalScalingActive) {
            Metallum.LOGGER.info("MetalFX Temporal workspace phase={} extent={}x{} format={} elapsed_ms={}",
                    phase, width, height, format, elapsed / 1_000_000.0);
        }
    }

    /** Publishes the immutable renderer generation after output, scale and material admission. */
    public synchronized void publishRendererGenerationState(
            final int displayWidth,
            final int displayHeight
    ) {
        int safeDisplayWidth = Math.max(displayWidth, 1);
        int safeDisplayHeight = Math.max(displayHeight, 1);
        MetalFxUpscaling.Dimensions dimensions = MetalFxUpscaling.effectiveDimensions(
                safeDisplayWidth,
                safeDisplayHeight
        );
        boolean temporalActive = this.temporalScalingSupported
                && MetalFxTemporalScaling.isActive();
        TemporalScalingMode temporalMode = MetalFxTemporalScaling.requestedMode();
        boolean dynamicTemporal = temporalActive && temporalMode.isDynamic();
        boolean spatialActive = MetalFxUpscaling.isSpatialPathActive();
        if (temporalActive) {
            spatialActive = false;
        }
        FrameInterpolationPolicy.UpstreamMode interpolationUpstream = temporalActive
                ? temporalMode.isFixedPreset()
                    ? FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL
                    : FrameInterpolationPolicy.UpstreamMode.DYNAMIC_TEMPORAL
                : spatialActive
                    ? FrameInterpolationPolicy.UpstreamMode.SPATIAL
                    : FrameInterpolationPolicy.UpstreamMode.NATIVE;
        RendererGenerationKey currentKey = this.publishedRendererGeneration;
        boolean rendererGenerationStable = currentKey != null
                && (dynamicTemporal && currentKey.dynamicTemporal()
                    || (currentKey.renderWidth() == dimensions.renderWidth()
                        && currentKey.renderHeight() == dimensions.renderHeight()))
                && currentKey.displayWidth() == dimensions.displayWidth()
                && currentKey.displayHeight() == dimensions.displayHeight()
                && currentKey.framebufferWidth() == safeDisplayWidth
                && currentKey.framebufferHeight() == safeDisplayHeight
                && currentKey.spatialActive() == spatialActive
                && currentKey.temporalActive() == temporalActive;
        HdrOutputMode storageCompatibleOutput = MetallumMaterialState.resolveCompatibleOutput(
                this.hdrOutputMode
        );
        MetallumMaterialState.Admission materialAdmission = MetallumMaterialState.admission();
        long materialCoverageEpoch = materialAdmission.coverageEpoch();
        AdvancedLightingRuntime.Admission advancedAdmission = AdvancedLightingRuntime.admission();
        boolean materialStorageCompatible = MetallumMaterialState.isSceneStorageCompatible(
                storageCompatibleOutput != HdrOutputMode.SDR
        );
        boolean materialGenerationAvailable = this.requestedRenderContract == RenderContractMode.METALLUM
                && materialAdmission.active()
                && materialStorageCompatible;
        int displayRefreshHz = this.displayRefreshRateHz();
        boolean displaySyncEnabled = Minecraft.getInstance().options.enableVsync().get();
        boolean spatialFiSupported = this.rendererCapabilities.canAttemptSpatialFrameInterpolation();
        boolean benchmarkInterpolation = MetalFxUpscaling.isBenchmarkScalerOverrideActive();
        if (FrameRateProfileSmokeStimulus.enabled()) {
            MetalFxUpscaling.updateFrameRateModePolicy(displayRefreshHz, displaySyncEnabled, spatialFiSupported,
                    rendererGenerationStable, this.frameInterpolationOnGlassActive);
        }
        boolean requestedFrameInterpolation = MetalFxUpscaling.frameInterpolationRequested(
                MetalFxUpscaling.savedFrameInterpolation());
        boolean frameInterpolationIntent = MetalFxUpscaling.frameInterpolationIntent(
                MetalFxUpscaling.savedFrameInterpolation());
        boolean spatialFrameInterpolationRequested = requestedFrameInterpolation
                && spatialActive && !temporalActive;
        boolean spatialFrameInterpolationIntent = frameInterpolationIntent
                && spatialActive && !temporalActive;
        RendererConfig interpolationConfig = this.rendererConfig.withFrameInterpolation(
                frameInterpolationIntent);
        boolean spatialFrameInterpolationRendererReady = this.requestedRenderContract
                != RenderContractMode.METALLUM || materialGenerationAvailable;
        // A zero compatibility source limit means "uncapped", not zero FPS.
        // The native coordinator still validates the actual source cadence.
        double nominalRealFramesPerSecond = Math.max(displayRefreshHz / 2.0, 35.0);
        boolean workspaceSupported = benchmarkInterpolation
                ? FrameInterpolationPolicy.evaluate(interpolationConfig, this.rendererCapabilities,
                    interpolationUpstream, displaySyncEnabled, displayRefreshHz, nominalRealFramesPerSecond,
                    Set.of()).canAttemptWorkspace()
                : this.canAttemptFrameInterpolationForGameplay()
                    && FrameInterpolationPolicy.evaluateGameplayWorkspace(
                            interpolationConfig, this.rendererCapabilities, interpolationUpstream,
                            displaySyncEnabled, displayRefreshHz).canAttemptWorkspace();
        boolean retainingDynamicTemporalWorkspace = dynamicTemporal && frameInterpolationIntent && currentKey != null
                && currentKey.dynamicTemporal() && currentKey.frameInterpolationActive()
                && MetalFxUpscaling.manualFrameInterpolationRetainsWorkspace();
        boolean frameInterpolationCandidate = (requestedFrameInterpolation || retainingDynamicTemporalWorkspace)
                && workspaceSupported
                && !this.frameInterpolationRuntimeQuarantined
                && this.frameInterpolationRecovery.pauseReason() == null;
        if (!benchmarkInterpolation) {
            frameInterpolationCandidate &= !spatialActive || spatialFrameInterpolationRendererReady;
        } else if (spatialFrameInterpolationIntent) {
            boolean profileAdmissionAllowed = spatialFrameInterpolationRequested
                    && spatialFrameInterpolationRendererReady;
            AdaptiveSpatialFrameInterpolationPolicy.Mode adaptiveMode =
                    MetalFxUpscaling.updateAdaptiveSpatialFrameInterpolation(
                            true,
                            spatialFiSupported,
                            displaySyncEnabled,
                            displayRefreshHz,
                            rendererGenerationStable,
                            rendererGenerationStable && !this.frameInterpolationRuntimeQuarantined,
                            profileAdmissionAllowed
                    );
            frameInterpolationCandidate &= profileAdmissionAllowed && adaptiveMode
                    == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI;
        } else {
            if (spatialFrameInterpolationRequested) {
                frameInterpolationCandidate = false;
            }
            MetalFxUpscaling.updateAdaptiveSpatialFrameInterpolation(
                    false,
                    false,
                    displaySyncEnabled,
                    displayRefreshHz,
                    rendererGenerationStable,
                    rendererGenerationStable,
                    false
            );
        }
        DisplayOutputMode requestedOutput = resolveRendererOutputMode(storageCompatibleOutput);
        // A native menu generation can be published between the last loading frame and world
        // admission. Preserve only the newly preheated workspace, until first use or a mode change.
        boolean keepLoadingWorkspace = this.loadingWorkspaceReady && temporalMode.isDynamic()
                && !temporalActive && !spatialActive && !MetalFxTemporalScaling.isRuntimeDisabled();
        boolean sameGenerationContract = currentKey != null
                && (keepLoadingWorkspace || this.activeRendererGeneration == null
                    || !this.activeRendererGeneration.featureMask().contains(RendererFeatureMask.TEMPORAL_WARM_STANDBY))
                && !this.frameInterpolationLayerModeChanged
                && currentKey.displayWidth() == dimensions.displayWidth()
                && currentKey.displayHeight() == dimensions.displayHeight()
                && currentKey.framebufferWidth() == safeDisplayWidth
                && currentKey.framebufferHeight() == safeDisplayHeight
                && currentKey.outputMode() == requestedOutput
                && currentKey.spatialActive() == spatialActive
                && currentKey.temporalActive() == temporalActive
                && currentKey.dynamicTemporal() == dynamicTemporal
                && currentKey.frameInterpolationActive() == frameInterpolationCandidate
                && frameInterpolationCandidate == (this.frameInterpolationCoordinator != null)
                && currentKey.materialCoverageEpoch() == materialCoverageEpoch
                && currentKey.advancedAdmissionEpoch() == advancedAdmission.epoch();
        if (sameGenerationContract
                && currentKey.renderWidth() == dimensions.renderWidth()
                && currentKey.renderHeight() == dimensions.renderHeight()) {
            return;
        }
        LightingModel requestedLighting = this.requestedRenderContract == RenderContractMode.METALLUM
                && this.rendererConfig.improvedLighting()
                ? LightingModel.ADVANCED
                : LightingModel.VANILLA;
        RendererFeatureMask activeFeatures = temporalActive
                ? RendererFeatureMask.of(
                        RendererFeatureMask.TEMPORAL_UPSCALING,
                        dynamicTemporal ? RendererFeatureMask.DYNAMIC_TEMPORAL : 0L,
                        frameInterpolationCandidate ? RendererFeatureMask.FRAME_INTERPOLATION : 0L
                )
                : spatialActive
                    ? RendererFeatureMask.of(
                            RendererFeatureMask.SPATIAL_UPSCALING,
                            frameInterpolationCandidate ? RendererFeatureMask.FRAME_INTERPOLATION : 0L
                    )
                    : keepLoadingWorkspace
                        ? RendererFeatureMask.of(RendererFeatureMask.TEMPORAL_WARM_STANDBY)
                        : RendererFeatureMask.NONE;
        RendererGenerationPlanner.MaterialSceneStorage materialSceneStorage = resolveMainSceneStorage(
                HdrSceneState.isRequested(),
                MetallumMaterialState.requiresFp16Scene()
        );
        MetalCapabilities failClosedCapabilities = materialGenerationAvailable
                ? this.rendererCapabilities.withRuntimeFeature(
                        MetalCapabilities.Feature.METALLUM_MATERIAL_CONTRACT
                )
                : this.rendererCapabilities;
        MetalCapabilities generationCapabilities = failClosedCapabilities;
        if (advancedAdmission.ready()) {
            generationCapabilities = generationCapabilities.withRuntimeFeature(
                    MetalCapabilities.Feature.ADVANCED_LIGHTING
            );
        }
        RendererGenerationPlanner.Plan plan = RendererGenerationPlanner.plan(
                this.requestedRenderContract,
                requestedLighting,
                requestedOutput,
                MetalExecutorKind.METAL3,
                this.rendererConfig.lightingPreset(),
                activeFeatures,
                requestedOutput,
                generationCapabilities,
                new RendererGenerationPlanner.Extent(dimensions.renderWidth(), dimensions.renderHeight()),
                new RendererGenerationPlanner.Extent(dimensions.displayWidth(), dimensions.displayHeight()),
                this.temporalDiagnosticsActive,
                materialSceneStorage,
                HdrSemanticState.isRequested()
        );
        if (!plan.manifest().executable()) {
            throw new IllegalStateException("Non-executable renderer generation passed admission");
        }

        // A drawable owner must be retired before allocating or changing
        // resources for a known new generation. A failed drain preserves the
        // published generation and its active bridge for the next attempt.
        if (!sameGenerationContract && this.frameInterpolationCoordinator != null) {
            this.replaceFrameInterpolationCoordinator(null);
        }

        TemporalDiagnosticResources nextDiagnosticResources = null;
        // Temporal consumes motion/reactive inputs regardless of the optional
        // diagnostic view. Spatial + FI takes the same safe depth/motion path
        // but allocates no reactive mask.
        if (this.temporalDiagnosticsActive || temporalActive
                || (spatialActive && frameInterpolationCandidate)) {
            try {
                // MetalFX Temporal's dynamic-resolution API requires fixed
                // physical input textures. Keep the diagnostic ring at the
                // display extent and let the native pass write only the active
                // low-resolution rectangle. Fixed Temporal presets and the
                // standalone diagnostic retain their exact render extent.
                int temporalInputWidth = dynamicTemporal
                        ? dimensions.displayWidth()
                        : dimensions.renderWidth();
                int temporalInputHeight = dynamicTemporal
                        ? dimensions.displayHeight()
                        : dimensions.renderHeight();
                boolean needsReactiveMask = this.temporalDiagnosticsActive || temporalActive;
                nextDiagnosticResources = this.acquireTemporalDiagnosticResources(
                        this, temporalInputWidth, temporalInputHeight, needsReactiveMask
                );
            } catch (RuntimeException exception) {
                if (temporalActive) {
                    MetalFxTemporalScaling.disableRuntimeAfterFailure(exception);
                    this.temporalScalingActive = false;
                    this.publishRendererGenerationState(safeDisplayWidth, safeDisplayHeight);
                    return;
                }
                this.temporalDiagnosticsActive = false;
                if (!this.temporalDiagnosticFailureLogged) {
                    this.temporalDiagnosticFailureLogged = true;
                    Metallum.LOGGER.warn(
                            "Temporal diagnostic resource ring creation failed; continuing with the normal renderer path",
                            exception
                    );
                }
                plan = RendererGenerationPlanner.plan(
                        this.requestedRenderContract,
                        requestedLighting,
                        requestedOutput,
                        MetalExecutorKind.METAL3,
                        this.rendererConfig.lightingPreset(),
                        activeFeatures,
                        requestedOutput,
                        generationCapabilities,
                        new RendererGenerationPlanner.Extent(dimensions.renderWidth(), dimensions.renderHeight()),
                        new RendererGenerationPlanner.Extent(dimensions.displayWidth(), dimensions.displayHeight()),
                        false,
                        materialSceneStorage,
                        HdrSemanticState.isRequested()
                );
            }
        } else {
            this.clearTemporalDiagnosticResourceCache();
        }

        RendererGenerationConfig previousGeneration = this.activeRendererGeneration;
        RendererGenerationConfig resolved = plan.resolution().config();
        RendererGenerationManifest manifest = plan.manifest();
        FrameState.ResourceBytes resourceBytes = resourceBytes(manifest);
        if (dynamicTemporal && !sameGenerationContract) {
            try {
                this.prepareDynamicTemporal(temporalSourcePixelFormat(manifest),
                        dimensions.displayWidth(), dimensions.displayHeight(), "world");
            } catch (RuntimeException exception) {
                MetalFxTemporalScaling.disableRuntimeAfterFailure(exception);
                this.temporalScalingActive = false;
                this.publishRendererGenerationState(safeDisplayWidth, safeDisplayHeight);
                return;
            }
        }
        long plannedLightingGeneration = this.lightingGenerationId;
        if (previousGeneration == null
                || previousGeneration.lightingModel() != resolved.lightingModel()) {
            plannedLightingGeneration = Math.addExact(plannedLightingGeneration, 1L);
        }
        AdvancedLightingGpuResources nextAdvancedResources = null;
        SunShadowGpuResources nextSunShadowResources = null;
        VoxelOccupancyGpuResources nextVoxelResources = null;
        LocalVoxelShadowGpuResources nextLocalVoxelShadowResources = null;
        if (resolved.lightingModel() == LightingModel.ADVANCED) {
            AdvancedLightingLayout.Budget lightingBudget = AdvancedLightingLayout.forGeneration(
                    resolved.lightingPreset(),
                    dimensions.renderWidth(),
                    dimensions.renderHeight()
            );
            try {
                if (this.advancedLightingResources != null
                        && this.advancedLightingResources.generation() == plannedLightingGeneration
                        && this.advancedLightingResources.budget().equals(lightingBudget)) {
                    nextAdvancedResources = this.advancedLightingResources;
                } else {
                    nextAdvancedResources = AdvancedLightingGpuResources.create(
                            this.metalDeviceHandle,
                            plannedLightingGeneration,
                            lightingBudget
                    );
                }
                SunShadowLayout.Budget shadowBudget = SunShadowLayout.forPreset(
                        resolved.lightingPreset()
                );
                if (this.sunShadowResources != null
                        && this.sunShadowResources.generation() == plannedLightingGeneration
                        && this.sunShadowResources.budget().equals(shadowBudget)) {
                    nextSunShadowResources = this.sunShadowResources;
                } else {
                    nextSunShadowResources = SunShadowGpuResources.create(
                            this,
                            plannedLightingGeneration,
                            shadowBudget
                    );
                }
                LocalVoxelShadowLayout.Budget localShadowBudget =
                        LocalVoxelShadowLayout.forPreset(resolved.lightingPreset());
                if (this.localVoxelShadowResources != null
                        && this.localVoxelShadowResources.generation()
                        == plannedLightingGeneration
                        && this.localVoxelShadowResources.budget().equals(localShadowBudget)
                        && this.localVoxelShadowResources.hasSignedMetalLabPacketTail()
                                == com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()) {
                    nextLocalVoxelShadowResources = this.localVoxelShadowResources;
                } else {
                    nextLocalVoxelShadowResources = LocalVoxelShadowGpuResources.create(
                            this,
                            plannedLightingGeneration,
                            localShadowBudget
                    );
                }
                try {
                    this.resetVoxelFailureForGeneration(
                            Math.addExact(this.rendererGenerationId, 1L),
                            plannedLightingGeneration
                    );
                    VoxelClipmapLayout.Budget voxelBudget = VoxelClipmapLayout.forPreset(
                            voxelPreset(resolved.lightingPreset())
                    );
                    VoxelClipmapSnapshot voxelSnapshot = VoxelClipmapController.global().snapshot();
                    if (this.voxelOccupancyResources != null
                            && (voxelSnapshot == null
                            ? this.voxelOccupancyResources.matchesGenerationAndBudget(
                                    plannedLightingGeneration, voxelBudget)
                            : this.voxelOccupancyResources.matches(
                                    plannedLightingGeneration, voxelBudget, voxelSnapshot))) {
                        nextVoxelResources = this.voxelOccupancyResources;
                    } else {
                        nextVoxelResources = VoxelOccupancyGpuResources.create(
                                this.metalDeviceHandle,
                                plannedLightingGeneration,
                                voxelBudget,
                                voxelSnapshot
                        );
                    }
                } catch (RuntimeException exception) {
                    if (nextVoxelResources != null
                            && nextVoxelResources != this.voxelOccupancyResources) {
                        nextVoxelResources.close();
                    }
                    nextVoxelResources = null;
                    this.suppressVoxelRetryForGeneration(
                            Math.addExact(this.rendererGenerationId, 1L),
                            plannedLightingGeneration,
                            "L5 voxel context creation failed; retaining the established L3/L4 generation",
                            exception
                    );
                }
            } catch (RuntimeException exception) {
                if (nextLocalVoxelShadowResources != null
                        && nextLocalVoxelShadowResources != this.localVoxelShadowResources) {
                    nextLocalVoxelShadowResources.close();
                }
                nextLocalVoxelShadowResources = null;
                if (nextVoxelResources != null
                        && nextVoxelResources != this.voxelOccupancyResources) {
                    nextVoxelResources.close();
                }
                nextVoxelResources = null;
                if (nextSunShadowResources != null
                        && nextSunShadowResources != this.sunShadowResources) {
                    nextSunShadowResources.close();
                }
                nextSunShadowResources = null;
                if (nextAdvancedResources != null
                        && nextAdvancedResources != this.advancedLightingResources) {
                    nextAdvancedResources.close();
                }
                nextAdvancedResources = null;
                AdvancedLightingRuntime.reportNativeAdmission(
                        false,
                        "Advanced lighting L3-L6 generation creation failed"
                );
                Metallum.LOGGER.warn(
                        "Advanced Lighting generation allocation failed; preserving METALLUM + VANILLA lighting",
                        exception
                );
                plan = RendererGenerationPlanner.plan(
                        this.requestedRenderContract,
                        requestedLighting,
                        requestedOutput,
                        MetalExecutorKind.METAL3,
                        this.rendererConfig.lightingPreset(),
                        activeFeatures,
                        requestedOutput,
                        failClosedCapabilities,
                        new RendererGenerationPlanner.Extent(
                                dimensions.renderWidth(), dimensions.renderHeight()),
                        new RendererGenerationPlanner.Extent(
                                dimensions.displayWidth(), dimensions.displayHeight()),
                        this.temporalDiagnosticsActive,
                        materialSceneStorage,
                        HdrSemanticState.isRequested()
                );
                resolved = plan.resolution().config();
                manifest = plan.manifest();
                resourceBytes = resourceBytes(manifest);
                plannedLightingGeneration = this.lightingGenerationId;
                if (previousGeneration == null
                        || previousGeneration.lightingModel() != resolved.lightingModel()) {
                    plannedLightingGeneration = Math.addExact(plannedLightingGeneration, 1L);
                }
            }
        }

        long committedAdvancedAdmissionEpoch = advancedAdmission.epoch();
        if (resolved.lightingModel() == LightingModel.ADVANCED
                && !AdvancedLightingRuntime.tryAdmitGeneration(
                        committedAdvancedAdmissionEpoch,
                        true
                )) {
            if (nextAdvancedResources != null
                    && nextAdvancedResources != this.advancedLightingResources) {
                nextAdvancedResources.close();
            }
            if (nextSunShadowResources != null
                    && nextSunShadowResources != this.sunShadowResources) {
                nextSunShadowResources.close();
            }
            if (nextVoxelResources != null
                    && nextVoxelResources != this.voxelOccupancyResources) {
                nextVoxelResources.close();
            }
            if (nextLocalVoxelShadowResources != null
                    && nextLocalVoxelShadowResources != this.localVoxelShadowResources) {
                nextLocalVoxelShadowResources.close();
            }
            nextAdvancedResources = null;
            nextSunShadowResources = null;
            nextVoxelResources = null;
            nextLocalVoxelShadowResources = null;
            plan = RendererGenerationPlanner.plan(
                    this.requestedRenderContract,
                    requestedLighting,
                    requestedOutput,
                    MetalExecutorKind.METAL3,
                    this.rendererConfig.lightingPreset(),
                    activeFeatures,
                    requestedOutput,
                    failClosedCapabilities,
                    new RendererGenerationPlanner.Extent(
                            dimensions.renderWidth(), dimensions.renderHeight()),
                    new RendererGenerationPlanner.Extent(
                            dimensions.displayWidth(), dimensions.displayHeight()),
                    this.temporalDiagnosticsActive,
                    materialSceneStorage,
                    HdrSemanticState.isRequested()
            );
            resolved = plan.resolution().config();
            manifest = plan.manifest();
            resourceBytes = resourceBytes(manifest);
            plannedLightingGeneration = this.lightingGenerationId;
            if (previousGeneration == null
                    || previousGeneration.lightingModel() != resolved.lightingModel()) {
                plannedLightingGeneration = Math.addExact(plannedLightingGeneration, 1L);
            }
            if (resolved.lightingModel() != LightingModel.VANILLA) {
                throw new IllegalStateException("Fail-closed Advanced admission did not resolve Vanilla");
            }
        }
        if (resolved.lightingModel() == LightingModel.VANILLA) {
            AdvancedLightingRuntime.admitGeneration(false);
            VoxelClipmapController.global().clear();
        }

        // A Dynamic Temporal scale step only changes the active input rectangle.
        // The renderer and presenter keep their generation identity and histories.
        boolean renderScaleOnly = dynamicTemporal && sameGenerationContract
                && previousGeneration != null
                && previousGeneration.renderContractMode() == resolved.renderContractMode()
                && previousGeneration.lightingModel() == resolved.lightingModel()
                && previousGeneration.lightingPreset() == resolved.lightingPreset()
                && previousGeneration.featureMask().equals(resolved.featureMask());
        long nextGeneration = renderScaleOnly ? this.rendererGenerationId
                : Math.addExact(this.rendererGenerationId, 1L);
        NativeFrameInterpolationCoordinator nextFrameInterpolationCoordinator =
                renderScaleOnly ? this.frameInterpolationCoordinator : null;
        if (!renderScaleOnly && activeFeatures.contains(RendererFeatureMask.FRAME_INTERPOLATION)) {
            // Both coordinators configure CAMetalLayer.maximumDrawableCount.
            // Drain and release the old owner before constructing the next
            // immutable extent/profile workspace; otherwise an old release
            // could restore the layer pool underneath the new owner.
            if (this.frameInterpolationCoordinator != null) {
                this.replaceFrameInterpolationCoordinator(null);
            }
            MTLPixelFormat interpolationPixelFormat = temporalSourcePixelFormat(manifest) == (int) MTLPixelFormat.RGBA16Float.value
                    ? MTLPixelFormat.RGBA16Float
                    : MTLPixelFormat.RGBA8Unorm;
            try {
                nextFrameInterpolationCoordinator = NativeFrameInterpolationCoordinator.create(
                        this.metalDeviceHandle,
                        this.metalLayer,
                        dynamicTemporal ? dimensions.displayWidth() : dimensions.renderWidth(),
                        dynamicTemporal ? dimensions.displayHeight() : dimensions.renderHeight(),
                        dimensions.displayWidth(),
                        dimensions.displayHeight(),
                        interpolationPixelFormat,
                        nextGeneration,
                        spatialActive ? NativeFrameInterpolationCoordinator.Inputs.SPATIAL
                                : dynamicTemporal
                                        ? NativeFrameInterpolationCoordinator.Inputs.DYNAMIC_TEMPORAL
                                        : NativeFrameInterpolationCoordinator.Inputs.LINKED_TEMPORAL
                ).orElse(null);
            } catch (RuntimeException exception) {
                Metallum.LOGGER.warn(
                        "Frame Interpolation workspace preflight failed; preserving the single-real-frame presenter",
                        exception
                );
            }
            if (nextFrameInterpolationCoordinator != null) {
                FrameInterpolationRuntimeStatus preflightStatus =
                        FrameInterpolationRuntimeStatus.fromPackedNative(
                                nextFrameInterpolationCoordinator.runtimeStatusPacked(),
                                this.frameInterpolationSessionId
                        );
                if (preflightStatus.state()
                        == FrameInterpolationRuntimeStatus.State.UNAVAILABLE) {
                    try {
                        nextFrameInterpolationCoordinator.close();
                    } catch (RuntimeException exception) {
                        Metallum.LOGGER.warn(
                                "Failed to release an unavailable FI workspace during preflight",
                                exception
                        );
                    } finally {
                        nextFrameInterpolationCoordinator = null;
                    }
                    this.quarantineFrameInterpolation(preflightStatus.reason());
                }
            }
            if (nextFrameInterpolationCoordinator == null) {
                if (!this.frameInterpolationRuntimeQuarantined) {
                    this.quarantineFrameInterpolation(
                            FrameInterpolationRuntimeStatus.Reason.NATIVE_FACTORY_UNAVAILABLE
                    );
                }
                frameInterpolationCandidate = false;
                activeFeatures = activeFeatures.without(RendererFeatureMask.FRAME_INTERPOLATION);
                plan = RendererGenerationPlanner.plan(
                        this.requestedRenderContract,
                        requestedLighting,
                        requestedOutput,
                        MetalExecutorKind.METAL3,
                        this.rendererConfig.lightingPreset(),
                        activeFeatures,
                        requestedOutput,
                        generationCapabilities,
                        new RendererGenerationPlanner.Extent(
                                dimensions.renderWidth(), dimensions.renderHeight()),
                        new RendererGenerationPlanner.Extent(
                                dimensions.displayWidth(), dimensions.displayHeight()),
                        this.temporalDiagnosticsActive,
                        materialSceneStorage,
                        HdrSemanticState.isRequested()
                );
                resolved = plan.resolution().config();
                manifest = plan.manifest();
                resourceBytes = resourceBytes(manifest);
                plannedLightingGeneration = this.lightingGenerationId;
                if (previousGeneration == null
                        || previousGeneration.lightingModel() != resolved.lightingModel()) {
                    plannedLightingGeneration = Math.addExact(plannedLightingGeneration, 1L);
                }
                Metallum.LOGGER.warn(
                        "Frame Interpolation requested but native {} workspace is unavailable; using real frames",
                        interpolationUpstream
                );
            }
        }
        long nextRenderContractGeneration = this.renderContractGenerationId;
        if (previousGeneration == null
                || previousGeneration.renderContractMode() != resolved.renderContractMode()) {
            nextRenderContractGeneration = Math.addExact(nextRenderContractGeneration, 1L);
        }
        long nextLightingGeneration = this.lightingGenerationId;
        if (previousGeneration == null
                || previousGeneration.lightingModel() != resolved.lightingModel()) {
            nextLightingGeneration = Math.addExact(nextLightingGeneration, 1L);
        }
        if (nextLightingGeneration != plannedLightingGeneration) {
            if (nextAdvancedResources != null
                    && nextAdvancedResources != this.advancedLightingResources) {
                nextAdvancedResources.close();
            }
            if (nextSunShadowResources != null
                    && nextSunShadowResources != this.sunShadowResources) {
                nextSunShadowResources.close();
            }
            if (nextVoxelResources != null
                    && nextVoxelResources != this.voxelOccupancyResources) {
                nextVoxelResources.close();
            }
            if (nextLocalVoxelShadowResources != null
                    && nextLocalVoxelShadowResources != this.localVoxelShadowResources) {
                nextLocalVoxelShadowResources.close();
            }
            throw new IllegalStateException("Advanced lighting generation prediction diverged");
        }
        long nextOutputGeneration = this.outputGenerationId;
        if (previousGeneration == null || previousGeneration.outputMode() != resolved.outputMode()) {
            nextOutputGeneration = Math.addExact(nextOutputGeneration, 1L);
        }

        this.replaceFrameInterpolationCoordinator(nextFrameInterpolationCoordinator);
        this.rendererGenerationId = nextGeneration;
        this.renderContractGenerationId = nextRenderContractGeneration;
        this.lightingGenerationId = nextLightingGeneration;
        this.outputGenerationId = nextOutputGeneration;
        this.temporalScalingActive = temporalActive;
        this.activeRendererGeneration = resolved;
        this.loadingWorkspaceReady = keepLoadingWorkspace;
        this.scenePixelFormat = temporalSourcePixelFormat(manifest);
        MetallumMaterialState.publishGeneration(
                resolved.renderContractMode() == RenderContractMode.METALLUM
        );
        if (!usesLegacyHdrSemanticAttachment(resolved.renderContractMode(), resolved.outputMode())) {
            this.releaseLegacyHdrGenerationResources();
        }
        this.activeRendererResourceBytes = resourceBytes;
        AdvancedLightingGpuResources previousAdvancedResources = this.advancedLightingResources;
        SunShadowGpuResources previousSunShadowResources = this.sunShadowResources;
        VoxelOccupancyGpuResources previousVoxelResources = this.voxelOccupancyResources;
        LocalVoxelShadowGpuResources previousLocalVoxelShadowResources =
                this.localVoxelShadowResources;
        this.advancedLightingResources = nextAdvancedResources;
        this.sunShadowResources = nextSunShadowResources;
        this.voxelOccupancyResources = nextVoxelResources;
        this.localVoxelShadowResources = nextLocalVoxelShadowResources;
        this.resetVoxelFailureForGeneration(nextGeneration, nextLightingGeneration);
        if (previousVoxelResources != nextVoxelResources) {
            this.observedVoxelNativeRejections = 0L;
            this.resetVoxelDebugChecksumState();
        }
        this.advancedLightingFrameReady = false;
        this.advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
        if (previousAdvancedResources != null
                && previousAdvancedResources != nextAdvancedResources) {
            previousAdvancedResources.close();
        }
        if (previousSunShadowResources != null
                && previousSunShadowResources != nextSunShadowResources) {
            previousSunShadowResources.close();
        }
        if (previousVoxelResources != null
                && previousVoxelResources != nextVoxelResources) {
            previousVoxelResources.close();
        }
        if (previousLocalVoxelShadowResources != null
                && previousLocalVoxelShadowResources != nextLocalVoxelShadowResources) {
            previousLocalVoxelShadowResources.close();
        }
        this.activeRenderExtent = new FrameState.Extent(
                dimensions.renderWidth(), dimensions.renderHeight()
        );
        this.activeDisplayExtent = new FrameState.Extent(
                dimensions.displayWidth(), dimensions.displayHeight()
        );
        if (this.temporalDiagnosticResources != nextDiagnosticResources) {
            this.l8ReactiveMaskClearedSubmitIndex = Long.MIN_VALUE;
            this.l8ReactiveMaskTouchedSubmitIndex = Long.MIN_VALUE;
        }
        this.temporalDiagnosticResources = nextDiagnosticResources;
        RendererGenerationKey key = new RendererGenerationKey(
                dimensions.renderWidth(),
                dimensions.renderHeight(),
                dimensions.displayWidth(),
                dimensions.displayHeight(),
                safeDisplayWidth,
                safeDisplayHeight,
                requestedOutput,
                spatialActive,
                temporalActive,
                dynamicTemporal,
                nextFrameInterpolationCoordinator != null,
                materialCoverageEpoch,
                committedAdvancedAdmissionEpoch
        );
        this.publishedRendererGeneration = key;
        this.frameInterpolationLayerModeChanged = false;
        RendererAdmissionLogState admissionLogState = new RendererAdmissionLogState(
                plan.resolution().rejectionReasons(),
                resolved.renderContractMode(),
                resolved.lightingModel(),
                resolved.outputMode(),
                spatialActive,
                temporalActive,
                nextFrameInterpolationCoordinator != null
        );
        if (!admissionLogState.equals(this.loggedRendererAdmission)) {
            this.loggedRendererAdmission = admissionLogState;
            if (plan.resolution().fellBack()) {
                Metallum.LOGGER.warn(
                        "Renderer generation request resolved with fallback {}: contract={}, lighting={}, output={}, upscale={}, interpolation={}",
                        plan.resolution().rejectionReasons(),
                        resolved.renderContractMode(),
                        resolved.lightingModel(),
                        resolved.outputMode(),
                        temporalActive ? "TEMPORAL" : spatialActive ? "SPATIAL" : "NATIVE",
                        nextFrameInterpolationCoordinator == null ? "OFF" : interpolationUpstream
                );
            } else {
                Metallum.LOGGER.info(
                        "Renderer generation admitted: contract={}, lighting={}, output={}, upscale={}, interpolation={}",
                        resolved.renderContractMode(),
                        resolved.lightingModel(),
                        resolved.outputMode(),
                        temporalActive ? "TEMPORAL" : spatialActive ? "SPATIAL" : "NATIVE",
                        nextFrameInterpolationCoordinator == null ? "OFF" : interpolationUpstream
                );
            }
        }
        if (requestedFrameInterpolation && !this.frameInterpolationAdmissionLogged) {
            this.frameInterpolationAdmissionLogged = true;
            if (nextFrameInterpolationCoordinator == null) {
                Metallum.LOGGER.warn(
                        "Frame Interpolation request is inactive: upstream={}, workspace_supported={}, reason={}",
                        interpolationUpstream, workspaceSupported, this.frameInterpolationRuntimeStatus().reason()
                );
            } else {
                Metallum.LOGGER.info(
                        "Frame Interpolation admitted for {} generation {}; generated frames remain disposable",
                        interpolationUpstream, nextGeneration
                );
            }
        }
    }

    public FrameStateTracker frameStateTracker() {
        return this.frameStateTracker;
    }

    public boolean temporalDiagnosticsActive() {
        return this.temporalDiagnosticsConfigured || this.temporalDiagnosticsActive;
    }

    public boolean temporalInputsActive() {
        RendererGenerationConfig generation = this.activeRendererGeneration;
        boolean spatialInterpolation = generation != null
                && generation.featureMask().contains(RendererFeatureMask.SPATIAL_UPSCALING)
                && generation.featureMask().contains(RendererFeatureMask.FRAME_INTERPOLATION);
        // Spatial + FI uses the same pre-UI depth/motion producer, but does
        // not depend on a Temporal scaler or its history.
        return this.temporalScalingActive || this.temporalDiagnosticsActive || spatialInterpolation;
    }

    public EntityTransformTracker entityTransformTracker() {
        return this.entityTransformTracker;
    }

    private static final String AMBIENT_SPECIALIZATION_ENV =
            System.getenv("METALLUM_BENCHMARK_AMBIENT_TERRAIN_SPECIALIZATION");

    /** Zero-sky terrain specialization is restricted to the celestial environment contract. */
    public boolean isCelestialTerrainEnvironmentActive() {
        return this.activeEnvironmentProfile == EnvironmentDescriptor.Profile.CELESTIAL;
    }

    public boolean isAmbientOnlyTerrainSpecializationActive() {
        String override = System.getProperty("metallum.benchmark.ambientTerrainSpecialization");
        if (override == null || override.isBlank()) {
            override = AMBIENT_SPECIALIZATION_ENV;
        }
        if ("full".equalsIgnoreCase(override)) {
            return false;
        }
        return this.activeEnvironmentProfile == EnvironmentDescriptor.Profile.AMBIENT_ONLY;
    }

    /** Publishes one final world-camera snapshot into its reusable in-flight ABI slot. */
    private int publishNativeFrameState(final FrameState frame) {
        final boolean stableGeometry = this.geometryReflectionResources != null
                && GeometryReflectionRuntime.pagedTerrainEnabled() && GeometryReflectionRuntime.active()
                && frame.worldIdentity() != 0L && frame.outputMode() == DisplayOutputMode.HDR
                && frame.lightingModel() == LightingModel.ADVANCED
                && frame.featureMask().contains(RendererFeatureMask.SPATIAL_UPSCALING)
                && !frame.featureMask().contains(RendererFeatureMask.FRAME_INTERPOLATION);
        return MetalNativeBridge.publishFrameState(this.frameStatePackets.encode(frame), stableGeometry);
    }

    public synchronized FrameState publishFrameState(
            final FrameCapture capture, final float cloudRain, final float cloudLightningFlash
    ) {
        Objects.requireNonNull(capture, "capture");
        // A frozen-reflection layout change closes PSOs and, by design, drains the current
        // command buffer.  It must happen before this method snapshots the submit index for
        // L4; doing it lazily from the shadow/reflection terrain pass would advance that index
        // after SunShadowRenderer has captured its frame and force Advanced Lighting to fail
        // closed for the rest of the session.
        this.refreshTerrainSpecialization();
        this.lodSky = capture.cloudShadow();
        this.lodEnvironment = capture.environment() == null ? EnvironmentDescriptor.NONE : capture.environment();
        this.activeEnvironmentProfile = capture.environment() != null
                ? capture.environment().profile()
                : EnvironmentDescriptor.Profile.CELESTIAL;
        RendererGenerationConfig generation = this.activeRendererGeneration;
        RendererGenerationKey generationKey = this.publishedRendererGeneration;
        FrameState.Extent renderExtent = this.activeRenderExtent;
        FrameState.Extent displayExtent = this.activeDisplayExtent;
        if (generation == null || generationKey == null
                || renderExtent == null || displayExtent == null) {
            throw new IllegalStateException("Renderer generation must be admitted before FrameState publication");
        }
        if (generation.lightingModel() == LightingModel.ADVANCED
                && !AdvancedLightingRuntime.isActive()) {
            this.publishedRendererGeneration = null;
            this.publishRendererGenerationState(generationKey.framebufferWidth(), generationKey.framebufferHeight());
            generation = this.activeRendererGeneration;
            generationKey = this.publishedRendererGeneration;
            renderExtent = this.activeRenderExtent;
            displayExtent = this.activeDisplayExtent;
            if (generation == null || generationKey == null
                    || renderExtent == null || displayExtent == null
                    || (generation.lightingModel() == LightingModel.ADVANCED
                    && !AdvancedLightingRuntime.isActive())) {
                throw new IllegalStateException(
                        "Advanced admission was lost before a fail-closed frame could be published"
                );
            }
        }
        if (generation.lightingModel() == LightingModel.ADVANCED
                && AdvancedLightingRuntime.isActive()) {
            this.detectAsyncVoxelFailure();
            this.refreshVoxelOccupancyResources(generation);
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        int cloudStyle = CloudAppearanceShader.pack(VisualStyleRuntime.activeClouds());
        if ((cloudStyle != 0 || this.lodEnvironment.medium() == EnvironmentDescriptor.Medium.WATER)
                && capture.cloudShadow().enabled() && this.cloudAppearanceResources == null) {
            this.cloudAppearanceResources = new CloudAppearanceGpuResources(this);
        }
        if (this.cloudAppearanceResources != null) {
            this.cloudAppearanceResources.prepare(
                    submitIndex, capture.cloudShadow(), capture.environment(), cloudStyle,
                    cloudRain, cloudLightningFlash);
        }
        this.advancedLightingFrameReady = false;
        this.advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
        AdvancedLightingGpuResources lightingResources = this.advancedLightingResources;
        SunShadowGpuResources shadowResources = this.sunShadowResources;
        VoxelOccupancyGpuResources voxelResources = this.voxelOccupancyResources;
        LocalVoxelShadowGpuResources localShadowResources =
                this.localVoxelShadowResources;
        VoxelClipmapController voxelController = VoxelClipmapController.global();
        LightFrameSnapshot lightSnapshot = null;
        FrameState.AdvancedLightingWork advancedWork = FrameState.AdvancedLightingWork.NONE;
        if (generation.lightingModel() == LightingModel.ADVANCED
                && AdvancedLightingRuntime.isActive()
                && retainsL3L4AfterVoxelFailure(lightingResources != null, shadowResources != null)
                && localShadowResources != null) {
            long lightSnapshotStart = AdvancedLightRegistry.benchmarkTelemetryEnabled()
                    ? System.nanoTime()
                    : 0L;
            DirectLightFrustum lightView = DirectLightFrustum.from(capture);
            lightSnapshot = AdvancedLightRegistry.global().snapshotForFrameIfHealthy(
                    lightView,
                    lightingResources.budget().maxLights(),
                    advancedLightingAdmissionLimit(generation.lightingPreset()),
                    this.denseStaticLights
            );
            if (lightSnapshot == null) {
                this.denseStaticLights.resetDistantVisibility();
            }
            if (lightSnapshot != null && lightSnapshotStart != 0L) {
                AdvancedLightRegistry.global().recordBenchmarkFrameTelemetry(
                        lightSnapshot,
                        System.nanoTime() - lightSnapshotStart
                );
            }
            if (lightSnapshot == null) {
                this.publishedRendererGeneration = null;
                this.publishRendererGenerationState(generationKey.framebufferWidth(), generationKey.framebufferHeight());
                generation = this.activeRendererGeneration;
                generationKey = this.publishedRendererGeneration;
                renderExtent = this.activeRenderExtent;
                displayExtent = this.activeDisplayExtent;
                lightingResources = null;
                if (generation == null || generationKey == null
                        || renderExtent == null || displayExtent == null
                        || generation.lightingModel() == LightingModel.ADVANCED) {
                    throw new IllegalStateException(
                            "Unhealthy Advanced registry did not resolve a fail-closed frame"
                    );
                }
            } else {
                advancedWork = advancedLightingWork(
                        lightSnapshot.lights().size(),
                        shadowResources.budget().cascadeCount(),
                        capture.environment().sunShadowEligible(),
                        localShadowResources.budget()
                );
            }
        } else if (generation.lightingModel() == LightingModel.ADVANCED) {
            AdvancedLightingRuntime.reportNativeAdmission(
                    false,
                    "active Advanced generation lost its native context"
            );
            this.publishedRendererGeneration = null;
        }
        FrameState candidate = new FrameState(
                generation.featureMask().contains(RendererFeatureMask.TEMPORAL_UPSCALING)
                        ? FrameContract.temporalProductionV1()
                        : FrameContract.temporalPreparationV1(),
                0L,
                this.rendererGenerationId,
                0L,
                this.renderContractGenerationId,
                this.lightingGenerationId,
                this.outputGenerationId,
                generation.renderContractMode(),
                generation.lightingModel(),
                generation.outputMode(),
                generation.lightingPreset(),
                generation.featureMask(),
                generation.executorKind(),
                generation.frameResourceContractVersion(),
                this.activeRendererResourceBytes,
                advancedWork,
                capture.transforms(),
                capture.transforms(),
                renderExtent,
                displayExtent,
                1.0,
                1.0,
                FrameState.JitterOffset.ZERO,
                Set.of(),
                submitIndex,
                (int) (submitIndex % FrameStatePacketRing.SLOT_COUNT),
                capture.deltaSeconds(),
                capture.nearPlane(),
                capture.farPlane(),
                capture.cameraPosition(),
                capture.cameraPosition(),
                capture.worldIdentity(),
                capture.dimensionIdentity(),
                this.hdrCurrentHeadroom,
                Math.max(
                        this.hdrCurrentHeadroom,
                        this.rendererCapabilities.displayCapabilities().potentialHeadroom()
                )
        );
        FrameState published = this.frameStateTracker.prepare(
                candidate,
                TemporalResetEvents.consume()
        );
        VoxelUploadBatch voxelBatch = null;
        VoxelOccupancyGpuResources.FrameUpload voxelUpload = null;
        boolean voxelUploadAttemptedThisFrame = false;
        if (lightSnapshot != null && voxelResources != null) {
            voxelBatch = voxelController.leaseUploadBatch(published.frameId());
            if (voxelBatch != null) {
                try {
                    VoxelClipmapSnapshot uploadClipmap = voxelController.snapshot();
                    voxelUpload = voxelResources.encode(
                            voxelBatch, uploadClipmap, published
                    );
                    published = published.withAdvancedLightingWork(withVoxelWork(
                            published.advancedLightingWork(),
                            voxelUpload.patchCount(),
                            voxelUpload.uploadBytes()
                    ));
                } catch (RuntimeException exception) {
                    voxelController.retryUploadBatch(voxelBatch.batchId());
                    voxelBatch = null;
                    Metallum.LOGGER.warn(
                            "L5 voxel batch became stale before native submission; retaining L3/L4",
                            exception
                    );
                }
            }
        }
        int status = this.publishNativeFrameState(published);
        if (status != 1) {
            if (voxelBatch != null) {
                voxelController.retryUploadBatch(voxelBatch.batchId());
            }
            throw new IllegalStateException("Native FrameState v3 admission failed with status " + status);
        }
        if (lightSnapshot != null && lightingResources != null) {
            int lightingStatus;
            try {
                AdvancedLightingGpuResources.FrameUpload upload = lightingResources.encode(
                        lightSnapshot,
                        published,
                        this.activeEnvironmentProfile == EnvironmentDescriptor.Profile.AMBIENT_ONLY
                );
                lightingStatus = this.commandEncoder.encodeAdvancedLighting(
                        lightingResources,
                        upload
                );
            } catch (RuntimeException exception) {
                lightingStatus = Integer.MIN_VALUE;
                Metallum.LOGGER.warn(
                        "Advanced Lighting frame upload failed; using Vanilla lighting for this frame",
                        exception
                );
            }
            if (lightingStatus == AdvancedLightingGpuResources.STATUS_OK) {
                if (voxelBatch != null && voxelUpload != null && voxelResources != null) {
                    int voxelStatus;
                    try {
                        voxelUploadAttemptedThisFrame = true;
                        voxelStatus = this.commandEncoder.encodeVoxelOccupancy(
                                voxelResources,
                                voxelUpload
                        );
                    } catch (RuntimeException exception) {
                        voxelStatus = Integer.MIN_VALUE;
                        Metallum.LOGGER.warn(
                                "L5 voxel upload failed; retaining the established L3/L4 frame",
                                exception
                        );
                    }
                    if (voxelStatus == VoxelOccupancyGpuResources.STATUS_OK) {
                        shadowResources.invalidateVoxelBatch(voxelBatch);
                        if (VoxelPreviewSettings.get().mode() != VoxelPreviewMode.OFF) {
                            VoxelPreviewMirror.global().acknowledge(voxelBatch);
                        }
                        voxelController.completeUploadBatch(voxelBatch.batchId());
                        voxelBatch = null;
                        this.acknowledgeVoxelNativeRejection(voxelResources);
                        this.voxelTransientBusyLogged = false;
                    } else {
                        AdvancedLightingRuntime.reportBenchmarkFrameFallback(
                                "L5 voxel upload was not active for Advanced frame: status " + voxelStatus
                        );
                        voxelController.retryUploadBatch(voxelBatch.batchId());
                        voxelBatch = null;
                        published = published.withAdvancedLightingWork(advancedWork);
                        int voxelFallbackStatus = this.publishNativeFrameState(published);
                        if (voxelFallbackStatus != 1) {
                            throw new IllegalStateException(
                                    "Native L5 fallback FrameState failed with status "
                                            + voxelFallbackStatus
                            );
                        }
                        if (voxelStatus == VoxelOccupancyGpuResources.STATUS_RING_SLOT_BUSY) {
                            this.acknowledgeVoxelNativeRejection(voxelResources);
                            if (!this.voxelTransientBusyLogged) {
                                this.voxelTransientBusyLogged = true;
                                Metallum.LOGGER.warn(
                                        "L5 voxel upload ring was busy; its batch was requeued without disabling L3/L4"
                                );
                            }
                        } else {
                            this.disableVoxelOccupancy(
                                    "native L5 voxel upload failed with status " + voxelStatus,
                                    null
                            );
                        }
                    }
                }
                GiSemanticTransportFieldView transportField = this.giTransportCoordinator == null
                        || !GiTransportRuntime.isPopulationRequested()
                        ? null : GiSemanticController.global().activeTransportField();
                GiTransportRuntime.reportSemanticSourceReady(transportField != null);
                if (GiTransportRuntime.isPopulationRequested()
                        && this.giTransportCoordinator != null && !this.giTransportDisabled) {
                    try {
                        boolean accepted = this.giTransportCoordinator.hasAcceptedEpoch();
                        int transportStatus;
                        if (accepted) {
                            if (GiTransportRuntime.isDebugPreviewRequested()) {
                                transportStatus = this.giTransportCoordinator
                                        .pollFrozenFrame(submitIndex);
                            } else {
                                GiDirectSourceCoordinator.TransportSourceIdentity observedSource =
                                        this.giTransportCoordinator.submittedSourceIdentity();
                                if (observedSource != null
                                        && !this.giDirectSourceCoordinator
                                        .transportSourceIdentityStillCurrent(
                                                observedSource,
                                                capture.giEnvironment(),
                                                AdvancedLightRegistry.global()
                                        )) {
                                    observedSource = null;
                                }
                                transportStatus = this.giTransportCoordinator.observeFrame(
                                        transportField, observedSource, submitIndex
                                );
                            }
                        } else {
                            GiDirectSourceCoordinator.TransportSource transportSource =
                                    this.giDirectSourceCoordinator == null
                                            ? null
                                            : this.giDirectSourceCoordinator.transportSource();
                            GiTransportRuntime.reportSourceReady(transportSource != null);
                            if (transportField != null && transportSource != null
                                    && GiTransportRuntime.isSubmissionAllowed()) {
                                transportStatus = this.commandEncoder.encodeGiTransport(
                                        this.giTransportCoordinator,
                                        transportField,
                                        transportSource,
                                        submitIndex
                                );
                            } else {
                                transportStatus = GiTransportCoordinator.STATUS_INPUT_NOT_READY;
                            }
                        }
                        if (transportStatus == GiTransportGpuResources.STATUS_STALE) {
                            if (!accepted && GiTransportRuntime.isDebugPreviewRequested()) {
                                this.giTransportFailureLogged = false;
                            } else {
                                this.giTransportDisabled = true;
                                GiTransportRuntime.reportInvalid(
                                        accepted
                                                ? "frozen G3/G2 source drifted"
                                                : "G3/G2 handoff raced before G4 admission"
                                );
                                if (!this.giTransportFailureLogged) {
                                    this.giTransportFailureLogged = true;
                                    Metallum.LOGGER.warn(
                                            "G4 frozen transport input became stale; retaining the private field without rebuilding"
                                    );
                                }
                            }
                        } else if (transportStatus == GiTransportGpuResources.STATUS_OK
                                || transportStatus == GiTransportCoordinator.STATUS_NO_WORK
                                || transportStatus == GiTransportCoordinator.STATUS_INPUT_NOT_READY
                                || transportStatus == GiTransportGpuResources.STATUS_BUSY) {
                            this.giTransportFailureLogged = false;
                        } else {
                            this.giTransportDisabled = true;
                            GiTransportRuntime.reportInvalid(
                                    "native transport status " + transportStatus
                            );
                            if (!this.giTransportFailureLogged) {
                                this.giTransportFailureLogged = true;
                                Metallum.LOGGER.warn(
                                        "G4 frozen transport failed with status {}; disabling further one-shot work",
                                        transportStatus
                                );
                            }
                        }
                        if (this.giTransportCoordinator.isFrozen()
                                && !this.giTransportAdmissionLogged) {
                            GiTransportGpuResources.Stats transportStats =
                                    this.giTransportCoordinator.nativeStats();
                            GiDirectSourceGpuResources.Stats sourceStats =
                                    this.giDirectSourceCoordinator.nativeStats();
                            GiDirectDirtyQueue.Telemetry queue =
                                    this.giDirectSourceCoordinator.queueTelemetry();
                            if (transportStats == null || sourceStats == null) {
                                GiTransportRuntime.reportInvalid(
                                        "READY transport telemetry disappeared"
                                );
                            } else {
                                boolean cleanBenchmarkPopulation =
                                        !GiTransportRuntime.isBenchmarkActive()
                                                || (queue.queued()
                                                == GiDirectSourceLayout.TOTAL_BRICKS
                                                && queue.completed()
                                                == GiDirectSourceLayout.TOTAL_BRICKS
                                                && queue.discarded() == 0L
                                                && queue.pending() == 0
                                                && sourceStats.directInjectDispatches()
                                                == GiDirectSourceLayout.TOTAL_BRICKS
                                                && sourceStats.geometryApplyDispatches()
                                                == GiDirectSourceLayout.TOTAL_BRICKS
                                                && sourceStats.fullVolumeRebuilds() == 1L
                                                && sourceStats.staleRejects() == 0L
                                                && sourceStats.rejectedCount() == 0L
                                                && transportStats.transportDispatches() == 1L
                                                && transportStats.fullVolumeBuilds() == 1L
                                                && transportStats.validSurfaceCount() > 0L
                                                && transportStats.staleRejects() == 0L
                                                && transportStats.rejectedCount() == 0L);
                                if (!cleanBenchmarkPopulation) {
                                    GiTransportRuntime.reportInvalid(
                                            "G4 READY telemetry is not a clean single population"
                                    );
                                } else {
                                    GiTransportRuntime.reportResolvedReady(transportStats);
                                }
                                if (GiTransportRuntime.isResolvedReady()) {
                                    this.giTransportAdmissionLogged = true;
                                    Metallum.LOGGER.info(
                                            "METALLUM_BENCHMARK EVENT=GI_G4_ADMISSION "
                                                    + "requested=g4_transport resolved=g4_transport "
                                                    + "contract=3 state=READY phase={} presented_frame={} "
                                                    + "resources=11 passes=4 dirty={}/{}/{}/{} "
                                                    + "injection_dispatches={} full_volume_rebuilds={} "
                                                    + "transport_dispatches={} field_epoch=1 "
                                                    + "stale={} rejected={} status=PASS "
                                                    + "field_only=true receiver=false image_binding=false",
                                            GiTransportRuntime.isBenchmarkWarmup()
                                                    ? "WARMUP" : "DIAGNOSTIC",
                                            submitIndex,
                                            queue.queued(), queue.completed(),
                                            queue.discarded(), queue.pending(),
                                            sourceStats.directInjectDispatches(),
                                            sourceStats.fullVolumeRebuilds(),
                                            transportStats.transportDispatches(),
                                            transportStats.staleRejects(),
                                            transportStats.rejectedCount()
                                    );
                                }
                            }
                        }
                        if (GiTransportRuntime.isResolvedReady()
                                && GiTransportRuntime.isDebugPreviewRequested()
                                && GiTransportRuntime.debugCapture() == null) {
                            GiTransportGpuResources.Capture debugCapture =
                                    this.giTransportCoordinator.pollDebugCapture();
                            if (debugCapture != null) {
                                GiTransportRuntime.reportDebugCapture(debugCapture);
                            }
                        }
                    } catch (RuntimeException exception) {
                        this.giTransportDisabled = true;
                        GiTransportRuntime.reportInvalid("G4 runtime exception");
                        if (!this.giTransportFailureLogged) {
                            this.giTransportFailureLogged = true;
                            Metallum.LOGGER.warn(
                                    "G4 frozen transport failed; disabling further one-shot work",
                                    exception
                            );
                        }
                    }
                }
                // G4 latches one frozen G3 generation. G6 instead keeps the same bounded
                // scheduler alive and advances it no more than once per world/source tick.
                if ((GiTransportRuntime.isPopulationRequested() || GiLiveRuntime.isOperational())
                        && this.giDirectSourceCoordinator != null
                        && (this.giTransportCoordinator == null
                        || !this.giTransportCoordinator.hasAcceptedEpoch()
                        || GiLiveRuntime.isOperational())) {
                    try {
                        boolean preparationAllowed = !GiTransportRuntime.isRequested()
                                || (GiTransportRuntime.isSourcePreparationAllowed()
                                && !GiTransportRuntime.isInvalid());
                        AdvancedLightRegistry liveRegistry = AdvancedLightRegistry.global();
                        Object liveWorldIdentity = preparationAllowed
                                ? liveRegistry.activeWorldIdentityForGi() : null;
                        GiSemanticDirectFieldView directField = liveWorldIdentity == null
                                ? null : GiSemanticController.global().directField(
                                        liveWorldIdentity
                                );
                        if (directField != null) {
                            LightWorldToken liveLightWorld = GiLiveRuntime.isOperational()
                                    ? liveRegistry.activeWorldTokenForGi(
                                            liveWorldIdentity,
                                            directField.world().dimensionId()
                                    ) : null;
                            GiDynamicSourceSnapshot liveDynamic = GiLiveRuntime.isOperational()
                                    && liveLightWorld != null
                                    ? GiLiveRuntime.dynamicSources(liveLightWorld) : null;
                            long publicationTick = liveDynamic == null ? -1L
                                    : GiLiveRuntime.dynamicSourceTick(liveDynamic);
                            // submitIndex is the authoritative renderer tick. It advances once per
                            // real rendered submit, while generated MetalFX presents cannot spend
                            // another G3/G6 brick budget and a frozen game tick cannot starve it.
                            long liveSourceTick = publicationTick < 0L ? -1L : submitIndex;
                            int directStatus;
                            if (GiLiveRuntime.isOperational()) {
                                directStatus = liveDynamic == null || liveSourceTick < 0L
                                        || !capture.giEnvironmentReady()
                                        ? GiDirectSourceCoordinator.STATUS_INPUT_NOT_READY
                                        : this.commandEncoder.encodeGiDirectSource(
                                                this.giDirectSourceCoordinator,
                                                directField,
                                                capture.giEnvironment(),
                                                liveDynamic,
                                                liveSourceTick
                                        );
                            } else {
                                directStatus = this.commandEncoder.encodeGiDirectSource(
                                        this.giDirectSourceCoordinator,
                                        directField,
                                        capture.giEnvironment(),
                                        submitIndex
                                );
                            }
                            if (directStatus
                                    == GiDirectSourceCoordinator.STATUS_FROZEN_INPUT_DRIFT) {
                                GiTransportRuntime.reportInvalid(
                                        "frozen G3 preparation tuple drifted"
                                );
                            } else if (directStatus
                                    == GiDirectSourceCoordinator.STATUS_FROZEN_PREPARATION_RESTARTED) {
                                this.giDirectSourceRestartCount++;
                                long nowNanos = System.nanoTime();
                                if (nowNanos - this.giDirectSourceRestartLogNanos
                                        >= 2_000_000_000L) {
                                    this.giDirectSourceRestartLogNanos = nowNanos;
                                    Metallum.LOGGER.info(
                                            "[GI_G3] interactive preparation retry #{} after {} drift",
                                            this.giDirectSourceRestartCount,
                                            this.giDirectSourceCoordinator
                                                    .frozenPreparationRestartReason()
                                    );
                                }
                                this.giDirectSourceFailureLogged = false;
                            } else if (directStatus == GiDirectSourceGpuResources.STATUS_OK
                                    || directStatus == GiDirectSourceCoordinator.STATUS_NO_WORK
                                    || directStatus == GiDirectSourceCoordinator.STATUS_INPUT_NOT_READY
                                    || directStatus == GiDirectSourceGpuResources.STATUS_BUSY) {
                                this.giDirectSourceFailureLogged = false;
                            } else {
                                if (GiTransportRuntime.isRequested()) {
                                    GiTransportRuntime.reportInvalid(
                                            "G3 native status " + directStatus
                                    );
                                }
                                if (GiLiveRuntime.isRequested()) {
                                    GiLiveRuntime.reportInvalid(
                                            "G3 native status " + directStatus
                                    );
                                }
                                if (!this.giDirectSourceFailureLogged) {
                                    this.giDirectSourceFailureLogged = true;
                                    Metallum.LOGGER.warn(
                                            "G3 direct-source batch was rejected with status {}; retaining its private prior field",
                                            directStatus
                                    );
                                }
                            }
                            if (GiTransportRuntime.isDebugPreviewRequested()
                                    && directStatus
                                    == GiDirectSourceCoordinator.STATUS_INPUT_NOT_READY) {
                                long nowNanos = System.nanoTime();
                                if (nowNanos - this.giDirectSourceDebugLogNanos
                                        >= 5_000_000_000L) {
                                    this.giDirectSourceDebugLogNanos = nowNanos;
                                    GiDirectSourceCoordinator.FrozenPreparationDebugState debug =
                                            this.giDirectSourceCoordinator
                                                    .frozenPreparationDebugState(nowNanos);
                                    Metallum.LOGGER.info(
                                            "[GI_G3] interactive preparation waiting: "
                                                    + "observed={} committed={} reason={} changes={} "
                                                    + "settled_ms={} clipmap={} palette={} content={}",
                                            debug.tupleObserved(), debug.committed(),
                                            debug.changeReason(), debug.changeCount(),
                                            debug.settledMillis(), debug.clipmapGeneration(),
                                            debug.paletteGeneration(), debug.contentGeneration()
                                    );
                                }
                            }
                        }
                    } catch (RuntimeException exception) {
                        if (GiTransportRuntime.isRequested()) {
                            GiTransportRuntime.reportInvalid("G3 runtime exception");
                        }
                        if (GiLiveRuntime.isRequested()) {
                            GiLiveRuntime.reportInvalid("G3 runtime exception");
                        }
                        if (!this.giDirectSourceFailureLogged) {
                            this.giDirectSourceFailureLogged = true;
                            Metallum.LOGGER.warn(
                                    "G3 direct-source update failed; retaining its private prior field",
                                    exception
                            );
                        }
                    }
                }
                // Re-prove the live tuple every submit. A world unload, dimension switch,
                // missing dynamic snapshot, or terminal G3/G6 error must bind native zero even
                // if an older epoch still has completed atlas coverage.
                this.giLiveFrameCompatible = false;
                if (GiLiveRuntime.isRequested() && this.giLiveCoordinator != null
                        && GiLiveRuntime.admissionState()
                        != GiLiveRuntime.AdmissionState.INVALID) {
                    try {
                        AdvancedLightRegistry liveRegistry = AdvancedLightRegistry.global();
                        Object liveWorldIdentity = liveRegistry.activeWorldIdentityForGi();
                        GiSemanticTransportFieldView liveField = liveWorldIdentity == null
                                ? null : GiSemanticController.global().transportField(
                                        liveWorldIdentity
                                );
                        LightWorldToken liveLightWorld = liveField == null ? null
                                : liveRegistry.activeWorldTokenForGi(
                                        liveWorldIdentity, liveField.world().dimensionId()
                                );
                        GiDynamicSourceSnapshot liveDynamic = liveLightWorld == null ? null
                                : GiLiveRuntime.dynamicSources(liveLightWorld);
                        long publicationTick = liveDynamic == null ? -1L
                                : GiLiveRuntime.dynamicSourceTick(liveDynamic);
                        long liveSourceTick = publicationTick < 0L ? -1L : submitIndex;
                        if (liveField != null && liveDynamic != null && liveSourceTick >= 0L
                                && capture.giEnvironmentReady()) {
                            int liveStatus = this.commandEncoder.encodeGiLive(
                                    this.giLiveCoordinator,
                                    liveField,
                                    liveDynamic,
                                    capture.giEnvironment(),
                                    liveSourceTick,
                                    submitIndex
                            );
                            if (liveStatus == GiLiveLayout.STATUS_OK
                                    || liveStatus == GiLiveCoordinator.STATUS_NO_WORK
                                    || liveStatus == GiLiveCoordinator.STATUS_RETAINED_HISTORY
                                    || liveStatus == GiLiveCoordinator.STATUS_RECOVERY_COOLDOWN
                                    || liveStatus == GiLiveCoordinator.STATUS_INPUT_NOT_READY
                                    || liveStatus == GiLiveLayout.STATUS_BUSY) {
                                this.giLiveFailureLogged = false;
                                // INPUT_NOT_READY can precede G6's observation/invalidation when
                                // the attached G3 environment identity has not been admitted yet
                                // (notably on world/dimension/resource reset). It is recoverable,
                                // but it cannot authorize an older atlas for this frame.
                                this.giLiveFrameCompatible = liveStatus
                                        != GiLiveCoordinator.STATUS_INPUT_NOT_READY
                                        && liveStatus
                                        != GiLiveCoordinator.STATUS_RECOVERY_COOLDOWN;
                            } else {
                                GiLiveRuntime.reportInvalid(
                                        "native G6 status " + liveStatus
                                );
                                if (!this.giLiveFailureLogged) {
                                    this.giLiveFailureLogged = true;
                                    Metallum.LOGGER.warn(
                                            "G6 live transport failed with status {}; "
                                                    + "receiver remains on exact zero fallback",
                                            liveStatus
                                    );
                                }
                            }
                        }
                    } catch (RuntimeException exception) {
                        GiLiveRuntime.reportInvalid("G6 runtime exception");
                        if (!this.giLiveFailureLogged) {
                            this.giLiveFailureLogged = true;
                            Metallum.LOGGER.warn(
                                    "G6 live update failed; receiver remains on exact zero fallback",
                                    exception
                            );
                        }
                    }
                }
                try {
                    if (shadowResources == null || localShadowResources == null) {
                        throw new IllegalStateException("L4/L6 shadow resources disappeared");
                    }
                    if (this.cloudShadowResources != null) {
                        this.cloudShadowResources.update(capture.cloudShadow(), this.cloudShadowSource);
                    }
                    shadowResources.encode(capture.environment(), published, capture.cloudShadow(), cloudStyle,
                            this.waterStarResources != null);
                    voxelResources = this.voxelOccupancyResources;
                    VoxelClipmapSnapshot localVoxelSnapshot = voxelController.snapshot();
                    boolean dynamicShadows = RendererConfig.load().dynamicShadows();
                    EntityShadowProxySnapshot proxySnapshot = !dynamicShadows || lightSnapshot.world() == null
                            ? null
                            : EntityShadowProxyRegistry.global().snapshot(
                                    lightSnapshot.world(), localShadowResources.budget().maxEntityProxies()
                            );
                    LocalVoxelShadowGpuResources.PreparedFrame localPrepared =
                            localShadowResources.encode(
                                    published,
                                    voxelResources,
                                    localVoxelSnapshot,
                                    proxySnapshot,
                                    lightSnapshot,
                                    dynamicShadows
                            );
                    localPrepared = localShadowResources.uploadPending(this.commandEncoder);
                    this.l6PreparedForPendingSource = localPrepared;
                    if (L6DynamicShadowBenchmarkTelemetry.isActive()
                            && (submitIndex + 1L) % 300L == 0L) {
                        Metallum.LOGGER.info(
                                "METALLUM_L6_DYNAMIC candidates={} selected={} dropped={} held={} dispatches={} rays={} ready={} fallback={} coverage_miss={} static_to_dynamic={} dynamic_to_static={} failures={} pages_bytes={}",
                                localPrepared.dynamicCandidates(),
                                localPrepared.dynamicSelected(),
                                localPrepared.dynamicDropped(),
                                localPrepared.heldAdmitted(),
                                localPrepared.dynamicDispatches(),
                                localPrepared.dynamicRays(),
                                localPrepared.dynamicReady(),
                                localPrepared.dynamicFallback(),
                                localPrepared.dynamicCoverageMisses(),
                                localPrepared.staticToDynamicTransitions(),
                                localPrepared.dynamicToStaticTransitions(),
                                localPrepared.dynamicAsyncFailures(),
                                localPrepared.dynamicPageBytes()
                        );
                    }
                    if (MetalGpuTiming.isReportEnabled()
                            && (submitIndex + 1L) % 300L == 0L) {
                        LocalVoxelShadowGpuResources.DescriptorEdgeCoverage edgeCoverage =
                                localShadowResources.descriptorEdgeCoverage();
                        Metallum.LOGGER.info(
                                "L6 local shadows: active={}, descriptors={}/snapshot={}, READY={}, STALE={}, APPROXIMATE={}, BUILDING={}, FAIL_CLOSED={}, cachedEdges=8:{}/16:{}/32:{}/64:{}, cacheCovered={}, coverageLimited={}, residents={}, pendingBuilds={}, pendingUploads={} ({} bytes), capacityBlocked={}, capacityWaitSkips={}, retryBackoff={}, uploads={} ({} bytes), proxies={}/{}, maxSteps={}, dynamic={}/{}/{} candidates/selected/dropped, held={}, dispatches={}, rays={}, ready={}, fallback={}, coverageMiss={}, transitions={}->{}, failures={}, pages={} bytes",
                                localPrepared.active(),
                                localPrepared.descriptorLights(),
                                lightSnapshot.lights().size(),
                                localPrepared.readyLights(),
                                localPrepared.staleLights(),
                                localPrepared.approximateDirectLights(),
                                localPrepared.buildingLights(),
                                localPrepared.failClosedLights(),
                                edgeCoverage.edge8(),
                                edgeCoverage.edge16(),
                                edgeCoverage.edge32(),
                                edgeCoverage.edge64(),
                                localPrepared.cacheCoveredLights(),
                                localPrepared.coverageLimitedLights(),
                                localPrepared.residentPages(),
                                localPrepared.pendingBuilds(),
                                localPrepared.pendingUploads(),
                                localPrepared.pendingPayloadBytes(),
                                localPrepared.capacityBlockedLights(),
                                localShadowResources.capacityWaitSkips(),
                                localPrepared.retryBackoffLights(),
                                localPrepared.cacheUploads(),
                                localPrepared.cacheUploadBytes(),
                                localPrepared.proxyCount(),
                                localShadowResources.budget().maxEntityProxies(),
                                localShadowResources.budget().maxSteps(),
                                localPrepared.dynamicCandidates(),
                                localPrepared.dynamicSelected(),
                                localPrepared.dynamicDropped(),
                                localPrepared.heldAdmitted(),
                                localPrepared.dynamicDispatches(),
                                localPrepared.dynamicRays(),
                                localPrepared.dynamicReady(),
                                localPrepared.dynamicFallback(),
                                localPrepared.dynamicCoverageMisses(),
                                localPrepared.staticToDynamicTransitions(),
                                localPrepared.dynamicToStaticTransitions(),
                                localPrepared.dynamicAsyncFailures(),
                                localPrepared.dynamicPageBytes()
                        );
                    }
                    this.advancedLightingFrameSubmitIndex = submitIndex;
                    this.advancedLightingFrameReady = shadowResources.isReady(submitIndex);
                    AdvancedLightingRuntime.reportFrameHealth(
                            this.rendererGenerationId,
                            submitIndex,
                            lightingResources != null,
                            voxelResources != null,
                            localPrepared.active()
                    );
                    this.advancedLightingTransientFallbackLogged = false;
                    if (shouldScheduleVoxelDebugChecksum(
                            this.rendererConfig.voxelDebugChecksum(),
                            generation.lightingModel(),
                            voxelResources != null,
                            this.advancedLightingFrameReady,
                            voxelUploadAttemptedThisFrame,
                            this.voxelDebugChecksumRuntimeDisabled,
                            submitIndex,
                            this.lastVoxelDebugChecksumSubmitIndex
                    )) {
                        int debugStatus;
                        try {
                            debugStatus = this.commandEncoder.encodeVoxelDebugChecksum(
                                    voxelResources,
                                    0,
                                    published.inFlightSlot()
                            );
                        } catch (RuntimeException exception) {
                            debugStatus = Integer.MIN_VALUE;
                            if (!this.voxelDebugChecksumFailureLogged) {
                                this.voxelDebugChecksumFailureLogged = true;
                                Metallum.LOGGER.warn(
                                        "L5 GPU checksum diagnostic failed; disabling only the diagnostic",
                                        exception
                                );
                            }
                        }
                        if (debugStatus == VoxelOccupancyGpuResources.STATUS_OK) {
                            this.lastVoxelDebugChecksumSubmitIndex = submitIndex;
                            this.voxelDebugChecksumFailureLogged = false;
                        } else if (debugStatus
                                != VoxelOccupancyGpuResources.STATUS_RING_SLOT_BUSY) {
                            this.voxelDebugChecksumRuntimeDisabled = true;
                            if (!this.voxelDebugChecksumFailureLogged) {
                                this.voxelDebugChecksumFailureLogged = true;
                                Metallum.LOGGER.warn(
                                        "L5 GPU checksum diagnostic returned status {}; disabling only the diagnostic",
                                        debugStatus
                                );
                            }
                        }
                    }
                } catch (RuntimeException exception) {
                    lightingStatus = Integer.MIN_VALUE;
                    this.advancedLightingFrameReady = false;
                    this.advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
                    AdvancedLightingRuntime.reportBenchmarkFrameFallback(
                            "L4/L6 Advanced frame preparation failed"
                    );
                    Metallum.LOGGER.warn(
                            "L4/L6 shadow frame preparation failed; using Vanilla lighting for this frame",
                            exception
                    );
                }
            }
            if (lightingStatus != AdvancedLightingGpuResources.STATUS_OK) {
                if (voxelBatch != null) {
                    voxelController.retryUploadBatch(voxelBatch.batchId());
                    voxelBatch = null;
                }
                this.advancedLightingFrameReady = false;
                this.advancedLightingFrameSubmitIndex = Long.MIN_VALUE;
                AdvancedLightingRuntime.reportBenchmarkFrameFallback(
                        "Advanced frame upload fell back with status " + lightingStatus
                );
                FrameState fallback = published.withAdvancedLightingWork(
                        FrameState.AdvancedLightingWork.NONE
                );
                int fallbackStatus = this.publishNativeFrameState(fallback);
                if (fallbackStatus != 1) {
                    throw new IllegalStateException(
                            "Native Advanced-lighting fallback FrameState failed with status "
                                    + fallbackStatus
                    );
                }
                published = fallback;
                if (lightingStatus == AdvancedLightingGpuResources.STATUS_RING_SLOT_BUSY) {
                    if (!this.advancedLightingTransientFallbackLogged) {
                        this.advancedLightingTransientFallbackLogged = true;
                        Metallum.LOGGER.warn(
                                "Advanced Lighting upload ring was busy; the affected frame uses Vanilla lighting"
                        );
                    }
                } else {
                    AdvancedLightingRuntime.reportNativeAdmission(
                            false,
                            "native Advanced lighting frame upload failed with status "
                                    + lightingStatus
                    );
                    this.publishedRendererGeneration = null;
                    Metallum.LOGGER.warn(
                            "Advanced Lighting native upload rejected status {}; preserving METALLUM + VANILLA lighting",
                            lightingStatus
                    );
                }
            }
        }
        this.frameStateTracker.commit(published);
        if (this.entityVelocityPackets != null) {
            this.entityTransformTracker.stepFrame(published.frameId(), published.worldIdentity(), published.dimensionIdentity());
        }
        this.godRayLocalSourceFrame = this.prepareGodRayLocalSourceFrame(
                published, lightSnapshot, voxelResources, voxelController
        );
        this.heatHaze.prepare(published.submitIndex(), lightSnapshot);
        return published;
    }

    /** Encodes typed Temporal inputs between world depth completion and the UI depth clear. */
    public synchronized void encodeTemporalDiagnostics(final GpuTexture depthTexture) {
        this.temporalInputsEncodedSubmitIndex = Long.MIN_VALUE;
        this.temporalInputsEncodedFrameId = Long.MIN_VALUE;
        TemporalDiagnosticResources resources = this.temporalDiagnosticResources;
        if (!this.temporalInputsActive() || resources == null) {
            if (this.entityVelocityPackets != null) EntityVelocityDrawRecorder.getInstance().clearFrame();
            return;
        }
        if (!(depthTexture instanceof MetalGpuTexture depth)
                || depth.getFormat() != GpuFormat.D32_FLOAT) {
            this.disableTemporalInputs("main depth is not a Metal D32Float texture", null);
            if (this.entityVelocityPackets != null) EntityVelocityDrawRecorder.getInstance().clearFrame();
            return;
        }
        int slot = (int) (this.commandEncoder.currentSubmitIndex() % FrameStatePacketRing.SLOT_COUNT);
        int status = this.commandEncoder.encodeTemporalDiagnostics(depth, resources.pair(slot));
        if (status < 0) {
            this.disableTemporalInputs("native temporal-input pass failed with status " + status, null);
        } else {
            FrameState temporalFrame = this.frameStateTracker.previous();
            if (status == 1 && temporalFrame != null
                    && temporalFrame.submitIndex() == this.commandEncoder.currentSubmitIndex()) {
                this.temporalInputsEncodedSubmitIndex = this.commandEncoder.currentSubmitIndex();
                this.temporalInputsEncodedFrameId = temporalFrame.frameId();
            }
            if (this.entityVelocityPackets == null) return;
            EntityVelocityDrawRecorder recorder = EntityVelocityDrawRecorder.getInstance();
            int packetCount = recorder.encodeInto(this.entityVelocityPackets, slot);
            if (packetCount > 0) {
                this.commandEncoder.encodeEntityVelocityReplay(
                        depth,
                        resources.pair(slot),
                        this.entityVelocityPackets.packetBuffer(slot, packetCount),
                        packetCount
                );
            }
        }
        if (this.entityVelocityPackets != null) EntityVelocityDrawRecorder.getInstance().clearFrame();
    }

    /**
     * Acquires a fixed physical Temporal input ring without touching the
     * current ring. Dynamic Temporal keys this by display extent so changing
     * the active DRS content rectangle performs no Java-side allocation.
     * Native releases remain deferred through each texture's Metal destruction
     * queue, so an LRU eviction cannot race in-flight work.
     */
    private TemporalDiagnosticResources acquireTemporalDiagnosticResources(
            final MetalDevice device,
            final int width,
            final int height,
            final boolean needsReactiveMask
    ) {
        TemporalDiagnosticResourceKey key = new TemporalDiagnosticResourceKey(
                width, height, needsReactiveMask
        );
        TemporalDiagnosticResources cached = this.temporalDiagnosticResourceCache.get(key);
        if (cached != null) {
            return cached;
        }
        TemporalDiagnosticResources created = TemporalDiagnosticResources.create(
                device, width, height, needsReactiveMask
        );
        this.temporalDiagnosticResourceCache.put(key, created);
        while (this.temporalDiagnosticResourceCache.size() > TEMPORAL_DIAGNOSTIC_CACHE_CAPACITY) {
            Iterator<TemporalDiagnosticResources> iterator =
                    this.temporalDiagnosticResourceCache.values().iterator();
            TemporalDiagnosticResources evicted = iterator.next();
            iterator.remove();
            evicted.close();
        }
        return created;
    }

    /** Clears every cached Temporal extent when Temporal itself is no longer admitted. */
    private void clearTemporalDiagnosticResourceCache() {
        for (TemporalDiagnosticResources resources : this.temporalDiagnosticResourceCache.values()) {
            resources.close();
        }
        this.temporalDiagnosticResourceCache.clear();
        this.temporalDiagnosticResources = null;
        this.l8ReactiveMaskClearedSubmitIndex = Long.MIN_VALUE;
        this.l8ReactiveMaskTouchedSubmitIndex = Long.MIN_VALUE;
        this.temporalInputsEncodedSubmitIndex = Long.MIN_VALUE;
        this.temporalInputsEncodedFrameId = Long.MIN_VALUE;
    }

    private void disableTemporalInputs(final String reason, @Nullable final Throwable exception) {
        if (this.temporalScalingActive) {
            this.temporalScalingActive = false;
            MetalFxTemporalScaling.disableRuntimeAfterFailure(
                    exception == null ? new IllegalStateException(reason) : exception
            );
        }
        this.temporalDiagnosticsActive = false;
        this.clearTemporalDiagnosticResourceCache();
        this.publishedRendererGeneration = null;
        if (!this.temporalDiagnosticFailureLogged) {
            this.temporalDiagnosticFailureLogged = true;
            if (exception == null) {
                Metallum.LOGGER.warn("Temporal diagnostics disabled: {}", reason);
            } else {
                Metallum.LOGGER.warn("Temporal diagnostics disabled: {}", reason, exception);
            }
        }
    }

    public HdrOutputMode hdrOutputMode() {
        return this.hdrOutputMode;
    }

    public void updateHdrConfig(HdrConfig newConfig) {
        this.hdrConfig = newConfig;
        newConfig.save();
    }

    /** Updates the in-memory HDR/bloom config for live preview without writing to disk. */
    public void previewHdrConfig(HdrConfig newConfig) {
        if (newConfig != null) {
            this.hdrConfig = newConfig;
        }
    }

    /** Updates the live color grading & 3D LUT state synced on the render thread without shader recompilation. */
    public void previewColorGrading(final ColorGradingProfile grading) {
        this.previewColorGrading = grading;
    }

    /** Synchronizes color grading uniforms and 3D LUT texture onto the Metal device on the render thread. */
    void syncColorGradingOnRenderThread() {
        var override = this.previewColorGrading;
        var active = override != null
                ? override
                : VisualStyleRuntime.activeResolvedColorGrading();
        if (active == null) {
            active = ColorGradingProfile.DEFAULTS;
        }
        if (!active.equals(this.syncedColorGrading)) {
            int status = MetalNativeBridge.metallum_set_post_process_config_v1(
                    this.metalDeviceHandle,
                    active.tonemapOperator().nativeId(),
                    active.exposureEv(),
                    active.autoExposureEnabled(),
                    active.autoExposureMinEv(),
                    active.autoExposureMaxEv(),
                    active.autoExposureSpeed(),
                    active.contrast(),
                    active.saturation(),
                    active.vibrance(),
                    active.whiteBalanceTemp(),
                    active.whiteBalanceTint(),
                    active.vignetteStrength(),
                    active.lutStrength()
            );
            if (status == 1) {
                this.syncedColorGrading = active;
            }
        }
        if (!active.hasLut()) {
            if (this.syncedLutCacheKey != 0L) {
                if (MetalNativeBridge.metallum_select_cached_lut_3d_v1(this.metalDeviceHandle, 0L) == 1) {
                    this.syncedLutCacheKey = 0L;
                }
            }
            return;
        }
        var lutOpt = LutRegistry.global().find(active.lutId());
        if (lutOpt.isEmpty()) {
            if (this.syncedLutCacheKey != 0L) {
                if (MetalNativeBridge.metallum_select_cached_lut_3d_v1(this.metalDeviceHandle, 0L) == 1) {
                    this.syncedLutCacheKey = 0L;
                }
            }
            return;
        }
        var lut = lutOpt.get();
        long key = lut.cacheKey();
        if (key == this.syncedLutCacheKey) {
            return;
        }
        int selected = MetalNativeBridge.metallum_select_cached_lut_3d_v1(this.metalDeviceHandle, key);
        if (selected == 1) {
            this.syncedLutCacheKey = key;
            return;
        }
        int uploaded = MetalNativeBridge.metallum_upload_lut_3d_v1(
                this.metalDeviceHandle,
                key,
                lut.size(),
                lut.rgbDataCopy(),
                lut.domainMinR(),
                lut.domainMinG(),
                lut.domainMinB(),
                lut.domainMaxR(),
                lut.domainMaxG(),
                lut.domainMaxB()
        );
        if (uploaded == 1) {
            this.syncedLutCacheKey = key;
        }
    }

    /** Ensures a 3D LUT is cached in native GPU memory for preview split-screen without mutating active world LUT selection. */
    public long ensurePreviewLutCachedOnRenderThread(@Nullable final String lutId) {
        RenderSystem.assertOnRenderThread();
        if (lutId == null || lutId.isBlank() || ColorGradingProfile.LUT_NONE.equalsIgnoreCase(lutId)) {
            return 0L;
        }
        var lutOpt = LutRegistry.global().find(lutId);
        if (lutOpt.isEmpty()) {
            return 0L;
        }
        var lut = lutOpt.get();
        long key = lut.cacheKey();
        if (key == 0L) {
            return 0L;
        }
        if (MetalNativeBridge.metallum_is_lut_3d_cached_v1(this.metalDeviceHandle, key) == 1) {
            return key;
        }
        int cached = MetalNativeBridge.metallum_cache_lut_3d_v1(
                this.metalDeviceHandle,
                key,
                lut.size(),
                lut.rgbDataCopy(),
                lut.domainMinR(),
                lut.domainMinG(),
                lut.domainMinB(),
                lut.domainMaxR(),
                lut.domainMaxG(),
                lut.domainMaxB()
        );
        return cached == 1 ? key : 0L;
    }

    /** Encodes GPU-to-GPU 3D voxel diorama style preview directly into {@code targetTexture} on the active command buffer. */
    public boolean renderStylePreviewOnRenderThread(
            final GpuTexture targetTexture,
            final MemorySegment uniforms,
            final int uniformsLength,
            final long baseLutKey,
            final long draftLutKey,
            @Nullable final GpuTexture blockAtlas,
            @Nullable final MemorySegment atlasRects,
            final int atlasRectsLength
    ) {
        RenderSystem.assertOnRenderThread();
        if (!(targetTexture instanceof MetalGpuTexture metalTex) || metalTex.isClosed() || uniforms == null) {
            return false;
        }
        MetalGpuTexture metalAtlas = blockAtlas instanceof MetalGpuTexture tex ? tex : null;
        return this.commandEncoder.encodeStylePreview(
                metalTex, uniforms, uniformsLength, baseLutKey, draftLutKey,
                metalAtlas, atlasRects, atlasRectsLength
        );
    }

    /** Captures a clean GPU-to-GPU 16:9 crop of the world frame into {@code destinationTexture} prior to menu blur. */
    public boolean captureLiveWorldPreviewOnRenderThread(
            final GpuTexture sourceTexture,
            final GpuTexture destinationTexture,
            final boolean applyColorGrading
    ) {
        RenderSystem.assertOnRenderThread();
        if (!(sourceTexture instanceof MetalGpuTexture src) || !(destinationTexture instanceof MetalGpuTexture dst)) {
            return false;
        }
        if (src.isClosed() || dst.isClosed()) {
            return false;
        }
        if (applyColorGrading) {
            this.syncColorGradingOnRenderThread();
        }
        int sourceEncoding = this.capturedFrameSourceEncoding(src);
        return this.commandEncoder.encodeLiveWorldPreviewCapture(
                src,
                dst,
                applyColorGrading,
                sourceEncoding,
                this.hdrCurrentHeadroom
        );
    }

    EdrCapabilities queryEdrCapabilities() {
        return MetalNativeBridge.metallum_EDRMonitor_query(this.edrMonitor);
    }

    void onPresentationModeChanged() {
        // Native invalidates FI whenever the CAMetalLayer sync mode changes,
        // even when the drawable and renderer extents are unchanged.
        if (this.frameInterpolationCoordinator != null) {
            this.frameInterpolationLayerModeChanged = true;
        }
    }

    void setHdrOutputMode(final HdrOutputMode outputMode, final float currentHeadroom) {
        HdrOutputMode compatibleOutputMode = this.availableHdrOutputMode(outputMode);
        HdrOutputMode previousOutputMode = this.hdrOutputMode;
        this.hdrOutputMode = compatibleOutputMode;
        this.hdrCurrentHeadroom = Float.isFinite(currentHeadroom)
                ? Math.clamp(currentHeadroom, 1.0f, HdrConfig.OUTPUT_HEADROOM)
                : 1.0f;
        this.hdrEnhancedActive = !this.hdrEnhancementUnavailable
                && compatibleOutputMode == HdrOutputMode.ENHANCED
                && currentHeadroom > 1.001f
                && this.hdrConfig.hdrStrength() > 0.0f
                && !this.hdrConfig.diagnosticPattern();
        if (this.hdrEnhancedActive && !this.hdrEnhancementActivationLogged) {
            this.hdrEnhancementActivationLogged = true;
            Metallum.LOGGER.info("Semantic HDR enhancement is active with current EDR headroom {}", currentHeadroom);
        }
        if (!this.hdrEnhancedActive && !this.isMaterialGenerationActive()) {
            this.hdrSceneAvailable = false;
            this.hdrSemanticSceneAvailable = false;
            this.resetHdrSceneColor();
        }
        MetalFxSpatialScaling.onHdrOutputModeChanged(previousOutputMode, compatibleOutputMode);
        // Presentation can observe an HDR change after world rendering. The
        // next resize boundary admits the matching renderer generation.
    }

    HdrOutputMode availableHdrOutputMode(final HdrOutputMode requestedMode) {
        return resolveAvailableHdrOutputMode(requestedMode, this.hdrEnhancementUnavailable);
    }

    static HdrOutputMode resolveAvailableHdrOutputMode(
            final HdrOutputMode requestedMode,
            final boolean hdrEnhancementUnavailable
    ) {
        HdrOutputMode storageCompatibleMode = MetallumMaterialState.resolveCompatibleOutput(
                requestedMode
        );
        return storageCompatibleMode == HdrOutputMode.ENHANCED && hdrEnhancementUnavailable
                ? HdrOutputMode.EDR
                : storageCompatibleMode;
    }

    /**
     * Resolves the scene-generation output axis independently from material
     * and lighting admission. Any HDR request remains HDR after either fails.
     */
    static DisplayOutputMode resolveRendererOutputMode(
            final HdrOutputMode outputMode
    ) {
        Objects.requireNonNull(outputMode, "outputMode");
        return outputMode != HdrOutputMode.SDR
                ? DisplayOutputMode.HDR
                : DisplayOutputMode.SDR;
    }

    static RenderContractMode requestedRenderContract() {
        String override = System.getProperty("metallum.renderer.contract");
        if (override == null || override.isBlank()) {
            return RenderContractMode.METALLUM;
        }
        if ("legacy".equalsIgnoreCase(override.strip())) {
            Metallum.LOGGER.warn(
                    "Compatibility override metallum.renderer.contract=legacy is active; forcing LEGACY + VANILLA"
            );
            return RenderContractMode.LEGACY;
        }
        Metallum.LOGGER.warn(
                "Ignoring unknown metallum.renderer.contract='{}'; requesting the automatic METALLUM contract",
                override
        );
        return RenderContractMode.METALLUM;
    }

    static RendererGenerationPlanner.MaterialSceneStorage resolveMainSceneStorage(
            final boolean legacyFp16SceneRequested,
            final boolean materialFp16SceneRequested
    ) {
        return legacyFp16SceneRequested || materialFp16SceneRequested
                ? RendererGenerationPlanner.MaterialSceneStorage.FIXED_LINEAR_RGBA16F
                : RendererGenerationPlanner.MaterialSceneStorage.FIXED_LINEAR_RGBA8;
    }

    void disableHdrEnhancement() {
        this.hdrEnhancementUnavailable = true;
        this.hdrEnhancedActive = false;
        this.hdrSceneAvailable = false;
        this.hdrSemanticSceneAvailable = false;
        this.resetHdrSceneColor();
        this.hdrUiSuppressSceneEnhancement = false;
    }

    boolean isMaterialGenerationActive() {
        RendererGenerationConfig generation = this.activeRendererGeneration;
        return generation != null
                && generation.renderContractMode() == RenderContractMode.METALLUM;
    }

    boolean isMaterialWorldPassActive() {
        return this.materialWorldPassActive && this.isMaterialGenerationActive();
    }

    static boolean isAdvancedLightingWorldPassActive(
            final RendererGenerationConfig generation,
            final boolean materialWorldPassActive,
            final boolean frameReady,
            final long frameSubmitIndex,
            final long currentSubmitIndex
    ) {
        return generation != null
                && generation.renderContractMode() == RenderContractMode.METALLUM
                && generation.lightingModel() == LightingModel.ADVANCED
                && materialWorldPassActive
                && frameReady
                && frameSubmitIndex == currentSubmitIndex;
    }

    boolean isAdvancedLightingWorldPassActive() {
        return isAdvancedLightingWorldPassActive(
                this.activeRendererGeneration,
                this.materialWorldPassActive,
                this.advancedLightingFrameReady,
                this.advancedLightingFrameSubmitIndex,
                this.commandEncoder.currentSubmitIndex()
        );
    }

    public FrameInterpolationCompatibilityProfile.Decision
            frameInterpolationCompatibilityDecision() {
        return this.frameInterpolationCompatibilityDecision;
    }

    /** True while the enabled displayed-FPS target can safely use an FI source cap. */
    public boolean frameInterpolationSourceLimitActive() {
        return this.frameInterpolationSourceLimitHz() > 0;
    }

    /** The target's half-rate FI source ceiling; zero leaves the displayed-FPS cap unhalved. */
    public int frameInterpolationSourceLimitHz() {
        return MetalFxUpscaling.frameRateProfileSourceLimitHz();
    }

    /**
     * Runtime truth for the HUD. Static eligibility is never reported as
     * Active; only the coordinator's presentedTime health state may do that.
     */
    public synchronized FrameInterpolationRuntimeStatus frameInterpolationRuntimeStatus() {
        if (this.frameInterpolationRuntimeQuarantined) {
            return FrameInterpolationRuntimeStatus.unavailable(
                    this.frameInterpolationQuarantineReason,
                    this.frameInterpolationSessionId,
                    this.frameInterpolationPresentedGeneratedCount
            );
        }
        if (this.frameInterpolationRecovery.pauseReason() != null
                && MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())) {
            return FrameInterpolationRuntimeStatus.unavailable(
                    this.frameInterpolationRecovery.pauseReason(), this.frameInterpolationSessionId,
                    this.frameInterpolationPresentedGeneratedCount);
        }
        NativeFrameInterpolationCoordinator coordinator = this.frameInterpolationCoordinator;
        if (coordinator == null) {
            if (MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())
                    && MetalFxSpatialScaling.isRequested()
                    && !MetalFxTemporalScaling.isRequested()) {
                return FrameInterpolationRuntimeStatus.unavailable(
                        spatialFrameInterpolationPendingReason(),
                        this.frameInterpolationSessionId,
                        this.frameInterpolationPresentedGeneratedCount
                );
            }
            if (MetalFxTemporalScaling.requestedMode().isDynamic()
                    && MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())
                    && !this.supportsRequestedFrameInterpolation()) {
                return FrameInterpolationRuntimeStatus.unavailable(
                        FrameInterpolationRuntimeStatus.Reason.FRAME_INTERPOLATION_UNSUPPORTED,
                        this.frameInterpolationSessionId,
                        this.frameInterpolationPresentedGeneratedCount
                );
            }
            if (this.frameInterpolationCompatibilityDecision.active()) {
                return FrameInterpolationRuntimeStatus.unavailable(
                        MetalFxUpscaling.manualFrameInterpolationPendingReason(),
                        this.frameInterpolationSessionId,
                        this.frameInterpolationPresentedGeneratedCount
                );
            }
            return FrameInterpolationRuntimeStatus.fromCompatibilityDecision(
                    this.frameInterpolationCompatibilityDecision,
                    this.frameInterpolationSessionId,
                    this.frameInterpolationPresentedGeneratedCount
            );
        }
        try {
            FrameInterpolationRuntimeStatus status = FrameInterpolationRuntimeStatus.fromPackedNative(
                    coordinator.runtimeStatusPacked(),
                    this.frameInterpolationSessionId
            );
            this.frameInterpolationPresentedGeneratedCount = status.presentedGeneratedCount();
            return status;
        } catch (RuntimeException | LinkageError unavailable) {
            return FrameInterpolationRuntimeStatus.unavailable(
                    FrameInterpolationRuntimeStatus.Reason.NATIVE_STATUS_INVALID,
                    this.frameInterpolationSessionId,
                    this.frameInterpolationPresentedGeneratedCount
            );
        }
    }

    private FrameInterpolationRuntimeStatus.Reason spatialFrameInterpolationPendingReason() {
        if (!this.supportsRequestedFrameInterpolation()) {
            return FrameInterpolationRuntimeStatus.Reason.FRAME_INTERPOLATION_UNSUPPORTED;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null && !minecraft.options.enableVsync().get()) {
            return FrameInterpolationRuntimeStatus.Reason.DISPLAY_SYNC_DISABLED;
        }
        if (!MetalFxUpscaling.isBenchmarkScalerOverrideActive()) {
            if (this.displayRefreshRateHz() < 60) {
                return FrameInterpolationRuntimeStatus.Reason.DISPLAY_REFRESH_UNSUPPORTED;
            }
            return MetalFxUpscaling.manualFrameInterpolationPendingReason();
        }
        return MetalFxUpscaling.adaptiveSpatialFrameInterpolationMode()
                == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                ? FrameInterpolationRuntimeStatus.Reason.COORDINATOR_NOT_INSTALLED
                : FrameInterpolationRuntimeStatus.Reason.ADAPTIVE_POLICY_REAL_ONLY;
    }

    /** Resolves session Temporal/FI policy before the resize boundary derives extents. */
    public synchronized void prepareFrameInterpolationPolicyForResizeBoundary() {
        com.metallum.client.renderer.interpolation.FrameRateModeSettings
                .ensureProfileRuntimeApplied();
        int requestedSourceRate = this.manualFrameInterpolationTargetSourceRate();
        boolean waiting = this.frameInterpolationRecovery.pauseReason() != null;
        int fallbackSourceRate = requestedSourceRate > 30 ? 30 : 0;
        boolean canProbe = waiting && this.canAttemptFrameInterpolationForGameplay()
                && MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())
                && MetalFxUpscaling.hasFrameInterpolationRecoveryHeadroom(
                        fallbackSourceRate > 0 ? fallbackSourceRate : requestedSourceRate, this.displayRefreshRateHz());
        if (waiting && this.frameInterpolationRecovery.considerRetry(System.nanoTime(), canProbe)) {
            waiting = false;
            Metallum.LOGGER.info("FI_RECOVERY retry=automatic");
        }
        MetalFxUpscaling.updateManualFrameInterpolationPacing(
                waiting ? 0 : requestedSourceRate,
                waiting ? 0 : fallbackSourceRate,
                this.publishedRendererGeneration != null,
                this.frameInterpolationOnGlassActive,
                this.frameInterpolationSessionId,
                this.frameInterpolationPresentedGeneratedCount
        );
        this.applyFrameInterpolationCompatibilityProfile();
    }

    private int manualFrameInterpolationTargetSourceRate() {
        if (!MetalFxUpscaling.isFpsLimitActive() || !this.canAttemptFrameInterpolationForGameplay()
                || !MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())) return 0;
        boolean temporal = MetalFxTemporalScaling.isRequested();
        if (temporal ? MetalFxTemporalScaling.isRuntimeDisabled()
                : !MetalFxSpatialScaling.isRequested() || MetalFxSpatialScaling.isRuntimeDisabled()) return 0;
        int attainableOutputHz = Math.min(MetalFxRenderSettings.getTargetFps(), this.displayRefreshRateHz());
        int sourceRate = attainableOutputHz / 2;
        if (sourceRate >= AdaptiveSpatialSourceRatePolicy.MIN_SOURCE_FPS) return sourceRate;
        return attainableOutputHz >= 60 ? 30 : 0;
    }

    /** Called at the frame boundary, before renderer-generation admission. */
    public synchronized void refreshFrameInterpolationRuntimeHealthBeforeResize() {
        NativeFrameInterpolationCoordinator coordinator = this.frameInterpolationCoordinator;
        if (coordinator == null || this.frameInterpolationRuntimeQuarantined) {
            this.frameInterpolationOnGlassActive = false;
            MetalFxUpscaling.observeNativeCadenceStatus(null, System.nanoTime());
            return;
        }
        FrameInterpolationRuntimeStatus status;
        try {
            status = FrameInterpolationRuntimeStatus.fromPackedNative(
                    coordinator.runtimeStatusPacked(),
                    this.frameInterpolationSessionId
            );
            this.frameInterpolationPresentedGeneratedCount = status.presentedGeneratedCount();
        } catch (RuntimeException | LinkageError unavailable) {
            status = FrameInterpolationRuntimeStatus.unavailable(
                    FrameInterpolationRuntimeStatus.Reason.NATIVE_STATUS_INVALID,
                    this.frameInterpolationSessionId,
                    this.frameInterpolationPresentedGeneratedCount
            );
        }
        Minecraft minecraft = Minecraft.getInstance();
        long nowNanos = System.nanoTime();
        boolean wasActive = this.frameInterpolationOnGlassActive;
        this.frameInterpolationOnGlassActive = status.state() == FrameInterpolationRuntimeStatus.State.ACTIVE;
        if (this.frameInterpolationOnGlassActive && !wasActive) {
            Metallum.LOGGER.info("FI_RUNTIME active session={} shown_generated={}",
                    status.sessionId(), status.presentedGeneratedCount());
        }
        MetalFxUpscaling.observeNativeCadenceStatus(status, nowNanos);
        this.frameInterpolationRecovery.observeDisplayedHealth(nowNanos, this.frameInterpolationOnGlassActive);
        boolean activeGameplay = minecraft != null
                && minecraft.level != null
                && minecraft.player != null
                && minecraft.isWindowActive()
                && !minecraft.isPaused()
                && minecraft.getFramerateLimitTracker().getThrottleReason()
                == FramerateLimitTracker.FramerateThrottleReason.NONE;
        if (this.frameInterpolationWarmupWatchdog.observe(status, activeGameplay, nowNanos)) {
            Metallum.LOGGER.warn(
                    "FI warm-up watchdog expired without presented progress: session={} generated_presented={} active_no_progress_ms={} budget_ms={} state={} reason={}",
                    status.sessionId(),
                    status.presentedGeneratedCount(),
                    this.frameInterpolationWarmupWatchdog.activeNoProgressNanos() / 1_000_000L,
                    FrameInterpolationWarmupWatchdog.ACTIVE_NO_PROGRESS_BUDGET_NANOS / 1_000_000L,
                    status.state(),
                    status.reason()
            );
            this.pauseFrameInterpolation(FrameInterpolationRuntimeStatus.Reason.WARMUP_TIMEOUT, nowNanos);
            return;
        }
        if (status.reason() == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE
                || status.reason() == FrameInterpolationRuntimeStatus.Reason.QUEUE_PRESSURE) {
            this.pauseFrameInterpolation(status.reason(), nowNanos);
        } else if (status.state() == FrameInterpolationRuntimeStatus.State.UNAVAILABLE) {
            this.quarantineFrameInterpolation(status.reason());
        }
    }

    private void pauseFrameInterpolation(
            final FrameInterpolationRuntimeStatus.Reason reason, final long nowNanos
    ) {
        if (this.frameInterpolationRecovery.pauseReason() != null) return;
        this.frameInterpolationRecovery.pause(reason, nowNanos);
        this.frameInterpolationWarmupWatchdog.reset();
        this.frameInterpolationOnGlassActive = false;
        MetalFxUpscaling.recordFrameInterpolationPause();
        Metallum.LOGGER.info("FI_RECOVERY paused={} session={} shown_generated={}",
                reason, this.frameInterpolationSessionId, this.frameInterpolationPresentedGeneratedCount);
    }

    private void quarantineFrameInterpolation(
            final FrameInterpolationRuntimeStatus.Reason reason
    ) {
        if (this.frameInterpolationRuntimeQuarantined) {
            return;
        }
        this.frameInterpolationRuntimeQuarantined = true;
        this.frameInterpolationQuarantineReason = reason;
        MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
        MetalFxTemporalScaling.setFrameInterpolationSessionOverride(null);
        this.publishedRendererGeneration = null;
        Metallum.LOGGER.warn(
                "Frame Interpolation quarantined for this game session: {}; restoring the ordinary real-frame profile",
                reason
        );
    }

    private void applyFrameInterpolationCompatibilityProfile() {
        if (!MetalFxUpscaling.isWorldFrameActive()
                || com.metallum.client.renderer.interpolation.FrameRateModeSettings.mode()
                != com.metallum.client.renderer.interpolation.FrameRateMode.MANUAL) {
            this.frameInterpolationCompatibilityDecision = SPATIAL_FI_COMPATIBILITY_BYPASS;
            MetalFxTemporalScaling.setFrameInterpolationSessionOverride(null);
            return;
        }
        // Spatial FI owns a render-resolution history and performs the final
        // display resolve after interpolation.  It must not inherit the old
        // compatibility path's hidden Fixed Temporal 40% profile.
        if (MetalFxSpatialScaling.isRequested()
                || !MetalFxTemporalScaling.savedRequestedMode().enabled()) {
            this.frameInterpolationCompatibilityDecision =
                    SPATIAL_FI_COMPATIBILITY_BYPASS;
            MetalFxTemporalScaling.setFrameInterpolationSessionOverride(null);
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        boolean displaySyncEnabled = minecraft != null
                && minecraft.options != null
                && minecraft.options.enableVsync().get();
        boolean benchmarkOwnsScaler = MetalFxUpscaling.isBenchmarkScalerOverrideActive();
        FrameInterpolationCompatibilityProfile.Decision decision =
                FrameInterpolationCompatibilityProfile.evaluate(
                        this.rendererConfig.withFrameInterpolation(
                                MetalFxUpscaling.frameInterpolationIntent(MetalFxUpscaling.savedFrameInterpolation())),
                        this.rendererCapabilities, displaySyncEnabled, this.displayRefreshRateHz(),
                        benchmarkOwnsScaler ? 70 : 60
        );
        this.frameInterpolationCompatibilityDecision = decision;
        MetalFxTemporalScaling.setFrameInterpolationSessionOverride(
                decision.active() && !this.frameInterpolationRuntimeQuarantined
                        && benchmarkOwnsScaler ? decision.temporalMode() : null
        );
    }

    /** L8 writes material reactivity only into Temporal's already-resident input ring. */
    boolean isL8ReactiveWorldPassActive() {
        if (!this.temporalScalingActive || !this.isAdvancedLightingWorldPassActive()) {
            return false;
        }
        TemporalDiagnosticResources resources = this.temporalDiagnosticResources;
        if (resources == null) {
            return false;
        }
        int slot = (int) (this.commandEncoder.currentSubmitIndex()
                % FrameStatePacketRing.SLOT_COUNT);
        FrameState.Extent extent = this.activeRenderExtent;
        return extent != null && reactiveMaskCovers(resources.pair(slot).reactive(), extent.width(), extent.height());
    }

    private boolean reactiveMaskCovers(@Nullable MetalGpuTexture mask, int width, int height) {
        return mask != null && !mask.isClosed() && mask.device() == this
                && mask.getFormat() == GpuFormat.R8_UNORM && mask.getDepthOrLayers() == 1
                && mask.getWidth(0) >= width && mask.getHeight(0) >= height;
    }

    // Decide before choosing tile-only shaders. No mask clear or ring mutation on a declined group.
    boolean acceptsTileLightingTargets(MetalGpuTexture color, MetalGpuTexture depth) {
        return color.device() == this && depth.device() == this && !color.isClosed() && !depth.isClosed()
                && color.getDepthOrLayers() == 1 && depth.getDepthOrLayers() == 1
                && color.getWidth(0) == depth.getWidth(0) && color.getHeight(0) == depth.getHeight(0)
                && matchesAdmittedRenderExtent(color.getWidth(0), color.getHeight(0))
                && (!this.temporalScalingActive || this.isL8ReactiveWorldPassActive());
    }

    boolean isL6TemporalWorldPassActive() {
        return L6TemporalShadowExperiment.enabled()
                && !this.temporalScalingActive
                && this.isAdvancedLightingWorldPassActive();
    }

    SemanticAttachment prepareL6TemporalHistoryAttachment(final MetalGpuTexture source) {
        if (!this.isL6TemporalWorldPassActive()) {
            throw new IllegalStateException(
                    "L6 temporal history requires an active native-resolution Advanced world pass"
            );
        }
        int width = source.getWidth(0);
        int height = source.getHeight(0);
        if (this.l6TemporalHistoryResources == null
                || !this.l6TemporalHistoryResources.matches(width, height)) {
            L6TemporalHistoryResources replacement =
                    new L6TemporalHistoryResources(this, width, height);
            L6TemporalHistoryResources previous = this.l6TemporalHistoryResources;
            this.l6TemporalHistoryResources = replacement;
            this.l6TemporalHistoryClearedSubmitIndex = Long.MIN_VALUE;
            replacement.materializeInitialClears(this.commandEncoder);
            if (previous != null) {
                previous.close();
            }
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        L6TemporalHistoryResources.Pair pair =
                this.l6TemporalHistoryResources.pair(submitIndex);
        this.commandEncoder.prepareTextureForRead(pair.read());
        boolean clear = this.l6TemporalHistoryClearedSubmitIndex != submitIndex;
        this.l6TemporalHistoryClearedSubmitIndex = submitIndex;
        return new SemanticAttachment(pair.write().nativeHandle(), clear);
    }

    public boolean usesStyledCloudMesh(final GpuTexture target,
                                       final RenderPipeline pipeline) {
        if (!(target instanceof MetalGpuTexture color) || !this.isMaterialWorldPassActive()) {
            return false;
        }
        MetalCompiledRenderPipeline compiled = (MetalCompiledRenderPipeline) this.precompilePipeline(pipeline, null);
        return compiled.steppedCloudMesh() && compiled.selectsStyledClouds(color.mtlPixelFormat(),
                color.hasSceneColorClearRole() && !color.hasDisplaySdrColorRole());
    }

    public boolean usesSimplifiedCloudMesh() {
        return this.rendererConfig.lightingPreset() == LightingPreset.PERFORMANCE;
    }

    float cloudSolarTransmission(FrameState.CameraPosition camera) {
        return this.cloudAppearanceResources == null ? 1.0f
                : this.cloudAppearanceResources.solarTransmission(this.commandEncoder.currentSubmitIndex(),
                        camera, this.cloudShadowSource);
    }

    void bindPlantWind(MTLRenderCommandEncoder encoder) {
        if (plantWind == null) {
            plantWind = new PlantWind(new MetalGpuBuffer(this,
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, PlantWind.BYTES));
        }
        plantWind.bind(encoder, this.commandEncoder.currentSubmitIndex());
    }

    void bindCloudAppearance(MTLRenderCommandEncoder encoder, MetalGpuTexture target,
                             boolean steppedMesh, boolean fallback) {
        if (this.cloudAppearanceResources == null) {
            this.cloudAppearanceResources = new CloudAppearanceGpuResources(this);
        }
        this.cloudAppearanceResources.bind(encoder, this.commandEncoder.currentSubmitIndex(), target, steppedMesh);
        if (fallback) this.cloudAppearanceResources.bindLodFallback(this, encoder);
    }

    int sparseMissClusterCount() {
        return this.advancedLightingResources == null || this.isL6TemporalWorldPassActive() ? 0
                : this.advancedLightingResources.budget().clusterCount();
    }

    boolean fillSparseMissInputs(MemorySegment pairs, long submit) {
        FrameState frame = this.frameStateTracker.previous();
        var l3 = this.advancedLightingResources;
        var l6 = this.localVoxelShadowResources;
        var l4 = this.sunShadowResources;
        if (this.commandEncoder.currentSubmitIndex() != submit || frame == null || frame.submitIndex() != submit
                || l3 == null || l6 == null || l4 == null || !isAdvancedLightingWorldPassActive()
                || !l4.isReady(submit)) return false;
        int slot = (int) (submit % FrameStatePacketRing.SLOT_COUNT);
        if (!l6.fillSparseMissInputs(pairs, submit, slot)) return false;
        var bindings = l3.bindings();
        SparseSolidMissCapture.pair(pairs, 0, bindings.worldLights(), 0);
        SparseSolidMissCapture.pair(pairs, 5, l4.environmentBuffer().nativeHandle(), l4.environmentOffset(submit));
        SparseSolidMissCapture.pair(pairs, 6, bindings.params(), 0);
        SparseSolidMissCapture.pair(pairs, 7, bindings.lights(), 0);
        SparseSolidMissCapture.pair(pairs, 8, bindings.headers(), 0);
        SparseSolidMissCapture.pair(pairs, 9, bindings.indices(), 0);
        return true;
    }

    void bindLodLighting(MTLRenderCommandEncoder encoder, int slot) {
        EnvironmentDescriptor light = this.lodEnvironment;
        boolean end = light.profile() == EnvironmentDescriptor.Profile.END;
        boolean active = this.isAdvancedLightingWorldPassActive()
                && (light.profile() == EnvironmentDescriptor.Profile.CELESTIAL || end)
                && light.medium() == EnvironmentDescriptor.Medium.AIR;
        if (slot >= 0 && active && !this.reportedLodLighting) {
            this.reportedLodLighting = true;
            Metallum.LOGGER.info("Distant Horizons terrain lighting active, Metal vertex slot {}", slot);
        }
        if (this.lodResources == null) {
            MetalGpuTexture depth = (MetalGpuTexture) createTexture("DH inactive shadow",
                    GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.D32_FLOAT, 1, 1, 1, 1);
            try {
                this.lodResources = new DistantHorizonsResources(this, depth);
            } catch (RuntimeException | Error failure) {
                depth.close();
                throw failure;
            }
        }
        if (slot < 0) {
            boolean waterActive = active && !end;
            this.lodResources.bindWater(encoder, this.commandEncoder.currentSubmitIndex(), waterActive);
            bindPreGlassRadiance(encoder, DistantWaterShader.RAYS_SLOT, waterActive);
            encoder.setTexture(reflectionFog().nativeHandle(),
                    DistantWaterShader.FOG_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            return;
        }
        this.lodResources.bind(encoder, this.commandEncoder.currentSubmitIndex(), light, this.lodSky, active,
                this.sunShadowResources);
    }

    long bindAdvancedLighting(
            final MTLRenderCommandEncoder encoder,
            final boolean g5TerrainPipeline
    ) {
        if (!this.isAdvancedLightingWorldPassActive() || this.advancedLightingResources == null) {
            throw new IllegalStateException("Advanced lighting bindings are not ready for this frame");
        }
        AdvancedLightingGpuResources.Bindings bindings = this.advancedLightingResources.bindings();
        encoder.setBuffer(
                bindings.params(), 0L, AdvancedLightingBindingAbi.PARAMS_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
        encoder.setBuffer(
                bindings.lights(), 0L, AdvancedLightingBindingAbi.LIGHTS_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
        encoder.setBuffer(
                bindings.headers(), 0L, AdvancedLightingBindingAbi.CLUSTER_HEADERS_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
        encoder.setBuffer(
                bindings.indices(), 0L, AdvancedLightingBindingAbi.CLUSTER_INDICES_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
        if (this.isL6TemporalWorldPassActive()
                && this.l6TemporalHistoryResources != null) {
            long submitIndex = this.commandEncoder.currentSubmitIndex();
            int inFlightSlot = (int) (submitIndex % FrameStatePacketRing.SLOT_COUNT);
            L6TemporalHistoryResources.Pair pair =
                    this.l6TemporalHistoryResources.pair(submitIndex);
            encoder.setBuffer(
                    bindings.l6TemporalParams(),
                    (long) inFlightSlot * AdvancedLightingLayout.L6_TEMPORAL_PARAMS_BYTES,
                    AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
            encoder.setTextureAndSampler(
                    pair.read().nativeHandle(),
                    this.l6TemporalHistoryResources.sampler().nativeHandle(),
                    AdvancedLightingBindingAbi.L6_TEMPORAL_HISTORY_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
        }
        SunShadowGpuResources shadows = this.sunShadowResources;
        LocalVoxelShadowGpuResources localShadows = this.localVoxelShadowResources;
        if (shadows == null || localShadows == null) {
            throw new IllegalStateException("L4/L6 shadow bindings are unavailable");
        }
        int inFlightSlot = (int) (this.commandEncoder.currentSubmitIndex()
                % FrameStatePacketRing.SLOT_COUNT);
        if (this.cloudShadowResources != null) {
            this.cloudShadowResources.bind(encoder);
        }
        if (this.waterStarResources != null) {
            this.waterStarResources.bind(encoder);
        } else if (WaterStarReflection.enabled() && this.cloudShadowResources != null) {
            // Keep Metal's texture argument valid. The frame packet disables all reads.
            encoder.setTextureAndSampler(this.cloudShadowResources.transmittanceTexture().nativeHandle(),
                    this.cloudShadowResources.transmittanceSampler().nativeHandle(),
                    WaterStarReflection.SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        }
        shadows.bind(encoder, inFlightSlot);
        localShadows.bind(
                encoder,
                inFlightSlot,
                this.commandEncoder.currentSubmitIndex()
        );
        this.bindGiReceiver(encoder, g5TerrainPipeline);
        this.bindFrozenReflectionIfReady(encoder);
        PlanarReflectionRenderer.bind(encoder);
        WaterReducedReflectionRenderer.bind(encoder);
        WaterHiZReflectionRenderer.bind(encoder);
        if (this.geometryReflectionResources != null)
            this.geometryReflectionResources.bind(encoder, this.commandEncoder);
        return CompactPositionCarrierSafety.revision();
    }

    /** Width-one sentinel. The shader checks width before sampling. */
    MetalGpuTexture inactiveColorSample() {
        if (inactiveColorSample == null) {
            inactiveColorSample = (MetalGpuTexture) createTexture("Inactive color sample",
                    GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.R8_UNORM, 1, 1, 1, 1);
        }
        return inactiveColorSample;
    }

    MetalGpuTexture reflectionFog() {
        MetalGpuTexture fog = distantFog.current(commandEncoder.currentSubmitIndex());
        return fog == null ? inactiveColorSample() : fog;
    }

    void captureDistantFog(@Nullable GpuTextureView fog) {
        distantFog.capture(commandEncoder.currentSubmitIndex(), fog instanceof MetalGpuTextureView view ? view : null);
    }

    // The late composite lights the whole scene when no glass is visible.
    // Otherwise both DH fade and water must retain the scattering they replace.
    private void bindPreGlassRadiance(MTLRenderCommandEncoder encoder, int slot, boolean active) {
        MetalGpuTexture rays = active && glassRaySubmit == commandEncoder.currentSubmitIndex()
                && godRayCelestialPrototypeRenderer != null ? godRayCelestialPrototypeRenderer.integratedRadiance() : null;
        if (rays == null || rays.isClosed()) rays = inactiveColorSample();
        encoder.setTexture(rays.nativeHandle(), slot, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    void bindTerrainWorldLights(final MTLRenderCommandEncoder encoder) {
        if (!this.isAdvancedLightingWorldPassActive() || this.advancedLightingResources == null) {
            throw new IllegalStateException("Advanced lighting world-light bindings are not ready");
        }
        bindPreGlassRadiance(encoder, 26, true);
        encoder.setBuffer(
                this.advancedLightingResources.bindings().worldLights(),
                0L,
                AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
    }

    /**
     * Rebinds only the two compact-position consumers after the terminal shared safety revision
     * changes. The caller holds {@link CompactPositionCarrierSafety}'s draw-side gate, so this
     * revision remains valid through the immediately following native draw.
     */
    long refreshCompactPositionCarrierBindings(
            final MTLRenderCommandEncoder encoder,
            final boolean g5TerrainPipeline
    ) {
        this.bindGiReceiver(encoder, g5TerrainPipeline);
        this.bindFrozenReflectionIfReady(encoder);
        return CompactPositionCarrierSafety.revision();
    }

    /**
     * Binds the vertex-only G5 view of G4. CONTROL and CANDIDATE deliberately use the
     * same textures, sampler and params allocation; only the immutable params select whether
     * the four vertex reads execute. No allocation or CPU readback occurs on this draw path.
     */
    private void bindGiReceiver(
            final MTLRenderCommandEncoder encoder,
            final boolean verifyTerrainBinding
    ) {
        if (!GiReceiverRuntime.isRequested()) {
            return;
        }
        boolean carrierSafe = (this.giUsesVanillaVertexMetadata || CompactPositionCarrierSafety.isSafe())
                && GiReceiverRuntime.admission().carrierSafe()
                && (!GiLiveRuntime.isRequested()
                || (this.giLiveFrameCompatible
                && GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.INVALID));
        int status;
        if (GiLiveRuntime.isRequested()) {
            GiLiveCoordinator live = this.giLiveCoordinator;
            if (live == null) {
                GiLiveRuntime.reportInvalid("G6 resources disappeared");
                GiReceiverRuntime.admission().reportInvalid("G6 resources disappeared");
                throw new IllegalStateException("G6 live vertex bindings are unavailable");
            }
            int inFlightSlot = (int) (this.commandEncoder.currentSubmitIndex()
                    % FrameStatePacketRing.SLOT_COUNT);
            status = live.bindVertex(encoder.handle(), inFlightSlot, carrierSafe);
            if (status != GiLiveLayout.STATUS_OK
                    && status != GiLiveLayout.STATUS_ZERO_READY) {
                GiLiveRuntime.reportInvalid("native G6 bind status " + status);
                GiReceiverRuntime.admission().reportInvalid(
                        "native G6 bind status " + status
                );
                throw new IllegalStateException(
                        "Native G6 vertex binding failed with status " + status
                );
            }
        } else {
            GiReceiverGpuResources resources = this.giReceiverResources;
            if (resources == null) {
                GiReceiverRuntime.admission().reportInvalid("G5 resources disappeared");
                throw new IllegalStateException("G5 vertex bindings are unavailable");
            }
            status = resources.bindVertex(
                    encoder.handle(), GiReceiverRuntime.arm(), carrierSafe
            );
            if (status != GiReceiverLayout.STATUS_OK
                    && status != GiReceiverLayout.STATUS_ZERO_READY) {
                GiReceiverRuntime.admission().reportInvalid(
                        "native G5 bind status " + status
                );
                throw new IllegalStateException(
                        "Native G5 vertex binding failed with status " + status
                );
            }
        }
        if (verifyTerrainBinding
                && (GiLiveRuntime.isRequested() || !this.giReceiverAdmissionLogged)) {
            this.giReceiverBindingProofSubmitIndex = this.commandEncoder.currentSubmitIndex();
            this.giReceiverBindingProofEncoderAddress = encoder.handle().address();
            this.giReceiverBindingProofStatus = status;
            this.giReceiverBindingProofCarrierSafe = carrierSafe;
        }
    }

    /**
     * Qualifies G5 only after the pinned Sodium private indirect draw was actually encoded with
     * the same encoder and submit for which native installed all five receiver bindings.
     */
    void reportG5TerrainDraw(
            final MTLRenderCommandEncoder encoder,
            final long drawnG5CarrierSlices
    ) {
        if (!GiReceiverRuntime.isRequested()) {
            return;
        }
        if (GiLiveRuntime.isRequested()) {
            this.reportG6TerrainDraw(encoder, drawnG5CarrierSlices);
            return;
        }
        if (!GiReceiverRuntime.isFrozenRequested()) return;
        GiReceiverRuntime.Admission admission = GiReceiverRuntime.admission();
        if (admission.state() == GiReceiverRuntime.AdmissionState.INVALID) {
            return;
        }
        if (drawnG5CarrierSlices <= 0L) {
            return;
        }
        admission.reportTerrainDrawEncoded(drawnG5CarrierSlices);
        if (this.giReceiverAdmissionLogged) {
            return;
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        boolean proofMatches = this.giReceiverBindingProofSubmitIndex == submitIndex
                && this.giReceiverBindingProofEncoderAddress == encoder.handle().address();
        if (!proofMatches) {
            // FIELD may legitimately draw the bound zero packet while the frozen G4 owner is
            // still becoming ready. Such a draw cannot qualify admission; a later encoder must
            // provide the exact ready binding proof before the warmup receipt can be emitted.
            return;
        }
        boolean receiptWindow = !GiTransportRuntime.isBenchmarkActive()
                || GiTransportRuntime.isBenchmarkWarmup();
        if (!receiptWindow) {
            return;
        }
        boolean fieldArm = GiReceiverRuntime.arm()
                == com.metallum.client.gi.GiRuntimeStages.ReceiverArm.FIELD;
        boolean admissionReady = admission.bindingAllowed()
                && this.giReceiverBindingProofCarrierSafe
                && CompactPositionCarrierSafety.isSafe()
                && (!fieldArm
                || this.giReceiverBindingProofStatus == GiReceiverLayout.STATUS_OK);
        if (!admissionReady) {
            return;
        }
        long g5CarrierWrites = admission.successfulCarrierWrites(
                CompactPositionCarrierSafety.carrierWriteCount()
        );
        if (g5CarrierWrites <= 0L) {
            return;
        }
        GiReceiverGpuResources resources = this.giReceiverResources;
        GiReceiverGpuResources.Stats stats = resources == null ? null : resources.stats();
        if (stats == null) {
            admission.reportInvalid("G5 admission telemetry disappeared");
            throw new IllegalStateException("G5 admission telemetry is unavailable");
        }
        int expectedArm = GiReceiverLayout.nativeArm(GiReceiverRuntime.arm());
        boolean expectedCounter = this.giReceiverBindingProofStatus == GiReceiverLayout.STATUS_OK
                ? stats.fieldBindings() > 0L
                : stats.zeroBindings() > 0L;
        if (stats.lastArm() != expectedArm
                || stats.carrierSafe() != this.giReceiverBindingProofCarrierSafe
                || stats.bindCount() == 0L
                || !expectedCounter
                || (this.giReceiverBindingProofStatus == GiReceiverLayout.STATUS_OK
                && !stats.ready())) {
            admission.reportInvalid("native G5 arm/carrier telemetry differs");
            throw new IllegalStateException(
                    "G5 native admission differs: arm=" + stats.lastArm()
                            + ", carrier=" + stats.carrierSafe()
                            + ", binds=" + stats.bindCount()
                            + ", zero=" + stats.zeroBindings()
                            + ", field=" + stats.fieldBindings()
            );
        }
        long combinedBytes;
        try {
            combinedBytes = Math.addExact(GI_G4_ACCOUNTED_BYTES, stats.allocatedBytes());
        } catch (ArithmeticException overflow) {
            combinedBytes = Long.MAX_VALUE;
        }
        if (stats.sharedTextureBytes() != 0L || combinedBytes > GI_TOTAL_BUDGET_BYTES) {
            admission.reportInvalid("G5 memory accounting exceeds the GI cap");
            throw new IllegalStateException(
                    "G5 memory census failed: shared=" + stats.sharedTextureBytes()
                            + ", combined=" + combinedBytes
            );
        }
        this.giReceiverAdmissionLogged = true;
        admission.reportBenchmarkReceiptEmitted();
        long totalDrawnG5CarrierSlices = admission.drawnG5CarrierSlices();
        String arm = GiReceiverRuntime.arm().name().toLowerCase(Locale.ROOT);
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G5_ADMISSION "
                        + "requested=g5_vertex_receiver resolved=g5_vertex_receiver contract=4 "
                        + "state=READY arm={} field={} phase={} presented_frame={} "
                        + "resources={} bindings={} allocated_bytes={} g4_accounted_bytes={} "
                        + "combined_accounted_bytes={} cap_bytes={} shared_texture_bytes={} "
                        + "carrier_skips={} g5_carrier_writes={} drawn_g5_carrier_slices={} "
                        + "status=PASS vertex_only=true "
                        + "fragment_texture3d=0 sidecar_bytes=0",
                arm,
                fieldArm ? "g4" : "zero",
                GiTransportRuntime.isBenchmarkWarmup() ? "WARMUP" : "DIAGNOSTIC",
                submitIndex,
                stats.resourceCount(),
                stats.bindingCount(),
                stats.allocatedBytes(),
                GI_G4_ACCOUNTED_BYTES,
                combinedBytes,
                GI_TOTAL_BUDGET_BYTES,
                stats.sharedTextureBytes(),
                admission.carrierSkipCount(),
                g5CarrierWrites,
                totalDrawnG5CarrierSlices
        );
    }

    void reportVanillaGiTerrainDraw(final MTLRenderCommandEncoder encoder) {
        if (!this.giUsesVanillaVertexMetadata) return;
        long submit = this.commandEncoder.currentSubmitIndex();
        if (this.lastVanillaGiSubmit != submit
                && this.giReceiverBindingProofSubmitIndex == submit
                && this.giReceiverBindingProofEncoderAddress == encoder.handle().address()) {
            this.lastVanillaGiSubmit = submit;
            publishLiveTerrainBinding(encoder);
        }
    }

    private void reportG6TerrainDraw(
            final MTLRenderCommandEncoder encoder,
            final long drawnCarrierSlices
    ) {
        GiLiveCoordinator live = this.giLiveCoordinator;
        if (live == null || drawnCarrierSlices <= 0L
                || GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.INVALID) {
            return;
        }
        publishLiveTerrainBinding(encoder);
    }

    private void publishLiveTerrainBinding(final MTLRenderCommandEncoder encoder) {
        GiLiveCoordinator live = this.giLiveCoordinator;
        if (live == null || GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.INVALID) return;
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        boolean proofMatches = this.giReceiverBindingProofSubmitIndex == submitIndex
                && this.giReceiverBindingProofEncoderAddress == encoder.handle().address();
        GiLiveGpuResources.Stats stats = live.stats();
        int latestBindStatus = proofMatches
                ? this.giReceiverBindingProofStatus : GiLiveLayout.STATUS_INVALID;
        boolean latestCarrierSafe = proofMatches && this.giReceiverBindingProofCarrierSafe;
        boolean latestFrameCompatible = proofMatches && this.giLiveFrameCompatible;
        GiLiveRuntime.publishTerrainBinding(
                this.giLiveDeviceGeneration,
                submitIndex,
                latestBindStatus,
                latestCarrierSafe,
                latestFrameCompatible,
                stats.readyMask(),
                proofMatches ? stats.lastBindVisibleMask() : 0,
                stats.fieldGeneration(),
                stats.sourceTick()
        );
        if (!GiLiveRuntime.isBenchmarkWarmup() || live.admissionLogged()
                || !proofMatches || !latestCarrierSafe || !latestFrameCompatible
                || latestBindStatus != GiLiveLayout.STATUS_OK) {
            return;
        }
        if (stats.rejectedCount() != 0L || stats.staleRejects() != 0L) {
            GiLiveRuntime.reportInvalid("G6 admission telemetry is not clean");
            return;
        }
        if ((stats.readyMask() & 1) == 0 || stats.buildInFlight()) return;
        long accounted = live.accountedBytes();
        long retirementReserve = live.nativeRetirementReserveBytes();
        if (!GiLiveCoordinator.fitsLiveBudgets(accounted, retirementReserve)) {
            GiLiveRuntime.reportInvalid("G6 memory budget exceeded: resident=" + accounted
                    + " retirement_reserve=" + retirementReserve);
            return;
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_ADMISSION "
                        + "requested=g6_live resolved=g6_live contract=6 state=READY "
                        + "device_generation={} presented_frame={} ready_mask={} "
                        + "field_generation={} source_tick={} "
                        + "transport_dispatches={} cascade_builds={}/{}/{} invalidations={} "
                        + "bindings={} zero_bindings={} field_bindings={} "
                        + "resident_bytes={} staging_bytes={} java_packet_bytes={} "
                        + "combined_accounted_bytes={} cap_bytes={} "
                        + "retirement_reserve_bytes={} peak_cap_bytes={} dynamic=true "
                        + "vertex_only=true fragment_texture3d=0 stale=0 rejected=0 status=PASS",
                this.giLiveDeviceGeneration,
                submitIndex,
                stats.readyMask(),
                stats.fieldGeneration(),
                stats.sourceTick(),
                stats.transportDispatches(),
                stats.cascadeBuilds0(), stats.cascadeBuilds1(), stats.cascadeBuilds2(),
                stats.invalidations(),
                stats.bindCount(), stats.zeroBindings(), stats.fieldBindings(),
                stats.residentBytes(), stats.stagingBytes(), GiLiveLayout.JAVA_PACKET_BYTES,
                accounted, GiLiveCoordinator.RESIDENT_BUDGET_BYTES,
                retirementReserve, GiLiveCoordinator.TOTAL_BUDGET_BYTES
        );
        GiLiveRuntime.reportAdmissionReceiptEmitted(
                this.giLiveDeviceGeneration, submitIndex
        );
        live.markAdmissionLogged();
    }

    /**
     * Consumes at most one already-complete Sodium snapshot.  No world lookup, source capture,
     * wait, or CPU readback happens here; native copies the snapshot into owned staging and later
     * publishes readiness from its command-buffer completion handler.
     */
    private void bindFrozenReflectionIfReady(final MTLRenderCommandEncoder encoder) {
        if (!VertexReflectionExperiment.isLayoutEnabled()) {
            return;
        }
        boolean contributionAllowed = VertexReflectionExperiment.isRuntimeEnabled();
        RealWorldReflectionField field = RealWorldReflectionField.get();
        // The reflection define changes the vertex function's Metal resource layout immediately,
        // while a Sodium snapshot arrives later on a worker thread.  Materialize a native context
        // first so its zero-ready resources cover that gap; otherwise the translucent Advanced
        // draw executes with texture/sampler slot 10 and buffer slot 27 unbound.
        if (this.frozenReflectionResources == null) {
            this.frozenReflectionResources = RadianceGpuResources.create(
                    this.metalDeviceHandle,
                    this.commandQueue.nativeHandle(),
                    0L,
                    this::queueFrozenReflectionContextRelease
            );
            if (this.frozenReflectionResources == null) {
                throw new IllegalStateException("Vertex reflection fallback resources are unavailable");
            }
        }
        FrozenReflectionFieldController.SourceSnapshot snapshot = contributionAllowed
                && this.pendingFrozenReflectionResources == null
                ? field.claimReadySnapshotForGpuUpload()
                : null;
        if (snapshot != null) {
            RadianceGpuResources replacement = RadianceGpuResources.create(
                    this.metalDeviceHandle,
                    this.commandQueue.nativeHandle(),
                    snapshot.worldGeneration(),
                    this::queueFrozenReflectionContextRelease
            );
            if (replacement == null || !replacement.queueFrozenBuild(
                    snapshot.worldGeneration(),
                    snapshot.originX(), snapshot.originY(), snapshot.originZ(),
                    snapshot.packedRgba(), snapshot.validity(),
                    field.strength(), field.roughness(), field.isContributionOnly()
            )) {
                if (replacement != null) {
                    replacement.close();
                }
                field.noteGpuFailure(snapshot.worldGeneration(), snapshot.fieldGeneration());
            } else {
                this.pendingFrozenReflectionResources = replacement;
                this.pendingFrozenReflectionFieldGeneration = snapshot.fieldGeneration();
            }
        }
        RadianceGpuResources pending = contributionAllowed
                ? this.pendingFrozenReflectionResources : null;
        if (pending != null) {
            switch (pending.buildStatus()) {
                case READY -> {
                    RadianceGpuResources previous = this.frozenReflectionResources;
                    this.frozenReflectionResources = pending;
                    this.frozenReflectionFieldGeneration = this.pendingFrozenReflectionFieldGeneration;
                    this.pendingFrozenReflectionResources = null;
                    this.pendingFrozenReflectionFieldGeneration = Long.MIN_VALUE;
                    field.noteGpuReady(pending.worldGeneration(), this.frozenReflectionFieldGeneration);
                    if (previous != null) {
                        previous.close();
                    }
                }
                case FAILED -> {
                    pending.close();
                    this.pendingFrozenReflectionResources = null;
                    field.noteGpuFailure(pending.worldGeneration(), this.pendingFrozenReflectionFieldGeneration);
                    this.pendingFrozenReflectionFieldGeneration = Long.MIN_VALUE;
                }
                case PENDING -> { }
            }
        }
        RadianceGpuResources resources = this.frozenReflectionResources;
        if (resources != null) {
            resources.bindVertexResources(encoder.handle(), contributionAllowed);
        }
    }

    private void closeFrozenReflectionResources() {
        if (this.frozenReflectionResources != null) {
            this.frozenReflectionResources.close();
            this.frozenReflectionResources = null;
        }
        if (this.pendingFrozenReflectionResources != null) {
            this.pendingFrozenReflectionResources.close();
            this.pendingFrozenReflectionResources = null;
        }
        this.frozenReflectionFieldGeneration = Long.MIN_VALUE;
        this.pendingFrozenReflectionFieldGeneration = Long.MIN_VALUE;
    }

    public com.metallum.client.lighting.cloud.CloudShadowSource cloudShadowSource() {
        return this.cloudShadowSource;
    }

    public void updateCloudShadowSource(final com.metallum.client.lighting.cloud.CloudShadowSource source) {
        this.cloudShadowSource = source != null
                ? source
                : com.metallum.client.lighting.cloud.CloudShadowSource.empty();
    }

    @Nullable
    CloudShadowGpuResources cloudShadowResources() {
        return this.cloudShadowResources;
    }

    void setMaterialWorldPassActive(final boolean active) {
        this.materialWorldPassActive = active;
    }

    int capturedFrameSourceEncoding(final MetalGpuTexture source) {
        return capturedFrameSourceEncoding(
                this.hdrWorldSceneAvailable
                        && this.hdrSceneAvailable
                        && this.hdrSceneSubmitIndex == this.commandEncoder.currentSubmitIndex(),
                HdrSceneState.sourceEncoding(),
                source.getFormat() == GpuFormat.RGBA16_FLOAT
        );
    }

    static int capturedFrameSourceEncoding(
            final boolean worldSceneRendered,
            final HdrSourceEncoding materialEncoding,
            final boolean fp16Source
    ) {
        return (worldSceneRendered ? materialEncoding : HdrSourceEncoding.SRGB)
                .nativeValue(fp16Source);
    }

    boolean isMaterialHdrGenerationActive() {
        RendererGenerationConfig generation = this.activeRendererGeneration;
        return generation != null
                && generation.renderContractMode() == RenderContractMode.METALLUM
                && generation.outputMode() == DisplayOutputMode.HDR;
    }

    boolean isLegacyHdrSemanticGenerationActive() {
        RendererGenerationConfig generation = this.activeRendererGeneration;
        return generation != null
                && usesLegacyHdrSemanticAttachment(
                        generation.renderContractMode(), generation.outputMode()
                );
    }

    boolean isLegacyHdrSceneLinearGenerationActive() {
        return this.isLegacyHdrSemanticGenerationActive()
                && SceneLinearPreflightGate.isActive();
    }

    synchronized long rendererGenerationIdForPresentation() {
        return this.rendererGenerationId;
    }

    static boolean usesLegacyHdrSemanticAttachment(
            final RenderContractMode renderContractMode,
            final DisplayOutputMode outputMode
    ) {
        return renderContractMode == RenderContractMode.LEGACY
                && outputMode == DisplayOutputMode.HDR;
    }

    static boolean usesLegacyHdrDepthSnapshot(
            final RenderContractMode renderContractMode,
            final boolean legacyHdrEnhancementActive
    ) {
        return renderContractMode == RenderContractMode.LEGACY && legacyHdrEnhancementActive;
    }

    private boolean isSceneRoutingActive() {
        return shouldRouteScene(
                this.hdrEnhancedActive,
                this.isMaterialGenerationActive(),
                this.hdrWorldSceneAvailable,
                this.hdrOutputMode != HdrOutputMode.SDR
        );
    }

    static boolean shouldRouteScene(
            final boolean hdrEnhancedActive,
            final boolean materialGenerationActive,
            final boolean worldSceneAvailable,
            final boolean hdrOutputActive
    ) {
        return hdrEnhancedActive
                || (materialGenerationActive && (worldSceneAvailable || hdrOutputActive));
    }

    static boolean shouldCaptureHdrScene(
            final boolean materialScene,
            final boolean worldSceneRendered,
            final boolean legacyHdrScene,
            final boolean temporalScene,
            final boolean diagnosticActive,
            final boolean sourceClosed
    ) {
        return !sourceClosed
                && ((materialScene && worldSceneRendered)
                    || legacyHdrScene
                    || temporalScene
                    || diagnosticActive);
    }

    private void releaseLegacyHdrGenerationResources() {
        this.hdrSceneAvailable = false;
        this.resetHdrSceneColor();
        this.hdrUiHandle = MemorySegment.NULL;
        this.hdrUiSubmitIndex = Long.MIN_VALUE;
        if (this.hdrSceneSnapshot != null) {
            this.hdrSceneSnapshot.close();
            this.hdrSceneSnapshot = null;
        }
        if (this.alternateFirstPersonDepthSnapshot != null) {
            this.alternateFirstPersonDepthSnapshot.close();
            this.alternateFirstPersonDepthSnapshot = null;
        }
        if (this.hdrSceneDepthSnapshot != null) {
            this.hdrSceneDepthSnapshot.close();
            this.hdrSceneDepthSnapshot = null;
        }
        this.hdrSceneDepthHandle = MemorySegment.NULL;
        if (this.hdrSemanticMask != null) {
            this.hdrSemanticMask.close();
            this.hdrSemanticMask = null;
        }
        this.hdrSemanticMaskClearedSubmitIndex = Long.MIN_VALUE;
        this.hdrSemanticMaskTouchedSubmitIndex = Long.MIN_VALUE;
        this.hdrSemanticSceneAvailable = false;
    }

    SemanticAttachment prepareHdrSemanticAttachment(final MetalGpuTexture source) {
        if (!this.isLegacyHdrSemanticGenerationActive()) {
            throw new IllegalStateException(
                    "Semantic HDR attachment is only valid for a resolved Legacy HDR generation"
            );
        }
        int width = source.getWidth(0);
        int height = source.getHeight(0);
        if (this.hdrSemanticMask == null
                || this.hdrSemanticMask.isClosed()
                || this.hdrSemanticMask.getWidth(0) != width
                || this.hdrSemanticMask.getHeight(0) != height) {
            MetalGpuTexture replacement = new MetalGpuTexture(
                    this,
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                    "Metallum HDR semantic mask",
                    GpuFormat.RGBA8_UNORM,
                    width,
                    height,
                    1,
                    1
            );
            MetalGpuTexture previous = this.hdrSemanticMask;
            this.hdrSemanticMask = replacement;
            this.hdrSemanticMaskClearedSubmitIndex = Long.MIN_VALUE;
            this.hdrSemanticMaskTouchedSubmitIndex = Long.MIN_VALUE;
            if (previous != null) {
                previous.close();
            }
        }

        long submitIndex = this.commandEncoder.currentSubmitIndex();
        boolean clear = this.hdrSemanticMaskClearedSubmitIndex != submitIndex;
        this.hdrSemanticMaskClearedSubmitIndex = submitIndex;
        this.hdrSemanticMaskTouchedSubmitIndex = submitIndex;
        return new SemanticAttachment(this.hdrSemanticMask.nativeHandle(), clear);
    }

    SemanticAttachment prepareL8ReactiveAttachment(final MetalGpuTexture source) {
        if (!this.isL8ReactiveWorldPassActive()) {
            throw new IllegalStateException(
                    "L8 reactive attachment requires an active Advanced Temporal world pass"
            );
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        int slot = (int) (submitIndex % FrameStatePacketRing.SLOT_COUNT);
        TemporalDiagnosticResources resources = Objects.requireNonNull(
                this.temporalDiagnosticResources,
                "Temporal resources disappeared during the L8 world pass"
        );
        MetalGpuTexture reactive = resources.pair(slot).reactive();
        if (!reactiveMaskCovers(reactive, source.getWidth(0), source.getHeight(0))) {
            throw new IllegalStateException(
                    "Temporal reactive texture is incompatible with the L8 scene attachment"
            );
        }
        boolean clear = this.l8ReactiveMaskClearedSubmitIndex != submitIndex;
        this.l8ReactiveMaskClearedSubmitIndex = submitIndex;
        this.l8ReactiveMaskTouchedSubmitIndex = submitIndex;
        return new SemanticAttachment(reactive.nativeHandle(), clear);
    }

    boolean materialReactiveAvailableForCurrentSubmit() {
        return this.l8ReactiveMaskTouchedSubmitIndex
                == this.commandEncoder.currentSubmitIndex();
    }

    /** Local rays render into the source frame for native, Spatial, Temporal and interpolation. */
    private boolean localGodRaysScalerPathSupported() {
        return !this.temporalDiagnosticsActive;
    }

    /** Called at device startup and when the player applies settings on the render thread. */
    public void refreshGodRaySettings() {
        RenderSystem.assertOnRenderThread();
        if (this.godRayCelestialPrototypeRenderer == null && GodRayCelestialPrototypeConfig.enabled()) {
            this.godRayCelestialPrototypeRenderer = new GodRayCelestialPrototypeRenderer(this);
        }
        if (this.godRayLocalPrototypeRenderer == null
                && GodRayLocalPrototypeConfig.requestedFor(this.rendererConfig.lightingPreset())
                && this.rendererConfig.improvedLighting()
                && this.requestedRenderContract == RenderContractMode.METALLUM
                && this.localGodRaysScalerPathSupported()) {
            this.godRayLocalPrototypeRenderer = new GodRayLocalPrototypeRenderer(this);
        }
        // Disabled passes stop encoding immediately. Retain their rings until device teardown.
    }

    private GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame prepareGodRayLocalSourceFrame(
            final FrameState frame,
            final @Nullable LightFrameSnapshot lightSnapshot,
            final @Nullable VoxelOccupancyGpuResources voxelResources,
            final VoxelClipmapController voxelController
    ) {
        this.godRayLocalVoxelResources = null;
        this.godRayLocalVoxelSnapshot = null;
        this.godRayLocalSourceBatch = null;
        GodRayLocalPrototypeRenderer renderer = this.godRayLocalPrototypeRenderer;
        if (renderer == null || !GodRayLocalPrototypeConfig.savedEnabled()
                || GodRayLocalPrototypeRenderer.effectiveRadianceScale() <= 0.0f
                || !this.localGodRaysScalerPathSupported()
                || frame.lightingModel() != LightingModel.ADVANCED
                || frame.renderContractMode() != RenderContractMode.METALLUM
                || lightSnapshot == null || lightSnapshot.world() == null
                || voxelResources == null || voxelResources != this.voxelOccupancyResources) {
            return null;
        }
        VoxelClipmapSnapshot snapshot = voxelController.snapshot();
        if (snapshot == null
                || snapshot.world().generation() != lightSnapshot.world().generation()
                || !snapshot.world().dimensionId().equals(lightSnapshot.world().dimensionId())
                || !voxelResources.matches(
                        frame.lightingGenerationId(), voxelResources.budget(), snapshot
                )) {
            return null;
        }
        GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame source = null;
        if (GodRayLocalPrototypeConfig.batchSourcesEnabled()) {
            GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame batch =
                    renderer.selectSources(lightSnapshot.world(), frame);
            if (batch == null) return null;
            this.godRayLocalSourceBatch = batch;
        } else {
            source = renderer.selectSource(lightSnapshot.world(), frame);
            if (source == null) return null;
        }
        this.godRayLocalVoxelResources = voxelResources;
        this.godRayLocalVoxelSnapshot = snapshot;
        return source;
    }

    // Draw into the background so glass attenuates the shafts with its own tint
    // and coverage. The later world snapshot still belongs to local emitters.
    void renderCelestialBeforeGlass(MetalGpuTexture source, MetalGpuTexture depth) {
        long submit = this.commandEncoder.currentSubmitIndex();
        if (this.glassRaySubmit == submit || !GodRayCelestialPrototypeConfig.enabled()
                || this.godRayCelestialPrototypeRenderer == null || !this.isAdvancedLightingWorldPassActive()) return;
        FrameState frame = this.frameStateTracker.previous();
        if (frame != null && frame.submitIndex() == submit
                && frame.renderExtent().width() == source.getWidth(0)
                && frame.renderExtent().height() == source.getHeight(0)
                && this.godRayCelestialPrototypeRenderer.render(source, depth,
                        this.sunShadowResourcesForCurrentFrame(), frame, frame.inFlightSlot())) {
            this.glassRaySubmit = submit;
        }
    }

    void renderHeatHaze(final MetalGpuTexture source, final MetalGpuTexture depth) {
        if (!source.isClosed() && !depth.isClosed() && (source.getFormat() == GpuFormat.RGBA16_FLOAT
                || source.getFormat() == GpuFormat.RGBA8_UNORM)) {
            this.heatHaze.render(this, source, depth, this.frameStateTracker.previous());
        }
    }

    boolean captureGodRayWorldScene(
            final MetalGpuTexture source,
            final MetalGpuTexture depth
    ) {
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        int inFlightSlot = (int) (submitIndex % MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT);
        GodRayWorldDepthSlot depthSlot = this.godRayWorldDepthSlots[inFlightSlot];
        depthSlot.invalidate();

        boolean celestialEnabled = this.glassRaySubmit != submitIndex && GodRayCelestialPrototypeConfig.enabled()
                && this.godRayCelestialPrototypeRenderer != null;
        FrameState frameState = this.frameStateTracker.previous();
        GodRayLocalPrototypeSourceSelector.SourceFrame localSource = this.godRayLocalSourceFrame;
        GodRayLocalPrototypeSourceSelector.SourceBatchFrame localBatch = this.godRayLocalSourceBatch;
        VoxelOccupancyGpuResources localVoxelResources = this.godRayLocalVoxelResources;
        VoxelClipmapSnapshot localVoxelSnapshot = this.godRayLocalVoxelSnapshot;
        boolean localSelectionMatches = localBatch != null
                ? localBatch.matches(frameState) && localBatch.primary().submitIndex() == submitIndex
                : localSource != null && localSource.matches(frameState)
                    && localSource.submitIndex() == submitIndex;
        boolean localEnabled = GodRayLocalPrototypeConfig.savedEnabled() && this.godRayLocalPrototypeRenderer != null
                && localVoxelResources != null && localVoxelResources == this.voxelOccupancyResources
                && localVoxelSnapshot != null && localSelectionMatches
                && localVoxelResources.matches(
                        frameState.lightingGenerationId(), localVoxelResources.budget(), localVoxelSnapshot
                );
        if ((!celestialEnabled && !localEnabled)
                || source.isClosed()
                || source.getFormat() != GpuFormat.RGBA16_FLOAT
                || depth == null
                || depth.isClosed()
                || depth.device() != this) {
            return false;
        }
        int width = source.getWidth(0);
        int height = source.getHeight(0);
        if (depth.getWidth(0) != width || depth.getHeight(0) != height) {
            return false;
        }

        if (frameState == null
                || frameState.submitIndex() != submitIndex
                || frameState.inFlightSlot() != inFlightSlot
                || frameState.renderExtent().width() != width
                || frameState.renderExtent().height() != height) {
            return false;
        }

        MetalGpuTexture worldDepthSnapshot = depthSlot.ensureTexture(
                this,
                inFlightSlot,
                depth,
                width,
                height
        );
        if (worldDepthSnapshot == null) {
            return false;
        }
        this.commandEncoder.copyTextureToTexture(
                depth,
                worldDepthSnapshot,
                0,
                0,
                0,
                0,
                0,
                width,
                height
        );
        depthSlot.record(submitIndex, width, height, frameState);
        if (!depthSlot.matches(submitIndex, width, height, depth.getFormat(), frameState)) {
            depthSlot.invalidate();
            return false;
        }

        boolean localIntegrated = false;
        if (localEnabled && this.godRayLocalPrototypeRenderer != null) {
            localIntegrated = localBatch != null
                    ? this.godRayLocalPrototypeRenderer.integrateBatch(
                            source, worldDepthSnapshot, localVoxelResources, localVoxelSnapshot,
                            frameState, inFlightSlot, localBatch
                    )
                    : this.godRayLocalPrototypeRenderer.integrate(
                            source, worldDepthSnapshot, localVoxelResources, localVoxelSnapshot,
                            frameState, inFlightSlot, localSource
                    );
        }
        boolean celestialRendered = false;
        if (celestialEnabled) {
            celestialRendered = this.godRayCelestialPrototypeRenderer.render(
                    source,
                    worldDepthSnapshot,
                    this.sunShadowResourcesForCurrentFrame(),
                    frameState,
                    inFlightSlot
            );
        }
        return localIntegrated || celestialRendered;
    }

    void captureHdrScene(
            final MetalGpuTexture source,
            @Nullable final MetalGpuTexture depth,
            final boolean worldSceneRendered
    ) {
        this.firstPersonDepthSnapshot = null;
        this.spatialSceneAvailable = !source.isClosed() && (MetalFxUpscaling.isActive()
                || source.getWidth(0) < MetalFxUpscaling.configuredDisplayWidth(source.getWidth(0))
                || source.getHeight(0) < MetalFxUpscaling.configuredDisplayHeight(source.getHeight(0)));
        this.spatialSceneSubmitIndex = this.spatialSceneAvailable
                ? this.commandEncoder.currentSubmitIndex()
                : Long.MIN_VALUE;
        this.hdrSceneAvailable = false;
        this.hdrSemanticSceneAvailable = false;
        this.resetHdrSceneColor();
        boolean diagnosticActive = GodRayVisibilityDiagnostic.isActive();
        boolean materialScene = this.isMaterialGenerationActive();
        RendererGenerationConfig generation = this.activeRendererGeneration;
        boolean legacyHdrScene = generation != null && usesLegacyHdrDepthSnapshot(
                generation.renderContractMode(), this.hdrEnhancedActive
        );
        boolean temporalScene = this.temporalScalingActive;
        boolean needsDepthSnapshot = legacyHdrScene || temporalScene || diagnosticActive;
        if (!shouldCaptureHdrScene(
                materialScene,
                worldSceneRendered,
                legacyHdrScene,
                temporalScene,
                diagnosticActive,
                source.isClosed()
        )) {
            return;
        }
        this.hdrWorldSceneAvailable = worldSceneRendered;

        int width = source.getWidth(0);
        int height = source.getHeight(0);
        if (needsDepthSnapshot
                && (depth == null
                || depth.isClosed()
                || depth.getWidth(0) != width
                || depth.getHeight(0) != height)) {
            if (diagnosticActive) {
                GodRayVisibilityDiagnostic.reportStatus(GodRayVisibilityDiagnostic.ExecutionStatus.ACTIVE_BUT_NO_DEPTH);
            }
            return;
        }
        if (worldSceneRendered && GodRayLocalPrototypeConfig.savedEnabled() && this.godRayLocalPrototypeRenderer != null
                && depth != null && !depth.isClosed() && depth.device() == this
                && depth.getWidth(0) == width && depth.getHeight(0) == height
                && source.getFormat() == GpuFormat.RGBA16_FLOAT) {
            FrameState localFrame = this.frameStateTracker.previous();
            GodRayLocalPrototypeSourceSelector.SourceFrame localSource = this.godRayLocalSourceFrame;
            GodRayLocalPrototypeSourceSelector.SourceBatchFrame localBatch = this.godRayLocalSourceBatch;
            long localSubmitIndex = this.commandEncoder.currentSubmitIndex();
            int localInFlightSlot = (int) (localSubmitIndex % MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT);
            TemporalDiagnosticResources.Pair localTemporalPair = null;
            if (temporalScene && this.temporalDiagnosticResources != null
                    && localFrame != null && this.temporalInputsEncodedSubmitIndex == localSubmitIndex
                    && this.temporalInputsEncodedFrameId == localFrame.frameId()) {
                localTemporalPair = this.temporalDiagnosticResources.pair(localInFlightSlot);
            }
            boolean temporalInputsReady = !temporalScene || (localTemporalPair != null
                    && localTemporalPair.reactive() != null && localTemporalPair.motion() != null);
            boolean localSelectionMatches = localBatch != null
                    ? localBatch.matches(localFrame) && localBatch.primary().submitIndex() == localSubmitIndex
                    : localSource != null && localSource.matches(localFrame)
                        && localSource.submitIndex() == localSubmitIndex;
            boolean localCompositeSucceeded = false;
            MetalGpuTexture localWorldDepth = null;
            if (temporalInputsReady && localSelectionMatches && localFrame != null
                    && localFrame.submitIndex() == localSubmitIndex
                    && localFrame.inFlightSlot() == localInFlightSlot) {
                GodRayWorldDepthSlot localDepthSlot = this.godRayWorldDepthSlots[localInFlightSlot];
                if (localDepthSlot.matches(
                        localSubmitIndex, width, height, depth.getFormat(), localFrame
                )) {
                    localWorldDepth = localDepthSlot.texture();
                    if (localBatch != null) {
                        localCompositeSucceeded = this.godRayLocalPrototypeRenderer.compositeLateBatch(
                                source, localDepthSlot.texture(), depth, localFrame,
                                localInFlightSlot, localBatch
                        );
                    } else {
                        localCompositeSucceeded = this.godRayLocalPrototypeRenderer.compositeLate(
                                source, localDepthSlot.texture(), depth, localFrame,
                                localInFlightSlot, localSource
                        );
                    }
                }
            }
            if (temporalScene && localFrame != null && localFrame.submitIndex() == localSubmitIndex
                    && localFrame.inFlightSlot() == localInFlightSlot) {
                if (!temporalInputsReady || !this.godRayLocalPrototypeRenderer.encodeTemporalReactiveMask(
                        localTemporalPair.motion(), localTemporalPair.reactive(), localWorldDepth,
                        depth, localFrame, localInFlightSlot, localCompositeSucceeded)) {
                    this.disableTemporalInputs("local God-Ray temporal reactive mask unavailable", null);
                }
            }
        }
        boolean directSpatialScene = MetalFxUpscaling.isActive();
        if (needsDepthSnapshot) {
            if (this.hdrSceneDepthSnapshot == null
                    || this.hdrSceneDepthSnapshot.isClosed()
                    || this.hdrSceneDepthSnapshot.getWidth(0) != width
                    || this.hdrSceneDepthSnapshot.getHeight(0) != height
                    || this.hdrSceneDepthSnapshot.getFormat() != depth.getFormat()) {
                if (this.hdrSceneDepthSnapshot != null) {
                    this.hdrSceneDepthSnapshot.close();
                }
                try {
                    this.hdrSceneDepthSnapshot = new MetalGpuTexture(
                            this,
                            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                            "Metallum scene depth snapshot",
                            depth.getFormat(),
                            width,
                            height,
                            1,
                            1
                    );
                } catch (RuntimeException exception) {
                    this.disableHdrEnhancement();
                    Metallum.LOGGER.error(
                            "Failed to allocate the HDR scene depth snapshot; continuing with EDR output",
                            exception
                    );
                    return;
                }
            }
        }

        if (directSpatialScene) {
            if (this.hdrSceneSnapshot != null) {
                this.hdrSceneSnapshot.close();
                this.hdrSceneSnapshot = null;
            }
            this.hdrDirectSceneSource = source;
            this.hdrSceneColorHandle = source.nativeHandle();
            this.hdrSceneColorState = HdrSceneColorState.DIRECT_SAFE;
            this.hdrDirectSceneRequiresSpatialScaling = true;
        } else {
            // Keep the live scene untouched while GUI redirection is being
            // prepared. The common native-HDR path samples it directly; a
            // snapshot is created lazily only if GUI must fall back to the
            // MainTarget and would otherwise overwrite the scene.
            this.hdrDirectSceneSource = source;
            this.hdrSceneColorState = HdrSceneColorState.PENDING_REDIRECT;
        }
        if (needsDepthSnapshot) {
            this.commandEncoder.copyTextureToTexture(
                    depth, this.hdrSceneDepthSnapshot, 0, 0, 0, 0, 0, width, height
            );
            if (temporalScene) {
                this.snapshotFirstPersonDepth(depth, width, height);
            }
        }
        if (diagnosticActive
                && this.hdrSceneDepthSnapshot != null
                && !this.hdrSceneDepthSnapshot.isClosed()) {
            boolean froxelMode = GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.FROXEL
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.WORLD_GRID_DEBUG
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.FREEZE_PHYSICAL_CAMERA
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.CAMERA_DELTA_DEBUG
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.HDR_PREVIEW
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.COMPONENT_RAW_VISIBILITY
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.COMPONENT_SCATTERING_ONLY
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.COMPONENT_PHASE_FUNCTION_ONLY
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.COMPONENT_EXTINCTION_ONLY
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.COMPONENT_FINAL_RADIANCE
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.FROXEL_CELL_ID_DEBUG
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.SUN_VISIBILITY_ONLY
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.FROXEL_WORLD_POSITION_DEBUG
                    || GodRayVisibilityDiagnostic.mode() == GodRayVisibilityDiagnostic.Mode.SUN_SHAFT_ONLY;
            boolean fullRes = GodRayVisibilityDiagnostic.resolution() == GodRayVisibilityDiagnostic.Resolution.FULL;
            int targetWidth = froxelMode ? 512 : (fullRes ? width : (width + 1) / 2);
            int targetHeight = froxelMode ? 144 : (fullRes ? height : (height + 1) / 2);
            if (this.godRayVisibilityTarget == null
                    || this.godRayVisibilityTarget.width != targetWidth
                    || this.godRayVisibilityTarget.height != targetHeight) {
                if (this.godRayVisibilityTarget != null) {
                    this.godRayVisibilityTarget.destroyBuffers();
                }
                this.godRayVisibilityTarget = this.createTrackedTextureTarget(
                        "Metallum God-Ray visibility target",
                        targetWidth,
                        targetHeight,
                        false,
                        GpuFormat.R16_FLOAT
                );
            }
            SunShadowGpuResources sunShadow = this.sunShadowResourcesForCurrentFrame();
            FrameState frameState = this.frameStateTracker.previous();
            if (this.godRayVisibilityRenderer != null) {
                int inFlightSlot = (int) (this.commandEncoder.currentSubmitIndex() % MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT);
                this.godRayVisibilityRenderer.render(
                        this.godRayVisibilityTarget,
                        this.hdrSceneDepthSnapshot,
                        sunShadow,
                        frameState,
                        inFlightSlot,
                        source
                );
            }
        }
        this.hdrSceneAvailable = true;
        this.hdrSceneWidth = width;
        this.hdrSceneHeight = height;
        this.hdrSceneSubmitIndex = this.commandEncoder.currentSubmitIndex();
        this.hdrUiHandle = MemorySegment.NULL;
        this.hdrUiSubmitIndex = Long.MIN_VALUE;
        this.hdrUiSuppressSceneEnhancement = false;
        this.hdrSceneDepthHandle = (legacyHdrScene || temporalScene)
                ? this.hdrSceneDepthSnapshot.nativeHandle()
                : MemorySegment.NULL;
        this.hdrSemanticSceneAvailable = legacyHdrScene
                && this.hdrSemanticMask != null
                && !this.hdrSemanticMask.isClosed()
                && this.hdrSemanticMask.getWidth(0) == width
                && this.hdrSemanticMask.getHeight(0) == height
                && this.hdrSemanticMaskTouchedSubmitIndex == this.hdrSceneSubmitIndex;
    }

    boolean materializeHdrSceneFallback(final MetalGpuTexture source) {
        if (this.hdrSceneColorState != HdrSceneColorState.PENDING_REDIRECT) {
            return true;
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        if (!this.isSceneRoutingActive()
                || !this.hdrSceneAvailable
                || this.hdrSceneSubmitIndex != submitIndex
                || this.hdrDirectSceneSource != source
                || source.isClosed()
                || source.getWidth(0) != this.hdrSceneWidth
                || source.getHeight(0) != this.hdrSceneHeight) {
            this.hdrSceneAvailable = false;
            this.hdrSemanticSceneAvailable = false;
            this.resetHdrSceneColor();
            return false;
        }

        int width = source.getWidth(0);
        int height = source.getHeight(0);
        try {
            if (this.hdrSceneSnapshot == null
                    || this.hdrSceneSnapshot.isClosed()
                    || this.hdrSceneSnapshot.getWidth(0) != width
                    || this.hdrSceneSnapshot.getHeight(0) != height
                    || this.hdrSceneSnapshot.getFormat() != source.getFormat()) {
                if (this.hdrSceneSnapshot != null) {
                    this.hdrSceneSnapshot.close();
                }
                this.hdrSceneSnapshot = new MetalGpuTexture(
                        this,
                        GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        "Metallum HDR scene snapshot",
                        source.getFormat(),
                        width,
                        height,
                        1,
                        1
                );
                Metallum.LOGGER.info("Pre-GUI fallback scene capture format: {}", source.getFormat());
            }
            this.commandEncoder.copyTextureToTexture(
                    source,
                    this.hdrSceneSnapshot,
                    0,
                    0,
                    0,
                    0,
                    0,
                    width,
                    height
            );
            this.hdrDirectSceneSource = null;
            this.hdrSceneColorHandle = this.hdrSceneSnapshot.nativeHandle();
            this.hdrSceneColorState = HdrSceneColorState.SNAPSHOT;
            return true;
        } catch (RuntimeException exception) {
            this.disableHdrEnhancement();
            Metallum.LOGGER.error(
                    "Failed to preserve the HDR scene before GUI fallback; continuing with EDR output",
                    exception
            );
            return false;
        }
    }

    // Resource reload can suspend material/HDR routing while MetalFX still
    // captures a scaled scene for the full-size GUI. The UI seed remains valid
    // for this submit only. consumeHdrSceneInputs still gates HDR separately.
    static boolean acceptsUiSeed(boolean sceneRouting, boolean spatialAvailable,
                                 long spatialSubmit, long currentSubmit, HdrSceneColorState state) {
        boolean spatial = spatialAvailable && spatialSubmit == currentSubmit;
        if (state == HdrSceneColorState.NONE) return spatial;
        return (sceneRouting || spatial)
                && (state == HdrSceneColorState.DIRECT_SAFE || state == HdrSceneColorState.PENDING_REDIRECT);
    }

    boolean confirmHdrUiRedirect(final MetalGpuTexture source) {
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        if (source.isClosed() || !acceptsUiSeed(this.isSceneRoutingActive(), this.spatialSceneAvailable,
                this.spatialSceneSubmitIndex, submitIndex, this.hdrSceneColorState)) {
            return false;
        }
        if (this.hdrSceneColorState == HdrSceneColorState.NONE) return true;
        if (!this.hdrSceneAvailable || this.hdrSceneSubmitIndex != submitIndex
                || this.hdrDirectSceneSource != source) {
            return false;
        }
        if (this.hdrSceneColorState == HdrSceneColorState.PENDING_REDIRECT) {
            this.hdrSceneColorHandle = source.nativeHandle();
            this.hdrSceneColorState = HdrSceneColorState.DIRECT_SAFE;
        }
        return this.hdrSceneColorState == HdrSceneColorState.DIRECT_SAFE;
    }

    void captureHdrUi(final MetalGpuTexture ui, final boolean suppressSceneEnhancement) {
        boolean seededUi = this.spatialSceneAvailable
                && this.spatialSceneSubmitIndex == this.commandEncoder.currentSubmitIndex();
        boolean hdrUi = this.isSceneRoutingActive()
                && this.hdrSceneAvailable
                && ui.getWidth(0) == this.hdrSceneWidth
                && ui.getHeight(0) == this.hdrSceneHeight;
        if (ui.isClosed() || ui.getFormat() != GpuFormat.RGBA8_UNORM || (!seededUi && !hdrUi)) {
            return;
        }
        this.commandEncoder.prepareTextureForRead(ui);
        this.hdrUiHandle = ui.nativeHandle();
        this.hdrUiSubmitIndex = this.commandEncoder.currentSubmitIndex();
        this.hdrUiSuppressSceneEnhancement = suppressSceneEnhancement;
    }

    void captureFrameInterpolationHandDepth(final MetalGpuTexture texture) {
        if (this.publishedRendererGeneration != null
                && this.temporalScalingActive) {
            this.firstPersonDepth = texture;
            this.firstPersonDepthSubmit = this.commandEncoder.currentSubmitIndex();
        }
    }

    private void snapshotFirstPersonDepth(
            final MetalGpuTexture sceneDepth, final int width, final int height
    ) {
        MetalGpuTexture handDepth = this.firstPersonDepth;
        this.firstPersonDepth = null;
        if (this.firstPersonDepthSubmit != this.commandEncoder.currentSubmitIndex()
                || handDepth == null || handDepth.isClosed()
                || handDepth.getWidth(0) != width || handDepth.getHeight(0) != height) {
            return;
        }
        if (handDepth == sceneDepth) {
            this.firstPersonDepthSnapshot = this.hdrSceneDepthSnapshot;
            return;
        }
        // Minecraft 26.3 can render first-person features with a separate depth target.
        MetalGpuTexture snapshot = this.alternateFirstPersonDepthSnapshot;
        try {
            if (snapshot == null || snapshot.isClosed() || snapshot.getWidth(0) != width
                    || snapshot.getHeight(0) != height || snapshot.getFormat() != handDepth.getFormat()) {
                if (snapshot != null) snapshot.close();
                snapshot = new MetalGpuTexture(
                        this, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        "Metallum first-person depth snapshot", handDepth.getFormat(), width, height, 1, 1
                );
                this.alternateFirstPersonDepthSnapshot = snapshot;
            }
            this.commandEncoder.copyTextureToTexture(handDepth, snapshot, 0, 0, 0, 0, 0, width, height);
            this.firstPersonDepthSnapshot = snapshot;
        } catch (RuntimeException exception) {
            Metallum.LOGGER.debug("First-person depth is unavailable for this frame", exception);
        }
    }

    boolean prepareHdrUiBackdrop(
            final MetalGpuTexture source,
            final MetalGpuTexture destination,
            final boolean hdrPrecomposeAllowed
    ) {
        boolean spatial = MetalFxUpscaling.isSpatialPathActive();
        boolean temporal = this.temporalScalingActive;
        boolean sceneReady = this.isHdrSceneReadyForUi(source);
        boolean compatible = sceneReady
                && !destination.isClosed()
                && source != destination
                && destination.getFormat() == GpuFormat.RGBA8_UNORM
                && source.getWidth(0) <= destination.getWidth(0)
                && source.getHeight(0) <= destination.getHeight(0);
        if (!compatible) {
            if (temporal) {
                Metallum.LOGGER.warn(
                        "MetalFX Temporal UI backdrop rejected before native encoding: sceneReady={}, source={}x{}, destination={}x{}, destinationClosed={}, destinationFormat={}",
                        sceneReady,
                        source.getWidth(0),
                        source.getHeight(0),
                        destination.getWidth(0),
                        destination.getHeight(0),
                        destination.isClosed(),
                        destination.getFormat()
                );
            }
            return false;
        }
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        boolean materialHdr = this.isMaterialHdrGenerationActive();
        boolean precomposeHdr = hdrPrecomposeAllowed
                && !GodRayVisibilityDiagnostic.isActive()
                && (materialHdr || this.hdrEnhancedActive)
                && this.hdrWorldSceneAvailable
                && this.hdrSceneAvailable
                && this.hdrSceneSubmitIndex == submitIndex
                && (this.hdrDirectSceneSource == null || this.hdrDirectSceneSource == source)
                && !this.hdrConfig.diagnosticPattern()
                && (materialHdr || !MetalNativeBridge.isNullHandle(this.hdrSceneDepthHandle));
        boolean directPerceptual = spatial
                && this.hdrOutputMode == HdrOutputMode.SDR
                && !precomposeHdr;
        MemorySegment semanticHandle = precomposeHdr
                && !materialHdr
                && this.hdrSemanticSceneAvailable
                && this.hdrSemanticMask != null
                ? this.hdrSemanticMask.nativeHandle()
                : MemorySegment.NULL;
        this.syncColorGradingOnRenderThread();
        int sourceEncoding = this.capturedFrameSourceEncoding(source);
        int result = this.commandEncoder.encodeHdrUiBackdrop(
                source,
                destination,
                sourceEncoding,
                (precomposeHdr || temporal) ? this.hdrSceneDepthHandle : MemorySegment.NULL,
                temporal && this.firstPersonDepthSubmit == submitIndex ? this.firstPersonDepthSnapshot : null,
                semanticHandle,
                precomposeHdr,
                directPerceptual,
                this.hdrCurrentHeadroom,
                this.hdrConfig
        );
        if (result <= 0 && temporal) {
            Metallum.LOGGER.warn(
                    "MetalFX Temporal native UI backdrop rejected (status={}): source={}x{} {}, destination={}x{}, encoding={}, materialHdr={}, precomposeHdr={}, depthAvailable={}",
                    result,
                    source.getWidth(0),
                    source.getHeight(0),
                    source.getFormat(),
                    destination.getWidth(0),
                    destination.getHeight(0),
                    sourceEncoding,
                    materialHdr,
                    precomposeHdr,
                    !MetalNativeBridge.isNullHandle(this.hdrSceneDepthHandle)
            );
        }
        this.spatialHdrPrecomposedSubmitIndex = result == 2 || result == 4
                ? submitIndex
                : Long.MIN_VALUE;
        if (result == 2 && !this.spatialHdrPrecomposeLogged) {
            this.spatialHdrPrecomposeLogged = true;
            Metallum.LOGGER.info(
                    "HDR world precompose is active with a full-resolution UI composite"
            );
        }
        if (result == 3 && !this.spatialPerceptualDirectLogged) {
            this.spatialPerceptualDirectLogged = true;
            Metallum.LOGGER.info(
                    "MetalFX SDR fast path is active: low-resolution perceptual input, direct full-resolution GUI output"
            );
        }
        if (result == 4 && !this.nativeHdrPrecomposeLogged) {
            this.nativeHdrPrecomposeLogged = true;
            Metallum.LOGGER.info(
                    "Native-resolution HDR fast path is active: fused HDR reconstruction and SDR UI seed, lightweight final composite"
            );
        }
        return result > 0;
    }

    void materializeHdrUiBackdrop(final MetalGpuTexture ui) {
        if (!ui.isClosed()) {
            this.commandEncoder.prepareTextureForRead(ui);
        }
    }

    void resolvePendingUiSeedForTexture(final MetalGpuTexture texture) {
        this.commandEncoder.discardPendingUiSeedForTexture(texture);
    }

    boolean isSpatialHdrPrecomposedForCurrentSubmit() {
        return this.spatialHdrPrecomposedSubmitIndex == this.commandEncoder.currentSubmitIndex();
    }

    boolean blurHdrUiBackdrop(
            final MetalGpuTexture rawScene,
            final MetalGpuTexture ui,
            final float radius
    ) {
        return this.isSpatialHdrPrecomposedForCurrentSubmit()
                && !rawScene.isClosed()
                && !ui.isClosed()
                && rawScene.getFormat() == GpuFormat.RGBA16_FLOAT
                && ui.getFormat() == GpuFormat.RGBA8_UNORM
                && this.commandEncoder.encodeCoherentMenuBlur(
                        rawScene,
                        ui,
                        radius,
                        this.hdrCurrentHeadroom
                );
    }

    boolean prepareSpatialScreenshot(
            final MetalGpuTexture rawScene,
            final MetalGpuTexture ui,
            final MetalGpuTexture destination
    ) {
        return MetalFxUpscaling.isSpatialPathActive()
                && (this.hdrEnhancedActive || this.isMaterialHdrGenerationActive())
                && !rawScene.isClosed()
                && !ui.isClosed()
                && !destination.isClosed()
                && rawScene.getFormat() == GpuFormat.RGBA16_FLOAT
                && ui.getFormat() == GpuFormat.RGBA8_UNORM
                && destination.getFormat() == GpuFormat.RGBA8_UNORM
                && ui.getWidth(0) == destination.getWidth(0)
                && ui.getHeight(0) == destination.getHeight(0)
                && this.commandEncoder.encodeSpatialScreenshot(
                        rawScene,
                        ui,
                        destination,
                        this.hdrCurrentHeadroom
                );
    }

    boolean isHdrSceneReadyForUi(final MetalGpuTexture source) {
        boolean spatialReady = this.spatialSceneAvailable
                && this.spatialSceneSubmitIndex == this.commandEncoder.currentSubmitIndex()
                && !source.isClosed();
        boolean hdrReady = this.isSceneRoutingActive()
                && this.hdrSceneAvailable
                && this.hdrSceneSubmitIndex == this.commandEncoder.currentSubmitIndex()
                && this.hdrSceneColorState != HdrSceneColorState.NONE
                && (this.hdrDirectSceneSource == null
                    || (this.hdrDirectSceneSource == source && !this.hdrDirectSceneSource.isClosed()))
                && !source.isClosed()
                && source.getWidth(0) == this.hdrSceneWidth
                && source.getHeight(0) == this.hdrSceneHeight;
        return spatialReady || hdrReady;
    }

    HdrSceneInputs consumeHdrSceneInputs(final MetalGpuTexture presentedSource) {
        long submitIndex = this.commandEncoder.currentSubmitIndex();
        MemorySegment uiHandle = this.hdrUiSubmitIndex == submitIndex
                ? this.hdrUiHandle
                : MemorySegment.NULL;
        if (GodRayVisibilityDiagnostic.isActive()) {
            return new HdrSceneInputs(
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    uiHandle,
                    false
            );
        }
        boolean directSourcePresent = this.hdrDirectSceneSource != null;
        boolean directRouteActive = !this.hdrDirectSceneRequiresSpatialScaling
                || MetalFxUpscaling.isActive();
        boolean sceneValid = this.isSceneRoutingActive()
                && this.hdrSceneAvailable
                && this.hdrSceneSubmitIndex == submitIndex
                && isHdrSceneColorConsumable(
                        this.hdrSceneColorState,
                        this.hdrWorldSceneAvailable,
                        !MetalNativeBridge.isNullHandle(this.hdrSceneColorHandle),
                        directSourcePresent,
                        this.hdrDirectSceneSource == presentedSource,
                        directSourcePresent && this.hdrDirectSceneSource.isClosed(),
                        directRouteActive
                )
                && !(this.hdrUiSubmitIndex == submitIndex && this.hdrUiSuppressSceneEnhancement);
        if (!sceneValid) {
            return MetalNativeBridge.isNullHandle(uiHandle)
                    ? HdrSceneInputs.NONE
                    : new HdrSceneInputs(
                            MemorySegment.NULL,
                            MemorySegment.NULL,
                            MemorySegment.NULL,
                            uiHandle,
                            false
                    );
        }
        boolean materialScene = this.isMaterialGenerationActive();
        MemorySegment semanticHandle = !materialScene
                && this.hdrSemanticSceneAvailable
                && this.hdrSemanticMask != null
                ? this.hdrSemanticMask.nativeHandle()
                : MemorySegment.NULL;
        return new HdrSceneInputs(
                this.hdrSceneColorHandle,
                materialScene ? MemorySegment.NULL : this.hdrSceneDepthHandle,
                semanticHandle,
                uiHandle,
                this.spatialHdrPrecomposedSubmitIndex == submitIndex
                        && !MetalNativeBridge.isNullHandle(uiHandle)
        );
    }

    private void resetHdrSceneColor() {
        this.hdrDirectSceneSource = null;
        this.hdrSceneColorHandle = MemorySegment.NULL;
        this.hdrSceneColorState = HdrSceneColorState.NONE;
        this.hdrDirectSceneRequiresSpatialScaling = false;
        this.hdrWorldSceneAvailable = false;
    }

    static boolean isHdrSceneColorConsumable(
            final HdrSceneColorState state,
            final boolean worldSceneAvailable,
            final boolean handlePresent,
            final boolean directSourcePresent,
            final boolean directSourceMatchesPresented,
            final boolean directSourceClosed,
            final boolean directRouteActive
    ) {
        if (!worldSceneAvailable || !handlePresent) {
            return false;
        }
        return switch (state) {
            case SNAPSHOT -> !directSourcePresent;
            case DIRECT_SAFE -> directSourcePresent
                    && directSourceMatchesPresented
                    && !directSourceClosed
                    && directRouteActive;
            case NONE, PENDING_REDIRECT -> false;
        };
    }

    void queueResourceRelease(final MemorySegment handle) {
        this.commandEncoder.queueForDestroy(() -> MetalNativeBridge.metallum_release_object(handle));
    }

    /** The native context retains all reflection textures until its own in-flight build completes. */
    private void queueFrozenReflectionContextRelease(final MemorySegment context) {
        this.commandEncoder.queueForDestroy(
                () -> MetalNativeBridge.metallum_radiance_context_destroy(context)
        );
    }

    void queueResourceRelease(final MemorySegment handle, final Runnable afterRelease) {
        this.commandEncoder.queueForDestroy(() -> {
            try {
                MetalNativeBridge.metallum_release_object(handle);
            } finally {
                afterRelease.run();
            }
        });
    }

    void queueStaticGeometryBufferRelease(final MemorySegment handle) {
        this.commandEncoder.queueForDestroy(
                () -> MetalNativeBridge.metallum_release_static_geometry_buffer(handle)
        );
    }

    void queueStaticGeometryBufferRelease(final MemorySegment handle, final Runnable afterRelease) {
        this.commandEncoder.queueForDestroy(() -> {
            try {
                MetalNativeBridge.metallum_release_static_geometry_buffer(handle);
            } finally {
                afterRelease.run();
            }
        });
    }

    /** Speculative reload work only installs complete pipelines into the normal identity cache. */
    public static boolean canPrewarmNativeTerrain() {
        return NativeTerrainRaster.coversAdvancedTerrainSources();
    }

    public int prewarmTerrain(final java.util.function.Function<TerrainPass, RenderPipeline> programs) {
        RenderSystem.assertOnRenderThread();
        try (SodiumPreflightShaderCompiler.Scope ignored = SodiumPreflightShaderCompiler.begin();
             SodiumNativePreflight nativeScope = SodiumNativePreflight.begin(this)) {
            int nativePasses = 0;
            for (TerrainPass pass : TerrainPass.values()) {
                RenderPipeline pipeline = programs.apply(pass);
                if (warmSodiumTerrainPipeline(pipeline, null)) nativePasses++;
                if (WaterHiZReflectionRenderer.requested()) {
                    WaterReducedReflectionRenderer.prewarmHiZReceiver(this, pipeline);
                }
                var shaders = net.minecraft.client.Minecraft.getInstance().getShaderManager();
                if (pass == TerrainPass.SOLID) HalfDiffuseRenderer.prewarm(this, pipeline, shaders);
                if (pass == TerrainPass.CUTOUT) SparseSolidMissCapture.prewarmErase(this, pipeline, shaders);
            }
            return nativePasses;
        }
    }

    boolean warmSodiumTerrainPipeline(final RenderPipeline pipeline, final ShaderSource shaderSource) {
        this.refreshTerrainSpecialization();
        MetalCompiledRenderPipeline existing = this.compiledPipelines.get(pipeline);
        if (existing != null) {
            if (!existing.isValid()) {
                throw new IllegalStateException("Existing terrain pipeline is invalid: " + pipeline.getLocation());
            }
            return existing.hasNativeAdvancedTerrainCoverage();
        }
        ShaderSource source = shaderSource == null ? this.defaultShaderSource : shaderSource;
        try (var warmup = com.metallum.client.renderer.OptionalShaderWarmup.begin()) {
            MetalCompiledRenderPipeline compiled = MetalCrossShaderCompiler.compile(this, pipeline, source);
            String rejection = warmup.rejection();
            if (!compiled.isValid() || rejection != null) {
                compiled.close();
                throw new IllegalStateException("Optional terrain pipeline rejected: "
                        + pipeline.getLocation() + (rejection == null ? "" : " (" + rejection + ")"));
            }
            this.compiledPipelines.put(pipeline, compiled);
            return compiled.hasNativeAdvancedTerrainCoverage();
        }
    }

    /** Track the terrain shader specialization of the newly published atlas. */
    public void refreshTerrainMaterialShaders() {
        RenderSystem.assertOnRenderThread();
        boolean authored = com.metallum.client.material.labpbr.LabPbrAtlasRegistry.baseTextureView() == null
                || com.metallum.client.material.labpbr.LabPbrAtlasRegistry.mappedSpriteCount() > 0;
        if (this.terrainAuthoredLabPbr == authored) {
            return;
        }
        this.terrainAuthoredLabPbr = authored;
        // The shader reload already cleared the old generation. Avoid discarding unrelated
        // pipelines compiled during reload when none use the previous terrain specialization.
        if (!this.inactiveTerrain.isEmpty()
                || this.compiledPipelines.keySet().stream().anyMatch(MetalDevice::isTerrainShader)) {
            this.clearPipelineCache();
        }
    }

    MetalCompiledRenderPipeline getOrCompilePipeline(final RenderPipeline pipeline) {
        this.refreshTerrainSpecialization();
        return this.compiledPipelines.computeIfAbsent(pipeline, p -> MetalCrossShaderCompiler.compile(this, p, this.defaultShaderSource));
    }

    /** Actual first-Geometry source seam, after bindDrawState. Prefix sky/clear coverage is separate. */
    boolean captureSignedMetalLabBoundInputs(SignedMetalLabBoundInputs inputs, MetalRenderPass actualProducerPass) {
        return com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                && inputs != null && this.isAdvancedLightingWorldPassActive()
                && this.geometryReflectionResources != null && this.localVoxelShadowResources != null
                && inputs.capture(this.geometryReflectionResources, this.localVoxelShadowResources,
                        this.commandEncoder, actualProducerPass);
    }

    MetalGpuBuffer signedMetalLabOwnedPacketRing() {
        return this.localVoxelShadowResources == null ? null : this.localVoxelShadowResources.signedMetalLabPacketRing();
    }

    long signedMetalLabOwnedPacketBase(MetalGpuBuffer ring) {
        return this.localVoxelShadowResources == null ? -1 : this.localVoxelShadowResources.signedMetalLabPacketBase(ring);
    }

    /** Root-owned cold installation. Caller supplies the exact-artifact qualification receipt,
     * already persistent packet ring, current kernels and complete covering pipeline inventory.
     * No property/path/hash is treated as proof and no default code fabricates an attestation.
     * Once installed, ordinary first-primary-pass and first-Geometry hooks drive the whole path.
     */
    public boolean installSignedMetalLabGeneration(SignedMetalLabGenerationOwner.RootFixtureAttestation attestation,
            GpuBuffer persistentPacketRing, MemorySegment filterFunction, MemorySegment replaceFunction,
            Collection<RenderPipeline> coveringPipelines) {
        return installSignedMetalLabAdmission(attestation, persistentPacketRing, filterFunction, replaceFunction, coveringPipelines);
    }

    private boolean installSignedMetalLabAdmission(SignedMetalLabGenerationOwner.Admission admission,
            GpuBuffer persistentPacketRing, MemorySegment filterFunction, MemorySegment replaceFunction,
            Collection<RenderPipeline> coveringPipelines) {
        RenderSystem.assertOnRenderThread();
        Object currentPrimary = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.phasedCoverageAvailable()
                || this.commandEncoder.hasOpenCommandBufferForResizeBoundary()
                || admission == null || !admission.matches(this)
                || !(persistentPacketRing instanceof MetalGpuBuffer ring)
                || !(currentPrimary instanceof com.mojang.blaze3d.pipeline.MainTarget primary)
                || coveringPipelines == null || coveringPipelines.isEmpty()) {
            if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.warn(
                    "SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=boundary phased={} open_cb={} admission={} ring_type={} primary_type={} covering={} qualified=false",
                    com.metallum.client.metal.render.bridge.SignedMetalLabNative.phasedCoverageAvailable(),
                    this.commandEncoder.hasOpenCommandBufferForResizeBoundary(), admission != null && admission.matches(this),
                    persistentPacketRing == null ? "null" : persistentPacketRing.getClass().getName(),
                    currentPrimary == null ? "null" : currentPrimary.getClass().getName(),
                    coveringPipelines == null ? -1 : coveringPipelines.size());
            return false;
        }
        this.uninstallSignedMetalLabGeneration();
        boolean hasProducer = false;
        try {
            for (RenderPipeline pipeline : coveringPipelines) {
                if (pipeline == null || !this.preflightSignedMetalLabPipeline(pipeline)) {
                    if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.warn(
                            "SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=writer_preflight pipeline={} qualified=false",
                            pipeline == null ? "null" : pipeline.getLocation());
                    return false;
                }
                MetalCompiledRenderPipeline compiled = getOrCompilePipeline(pipeline);
                var mapping = compiled.signedMetalLabProducerMapping();
                if (mapping != null && mapping != admission.emittedMapping()) {
                    if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.warn(
                            "SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=producer_mapping pipeline={} actual={} expected={} qualified=false",
                            pipeline.getLocation(), mapping, admission.emittedMapping());
                    return false;
                }
                hasProducer |= mapping != null;
                if (!compiled.preflightAllSignedMetalLabPipelines()) {
                    if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.warn(
                            "SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=all_flavor_PSO pipeline={} qualified=false", pipeline.getLocation());
                    return false;
                }
            }
        } catch (ShaderCompileException | IllegalStateException failure) {
            Metallum.LOGGER.warn("Signed roughness lab generation refused during cold pipeline preflight", failure);
            return false;
        }
        if (!hasProducer) {
            if (SignedMetalLabGameProbe.enabled()) Metallum.LOGGER.warn("SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=no_producer qualified=false");
            return false;
        }
        this.signedMetalLabGenerationOwner = SignedMetalLabGenerationOwner.create(this, this.commandEncoder,
                primary, ring, filterFunction, replaceFunction, admission);
        if (this.signedMetalLabGenerationOwner == null && SignedMetalLabGameProbe.enabled()) {
            var color = primary.getColorTexture(); var depth = primary.getDepthTexture();
            Metallum.LOGGER.warn("SIGNED_METAL_GAME_PROBE INSTALL_REFUSED stage=owner_create open_cb={} fp16_requested={} output={} extent={}x{} scene_format={} depth_format={} scene_usage={} scene_write={} ring_cpu={} ring_private={} ring_base={} qualified=false",
                    this.commandEncoder.hasOpenCommandBufferForResizeBoundary(), MetallumMaterialState.requiresFp16Scene(),
                    this.hdrOutputMode().nativeValue(), primary.width, primary.height, color == null ? "null" : color.getFormat(),
                    depth == null ? "null" : depth.getFormat(), color == null ? -1 : color.usage(),
                    color instanceof MetalGpuTexture metal && metal.hasSignedMetalLabSceneWrite(), ring.hasCpuVisibleStorage(),
                    ring == this.signedMetalLabOwnedPacketRing(), this.signedMetalLabOwnedPacketBase(ring));
        }
        return this.signedMetalLabGenerationOwner != null;
    }

    /** Packaged-kernel entry point for the root's qualified fixture; no loose source/functions. */
    public boolean installSignedMetalLabGeneration(SignedMetalLabGenerationOwner.RootFixtureAttestation attestation,
            GpuBuffer persistentPacketRing, Collection<RenderPipeline> coveringPipelines) {
        return installSignedMetalLabGeneration(attestation, persistentPacketRing, MemorySegment.NULL,
                MemorySegment.NULL, coveringPipelines);
    }

    public synchronized long signedMetalLabRendererGeneration() { return this.rendererGenerationId; }
    long signedMetalLabSubmitIndex() { return this.commandEncoder.currentSubmitIndex(); }
    boolean hasObservedSignedMetalLabRuntimeOrigin(String origin) {
        return this.signedMetalLabGameProbe.hasObservedRuntimeOrigin(origin);
    }

    boolean installSignedMetalLabRuntime(SignedMetalLabGenerationOwner.ObservedRuntimeAdmission acquisition,
            Collection<RenderPipeline> observedCoveringPipelines) {
        return installSignedMetalLabAdmission(acquisition, signedMetalLabOwnedPacketRing(), MemorySegment.NULL,
                MemorySegment.NULL, observedCoveringPipelines);
    }

    void observeSignedMetalLabPipeline(RenderPipeline pipeline, MetalGpuTexture color, boolean actualDrawBinding) {
        this.signedMetalLabGameProbe.observe(pipeline, color, actualDrawBinding);
    }

    void observeSignedMetalLabHdr(MetalGpuTexture source, boolean actualDirectHdr) {
        this.signedMetalLabGameProbe.observeHdr(source, actualDirectHdr);
    }

    void afterSignedMetalLabSubmit() {
        if (!this.signedMetalLabPrimaryAllocationSubmission)
            this.signedMetalLabGameProbe.afterSubmit(this.commandEncoder.currentSubmitIndex());
    }

    public void uninstallSignedMetalLabGeneration() {
        RenderSystem.assertOnRenderThread();
        if (this.signedMetalLabGenerationOwner == null) return;
        this.signedMetalLabGenerationOwner.close();
        this.signedMetalLabGenerationOwner = null;
    }

    void beforeSignedMetalLabPrimaryPass(MetalGpuTexture color, MetalGpuTexture depth, SignedMetalLabWriterKind kind) {
        this.commandEncoder.detachRefusedSignedMetalLabFrame();
        if (this.signedMetalLabGenerationOwner == null) return;
        if (!this.signedMetalLabGenerationOwner.current()) { this.uninstallSignedMetalLabGeneration(); return; }
        this.signedMetalLabGenerationOwner.beforePrimaryPass(color, depth, kind);
    }

    void prepareGeometryReflectionEntityTextureArrayUploads(MetalCommandEncoder commands) {
        if (this.geometryReflectionResources != null
                && com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture
                        .entityTextureArrayEnabled()) {
            this.geometryReflectionResources.prepareEntityTextureArrayUploads(commands);
        }
    }

    boolean geometryReflectionModelsPending() {
        return this.geometryReflectionResources != null && this.geometryReflectionResources.modelsPending();
    }

    boolean hasSignedMetalLabGeneration() { return this.signedMetalLabGenerationOwner != null; }

    /** Call only during explicit lab shader-cache/generation preflight, before any lab PSO draw.
     * A later unpreflighted covering pipeline cancels blur through the actual draw seam.
     */
    boolean preflightSignedMetalLabPipeline(final RenderPipeline pipeline) throws ShaderCompileException {
        if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()) return false;
        MetalCompiledRenderPipeline compiled = getOrCompilePipeline(pipeline);
        for (HdrShaderFlavor flavor : compiled.signedMetalLabPreflightFlavors()) {
            if (flavor == HdrShaderFlavor.SUN_SHADOW || compiled.hasSignedMetalLabWriter(flavor)) continue;
            var variant = MetalCrossShaderCompiler.compileSignedMetalLabVariant(
                    this,pipeline,this.defaultShaderSource,flavor,compiled.resources());
            SignedMetalLabGameProbe.recordCodegen(pipeline, flavor, variant);
            if (!compiled.installSignedMetalLabVariant(flavor,variant)) return false;
        }
        return true;
    }

    private static boolean isTerrainShader(RenderPipeline pipeline) {
        return NativeTerrainRaster.isVanillaTerrain(pipeline)
                || isSpecializedTerrainFragment(pipeline.getFragmentShader());
    }

    boolean terrainThinSss() {
        return this.terrainThinSss;
    }

    // Only exchange terrain PSOs at a zero crossing. Keeping both variants alive
    // avoids a GPU drain and recompilation when a style preview is cancelled.
    private void refreshThinSss() {
        boolean enabled = ThinSssConfig.activeForThisRun() && ThinSssConfig.runtimeStrength() > 0.0f
                && VisualStyleRuntime.activeResolvedProfile().thinSssStrength() > 0.0f;
        if (this.terrainThinSss == enabled) return;
        this.terrainThinSss = enabled;
        Map<RenderPipeline, MetalCompiledRenderPipeline> next = this.inactiveTerrain;
        this.inactiveTerrain = new IdentityHashMap<>();
        this.compiledPipelines.entrySet().removeIf(entry -> {
            if (!isTerrainShader(entry.getKey())) return false;
            this.inactiveTerrain.put(entry.getKey(), entry.getValue());
            return true;
        });
        this.compiledPipelines.putAll(next);
        if (this.sunShadowResources != null) this.sunShadowResources.invalidate();
    }

    /** Keep all terrain specializations stable throughout a submit. */
    private void refreshTerrainSpecialization() {
        // A cache clear drains the submit and closes its render pass. Let frame publication
        // pick up the change when pipeline lookup occurs inside a live pass (e.g. the lightmap).
        if (this.commandEncoder.hasActiveRenderPass()) return;
        long submit = this.commandEncoder.currentSubmitIndex();
        if (this.terrainReflectionCheckedSubmit == submit && this.terrainReflectionOwners != null) {
            return;
        }
        this.terrainReflectionCheckedSubmit = submit;
        this.refreshThinSss();
        var current = new ReflectionSourceSpecialization.Owners(
                ScreenSpaceReflectionRenderer.isTraceRequested(),
                PlanarReflectionConfig.captureMode() != PlanarReflectionConfig.CaptureMode.DISABLED,
                VertexReflectionExperiment.isLayoutEnabled(),
                com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.layoutEnabled(),
                !com.metallum.client.lighting.reflection.WaterReflectionConfig.isOff(),
                WaterHiZReflectionRenderer.requested()
        );
        var previous = this.terrainReflectionOwners;
        this.terrainReflectionOwners = current;
        if (previous != null && !previous.equals(current)) {
            this.clearPipelineCache();
            if (previous.vertex() != current.vertex()) {
                this.closeFrozenReflectionResources();
            }
            Metallum.LOGGER.info("Refreshed terrain reflection shader options: {}", current);
        }
    }

    IntermediaryShaderModule getOrCompileShader(
            final Identifier id,
            final ShaderType type,
            final ShaderDefines defines,
            final ShaderSource shaderSource,
            final HdrShaderFlavor flavor
    ) {
        ShaderCompilationRequest request = this.prepareShaderCompilation(id, type, defines, shaderSource, flavor);
        if (request.module() != null) return request.module();
        try {
            return this.compileAndPublish(request,
                    SodiumPreflightShaderCompiler.compile(request.debugName(), request.sourceWithDefines(), request.type()));
        } catch (ShaderCompileException e) {
            throw new IllegalStateException("Failed to compile " + flavor + " shader " + id, e);
        }
    }

    ShaderModulePair getOrCompileShaderPair(
            final Identifier vertexId, final ShaderDefines vertexDefines,
            final Identifier fragmentId, final ShaderDefines fragmentDefines,
            final ShaderSource shaderSource, final HdrShaderFlavor flavor
    ) {
        ShaderCompilationRequest vertex = this.prepareShaderCompilation(
                vertexId, ShaderType.VERTEX, vertexDefines, shaderSource, flavor);
        ShaderCompilationRequest fragment = this.prepareShaderCompilation(
                fragmentId, ShaderType.FRAGMENT, fragmentDefines, shaderSource, flavor);
        java.util.concurrent.Future<IntermediaryShaderModule> worker = SodiumPreflightShaderCompiler.isActive()
                && vertex.needsCompilation() && fragment.needsCompilation()
                ? SodiumPreflightShaderCompiler.submit(fragment.debugName(), fragment.sourceWithDefines(), fragment.type())
                : null;
        IntermediaryShaderModule vertexModule;
        try {
            vertexModule = vertex.module() != null ? vertex.module() : this.compileAndPublish(vertex,
                    SodiumPreflightShaderCompiler.compile(vertex.debugName(), vertex.sourceWithDefines(), vertex.type()));
        } catch (ShaderCompileException failure) {
            if (worker != null) SodiumPreflightShaderCompiler.awaitAndClose(worker);
            throw new IllegalStateException("Failed to compile " + flavor + " shader " + vertexId, failure);
        } catch (RuntimeException | Error failure) {
            if (worker != null) SodiumPreflightShaderCompiler.awaitAndClose(worker);
            throw failure;
        }
        IntermediaryShaderModule fragmentModule;
        if (worker != null) {
            try {
                fragmentModule = this.compileAndPublish(fragment, SodiumPreflightShaderCompiler.await(worker));
            } catch (ShaderCompileException failure) {
                throw new IllegalStateException("Failed to compile " + flavor + " shader " + fragmentId, failure);
            }
        } else if (fragment.module() != null) {
            fragmentModule = fragment.module();
        } else {
            try {
                fragmentModule = this.compileAndPublish(fragment,
                        SodiumPreflightShaderCompiler.compile(fragment.debugName(), fragment.sourceWithDefines(), fragment.type()));
            } catch (ShaderCompileException failure) {
                throw new IllegalStateException("Failed to compile " + flavor + " shader " + fragmentId, failure);
            }
        }
        return new ShaderModulePair(vertexModule, fragmentModule);
    }

    private ShaderCompilationRequest prepareShaderCompilation(
            final Identifier id, final ShaderType type, final ShaderDefines defines,
            final ShaderSource shaderSource, final HdrShaderFlavor flavor
    ) {
        boolean terrainFragment = type == ShaderType.FRAGMENT && isSpecializedTerrainFragment(id);
        ShaderCompilationKey key = new ShaderCompilationKey(id, type, defines, flavor,
                terrainFragment ? this.terrainSunShadowBudget : null,
                terrainFragment ? this.terrainReflectionOwners : null,
                !terrainFragment || this.terrainAuthoredLabPbr, terrainFragment && this.terrainThinSss);
        IntermediaryShaderModule inMemory = this.shaderCache.get(key);
        if (inMemory != null) return ShaderCompilationRequest.ready(key, inMemory);

        String source = shaderSource.get(id, type);
        if (source == null) {
            if (com.metallum.client.renderer.OptionalShaderWarmup.isActive()) {
                return ShaderCompilationRequest.ready(key, IntermediaryShaderModule.INVALID);
            }
            this.shaderCache.put(key, IntermediaryShaderModule.INVALID);
            return ShaderCompilationRequest.ready(key, IntermediaryShaderModule.INVALID);
        }

        String flavorSource = prepareFlavorSource(key, source);
        SignedMetalLabWriterKind labKind = SignedMetalLabWriterKind.NONE;
        if (type == ShaderType.FRAGMENT && (defines.flags().contains(SignedMetalLabOutputs.DEFINE)
                || defines.values().containsKey(SignedMetalLabOutputs.DEFINE))) {
            if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()) {
                throw new IllegalStateException("Signed metal shader cache requires explicit lab opt-in");
            }
            boolean zeroOnly = defines.flags().contains(SignedMetalLabOutputs.ZERO_ONLY_DEFINE)
                    || defines.values().containsKey(SignedMetalLabOutputs.ZERO_ONLY_DEFINE);
            boolean geometryProducer = !zeroOnly && flavorSource.contains("METALLUM_GEOMETRY_REFLECTION_V1");
            flavorSource = geometryProducer ? SignedMetalLabShader.patchGeometry(flavorSource)
                    : SignedMetalLabShader.coveringZero(flavorSource);
            labKind = geometryProducer ? SignedMetalLabWriterKind.GEOMETRY_NEUTRAL_METAL
                    : SignedMetalLabWriterKind.ZERO_ONLY;
        }
        if (type == ShaderType.FRAGMENT && defines.flags().contains(GlassOpticsShader.DEFINE)) {
            flavorSource = GlassOpticsShader.apply(flavorSource,
                    key.terrainReflectionOwners() != null && key.terrainReflectionOwners().hybrid());
        }
        if (key.terrainReflectionOwners() != null && key.terrainReflectionOwners().hybrid()) {
            boolean receiver = defines.flags().contains(WaterHiZReflectionShader.CAPTURE);
            flavorSource = WaterHiZReflectionShader.apply(flavorSource,
                    receiver && flavorSource.contains("bool metallumReflectionSelectedV1()"));
        }
        String sourceWithDefines = prepareShaderSource(flavorSource, defines);
        String debugName = id.toDebugFileName() + "_" + flavor.name().toLowerCase(Locale.ROOT);
        MetalShaderDiskCache.CacheLookup disk = MetalShaderDiskCache.lookupDefault(debugName, sourceWithDefines, type);
        if (disk.module() != null) {
            this.publishShaderModule(key, disk.module(), labKind);
            return ShaderCompilationRequest.ready(key, disk.module());
        }
        return new ShaderCompilationRequest(key, type, debugName, sourceWithDefines, labKind, disk, null);
    }

    private IntermediaryShaderModule compileAndPublish(
            final ShaderCompilationRequest request, final IntermediaryShaderModule module
    ) {
        MetalShaderDiskCache.publishDefault(request.diskLookup(), module);
        this.publishShaderModule(request.key(), module, request.labKind());
        return module;
    }

    private void publishShaderModule(
            final ShaderCompilationKey key, final IntermediaryShaderModule module,
            final SignedMetalLabWriterKind labKind
    ) {
        this.shaderCache.put(key, module);
        if (module != IntermediaryShaderModule.INVALID && labKind != SignedMetalLabWriterKind.NONE) {
            this.signedMetalLabModuleKinds.put(module, labKind);
        }
    }

    record ShaderModulePair(IntermediaryShaderModule vertex, IntermediaryShaderModule fragment) { }

    private record ShaderCompilationRequest(
            ShaderCompilationKey key, ShaderType type, String debugName, String sourceWithDefines,
            SignedMetalLabWriterKind labKind, MetalShaderDiskCache.CacheLookup diskLookup,
            IntermediaryShaderModule module
    ) {
        static ShaderCompilationRequest ready(ShaderCompilationKey key, IntermediaryShaderModule module) {
            return new ShaderCompilationRequest(key, null, null, null, SignedMetalLabWriterKind.NONE, null, module);
        }
        boolean needsCompilation() { return this.module == null; }
    }

    boolean usesTwoCascadeTerrainPso(final RenderPipeline pipeline) {
        return this.terrainSunShadowBudget.cascadeCount() == 2
                && (NativeTerrainRaster.isVanillaTerrain(pipeline)
                    || isSpecializedTerrainFragment(pipeline.getFragmentShader()));
    }

    private static boolean isSpecializedTerrainFragment(final Identifier id) {
        return "sodium".equals(id.getNamespace())
                && AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH.equals(id.getPath());
    }

    SignedMetalLabWriterKind signedMetalLabModuleKind(IntermediaryShaderModule exactModule) {
        return this.signedMetalLabModuleKinds.getOrDefault(exactModule, SignedMetalLabWriterKind.NONE);
    }

    private static String prepareFlavorSource(final ShaderCompilationKey key, final String original) {
        return ShaderFlavorSource.prepare(key, original);
    }

    static boolean usesSemanticShaderFlavor(final HdrShaderFlavor flavor) {
        return flavor == HdrShaderFlavor.LEGACY_HDR_SEMANTIC
                || flavor == HdrShaderFlavor.SCENE_RASTER_LINEAR
                || flavor == HdrShaderFlavor.SCENE_POST_LINEAR;
    }

    static int advancedLightingAdmissionLimit(final LightingPreset preset) {
        Objects.requireNonNull(preset, "preset");
        return AdvancedLightingLayout.maxLightsForPreset(preset);
    }

    static VoxelClipmapLayout.Preset voxelPreset(final LightingPreset preset) {
        return switch (Objects.requireNonNull(preset, "preset")) {
            case PERFORMANCE -> VoxelClipmapLayout.Preset.PERFORMANCE;
            case BALANCED, HIGH -> VoxelClipmapLayout.Preset.BALANCED;
            case ULTRA -> VoxelClipmapLayout.Preset.ULTRA;
        };
    }

    private boolean refreshVoxelOccupancyResources(
            final RendererGenerationConfig generation
    ) {
        if (isVoxelRetrySuppressed(
                this.voxelRetrySuppressedRendererGeneration,
                this.voxelRetrySuppressedLightingGeneration,
                this.rendererGenerationId,
                this.lightingGenerationId
        )) {
            return false;
        }
        VoxelClipmapLayout.Budget budget = VoxelClipmapLayout.forPreset(
                voxelPreset(generation.lightingPreset())
        );
        VoxelClipmapSnapshot snapshot = VoxelClipmapController.global().snapshot();
        VoxelOccupancyGpuResources current = this.voxelOccupancyResources;
        if (current != null && (snapshot == null
                ? current.matchesGenerationAndBudget(this.lightingGenerationId, budget)
                : current.matches(this.lightingGenerationId, budget, snapshot))) {
            return true;
        }
        try {
            VoxelOccupancyGpuResources replacement = VoxelOccupancyGpuResources.create(
                    this.metalDeviceHandle,
                    this.lightingGenerationId,
                    budget,
                    snapshot
            );
            this.voxelOccupancyResources = replacement;
            this.observedVoxelNativeRejections = 0L;
            this.voxelFailureLogged = false;
            this.resetVoxelDebugChecksumState();
            this.voxelRetrySuppressedRendererGeneration = Long.MIN_VALUE;
            this.voxelRetrySuppressedLightingGeneration = Long.MIN_VALUE;
            if (current != null) {
                current.close();
            }
            return true;
        } catch (RuntimeException exception) {
            this.suppressVoxelRetryForGeneration(
                    this.rendererGenerationId,
                    this.lightingGenerationId,
                    "L5 voxel context refresh failed; retaining the established L3/L4 generation",
                    exception
            );
            if (current != null && current == this.voxelOccupancyResources) {
                this.voxelOccupancyResources = null;
                current.close();
            }
            return false;
        }
    }

    /** L5 has no consumer before L6, so its failure must not revoke an established L3/L4 frame. */
    static boolean retainsL3L4AfterVoxelFailure(
            final boolean lightingResourcesReady,
            final boolean shadowResourcesReady
    ) {
        return lightingResourcesReady && shadowResourcesReady;
    }

    static boolean shouldScheduleVoxelDebugChecksum(
            final boolean configured,
            final LightingModel lightingModel,
            final boolean voxelResourcesReady,
            final boolean advancedFrameReady,
            final boolean voxelUploadAttemptedThisFrame,
            final boolean runtimeDisabled,
            final long submitIndex,
            final long lastChecksumSubmitIndex
    ) {
        if (submitIndex < 0L) {
            throw new IllegalArgumentException("submitIndex must be non-negative");
        }
        return configured
                && lightingModel == LightingModel.ADVANCED
                && voxelResourcesReady
                && advancedFrameReady
                && !voxelUploadAttemptedThisFrame
                && !runtimeDisabled
                && (lastChecksumSubmitIndex < 0L
                || submitIndex - lastChecksumSubmitIndex >= VOXEL_DEBUG_CHECKSUM_CADENCE_FRAMES);
    }

    private void detectAsyncVoxelFailure() {
        VoxelOccupancyGpuResources current = this.voxelOccupancyResources;
        if (current == null) {
            return;
        }
        try {
            VoxelOccupancyGpuResources.CompletedStats stats = current.readLastCompletedStats();
            if (hasUnacknowledgedVoxelNativeRejection(
                    this.observedVoxelNativeRejections, stats.rejected())) {
                this.disableVoxelOccupancy("asynchronous L5 voxel command failed", null);
                return;
            }
            this.observedVoxelNativeRejections = stats.rejected();
        } catch (RuntimeException exception) {
            this.disableVoxelOccupancy("L5 voxel health query failed", exception);
        }
    }

    private void resetVoxelDebugChecksumState() {
        this.lastVoxelDebugChecksumSubmitIndex = Long.MIN_VALUE;
        this.voxelDebugChecksumRuntimeDisabled = false;
        this.voxelDebugChecksumFailureLogged = false;
    }

    static boolean hasUnacknowledgedVoxelNativeRejection(
            final long observedRejections,
            final long currentRejections
    ) {
        if (observedRejections < 0L || currentRejections < 0L) {
            throw new IllegalArgumentException("Native L5 rejection counters must be non-negative");
        }
        return currentRejections > observedRejections;
    }

    /** A failed L5 allocation gets one retry per renderer/lighting generation, never per frame. */
    static boolean isVoxelRetrySuppressed(
            final long suppressedRendererGeneration,
            final long suppressedLightingGeneration,
            final long rendererGeneration,
            final long lightingGeneration
    ) {
        return suppressedRendererGeneration == rendererGeneration
                && suppressedLightingGeneration == lightingGeneration;
    }

    private void acknowledgeVoxelNativeRejection(final VoxelOccupancyGpuResources resources) {
        try {
            this.observedVoxelNativeRejections = resources.readLastCompletedStats().rejected();
        } catch (RuntimeException exception) {
            this.disableVoxelOccupancy("L5 voxel rejection-baseline query failed", exception);
        }
    }

    private void disableVoxelOccupancy(final String reason, @Nullable final RuntimeException failure) {
        VoxelOccupancyGpuResources stale = this.voxelOccupancyResources;
        this.voxelOccupancyResources = null;
        this.observedVoxelNativeRejections = 0L;
        this.voxelTransientBusyLogged = false;
        VoxelClipmapController.global().recoverAfterGpuFailure();
        if (stale != null) {
            stale.close();
        }
        if (!this.voxelFailureLogged) {
            this.voxelFailureLogged = true;
            if (failure == null) {
                Metallum.LOGGER.warn("{}; disabling only L5 and retaining L3/L4", reason);
            } else {
                Metallum.LOGGER.warn("{}; disabling only L5 and retaining L3/L4", reason, failure);
            }
        }
    }

    private void suppressVoxelRetryForGeneration(
            final long rendererGeneration,
            final long lightingGeneration,
            final String reason,
            @Nullable final RuntimeException failure
    ) {
        this.voxelRetrySuppressedRendererGeneration = rendererGeneration;
        this.voxelRetrySuppressedLightingGeneration = lightingGeneration;
        if (!this.voxelFailureLogged) {
            this.voxelFailureLogged = true;
            if (failure == null) {
                Metallum.LOGGER.warn("{}; L5 retry is latched until the next generation", reason);
            } else {
                Metallum.LOGGER.warn(
                        "{}; L5 retry is latched until the next generation", reason, failure
                );
            }
        }
    }

    private void resetVoxelFailureForGeneration(
            final long rendererGeneration,
            final long lightingGeneration
    ) {
        if (!isVoxelRetrySuppressed(
                this.voxelRetrySuppressedRendererGeneration,
                this.voxelRetrySuppressedLightingGeneration,
                rendererGeneration,
                lightingGeneration
        )) {
            this.voxelRetrySuppressedRendererGeneration = Long.MIN_VALUE;
            this.voxelRetrySuppressedLightingGeneration = Long.MIN_VALUE;
            this.voxelFailureLogged = false;
        }
    }

    static FrameState.AdvancedLightingWork advancedLightingWork(final int lightCount) {
        return advancedLightingWork(lightCount, 0, false);
    }

    static FrameState.AdvancedLightingWork advancedLightingWork(
            final int lightCount,
            final int cascadeCount,
            final boolean shadowPass
    ) {
        if (lightCount < 0) {
            throw new IllegalArgumentException("Light count must be non-negative");
        }
        if (cascadeCount < 0 || cascadeCount > SunShadowLayout.MAX_CASCADES
                || (shadowPass && cascadeCount < 2)) {
            throw new IllegalArgumentException("Invalid per-frame cascade declaration");
        }
        long uploadBytes = Math.addExact(
                AdvancedLightingLayout.UPLOAD_HEADER_BYTES,
                Math.multiplyExact((long) lightCount, AdvancedLightingLayout.GPU_LIGHT_STRIDE)
        );
        if (cascadeCount > 0) {
            uploadBytes = Math.addExact(uploadBytes, SunShadowLayout.PARAMS_BYTES);
        }
        return new FrameState.AdvancedLightingWork(
                lightCount,
                (lightCount == 0
                        ? AdvancedLightingGpuResources.EMPTY_PRODUCTION_PASS_COUNT
                        : AdvancedLightingGpuResources.PRODUCTION_PASS_COUNT)
                        + (shadowPass ? SunShadowGpuResources.PRODUCTION_PASS_COUNT : 0),
                AdvancedLightingGpuResources.PRODUCTION_ENCODER_COUNT
                        + (shadowPass
                        ? cascadeCount * SunShadowGpuResources.MAX_ENCODERS_PER_CASCADE
                        : 0),
                AdvancedLightingGpuResources.RESIDENT_PSO_COUNT
                        + (cascadeCount > 0 ? SunShadowGpuResources.RESIDENT_PSO_COUNT : 0),
                AdvancedLightingGpuResources.PRODUCTION_WORK_QUEUE_COUNT,
                AdvancedLightingGpuResources.productionDispatchCount(lightCount),
                uploadBytes
        );
    }

    static FrameState.AdvancedLightingWork advancedLightingWork(
            final int lightCount,
            final int cascadeCount,
            final boolean shadowPass,
            final LocalVoxelShadowLayout.Budget localShadowBudget
    ) {
        FrameState.AdvancedLightingWork base = advancedLightingWork(
                lightCount, cascadeCount, shadowPass);
        return new FrameState.AdvancedLightingWork(
                base.lightCount(),
                Math.addExact(
                        base.passCount(), LocalVoxelShadowGpuResources.PRODUCTION_PASS_COUNT),
                Math.addExact(
                        base.encoderCount(),
                        LocalVoxelShadowGpuResources.PRODUCTION_ENCODER_COUNT),
                Math.addExact(
                        base.psoCount(), LocalVoxelShadowGpuResources.RESIDENT_PSO_COUNT),
                Math.addExact(
                        base.workQueueCount(),
                        LocalVoxelShadowGpuResources.PRODUCTION_WORK_QUEUE_COUNT
                ),
                Math.addExact(
                        base.dispatchCount(),
                        LocalVoxelShadowGpuResources.MAX_DYNAMIC_DISPATCH_COUNT),
                Math.addExact(
                        base.uploadBytes(),
                        LocalVoxelShadowGpuResources.frameUploadBytes(localShadowBudget)
                )
        );
    }

    static FrameState.AdvancedLightingWork withVoxelWork(
            final FrameState.AdvancedLightingWork base,
            final int patchCount,
            final long uploadBytes
    ) {
        Objects.requireNonNull(base, "base");
        if (patchCount <= 0 || uploadBytes <= 0L || base.isEmpty()) {
            throw new IllegalArgumentException("Invalid L5 per-frame work declaration");
        }
        return new FrameState.AdvancedLightingWork(
                base.lightCount(),
                Math.addExact(base.passCount(), VoxelOccupancyGpuResources.PRODUCTION_PASS_COUNT),
                Math.addExact(
                        base.encoderCount(),
                        VoxelOccupancyGpuResources.PRODUCTION_ENCODER_COUNT
                ),
                Math.addExact(base.psoCount(), VoxelOccupancyGpuResources.RESIDENT_PSO_COUNT),
                Math.addExact(
                        base.workQueueCount(), VoxelOccupancyGpuResources.PRODUCTION_WORK_QUEUE_COUNT
                ),
                Math.addExact(base.dispatchCount(), patchCount),
                Math.addExact(base.uploadBytes(), uploadBytes)
        );
    }

    private static FrameState.ResourceBytes resourceBytes(
            final RendererGenerationManifest manifest
    ) {
        return new FrameState.ResourceBytes(
                manifest.resourceBytes(RendererGenerationManifest.Domain.BASE),
                manifest.resourceBytes(RendererGenerationManifest.Domain.MATERIAL_ONLY),
                manifest.resourceBytes(RendererGenerationManifest.Domain.HDR_ONLY),
                manifest.resourceBytes(RendererGenerationManifest.Domain.ADVANCED_LIGHTING_ONLY),
                manifest.resourceBytes(RendererGenerationManifest.Domain.UPSCALE_ONLY),
                manifest.resourceBytes(RendererGenerationManifest.Domain.INTERPOLATION_ONLY),
                manifest.resourceBytes(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY)
        );
    }

    /** Source color format accepted by the Dynamic MetalFX workspace. */
    private static int temporalSourcePixelFormat(final RendererGenerationManifest manifest) {
        return (int) (manifest.sceneStorageContract().bytesPerPixel() == 8
                ? MTLPixelFormat.RGBA16Float.value
                : MTLPixelFormat.RGBA8Unorm.value);
    }

    private static String prepareShaderSource(final String source, final ShaderDefines defines) {
        String stripped = BLOCK_COMMENTS.matcher(source).replaceAll("");
        stripped = LINE_COMMENTS.matcher(stripped).replaceAll("").stripLeading();
        return GlslPreprocessor.injectDefines(stripped, defines);
    }

    void warmShaderLibraries(final Collection<MetalCompiledRenderPipeline.ShaderVariantSource> variants) {
        if (!SodiumNativePreflight.isActive()) return;
        synchronized (this.functionCache) {
            var missing = new java.util.LinkedHashSet<MslFunctionKey>();
            for (var variant : variants) {
                if (variant.terrainSpecialization() == null) {
                    missing.add(new MslFunctionKey(variant.vertexMsl(), variant.vertexEntryPoint(), null));
                    missing.add(new MslFunctionKey(variant.fragmentMsl(), variant.fragmentEntryPoint(), null));
                }
            }
            missing.removeAll(this.functionCache.keySet());
            var keys = List.copyOf(missing);
            for (int offset = 0; offset < keys.size(); offset += 4) {
                int count = Math.min(4, keys.size() - offset);
                if (count < 2) break;
                var sources = new String[count];
                var entries = new String[count];
                for (int i = 0; i < count; i++) {
                    var key = keys.get(offset + i);
                    sources[i] = key.msl();
                    entries[i] = key.entryPoint();
                }
                MemorySegment[] functions = MetalNativeBridge.createShaderFunctionsBatch(
                        this.metalDeviceHandle, sources, entries);
                if (functions == null) break;
                for (int i = 0; i < count; i++) {
                    if (!MetalNativeBridge.isNullHandle(functions[i])) {
                        this.functionCache.put(keys.get(offset + i), functions[i]);
                    }
                }
            }
        }
    }

    MemorySegment getOrCompileFunction(final String msl, final String entryPoint) {
        return getOrCompileFunction(msl, entryPoint, null);
    }

    MemorySegment getOrCompileFunction(final String msl, final String entryPoint,
                                       final NativeTerrainRaster.@Nullable Specialization specialization) {
        // Only cutout vertices read plant wind. Solid and translucent draws
        // still share the same vertex function regardless of fragment flags.
        final var functionConstants = specialization != null && "terrain_vertex_sodium".equals(entryPoint)
                ? new NativeTerrainRaster.Specialization(specialization.features() & 0b111,
                        specialization.pass() == 1 ? 1 : 0, 0)
                : specialization;
        synchronized (this.functionCache) {
            MemorySegment cached = this.functionCache.computeIfAbsent(
                    new MslFunctionKey(msl, entryPoint, functionConstants),
                    key -> {
                        MemorySegment compiled = functionConstants == null
                                ? MetalNativeBridge.metallum_create_shader_function(this.metalDeviceHandle, msl, entryPoint)
                                : MetalNativeBridge.createTerrainShaderFunction(this.metalDeviceHandle, entryPoint,
                                        functionConstants.features(), functionConstants.pass(), functionConstants.reflectionMode());
                        return MetalNativeBridge.isNullHandle(compiled)
                                && com.metallum.client.renderer.OptionalShaderWarmup.isActive()
                                ? null : compiled;
                    }
            );
            return cached == null ? MemorySegment.NULL : cached;
        }
    }

    boolean terrainAuthoredLabPbr() {
        return this.terrainAuthoredLabPbr;
    }

    boolean terrainHybridReflections() {
        return this.terrainReflectionOwners != null && this.terrainReflectionOwners.hybrid();
    }

    boolean terrainUsesSingleSunCompare() {
        return this.terrainSunShadowBudget.pcfRadiusTexels() == 0.0f;
    }

    record ShaderCompilationKey(
            Identifier id,
            ShaderType type,
            ShaderDefines defines,
            HdrShaderFlavor flavor,
            SunShadowLayout.@Nullable Budget terrainSunShadowBudget,
            ReflectionSourceSpecialization.@Nullable Owners terrainReflectionOwners,
            boolean terrainAuthoredLabPbr,
            boolean thinSss
    ) {
        private ShaderCompilationKey(Identifier id, ShaderType type, ShaderDefines defines, HdrShaderFlavor flavor) {
            this(id, type, defines, flavor, null, null, true, false);
        }
    }

    private record MslFunctionKey(String msl, String entryPoint,
                                  NativeTerrainRaster.@Nullable Specialization terrainSpecialization) {
    }

    private DeviceInfo buildDeviceInfo(final String deviceName) {
        DeviceType type = DeviceType.INTEGRATED;
        Set<String> underlyingExtensions = Set.of("CAMetalLayer", "MTLDevice");
        String osVersion = System.getProperty("os.version", "").trim();
        String driverDescription = "macOS " + osVersion;
        long maxMemoryAllocationSize = MetalNativeBridge.MTLDevice_maxMemoryAllocationSize(metalDeviceHandle);
        return new DeviceInfo(
                deviceName,
                "Apple",
                driverDescription,
                true,
                "Metal",
                1.0F,
                new DeviceLimits(16, 256, 16384, maxMemoryAllocationSize, 0, 1),
                new DeviceFeatures(false, false, true, true, true, false, true),
                underlyingExtensions,
                new HintsAndWorkarounds(false, false),
                type
        );
    }

    @Nullable
    private String resolveDebugLabel(@Nullable final Supplier<String> label) {
        return this.useLabels() && label != null ? label.get() : null;
    }
}
