package com.metallum.client.metal.render;

import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.*;

/** Canonical opt-in output remap; aux1 stays independent of delta2/guide3. */
final class SignedMetalLabOutputs {
    static final String DEFINE="METALLUM_SIGNED_METAL_LAB";
    static final String ZERO_ONLY_DEFINE="METALLUM_SIGNED_METAL_LAB_ZERO_ONLY";
    static final String DELTA="metallumMetalDelta",GUIDE="metallumMetalGuide";
    static final int UNKNOWN_GUIDE=6;
    static boolean requiresZeroOnly(RenderPipeline pipeline){
        if(pipeline==null)return false;
        var colorTarget=pipeline.getColorTargetState();
        return colorTarget!=null&&(colorTarget.blendFunction().isPresent()
                ||com.metallum.client.metal.render.mtl.MTLColorWriteMask.from(colorTarget.writeMask())
                !=com.metallum.client.metal.render.mtl.MTLColorWriteMask.All.value);
    }
    static boolean guideIsUnknown(int guide){return (guide&7)>=UNKNOWN_GUIDE;}
    static Map<String,Integer> locations(List<String> actual,Map<String,Integer> ordinary){
        boolean delta=actual.contains(DELTA),guide=actual.contains(GUIDE);
        if(!delta&&!guide)return ordinary;
        if(!SignedMetalLabNative.requested()||!delta||!guide||!actual.contains("fragColor"))
            throw new IllegalArgumentException("unqualified signed metal lab fragment output");
        Map<String,Integer> locations=new HashMap<>(ordinary);
        locations.put("fragColor",0);locations.put(DELTA,2);locations.put(GUIDE,3);
        for(String name:actual)if(!locations.containsKey(name)){
            if(locations.containsValue(1))throw new IllegalArgumentException("multiple auxiliary lab outputs");
            locations.put(name,1);
        }
        if(actual.size()!=locations.size()||new HashSet<>(locations.values()).size()!=locations.size())
            throw new IllegalArgumentException("lab output count/location mismatch");
        return Map.copyOf(locations);
    }
    static boolean hasOutputs(String msl){
        return msl.matches("(?s).*\\b(?:half|float)4\\s+"+DELTA+"\\s*\\[\\[color\\(2\\)\\]\\].*")
                &&msl.matches("(?s).*\\buint\\s+"+GUIDE+"\\s*\\[\\[color\\(3\\)\\]\\].*");
    }
    static void validate(String msl,boolean expected){
        if(expected&&!hasOutputs(msl))throw new IllegalArgumentException("lab MSL signed half/float4 delta2 and uint guide3 missing");
    }
}
