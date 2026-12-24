package com.metallum.client.lighting.reflection.geometry;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Guards the Minecraft call order that previously let hand/screen passes erase the world packet. */
public final class GeometryReflectionWorldFrameBoundaryTests {
    private static final String GAME = "net/minecraft/client/renderer/GameRenderer";
    private static final String LEVEL = "net/minecraft/client/renderer/LevelRenderer";
    private static final String FEATURES = "net/minecraft/client/renderer/feature/FeatureRenderDispatcher";

    public static void main(String[] args) throws Exception {
        List<String> renderLevel = calls(GAME, "renderLevel");
        int world = renderLevel.indexOf(LEVEL + ".render");
        int hand = renderLevel.indexOf(GAME + ".renderItemInHand");
        int screen = renderLevel.indexOf(FEATURES + ".renderAllFeatures");
        require(world >= 0 && hand > world && screen > hand,
                "Minecraft world preparation must precede separate hand and screen feature passes");
        require(calls(GAME, "renderItemInHand").contains(FEATURES + ".renderAllFeatures"),
                "hand rendering uses the same feature dispatcher after the world");
        require(calls(FEATURES, "renderAllFeatures").contains(FEATURES + ".prepareFrame"),
                "a dispatcher-global prepareFrame capture would publish again for non-world passes");
        require(calls(LEVEL, "render").stream().filter((FEATURES + ".prepareFrame")::equals).count() == 1,
                "the selected LevelRenderer render boundary must prepare world features exactly once");

        String hook = Files.readString(Path.of(
                "src/main/java/com/metallum/mixin/render/GeometryReflectionFeatureDispatcherMixin.java"));
        int captureStart = hook.indexOf("GeometryReflectionModelCapture.beginFrame(submits, camera.pos)");
        int prepareWorld = hook.indexOf("original.call(dispatcher, submits)");
        int isolated = hook.indexOf("GeometryReflectionModelCapture.captureIsolatedPoses(");
        int missingPoses = hook.indexOf("metallum$captureMissingPoses(minecraft, level, entities, camera)");
        int publish = hook.indexOf("GeometryReflectionModelCapture.endFrame()");
        require(hook.contains("@Mixin(LevelRenderer.class)")
                        && hook.contains("@WrapOperation(method = \"render\"")
                        && hook.contains("FeatureRenderDispatcher;prepareFrame(")
                        && hook.contains("require = 1, allow = 1")
                        && captureStart >= 0 && prepareWorld > captureStart
                        && isolated > prepareWorld && missingPoses > isolated && publish > missingPoses
                        && hook.contains("finally")
                        && !hook.contains("@Mixin(FeatureRenderDispatcher.class)"),
                "only the world caller may open/publish a capture; hand/screen must leave its packet intact");
        String entityHooks = Files.readString(Path.of("src/main/java/com/metallum/mixin/render/EntityRendererMixin.java"));
        requireIsolatedPoseGuard(entityHooks, "metallum$onExtractRenderState", "metallum$setExplicitTeleport(false)");
        requireIsolatedPoseGuard(entityHooks, "metallum$onEntitySubmitHead", "incrementSubmitCalls()");
        requireIsolatedPoseGuard(entityHooks, "metallum$onEntitySubmitReturn", "endEntitySubmit()");
        System.out.println("GEOMETRY_REFLECTION_WORLD_FRAME_BOUNDARY PASS world-before-hand-screen shared-dispatcher scoped-capture");
    }

    private static void requireIsolatedPoseGuard(String hooks, String hook, String temporalEffect) {
        int start = hooks.indexOf(hook);
        int guard = hooks.indexOf("if (GeometryReflectionModelCapture.isolatedPoseCapture()) return;", start);
        int effect = hooks.indexOf(temporalEffect, start);
        require(start >= 0 && guard > start && effect > guard,
                "reflection-only pose extraction/publication must not consume ordinary entity motion state: " + hook);
    }

    private static List<String> calls(String owner, String method) throws Exception {
        List<String> calls = new ArrayList<>();
        try (InputStream input = GeometryReflectionWorldFrameBoundaryTests.class.getClassLoader()
                .getResourceAsStream(owner + ".class")) {
            require(input != null, "Minecraft class is missing: " + owner);
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                        String signature, String[] exceptions) {
                    if (!method.equals(name)) return null;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitMethodInsn(int opcode, String calledOwner, String name,
                                String descriptor, boolean isInterface) {
                            calls.add(calledOwner + "." + name);
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        return calls;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
