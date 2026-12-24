package com.metallum.client.metal.render;

import java.util.regex.Pattern;

/** Narrow recognition of CURRENT emitted vertex statements. Unknown/depth-adjusted/multiply-written
 * positions refuse; compiler options/comments alone never select a mapping. Native raster/normal
 * fixtures and live source ownership still need independent runtime evidence. */
final class SignedMetalLabRasterEvidence {
    private static final Pattern POSITION = Pattern.compile("(?m)\\b(\\w+)\\.gl_Position(\\.[xyzw])?\\s*([+*/-]?=)\\s*([^;]+);");
    static SignedMetalLabRasterParams.EmittedClipMapping mapping(String source) {
        if(source==null || !source.contains("vertex ")) return null;
        var positions=POSITION.matcher(source); String output=null; boolean base=false,flip=false; int writes=0;
        while(positions.find()) {
            writes++;
            if(output==null)output=positions.group(1);
            if(!output.equals(positions.group(1)) || !positions.group(3).equals("="))return null;
            String component=positions.group(2), value=positions.group(4).replaceAll("\\s+","");
            if(component==null) {
                // Recognize only the current Sodium P*M*float4(position,1) shape. Reject any
                // added clip/depth offset, divide, remap, alternate projection or extra term.
                String shape=value.replace("(","").replace(")","");
                if(base || !shape.matches("(\\w+)\\.u_ProjectionMatrix\\*\\1\\.u_ModelViewMatrix\\*float4\\w+(?:\\.\\w+)*,1\\.0"))return null;
                base=true;
            } else if(component.equals(".y") && base && !flip
                    && (value.equals("-"+output+".gl_Position.y")
                    || value.equals("-("+output+".gl_Position.y)"))) {
                flip=true;
            } else return null;
        }
        if(!base || writes!=(flip?2:1))return null;
        return flip ? SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_NEGATED
                : SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_UNCHANGED;
    }
}
