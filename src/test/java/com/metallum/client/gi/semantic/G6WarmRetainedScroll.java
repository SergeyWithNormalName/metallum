package com.metallum.client.gi.semantic;

import com.metallum.client.gi.live.GiLiveContinuationValidation;
import com.metallum.client.gi.live.GiLiveCoordinator;
import com.metallum.client.gi.live.GiLiveEpoch;
import com.metallum.client.gi.live.GiLiveGpuResources;
import com.metallum.client.gi.live.GiLiveLayout;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.gi.source.GiDirectSourceGpuResources;
import com.metallum.client.gi.source.GiDynamicSourceCollector;
import com.metallum.client.gi.source.GiDynamicSourceSnapshot;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import com.metallum.client.gi.semantic.GiSemanticPalette;
import com.metallum.client.gi.semantic.GiSemanticFieldAssembler;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.gi.semantic.GiSemanticSectionSnapshot;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.gi.semantic.GiSemanticCoordinates;
import com.metallum.client.gi.semantic.GiSemanticValidity;
import com.metallum.client.gi.semantic.GiSemanticProvenance;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLCommandBuffer;
import com.metallum.client.metal.render.mtl.MTLCommandQueue;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLStorageMode;
import com.metallum.client.metal.render.mtl.MTLTextureUsage;

import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Real G2/G3 source -> production G6 atlas warm-up and retained scroll smoke. */
public final class G6WarmRetainedScroll {
    private static final String DIMENSION = "metallum:fixture";
    private static final int MAX_G3_SUBMITS = 32;
    private static final int WAIT_MS = 500;
    private static final long MAX_RUNTIME_NANOS = TimeUnit.SECONDS.toNanos(25L);
    private static long deadlineNanos;

    private G6WarmRetainedScroll() { }

