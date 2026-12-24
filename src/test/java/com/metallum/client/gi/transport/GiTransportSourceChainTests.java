package com.metallum.client.gi.transport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Static dependency and hot-path allocation guard for the field-only G4 Java package. */
public final class GiTransportSourceChainTests {
    private GiTransportSourceChainTests() {
    }

    public static void main(final String[] arguments) throws IOException {
        Path root = Path.of("src/main/java/com/metallum/client/gi/transport");
        List<String> requiredFiles = List.of(
                "GiTransportLayout.java", "GiTransportRuntime.java", "GiTransportEpoch.java",
                "GiTransportGpuResources.java", "GiTransportCoordinator.java"
        );
        for (String required : requiredFiles) {
            if (!Files.isRegularFile(root.resolve(required))) {
                throw new AssertionError("Missing bounded G4 Java core file " + required);
            }
        }

        List<String> forbidden = List.of(
                "lightmap", "brightness", "camera", "screen", "depth", "history",
                "receiver", "terrain", "scenecolor", "fragment", "bounce1", "secondbounce",
                "gisemanticfieldsnapshot", "gisemanticgpuencoder", "gisemanticdirectfieldview"
        );
        try (var paths = Files.walk(root)) {
            for (Path source : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
                String content = Files.readString(source).toLowerCase(Locale.ROOT);
                for (String token : forbidden) {
                    if (content.contains(token)) {
                        throw new AssertionError(source + " retains forbidden G4 source token " + token);
                    }
                }
                if (content.contains("com.metallum.client.metal.render.metaldevice")
                        || content.contains("com.metallum.client.metal.render.metalcommandencoder")) {
                    throw new AssertionError(source + " depends on renderer/image wiring");
                }
            }
        }

        String coordinator = Files.readString(root.resolve("GiTransportCoordinator.java"));
        if (coordinator.contains("Arena") || coordinator.contains("allocate(")) {
            throw new AssertionError("G4 frame coordinator allocates native memory");
        }
        if (!coordinator.contains("BuildState.SUBMITTED")
                || !coordinator.contains("resolveSubmittedState")
                || !coordinator.contains("this.buildState == BuildState.READY")
                || !coordinator.contains("STATUS_STALE")
                || !coordinator.contains("this.resources.reportStale()")) {
            throw new AssertionError(
                    "G4 coordinator does not confirm and observe one immutable frozen epoch"
            );
        }

        String resources = Files.readString(root.resolve("GiTransportGpuResources.java"));
        require(resources.contains("this.header = arena.allocate(GiTransportLayout.HEADER_BYTES")
                        && resources.contains("this.cells = arena.allocate(GiTransportLayout.CELLS_BYTES")
                        && resources.contains("this.stats = arena.allocate(GiTransportLayout.STATS_BYTES"),
                "G4 context does not own the three fixed Java FFM packets");
        require(resources.contains("try (Arena captureArena = Arena.ofConfined())")
                        && occurrences(resources, "captureArena.allocate(") == 5,
                "G4 capture does not isolate exactly five temporary compact destinations");
        require(resources.contains("telemetrySource.attachTransportTelemetry(context)")
                        && resources.contains("metallum_gi_transport_encode_frozen_v1")
                        && resources.contains("metallum_gi_transport_capture_volume_once_v1")
                        && resources.contains("metallum_gi_transport_begin_debug_capture_v1")
                        && resources.contains("metallum_gi_transport_poll_debug_capture_v1")
                        && resources.contains("this.deferredRelease.accept(stale)"),
                "G4 native encode/capture/deferred-retirement chain is incomplete");
        String runtime = Files.readString(root.resolve("GiTransportRuntime.java"));
        require(runtime.contains("private static final boolean DEBUG_PREVIEW_REQUESTED")
                        && runtime.contains("return DEBUG_PREVIEW_REQUESTED;")
                        && resources.contains("GiTransportRuntime.isDebugPreviewRequested()")
                        && !resources.contains("GiTransportDebugSettings.isEnabled()"),
                "G4 debug capture is not latched once at restart-time admission");

        String directCoordinator = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/source/GiDirectSourceCoordinator.java"
        ));
        String directResources = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/source/GiDirectSourceGpuResources.java"
        ));
        require(directCoordinator.contains("public static final class TransportSource")
                        && directCoordinator.contains("private TransportSource(")
                        && directCoordinator.contains("private TelemetrySource(")
                        && directCoordinator.contains("public TelemetrySource telemetrySource()")
                        && directCoordinator.contains("attachTransportTelemetry")
                        && directCoordinator.contains(
                        "metallum_gi_transport_attach_telemetry_v1")
                        && occurrences(directCoordinator,
                        "public MemorySegment directContext()") == 1
                        && directCoordinator.contains("record TransportSourceIdentity")
                        && directCoordinator.contains("isSettledTransportSource")
                        && directCoordinator.contains("queue.fullVolumeEnqueued()")
                        && directCoordinator.contains("!stats.ready() || stats.buildInFlight()")
                        && directCoordinator.contains("transportSourceIdentityStillCurrent")
                        && directResources.contains("transportContextHandle()"),
                "G3 did not expose a fully converged opaque source boundary for G4");
        require(!directCoordinator.contains("com.metallum.client.gi.transport")
                        && !directResources.contains("com.metallum.client.gi.transport"),
                "G3 source implementation depends on G4 instead of an opaque handoff");

        String debugSettings = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/debug/GiTransportDebugSettings.java"
        ));
        String debugHud = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/debug/GiTransportDebugHud.java"
        ));
        require(debugSettings.contains("metallum-gi-g4-debug.properties")
                        && debugHud.contains("GiTransportRuntime.debugSnapshot()")
                        && debugHud.contains("GiTransportRuntime.isBenchmarkActive()"),
                "G4 Sodium diagnostic is not persisted or isolated from benchmark receipts");
        require(!debugHud.contains("captureVolumeOnce")
                        && !debugHud.contains("MetalNativeBridge")
                        && !debugHud.contains("MemorySegment")
                        && !debugHud.contains("GiTransportGpuResources"),
                "G4 HUD attempts to read or bind the private transport field");
        require(debugHud.contains("buildIndirectDcSlice")
                        && debugHud.contains("Float.float16ToFloat"),
                "G4 HUD does not visualize the captured indirect SH DC field");

        String nativeSource = Files.readString(Path.of("src/main/native/gi/GiTransport.swift"));
        int asyncStart = nativeSource.indexOf("func beginDebugCapture()");
        int asyncEnd = nativeSource.indexOf("func pollDebugCapture(", asyncStart);
        require(asyncStart >= 0 && asyncEnd > asyncStart
                        && !nativeSource.substring(asyncStart, asyncEnd)
                        .contains("waitUntilCompleted"),
                "G4 interactive debug capture blocks the render thread on GPU completion");

        String transportShader = Files.readString(Path.of("src/main/metal/MetallumGiTransport.metal"));
        require(transportShader.contains("metallumGiTransportSourceCandidates = 400u")
                        && transportShader.contains("metallumGiTransportNearRadius = 4")
                        && transportShader.contains("metallum_gi_transport_rectangle_solid_angle")
                        && transportShader.contains("metallum_gi_transport_surface_segment")
                        && transportShader.contains("moments.dc += weighted * 0.25f")
                        && transportShader.contains("moments.x += weighted * (0.5f * omega.x)")
                        && transportShader.contains("2.0f * radius")
                        && transportShader.contains("knownWeight += confidenceWeight;")
                        && !transportShader.contains("formFactor")
                        && !transportShader.contains("sourceSupport")
                        && !transportShader.contains("faceSum"),
                "G4 surface angular energy is coupled to legacy stencil/source-face dilution");
        require(occurrences(transportShader, "= metallum_gi_transport_surface_moments(") == 1
                        && transportShader.contains("cells, directFaceEnergy, geometry, receiverCell, int3(position)")
                        && transportShader.contains("metallum_gi_live_surface_faces(cells, directFaceEnergy, geometry,")
                        && occurrences(transportShader, "float3 outgoing = rho * (1.0f / metallumGiTransportPi)") == 2
                        && !transportShader.contains("cells, bounce, geometry, false"),
                "frozen SH and live face transport must consume current direct face irradiance with rho/pi");

        System.out.println("G4 Java source-chain contract tests passed");
    }

    private static int occurrences(final String source, final String token) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(token, offset)) >= 0) {
            count++;
            offset += token.length();
        }
        return count;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
