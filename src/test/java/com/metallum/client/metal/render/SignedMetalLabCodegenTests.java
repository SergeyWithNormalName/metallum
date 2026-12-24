package com.metallum.client.metal.render;

import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.renderer.LightingModel;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import net.minecraft.client.renderer.ShaderDefines;
import org.lwjgl.util.spvc.Spv;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** CPU compiler fixture using the CURRENT production MSL emitter, never the historical smoke
 * emitter. Reuses real patchers, module metadata filters, canonical entry ordering and output remap.
 * Dumps evidence for review. Does not instantiate a MetalDevice, compile a native PSO, submit GPU
 * work, qualify game input lifetime, or create an activation attestation. */
public final class SignedMetalLabCodegenTests {
    public static void main(String[] args) throws Exception {
        check(args.length == 1, "usage: CURRENT_OUTPUT_DIRECTORY");
        check(com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested(), "dual explicit lab opt-in");
        Path output = Path.of(args[0]); Files.createDirectories(output);
        checkGuardRefusals();
        Method read = RealWorldVertexReflectionTests.class.getDeclaredMethod("preprocess", String.class,
                String.class, MetallumMaterialShaderPatcher.Stage.class); read.setAccessible(true);
        Method prepare = MetalDevice.class.getDeclaredMethod("prepareShaderSource", String.class, ShaderDefines.class);
        prepare.setAccessible(true);
        ShaderDefines defines = ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG").build();
        VertexFormat compact = (VertexFormat)Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex")
                .getField("VERTEX_FORMAT").get(null);
        Map<String,GpuFormat> attributes = new LinkedHashMap<>();
        for(var element:compact.getElements()) attributes.put(element.name(),element.format());
        String vertex = patched(read, MetallumMaterialShaderPatcher.Stage.VERTEX);
        String point = patched(read, MetallumMaterialShaderPatcher.Stage.FRAGMENT);
        String producer = SignedMetalLabShader.patchGeometry(point);
        String zero = SignedMetalLabShader.coveringZero(point);
        check(count(producer, "metallumGeometryTraceV1(") == 2, "one existing trace definition + invocation");
        check(producer.contains("vec3 worldNormal = metallumSafeNormalV1(worldFromView * normal);")
                && producer.contains("ray.receiverNormal = worldNormal;"), "actual producer uses world-space receiver normal");
        List<String> receipts = new ArrayList<>();
        for (var item : Map.of("producer", producer, "zero", zero).entrySet()) {
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule v = compiler.createIntermediary("roughness_current_vertex",
                         (String)prepare.invoke(null, vertex, defines), ShaderType.VERTEX);
                 IntermediaryShaderModule f = compiler.createIntermediary("roughness_current_" + item.getKey(),
                         (String)prepare.invoke(null, item.getValue(), defines), ShaderType.FRAGMENT)) {
                check(v != IntermediaryShaderModule.INVALID && f != IntermediaryShaderModule.INVALID, "actual modules compiled");
                IntermediaryShaderModule vl = metadata(v, "withoutExternalVertexReflectionSamplers");
                IntermediaryShaderModule fl = metadata(f, "withoutExternalShadowSamplers");
                fl = metadata(fl, "withoutExternalL6TemporalResources");
                fl = metadata(fl, "withoutExternalVertexReflectionSamplers");
                List<VulkanBindGroupLayout.Entry> entries = new ArrayList<>();
                addEntries(entries, vl); addEntries(entries, fl);
                MetalCrossShaderCompiler.canonicalizeLayoutEntries(entries);
                vl.rebind(names(vl.inputs()), entries);
                fl.rebind(names(v.outputs()), entries);
                String vm = emit(v.spirv(), entries.size(), attributes, Map.of());
                String fm = emit(f.spirv(), entries.size(), Map.of(), SignedMetalLabOutputs.locations(names(f.outputs()), Map.of()));
                SignedMetalLabOutputs.validate(fm, true);
                Files.writeString(output.resolve(item.getKey()+".vertex.metal"), vm);
                Files.writeString(output.resolve(item.getKey()+".fragment.metal"), fm);
                Files.writeString(output.resolve(item.getKey()+".fragment.glsl"), item.getValue());
                var mapping = SignedMetalLabRasterEvidence.mapping(vm);
                check(mapping != null, "actual production-emitted clip mapping recognized");
                check(mapping == SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_NEGATED,
                        "actual production Y flip with no post-projection depth remap");
                Files.writeString(output.resolve(item.getKey()+".vertex.metal"), vm);
                Files.writeString(output.resolve(item.getKey()+".fragment.metal"), fm);
                Files.writeString(output.resolve(item.getKey()+".fragment.glsl"), item.getValue());
                String entryReceipt = item.getKey()+" mapping="+mapping+" vertex_sha256="+hash(vm)
                        +" fragment_sha256="+hash(fm)+" canonical_entries="+entries;
                receipts.add(entryReceipt);
            }
        }
        check(Files.readString(output.resolve("producer.vertex.metal")).equals(
                Files.readString(output.resolve("zero.vertex.metal"))), "covering variant does not change emitted raster vertex");
        Files.writeString(output.resolve("receipt.txt"), "CURRENT_PRODUCTION_MSL_EMISSION_PASS\n"
                +String.join("\n",receipts)+"\nNative PSO/GPU/raster/source-owner/game/HDR/motion/cost NOT qualified.\n");
        System.out.println("PASS current production Geometry producer/covering MSL emission; native PSO/game remain unqualified");
    }
    private static void checkGuardRefusals() {
        String vertex="vertex Out main0() { out.gl_Position = (u_Globals.u_ProjectionMatrix * u_Globals.u_ModelViewMatrix) * float4(in.position, 1.0); out.gl_Position.y = -out.gl_Position.y; return out; }";
        check(SignedMetalLabRasterEvidence.mapping(vertex)==SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_NEGATED,
                "current matrix/position shape accepts qualified mapping");
        check(SignedMetalLabRasterEvidence.mapping(vertex.replace("-out.gl_Position.y;", "-(out.gl_Position.y);"))
                ==SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_NEGATED,
                "actual production emitter's parenthesized Y negation accepts same mapping");
        check(SignedMetalLabRasterEvidence.mapping(vertex.replace("float4(in.position, 1.0);","float4(in.position, 1.0) + float4(0,0,1,0);"))==null,
                "post-projection depth offset refused");
        check(SignedMetalLabRasterEvidence.mapping(vertex.replace("return out;","out.gl_Position.z = (out.gl_Position.z + out.gl_Position.w) * 0.5; return out;"))==null,
                "unattested depth remap refused");
        check(SignedMetalLabRasterEvidence.mapping(vertex.replace("return out;","out.gl_Position += float4(0,0,1,0); return out;"))==null,
                "additional position write refused");
        check(SignedMetalLabPacketLayout.allocationBytes(768,false)==768
                && SignedMetalLabPacketLayout.allocationBytes(768,true)==1536,"lab-only allocation accounting");
        for(int slot=0;slot<3;slot++) {
            long offset=SignedMetalLabPacketLayout.offset(slot);
            check(offset>=768 && offset+160<=1536,"lease outside entire ordinary L6 body and inside allocation");
            for(int other=0;other<3;other++)if(other!=slot) {
                long otherOffset=SignedMetalLabPacketLayout.offset(other);
                check(offset+160<=otherOffset || otherOffset+160<=offset,"three packet leases never overlap");
            }
            check(SignedMetalLabPacketLayout.offset(slot+3)==offset,"three-slot reuse preserves exact native range");
        }
    }

    private static String patched(Method read, MetallumMaterialShaderPatcher.Stage stage) throws Exception {
        String raw=(String)read.invoke(null,"sodium","blocks/block_layer_opaque",stage);
        Class<?> keyType=Class.forName("com.metallum.client.metal.render.MetalDevice$ShaderCompilationKey");
        var constructor=keyType.getDeclaredConstructor(net.minecraft.resources.Identifier.class,
                ShaderType.class,ShaderDefines.class,HdrShaderFlavor.class); constructor.setAccessible(true);
        ShaderDefines defines=ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG").build();
        Object key=constructor.newInstance(net.minecraft.resources.Identifier.fromNamespaceAndPath(
                "sodium","blocks/block_layer_opaque"),stage==MetallumMaterialShaderPatcher.Stage.VERTEX
                ? ShaderType.VERTEX : ShaderType.FRAGMENT,defines,HdrShaderFlavor.METALLUM_ADVANCED);
        Method flavor=MetalDevice.class.getDeclaredMethod("prepareFlavorSource",keyType,String.class);
        flavor.setAccessible(true); return (String)flavor.invoke(null,key,raw);
    }
    private static IntermediaryShaderModule metadata(IntermediaryShaderModule module, String method) throws Exception {
        Method m=MetalCrossShaderCompiler.class.getDeclaredMethod(method,IntermediaryShaderModule.class,HdrShaderFlavor.class);
        m.setAccessible(true); return (IntermediaryShaderModule)m.invoke(null,module,HdrShaderFlavor.METALLUM_ADVANCED);
    }
    private static void addEntries(List<VulkanBindGroupLayout.Entry> entries, IntermediaryShaderModule module) {
        for(var u:module.uniformBuffers()) add(entries,new VulkanBindGroupLayout.Entry(
                VulkanBindGroupLayout.VulkanBindGroupEntryType.UNIFORM_BUFFER,u.name(),null));
        for(var s:module.samplers()) add(entries,new VulkanBindGroupLayout.Entry(
                s.dimensions()==Spv.SpvDimBuffer ? VulkanBindGroupLayout.VulkanBindGroupEntryType.TEXEL_BUFFER
                        : VulkanBindGroupLayout.VulkanBindGroupEntryType.SAMPLED_IMAGE,s.name(),
                s.dimensions()==Spv.SpvDimBuffer ? GpuFormat.R32_SINT : null));
    }
    private static void add(List<VulkanBindGroupLayout.Entry> entries,VulkanBindGroupLayout.Entry entry) {
        if(entries.stream().noneMatch(e->e.type()==entry.type() && e.name().equals(entry.name()))) entries.add(entry);
    }
    private static List<String> names(List<?> reflected) throws Exception {
        List<String> names=new ArrayList<>();
        for(Object value:reflected) { Method name=value.getClass().getDeclaredMethod("name");name.setAccessible(true);
            names.add((String)name.invoke(value)); }
        return names;
    }
    private static String emit(ByteBuffer spirv,int bindings,Map<String,GpuFormat> attributes,Map<String,Integer> outputs) throws Exception {
        Method m=MetalCrossShaderCompiler.class.getDeclaredMethod("spirvToMsl",ByteBuffer.class,int.class,Map.class,Map.class,List.class);
        m.setAccessible(true); return ((MetalCrossShaderCompiler.MslShader)m.invoke(null,spirv,bindings,attributes,outputs,List.of())).source();
    }
    private static String hash(String value)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    private static int count(String value,String needle) { return (value.length()-value.replace(needle,"").length())/needle.length(); }
    private static void check(boolean ok,String message) { if(!ok)throw new AssertionError(message); }
}