    public static void main(String[] args) throws Exception {
        deadlineNanos = System.nanoTime() + MAX_RUNTIME_NANOS;
        requireNoMinecraftClient();
        System.out.printf("Java executable home=%s version=%s vendor=%s%n",
                System.getProperty("java.home"), System.getProperty("java.version"),
                System.getProperty("java.vendor"));
        System.out.println("CodeSource GiLiveGpuResources=" + codeSource(GiLiveGpuResources.class));
        System.out.println("CodeSource MetalNativeBridge=" + codeSource(MetalNativeBridge.class));
        System.out.println("CodeSource Fabric EnvType=" + codeSource(net.fabricmc.api.EnvType.class));
        System.out.println("CodeSource JSpecify Nullable=" + codeSource(org.jspecify.annotations.Nullable.class));
        System.out.println("CodeSource Minecraft GpuFormat=" + codeSource(com.mojang.blaze3d.GpuFormat.class));
        System.out.println("CodeSource SLF4J Logger=" + codeSource(org.slf4j.Logger.class));
        System.out.println("Native resource URL dylib="
                + MetalNativeBridge.class.getResource("/natives/macos/libmetallum.dylib"));
        System.out.println("Native resource URL metallib="
                + MetalNativeBridge.class.getResource("/natives/macos/metallum.metallib"));
        MemorySegment device = MetalNativeBridge.metallum_create_system_default_device();
        require(!MetalNativeBridge.isNullHandle(device), "no Metal device");
        MemorySegment layer = MemorySegment.NULL;
        MemorySegment fence = MemorySegment.NULL;
        MTLCommandQueue queue = null;
        GiDirectSourceCoordinator direct = null;
        GiLiveGpuResources live = null;
        try {
            printLoadedNativeArtifacts();
            layer = MetalNativeBridge.metallum_create_metal_layer(device, 1.0);
            require(!MetalNativeBridge.isNullHandle(layer), "no Metal layer");
            queue = MTLCommandQueue.create(device, layer);
            fence = MetalNativeBridge.metallum_create_fence(device);
            require(!MetalNativeBridge.isNullHandle(fence), "Metal fence creation failed");

            GiSemanticWorldToken world = new GiSemanticWorldToken(1, 1, 1, DIMENSION);
            GiSemanticPalette palette = GiSemanticPalette.build(1, 1, 1, List.of(
                    new GiSemanticPalette.Seed("fixture:stone", GiSemanticMaterial.STONE,
                            GiSemanticMedium.OPAQUE, 0.4F, 0.4F, 0.4F,
                            0, 0, 0, 0,
                            GiSemanticProvenance.MATERIAL_DERIVED
                                    | GiSemanticProvenance.RESOURCE_DERIVED)));
            GiSemanticFieldAssembler assembler = new GiSemanticFieldAssembler(world, palette, 0, 0, 0);
            publishScene(assembler, world, palette, false, 1L);
            GiSemanticTransportFieldView field = new GiSemanticTransportFieldView(assembler);
            GiSemanticDirectFieldView directField = new GiSemanticDirectFieldView(assembler);

            AdvancedLightRegistry registry = new AdvancedLightRegistry();
            Object worldIdentity = new Object();
            LightWorldToken lightWorld = registry.openWorld(worldIdentity, DIMENSION);
            GiDynamicSourceCollector collector = new GiDynamicSourceCollector(4, 100L);
            collector.beginTick(lightWorld, 1L);
            collector.offer(GiDynamicSourceCollector.entityAtWorldPosition(
                    lightWorld, UUID.fromString("00000000-0000-0000-0000-000000000042"),
                    8.5, 8.5, 8.5, 12.0F, 1.0F, 0.32F, 0.06F, 2.5F, 200));
            GiDynamicSourceSnapshot dynamic = collector.finishTick();
            direct = new GiDirectSourceCoordinator(device, queue.nativeHandle(), false, false,
                    MetalNativeBridge::metallum_release_object);
            live = GiLiveGpuResources.create(device, queue.nativeHandle(), direct.liveOwner(),
                    MetalNativeBridge::metallum_release_object);
            require(live != null, "G6 context creation failed");

            GiDirectSourceCoordinator.LiveSource[] sources = settleG3(
                    queue, fence, direct, directField, registry, dynamic, 1L);
            System.out.println("G3 native stats: " + direct.nativeStats());
            float[] warmG3Energy = probeG3(direct);
            require(warmG3Energy[0] > 1.0e-5F && warmG3Energy[1] > 1.0e-5F,
                    "warm G3 receiver/control lacks positive direct irradiance");
            GiLiveEpoch warmEpoch = epoch(1L, field, sources[0]);
            int invalidated = live.invalidate(warmEpoch, GiLiveLayout.ResetKind.WORLD, 1L);
            require(invalidated == GiLiveLayout.STATUS_OK, "initial G6 reset failed: " + invalidated);
            buildFullAtlas(queue, live, warmEpoch, field, sources, false, false,
                    new boolean[3]);
            GiLiveGpuResources.Stats warm = live.stats();
            require(warm.allCascadesReady()
                            && warm.receiverVisibleMask() == GiLiveLayout.READY_MASK_ALL,
                    "warm G6 atlas never became fully receiver-visible");
            GiLiveGpuResources.DebugProbeCapture warmCapture = probeReceiver(live);
            float warmEnergy = sampleMax(warmCapture, 0);
            float warmControlEnergy = sampleMax(warmCapture, 1);
            require(warmEnergy > 1.0e-5F && warmControlEnergy > 1.0e-5F,
                    "warm G6 receiver/control lacks positive irradiance");
            System.out.printf("warm G6 receiver SH=%g source-side control SH=%g%n",
                    warmEnergy, warmControlEnergy);

            // Probes are one-shot per context. Compare independent serial and grouped
            // builds first, then use a fresh context to check scroll/remap.
            live.close();
            direct.close();
            direct = new GiDirectSourceCoordinator(device, queue.nativeHandle(), false, false,
                    MetalNativeBridge::metallum_release_object);
            checkNearGroup(queue, fence, direct, directField, registry, dynamic);
            sources = settleG3(queue, fence, direct, directField, registry, dynamic, 5L);
            require(java.util.Arrays.equals(warmG3Energy, probeG3(direct)), "grouped G3 irradiance changed");
            live = GiLiveGpuResources.create(device, queue.nativeHandle(), direct.liveOwner(),
                    MetalNativeBridge::metallum_release_object);
            require(live != null, "concurrent G6 context creation failed");
            require(live.invalidate(warmEpoch, GiLiveLayout.ResetKind.WORLD, 1L)
                            == GiLiveLayout.STATUS_OK, "concurrent G6 reset failed");
            buildFullAtlas(queue, live, warmEpoch, field, sources, true, false, new boolean[3]);
            GiLiveContinuationValidation.compare(warmCapture, probeReceiver(live));

            live.close();
            live = GiLiveGpuResources.create(device, queue.nativeHandle(), direct.liveOwner(),
                    MetalNativeBridge::metallum_release_object);
            require(live != null, "scroll G6 context creation failed");
            require(live.invalidate(warmEpoch, GiLiveLayout.ResetKind.WORLD, 1L)
                            == GiLiveLayout.STATUS_OK,
                    "scroll G6 context warm reset failed");
            buildFullAtlas(queue, live, warmEpoch, field, sources, false, false,
                    new boolean[3]);
            System.out.printf("warm G6 ready=0x%x visible=0x%x G3_epoch=%s%n",
                    live.stats().readyMask(), live.stats().receiverVisibleMask(), sources[0].epoch());

            require(assembler.updateCamera(16, 0, 0), "fixture camera move did not scroll G2");
            sources = settleG3(queue, fence, direct, directField, registry, dynamic, 100L);
            GiLiveEpoch movedEpoch = epoch(2L, field, sources[0]);
            boolean[] scroll = new boolean[3];
            long[] required = new long[3];
            for (int cascade = 0; cascade < 3; cascade++) {
                scroll[cascade] = !warmEpoch.origin(cascade).equals(movedEpoch.origin(cascade));
                required[cascade] = sources[cascade].cumulativeAffectedBrickMask();
            }
            require(scroll[0], "near cascade did not scroll in the fixture");
            int planned = live.invalidatePlanned(movedEpoch, GiLiveLayout.ResetKind.SCROLL,
                    2L, true, false, scroll, required);
            require(planned == GiLiveLayout.STATUS_OK, "G6 scroll successor rejected: " + planned);

            // Each moved cascade needs its own native remap receipt. Keep C0 uncommitted long
            // enough to record the before-completion receiver bind, then retire all moved axes.
            int preCompletionVisible = GiLiveLayout.STATUS_INVALID;
            int expectedMovedCascadeMask = 0;
            int remappedCascadeMask = 0;
            for (int cascade = 0; cascade < 3; cascade++) {
                if (scroll[cascade]) expectedMovedCascadeMask |= 1 << cascade;
            }
            for (int cascade = 0; cascade < 3; cascade++) {
                if (!scroll[cascade]) continue;
                requireWithinTimeBudget("G6 remap");
                MTLCommandBuffer remapBuffer = queue.makeCommandBuffer(
                        "G6 warm-history scroll remap C" + cascade);
                int remap = live.encodeScrollRemap(remapBuffer.handle(), MemorySegment.NULL, 0,
                        movedEpoch, field, cascade, required[cascade]);
                require(remap == GiLiveLayout.STATUS_OK,
                        "G6 scroll remap C" + cascade + " rejected: " + remap);
                MemorySegment color = MemorySegment.NULL;
                try {
                    if (cascade == 0) {
                        color = MetalNativeBridge.metallum_create_texture_2d(device,
                                MTLPixelFormat.RGBA8Unorm, 1, 1, 1, 1, 0,
                                MTLTextureUsage.RenderTarget.value, MTLStorageMode.Private, true,
                                "G6WarmRetainedScroll");
                        require(!MetalNativeBridge.isNullHandle(color), "offscreen render target creation failed");
                        var encoder = remapBuffer.makeRenderCommandEncoder(color, MemorySegment.NULL,
                                MemorySegment.NULL, 1, 1, 0, 0, 0, 0, 0, 0, 0, 1, 0);
                        try {
                            preCompletionVisible = live.bindVertex(encoder.handle(), 0, true);
                        } finally {
                            encoder.endEncoding();
                        }
                        GiLiveGpuResources.Stats preCompletion = live.stats();
                        require(preCompletionVisible == GiLiveLayout.STATUS_OK,
                                "pending retained-history bind failed: " + preCompletionVisible);
                        require(preCompletion.buildInFlight()
                                        && (preCompletion.receiverVisibleMask() & (1 << cascade)) != 0
                                        && (preCompletion.lastBindVisibleMask() & (1 << cascade)) != 0,
                                "pending C0 bind did not expose the retained C0 receiver mask");
                        System.out.printf("scroll pending C0: bind=%d visible=0x%x inFlight=%s%n",
                                preCompletionVisible, preCompletion.receiverVisibleMask(),
                                preCompletion.buildInFlight());
                    }
                    remapBuffer.commit();
                    require(remapBuffer.waitUntilCompleted(WAIT_MS),
                            "scroll remap timed out C" + cascade);
                } finally {
                    if (!MetalNativeBridge.isNullHandle(color)) {
                        MetalNativeBridge.metallum_release_object(color);
                    }
                }
                GiLiveGpuResources.Stats remapped = live.stats();
                require((remapped.receiverVisibleMask() & (1 << cascade)) != 0,
                        "compatible scroll C" + cascade + " lost its own receiver-visible mask");
                remappedCascadeMask |= 1 << cascade;
                System.out.printf("scroll completed C%d: ready=0x%x visible=0x%x field=%d source=%d%n",
                        cascade, remapped.readyMask(), remapped.receiverVisibleMask(),
                        remapped.fieldGeneration(), remapped.sourceTick());
            }
            require((remappedCascadeMask & expectedMovedCascadeMask) == expectedMovedCascadeMask,
                    "not every shifted cascade received a completed remap");

            // Refresh all local bricks against the new exact G3/G2 epoch so the native one-shot
            // atlas probe can verify the rebuilt post-scroll state after asynchronous remap.
            buildFullAtlas(queue, live, movedEpoch, field, sources, false, true, scroll);
            GiLiveGpuResources.Stats settled = live.stats();
            require(settled.allCascadesReady()
                            && settled.receiverVisibleMask() == GiLiveLayout.READY_MASK_ALL,
                    "post-scroll atlas did not converge to full receiver visibility");
            GiLiveGpuResources.DebugProbeCapture capture = probeReceiver(live);
            float postScrollEnergy = sampleMax(capture, 0);
            float postScrollControl = sampleMax(capture, 1);
            require(postScrollEnergy > 1.0e-5F && postScrollControl > 1.0e-5F,
                    "post-scroll G6 receiver/control lost positive irradiance");
            System.out.printf("post-scroll rebuilt G6 receiver SH=%g control SH=%g%n",
                    postScrollEnergy, postScrollControl);
            verifyNearHistoryReset(queue, live, field, sources[0]);

            // Add a real opaque G2 blocker between the dynamic emitter and receiver. Settle
            // current G3 geometry/source replay first, then inspect only the completed state.
            publishScene(assembler, world, palette, true, 2L);
            sources = settleG3(queue, fence, direct, directField, registry, dynamic, 200L);
            float[] blockedG3Energy = probeG3(direct);
            require(blockedG3Energy[0] <= 1.0e-5F && blockedG3Energy[1] > 1.0e-5F,
                    "G3 far-side receiver/control post-blocker values unexpected: "
                            + java.util.Arrays.toString(blockedG3Energy));
            GiLiveEpoch blockedEpoch = epoch(3L, field, sources[0]);
            live.close();
            live = GiLiveGpuResources.create(device, queue.nativeHandle(), direct.liveOwner(),
                    MetalNativeBridge::metallum_release_object);
            require(live != null, "blocked G6 context creation failed");
            require(live.invalidate(blockedEpoch, GiLiveLayout.ResetKind.SOURCE, 3L)
                            == GiLiveLayout.STATUS_OK,
                    "blocked G6 reset failed");
            buildFullAtlas(queue, live, blockedEpoch, field, sources, false, false,
                    new boolean[3]);
            GiLiveGpuResources.DebugProbeCapture blockedCapture = probeReceiver(live);
            float blockedG6Energy = sampleMax(blockedCapture, 0);
            float blockedG6Control = sampleMax(blockedCapture, 1);
            require(blockedG6Energy <= 1.0e-5F && blockedG6Control > 1.0e-5F,
                    "G6 far-side receiver/control post-blocker values unexpected: receiver="
                            + blockedG6Energy + " control=" + blockedG6Control);
            System.out.printf("blocked post-replay: G3 receiver=%g control=%g; G6 receiver=%g control=%g%n",
                    blockedG3Energy[0], blockedG3Energy[1], blockedG6Energy, blockedG6Control);
            live.close();
            live = null;
            try (var coordinator = new GiLiveCoordinator(device, queue.nativeHandle(), direct,
                    GiLiveRuntime.resetDeviceState(), MetalNativeBridge::metallum_release_object)) {
                verifyGeometryProgress(queue, fence, coordinator, direct, assembler, world, palette,
                        field, directField, registry, worldIdentity, dynamic);
            }
            System.out.println("PASS: G3 dynamic source -> production G6 nonzero warm atlas -> "
                    + "retained scroll/remap -> nonzero post-completion probe -> "
                    + "cascade-local reset, captured-basis handoff, and rebuild -> "
                    + "opaque blocker with zero G3/G6 after completed replay; "
                    + "Sodium pixel shader remains untested");
        } finally {
            final GiLiveGpuResources closeLive = live;
            final GiDirectSourceCoordinator closeDirect = direct;
            final MTLCommandQueue closeQueue = queue;
            final MemorySegment closeFence = fence;
            final MemorySegment closeLayer = layer;
            cleanup("G6 resources", () -> { if (closeLive != null) closeLive.close(); });
            cleanup("G3 resources", () -> { if (closeDirect != null) closeDirect.close(); });
            cleanup("command queue", () -> { if (closeQueue != null) closeQueue.close(); });
            cleanup("fence", () -> {
                if (!MetalNativeBridge.isNullHandle(closeFence)) {
                    MetalNativeBridge.metallum_release_object(closeFence);
                }
            });
            cleanup("Metal layer", () -> {
                if (!MetalNativeBridge.isNullHandle(closeLayer)) {
                    MetalNativeBridge.metallum_release_object(closeLayer);
                }
            });
            cleanup("device caches", () -> MetalNativeBridge.metallum_release_device_caches(device));
            cleanup("device", () -> MetalNativeBridge.metallum_release_object(device));
        }
    }

    private static void verifyGeometryProgress(
            MTLCommandQueue queue, MemorySegment fence, GiLiveCoordinator coordinator,
            GiDirectSourceCoordinator direct, GiSemanticFieldAssembler assembler,
            GiSemanticWorldToken world, GiSemanticPalette palette, GiSemanticTransportFieldView field,
            GiSemanticDirectFieldView directField, AdvancedLightRegistry registry,
            Object worldIdentity, GiDynamicSourceSnapshot dynamic
    ) throws Exception {
        // Use the production coordinator rather than supplying required masks to Metal by hand.
        publishScene(assembler, world, palette, false, 3L);
        settleG3(queue, fence, direct, directField, registry, dynamic, 1000L);
        for (int i = 0; i < 24; i++) {
            advanceCoordinator(queue, fence, coordinator, field, dynamic, registry, 1100L + i);
        }
        require(coordinator.stats().allCascadesReady(), "coordinator did not warm all cascades");
        long before = coordinator.stats().cascadeBuilds0();
        long oldGeometry = field.geometryMutationGeneration(0);
        publishScene(assembler, world, palette, true, 4L);
        long geometry = field.geometryMutationGeneration(0);
        require(geometry != oldGeometry, "blocker failed to invalidate C0 geometry");
        int batches = GiLiveLayout.BRICKS_PER_CASCADE / GiLiveLayout.MAX_BRICKS_PER_SUBMIT;
        for (int i = 0; i < 2 * batches; i++) {
            long tick = 1200L + (MAX_G3_SUBMITS + 1L) * i;
            long previousEpoch = coordinator.stats().staticSourceEpoch();
            if (i > 0) {
                // Publish a registry tombstone outside every cascade. This changes the identity
                // between G6 submissions without touching any physical near source or occluder.
                registry.recordBlockChange(worldIdentity, DIMENSION,
                        GiSemanticCoordinates.sectionKey(100, 0, 0), i, i, null);
            }
            settleG3(queue, fence, direct, directField, registry, dynamic, tick);
            advanceCoordinator(queue, fence, coordinator, field, dynamic, registry, tick + MAX_G3_SUBMITS);
            var stats = coordinator.stats();
            require(field.geometryMutationGeneration(0) == geometry
                            && (i == 0 || stats.staticSourceEpoch() != previousEpoch),
                    "fixture did not isolate a metadata-only source change at step " + i);
            long completed = stats.cascadeBuilds0() - before;
            require(((stats.readyMask() & 1) != 0) == (completed == batches),
                    "incorrect C0 readiness after " + completed + " batches: " + coordinator.debugSummary());
            if (completed == batches) break;
        }
        require((coordinator.stats().readyMask() & 1) != 0,
                "source rollovers starved C0: " + coordinator.debugSummary());
        for (int i = 0; i < 24 && !coordinator.stats().allCascadesReady(); i++) {
            advanceCoordinator(queue, fence, coordinator, field, dynamic, registry, 1600L + i);
        }
        require(coordinator.stats().allCascadesReady(), "coordinator did not finish coarse recovery");
        var capture = probeReceiver(coordinator::beginDebugProbe, coordinator::pollDebugProbe);
        require(sampleMax(capture, 0) <= 1.0e-5F && sampleMax(capture, 1) > 1.0e-5F,
                "coordinator recovery leaked through the blocker or lost the source-side control");
        System.out.printf("C0 converged in %d batches across source rollovers; receiver=%g control=%g%n",
                batches, sampleMax(capture, 0), sampleMax(capture, 1));
    }

    private static void advanceCoordinator(
            MTLCommandQueue queue, MemorySegment fence, GiLiveCoordinator coordinator,
            GiSemanticTransportFieldView field, GiDynamicSourceSnapshot dynamic,
            AdvancedLightRegistry registry, long tick
    ) throws Exception {
        requireWithinTimeBudget("G6 coordinator recovery");
        MTLCommandBuffer cb = queue.makeCommandBuffer("G6 coordinator recovery " + tick);
        int status = coordinator.observeAndEncode(cb.handle(), fence, 0, field, dynamic,
                EnvironmentDescriptor.NONE, registry, tick, tick);
        cb.commit();
        require(cb.waitUntilCompleted(WAIT_MS), "G6 coordinator timed out at " + tick);
        require(status >= 0 || status == GiLiveCoordinator.STATUS_INPUT_NOT_READY,
                "G6 coordinator failed at " + tick + " with status " + status);
    }

    private static void verifyNearHistoryReset(
            MTLCommandQueue queue,
            GiLiveGpuResources live,
            GiSemanticTransportFieldView field,
            GiDirectSourceCoordinator.LiveSource nearSource
    ) throws Exception {
        int nearMask = 1;
        int coarseMask = GiLiveLayout.READY_MASK_ALL & ~nearMask;
        long[] required = {GiLiveLayout.ALL_BRICKS_MASK, 0L, 0L};
        boolean[] noScroll = new boolean[GiLiveLayout.CASCADE_COUNT];

        // Keep real G3 sources on the warmed grid so recovery can use the same fixture.
        // The plan explicitly requests the history drop produced when C0 loses overlap.
        GiLiveEpoch resetEpoch = epoch(3L, field, nearSource);
        require(live.invalidatePlanned(resetEpoch, GiLiveLayout.ResetKind.SCROLL,
                        3L, true, false, noScroll, required, nearMask) == GiLiveLayout.STATUS_OK,
                "cascade-local reset was rejected");
        GiLiveGpuResources.Stats reset = live.stats();
        require(reset.receiverVisibleMask() == coarseMask && reset.readyMask() == coarseMask,
                "C0 reset lost coarse coverage or left stale near coverage visible");

        // The successor reuses the captured basis without issuing another reset command.
        GiLiveEpoch handoffEpoch = epoch(4L, field, nearSource);
        require(live.invalidatePlanned(handoffEpoch, GiLiveLayout.ResetKind.SCROLL,
                        4L, true, true, noScroll, required) == GiLiveLayout.STATUS_OK
                        && live.planCascade(handoffEpoch, 0, true, false, false, required[0])
                        == GiLiveLayout.STATUS_OK,
                "cascade-local reset could not hand off to an authoritative plan");
        GiLiveGpuResources.Stats handoff = live.stats();
        require(handoff.receiverVisibleMask() == coarseMask && handoff.readyMask() == coarseMask,
                "a captured-basis handoff resurrected C0 or dropped coarse coverage");

        for (int firstBrick = 0; firstBrick < GiLiveLayout.BRICKS_PER_CASCADE;
                firstBrick += GiLiveLayout.MAX_BRICKS_PER_SUBMIT) {
            requireWithinTimeBudget("G6 cascade-local reset recovery");
            long batch = 0xffffL << firstBrick;
            boolean prepare = firstBrick == 0;
            MTLCommandBuffer cb = queue.makeCommandBuffer("G6 C0 rebuild after history reset");
            int status = live.encodeBricks(cb.handle(), MemorySegment.NULL, 0, handoffEpoch,
                    nearSource, field, batch, GiLiveLayout.MAX_BRICKS_PER_SUBMIT,
                    prepare ? required[0] : 0L, prepare, true, false);
            require(status == GiLiveLayout.STATUS_OK, "C0 recovery batch rejected: " + status);
            cb.commit();
            require(cb.waitUntilCompleted(WAIT_MS), "C0 recovery batch timed out");
        }
        GiLiveGpuResources.Stats rebuilt = live.stats();
        require(rebuilt.allCascadesReady()
                        && rebuilt.receiverVisibleMask() == GiLiveLayout.READY_MASK_ALL,
                "fresh C0 transport did not republish fully usable coverage");
        System.out.println("C0 history reset held C1/C2 through handoff and recovered after transport");
    }

    private static void publishScene(
            GiSemanticFieldAssembler assembler,
            GiSemanticWorldToken world,
            GiSemanticPalette palette,
            boolean includeBlocker,
            long revision
    ) {
        GiSemanticSectionSnapshot empty = GiSemanticSectionSnapshot.empty();
        short[] albedo = empty.albedoRgb();
        short[] emission = empty.emissionRgbIntensity();
        byte[] occupancy = empty.occupancy();
        byte[] medium = empty.mediumMasks();
        byte[] validity = empty.validity();
        byte[] provenance = empty.provenance();
        byte[] faces = empty.faceWeights();
        byte[] coverage = empty.knownCoverage();
        short[] ids = empty.dominantMaterialIds();
        int receiverCell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 12, 8, 8);
        int emitterCell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 8, 8, 8);
        int sourceSideControlCell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 9, 9, 8);
        int blockerCell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 10, 8, 8);
        int[] contentCells = includeBlocker
                ? new int[]{receiverCell, emitterCell, sourceSideControlCell, blockerCell}
                : new int[]{receiverCell, emitterCell, sourceSideControlCell};
        for (int cell : contentCells) {
            validity[cell] = (byte) GiSemanticValidity.KNOWN_CONTENT.abiId();
            provenance[cell] = (byte) GiSemanticProvenance.ACCEPTED_QUAD;
            occupancy[cell] = (byte) 0xff;
            medium[cell] = (byte) GiSemanticMedium.OPAQUE.mask();
            coverage[cell] = (byte) 0xff;
            ids[cell] = (short) palette.idFor("fixture:stone");
            int rgb = cell * 3;
            albedo[rgb] = (short) 0x5000;
            albedo[rgb + 1] = (short) 0x5000;
            albedo[rgb + 2] = (short) 0x5000;
            for (int face = 0; face < GiSemanticSectionSnapshot.FACE_COUNT; face++) {
                faces[cell * GiSemanticSectionSnapshot.FACE_COUNT + face] = (byte) 0xff;
            }
        }
        GiSemanticSectionSnapshot section = new GiSemanticSectionSnapshot(
                albedo, emission, occupancy, medium, validity, provenance,
                faces, coverage, ids, contentCells.length, 0);
        GiSemanticSectionTask task = new GiSemanticSectionTask(world,
                assembler.clipmapGeneration(), palette.generation(),
                GiSemanticCoordinates.sectionKey(0, 0, 0), revision, 1L);
        require(assembler.apply(task, section) == GiSemanticFieldAssembler.ApplyResult.ACCEPTED,
                "fixture G2 receiver section rejected");
    }

    private static void checkNearGroup(
            MTLCommandQueue queue, MemorySegment fence, GiDirectSourceCoordinator direct,
            GiSemanticDirectFieldView field, AdvancedLightRegistry registry, GiDynamicSourceSnapshot dynamic
    ) {
        // Establish the scheduler and one 16-brick packet. Keep the remaining
        // three uncommitted to force the exact lifetime seen under GPU load.
        MTLCommandBuffer initial = queue.makeCommandBuffer("G3 serial preparation");
        int initialStatus = direct.encodeFrame(initial.handle(), fence, field,
                EnvironmentDescriptor.NONE, registry, dynamic, 1L);
        initial.commit();
        require(initial.waitUntilCompleted(WAIT_MS) && initialStatus == GiDirectSourceGpuResources.STATUS_OK,
                "G3 first batch failed");
        initial.close();
        MTLCommandBuffer[] jobs = new MTLCommandBuffer[3];
        int committed = 0;
        try {
            for (int i = 0; i < jobs.length; i++) {
                var cb = jobs[i] = queue.makeCommandBuffer("G3 disjoint near " + i);
                if (i == 1) {
                    require(direct.encodeFrame(cb.handle(), fence, field, EnvironmentDescriptor.NONE,
                            registry, dynamic, 2L) == GiDirectSourceGpuResources.STATUS_BUSY,
                            "G3 spent a second budget within one submit");
                }
                int status = direct.encodeFrame(cb.handle(), fence, field, EnvironmentDescriptor.NONE,
                        registry, dynamic, 2L + i);
                require(status == GiDirectSourceGpuResources.STATUS_OK,
                        "G3 continuation rejected at " + i + " status=" + status);
                require(direct.queueTelemetry().inFlight() == (i + 1) * 16,
                        "uncommitted G3 packets lost ownership");
                require(direct.liveTransportSourceForSubmit(0, dynamic.epoch().sourceEpoch(),
                        dynamic.sourceHash(), cb.handle(), fence, 2L + i) == null,
                        "cross-buffer G3 results projected before completion");
            }
            for (var cb : jobs) {
                cb.commit();
                committed++;
                require(cb.waitUntilCompleted(WAIT_MS), "G3 grouped receipt timeout");
                var stats = direct.nativeStats();
                require(stats != null && stats.batches() == 1 + committed
                                && stats.buildInFlight() == (committed < jobs.length)
                                && stats.ready() == (committed == jobs.length),
                        "G3 native status did not account for all outstanding slots");
            }
        } finally {
            for (int i = committed; i < jobs.length; i++) {
                if (jobs[i] != null) {
                    jobs[i].commit();
                    jobs[i].waitUntilCompleted(WAIT_MS);
                }
            }
            for (var cb : jobs) if (cb != null) cb.close();
        }
        System.out.println("G3 disjoint near writes retired in three independent command buffers");
    }

    private static GiDirectSourceCoordinator.LiveSource[] settleG3(
            MTLCommandQueue queue,
            MemorySegment fence,
            GiDirectSourceCoordinator direct,
            GiSemanticDirectFieldView field,
            AdvancedLightRegistry registry,
            GiDynamicSourceSnapshot dynamic,
            long firstTick
    ) throws Exception {
        GiDirectSourceCoordinator.LiveSource[] sources = new GiDirectSourceCoordinator.LiveSource[3];
        for (int submit = 0; submit < MAX_G3_SUBMITS; submit++) {
            requireWithinTimeBudget("G3 settle");
            long tick = firstTick + submit;
            MTLCommandBuffer commandBuffer = queue.makeCommandBuffer("G3 fixture source settle " + tick);
            int status = direct.encodeFrame(commandBuffer.handle(), fence, field,
                    EnvironmentDescriptor.NONE, registry, dynamic, tick);
            commandBuffer.commit();
            require(commandBuffer.waitUntilCompleted(WAIT_MS), "G3 source settle timed out at " + tick);
            commandBuffer.close();
            if (status < 0 && status != GiDirectSourceCoordinator.STATUS_INPUT_NOT_READY) {
                throw new AssertionError("G3 source admission failed with status " + status);
            }
            for (int cascade = 0; cascade < 3; cascade++) {
                sources[cascade] = direct.liveTransportSource(
                        cascade, dynamic.epoch().sourceEpoch(), dynamic.sourceHash());
            }
            if (sources[0] != null && sources[1] != null && sources[2] != null) {
                System.out.printf("G3 settled after %d submits%n", submit + 1);
                return sources;
            }
        }
        throw new AssertionError("G3 did not publish all three genuine live-source capabilities "
                + "within " + MAX_G3_SUBMITS + " submits");
    }

    private static GiLiveEpoch epoch(
            long version, GiSemanticTransportFieldView field,
            GiDirectSourceCoordinator.LiveSource source
    ) {
        var g3 = source.epoch();
        GiLiveEpoch.Origin[] origins = new GiLiveEpoch.Origin[3];
        for (int cascade = 0; cascade < 3; cascade++) {
            origins[cascade] = new GiLiveEpoch.Origin(
                    field.originComponent(cascade * 3),
                    field.originComponent(cascade * 3 + 1),
                    field.originComponent(cascade * 3 + 2));
        }
        return new GiLiveEpoch(version, field.world().dimensionId(), g3.g2WorldGeneration(),
                g3.g2ResourceEpoch(), g3.g2MaterialEpoch(), g3.g2ClipmapGeneration(),
                g3.g2PaletteGeneration(), g3.g2ContentGeneration(),
                g3.staticLightRegistryEpoch(), source.dynamicSourceEpoch(), g3.environmentEpoch(),
                origins[0], origins[1], origins[2]);
    }

    private static void buildFullAtlas(
            MTLCommandQueue queue,
            GiLiveGpuResources live,
            GiLiveEpoch epoch,
            GiSemanticTransportFieldView field,
            GiDirectSourceCoordinator.LiveSource[] sources,
            boolean concurrentNear,
            boolean preserving,
            boolean[] remappedCascades
    ) throws Exception {
        for (int cascade = 0; cascade < 3; cascade++) {
            for (int firstBrick = 0; firstBrick < 64; firstBrick += 16) {
                requireWithinTimeBudget("G6 atlas build");
                if (concurrentNear && cascade == 0 && firstBrick == 16) {
                    GiLiveContinuationValidation.finishNear(queue, live, epoch, field, sources[0], WAIT_MS);
                    break;
                }
                long mask = 0xffffL << firstBrick;
                int count = 16;
                boolean prepare = firstBrick == 0
                        && (!preserving || !remappedCascades[cascade]);
                MTLCommandBuffer cb = queue.makeCommandBuffer("G6 fixture cascade " + cascade
                        + " bricks " + firstBrick);
                int status = live.encodeBricks(cb.handle(), MemorySegment.NULL, 0, epoch,
                        sources[cascade], field, mask, count,
                        prepare ? sources[cascade].cumulativeAffectedBrickMask() : 0L,
                        prepare, preserving, false);
                require(status == GiLiveLayout.STATUS_OK,
                        "G6 atlas batch rejected c=" + cascade + " first=" + firstBrick + " status=" + status);
                cb.commit();
                require(cb.waitUntilCompleted(WAIT_MS), "G6 atlas batch timed out");
                cb.close();
            }
        }
    }

    private static GiLiveGpuResources.DebugProbeCapture probeReceiver(
            GiLiveGpuResources live
    ) throws InterruptedException {
        return probeReceiver(live::beginDebugProbe, live::pollDebugProbe);
    }

    @FunctionalInterface
    private interface ProbeRequest {
        int begin(int[] cascades, int[] xs, int[] ys, int[] zs);
    }

    private static GiLiveGpuResources.DebugProbeCapture probeReceiver(
            ProbeRequest request, java.util.function.Supplier<GiLiveGpuResources.DebugProbeCapture> poll
    ) throws InterruptedException {
        int[] cascades = {0, 0, 0, 0, 0, 0, 0};
        int[] xs = {12, 9, 8, 10, 12, 9, 8};
        int[] ys = {8, 9, 8, 8, 8, 9, 8};
        int[] zs = {8, 8, 8, 8, 9, 9, 9};
        for (int left = 0; left < xs.length; left++) {
            for (int right = left + 1; right < xs.length; right++) {
                require(xs[left] != xs[right] || ys[left] != ys[right] || zs[left] != zs[right],
                        "G6 probe fixture contains coincident coordinates");
            }
        }
        int status = request.begin(cascades, xs, ys, zs);
        require(status == GiLiveLayout.STATUS_OK, "G6 atlas probe rejected: " + status);
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < deadline) {
            requireWithinTimeBudget("G6 debug probe");
            GiLiveGpuResources.DebugProbeCapture capture = poll.get();
            if (capture != null) return capture;
            Thread.sleep(5L);
        }
        throw new AssertionError("G6 atlas probe did not complete within 2 seconds");
    }

    private static float sampleMax(GiLiveGpuResources.DebugProbeCapture capture, int index) {
        GiLiveGpuResources.DebugProbeSample sample = capture.samples()[index];
        int expectedX = switch (index) {
            case 0, 4 -> 12;
            case 1, 5 -> 9;
            case 2, 6 -> 8;
            case 3 -> 10;
            default -> throw new IndexOutOfBoundsException(index);
        };
        int expectedY = (index == 1 || index == 5) ? 9 : 8;
        int expectedZ = index >= 4 ? 9 : 8;
        require(sample.cascade() == 0 && sample.worldX() == expectedX
                        && sample.worldY() == expectedY && sample.worldZ() == expectedZ,
                "G6 debug sample coordinate mismatch at index " + index);
        float maximum = 0.0F;
        for (float value : sample.faceIrradiance()) maximum = Math.max(maximum, value);
        return maximum;
    }

    private static String codeSource(Class<?> type) {
        var source = type.getProtectionDomain().getCodeSource();
        return source == null ? "<unknown>" : source.getLocation().toExternalForm();
    }

    private static void printLoadedNativeArtifacts() throws Exception {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        List<Path> candidates;
        try (var paths = Files.list(temp)) {
            candidates = paths.filter(path -> path.getFileName().toString().startsWith("metallum-native-"))
                    .filter(path -> Files.isRegularFile(path.resolve("libmetallum.dylib")))
                    .toList();
        }
        require(candidates.size() == 1,
                "isolated java.io.tmpdir must contain exactly one extracted native directory; found "
                        + candidates.size());
        Path nativeDirectory = candidates.getFirst();
        Path dylib = nativeDirectory.resolve("libmetallum.dylib");
        Path metallib = nativeDirectory.resolve("metallum.metallib");
        require(Files.isRegularFile(metallib), "MetalNativeBridge did not extract metallum.metallib");
        System.out.println("Loaded dylib path=" + dylib.toRealPath()
                + " sha256=" + sha256(dylib));
        System.out.println("Loaded metallib path=" + metallib.toRealPath()
                + " sha256=" + sha256(metallib));
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) >= 0;) {
                if (count > 0) digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static float[] probeG3(GiDirectSourceCoordinator direct) throws InterruptedException {
        int[] xs = {12, 9};
        int[] ys = {8, 9};
        int[] zs = {8, 8};
        int status = direct.beginDebugProbe(xs, ys, zs);
        require(status == 1, "G3 debug probe rejected: " + status);
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < deadline) {
            requireWithinTimeBudget("G3 debug probe");
            var capture = direct.pollDebugProbe();
            if (capture != null) {
                float[] maximum = new float[2];
                for (int sample = 0; sample < maximum.length; sample++) {
                    var result = capture.samples()[sample];
                    int expectedX = sample == 0 ? 12 : 9;
                    int expectedY = sample == 0 ? 8 : 9;
                    require(result.worldX() == expectedX && result.worldY() == expectedY
                                    && result.worldZ() == 8,
                            "G3 debug sample coordinate mismatch");
                    for (float value : result.directFaceRgb()) {
                        maximum[sample] = Math.max(maximum[sample], value);
                    }
                }
                System.out.println("G3 distinct receiver/control max RGB="
                        + java.util.Arrays.toString(maximum));
                return maximum;
            }
            Thread.sleep(5L);
        }
        throw new AssertionError("G3 debug probe timed out, status=" + direct.debugProbeLastStatus());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void requireWithinTimeBudget(String phase) {
        if (System.nanoTime() >= deadlineNanos) {
            throw new AssertionError("fixture exceeded its 25-second runtime budget in " + phase);
        }
    }

    private static void cleanup(String label, Runnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            System.err.println("cleanup failed for " + label + ": " + failure);
        }
    }

    private static void requireNoMinecraftClient() {
        boolean active = ProcessHandle.allProcesses().anyMatch(process -> {
            if (process.pid() == ProcessHandle.current().pid()) return false;
            String command = process.info().commandLine().orElse("").toLowerCase(java.util.Locale.ROOT);
            return command.contains("net.minecraft.client.main.main")
                    || command.contains("net.fabricmc.loader.impl.launch.knot.knotclient")
                    || command.contains("knotclient");
        });
        require(!active, "Minecraft/KnotClient is running; refusing the offscreen fixture");
        System.out.println("Minecraft process preflight: none detected");
    }
}
