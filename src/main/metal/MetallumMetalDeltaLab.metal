#include <metal_stdlib>
using namespace metal;

// Explicitly root-attested lab. Full signed final delta RGBA16F, guide R16Uint,
// one quarter-axis RGBA16F result. Scene RGBA16F is corrected in place BEFORE bloom/histogram.
// One ordered queue; dispatches are ordered after all covering world draws and before HDR.
struct MetalDeltaParams {
    uint2 extent;
    uint2 quarterExtent;
    float4x4 inverseRasterProjection; // Actual jittered projection inverse, not scalar reverse-Z approximation.
    float3x3 worldFromView;
    ulong sourceEpoch;
    ulong admittedEpoch;
    uint qualified; // Universal coverage + supported MRT + source/world/atlas/mode authority.
    uint reserved;
};
bool metalDeltaQualified(constant MetalDeltaParams& p) {
    return p.qualified==1u && p.sourceEpoch==p.admittedEpoch;
}
float3 metalViewPosition(uint2 pixel, float depth, constant MetalDeltaParams& p) {
    // Native adapter must attest texture Y direction and actual Metal clip-depth convention.
    float2 uv=(float2(pixel)+0.5f)/float2(p.extent);
    float4 clip=float4(uv.x*2.0f-1.0f,1.0f-uv.y*2.0f,depth,1.0f);
    float4 view=p.inverseRasterProjection*clip;
    return abs(view.w)>1.0e-8f?view.xyz/view.w:float3(INFINITY);
}
float3 metalAxisNormal(uint guide) {
    uint face=guide&7u;
    float3 n=float3(0.0f); if(face<6u)n[face/2u]=(face&1u)==0u?1.0f:-1.0f;
    return n;
}
bool metalSamePlane(uint2 a,uint2 b,uint guide,
        texture2d<float,access::read> depth,constant MetalDeltaParams& p) {
    float3 av=metalViewPosition(a,depth.read(a).x,p),bv=metalViewPosition(b,depth.read(b).x,p);
    if(!all(isfinite(av))||!all(isfinite(bv)))return false;
    float planeDistance=abs(dot(p.worldFromView*(av-bv),metalAxisNormal(guide)));
    // Symmetric predicate. Oblique views use reconstructed plane distance, not equal device Z.
    return planeDistance<=max(0.001f,min(length(av),length(bv))*0.0001f);
}
float4 metalQuarterAverage(int2 q,uint guide,
        texture2d<half,access::read> raw,texture2d<ushort,access::read> guides,
        texture2d<float,access::read> depth,constant MetalDeltaParams& p) {
    if(any(q<0)||any(q>=int2(p.quarterExtent)))return float4(0.0f);
    uint2 start=uint2(q)*4u;
    if(any(start+uint2(3u)>=p.extent))return float4(0.0f); // Partial edge blocks preserve point scene.
    float3 sum=float3(0.0f);
    for(uint y=0;y<4u;y++)for(uint x=0;x<4u;x++) {
        uint2 pixel=start+uint2(x,y);float4 value=float4(raw.read(pixel));
        if(value.w!=1.0f||guides.read(pixel).x!=guide||!all(isfinite(value.xyz))
                ||!metalSamePlane(start,pixel,guide,depth,p))return float4(0.0f);
        sum+=value.xyz;
    }
    return float4(sum*(1.0f/16.0f),1.0f);
}
kernel void filterMetalDelta(
        texture2d<half,access::read> raw [[texture(0)]],
        texture2d<ushort,access::read> guides [[texture(1)]],
        texture2d<float,access::read> depth [[texture(2)]],
        texture2d<half,access::write> filtered [[texture(3)]],
        constant MetalDeltaParams& p [[buffer(0)]],uint2 q [[thread_position_in_grid]]) {
    if(any(q>=p.quarterExtent))return;
    filtered.write(half4(0.0h),q);
    if(!metalDeltaQualified(p)||any(q*4u>=p.extent))return;
    uint guide=guides.read(q*4u).x;
    if((guide&7u)>=6u)return;
    float4 center=metalQuarterAverage(int2(q),guide,raw,guides,depth,p);
    if(center.w!=1.0f)return; // A neighbor cannot fill this receiver's UNKNOWN support.
    float4 taps[9];
    bool valid[9];
    // Adjacent support only. The old radius-two path could leap over a missing/occluding
    // receiver block and abruptly change footprint at roughness .35. Roughness now varies
    // the point/blur mixture in the consumer within this fixed, bounded support.
    for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++) {
        int index=(y+1)*3+x+1;
        int2 neighbor=int2(q)+int2(x,y);
        taps[index]=(x==0&&y==0)?center:metalQuarterAverage(neighbor,guide,raw,guides,depth,p);
        valid[index]=taps[index].w==1.0f;
        if(valid[index])valid[index]=metalSamePlane(q*4u,uint2(neighbor)*4u,guide,depth,p);
    }
    float3 sum=center.xyz*0.25f;
    // Fixed symmetric normalized nine-point blur; rejected taps substitute center.
    // No additional BVH rays, history, SSR or confidence amplification.
    for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++) {
        if(x==0&&y==0)continue;
        int index=(y+1)*3+x+1;
        float weight=x==0||y==0?0.125f:0.0625f;
        // A diagonal may not bridge a corner covered by an incompatible/unknown receiver.
        // Both connecting axial blocks must be complete and compatible; their cached taps
        // add no texture reads, resources, world rays or history.
        bool accepts=valid[index];
        if(x!=0&&y!=0)accepts=accepts&&valid[4+x]&&valid[4+3*y];
        sum+=(accepts?taps[index].xyz:center.xyz)*weight;
    }
    filtered.write(half4(float4(sum,1.0f)),q);
}

float4 metalQuarterResolveTap(int2 q,uint2 pixel,uint guide,
        texture2d<ushort,access::read> guides,texture2d<float,access::read> depth,
        texture2d<half,access::read> filtered,constant MetalDeltaParams& p) {
    if(any(q<0)||any(q>=int2(p.quarterExtent)))return float4(0.0f);
    uint2 start=uint2(q)*4u;
    if(any(start+uint2(3u)>=p.extent)||guides.read(start).x!=guide
            ||!metalSamePlane(pixel,start,guide,depth,p))return float4(0.0f);
    // A valid filtered stamp proves its entire receiver block was eligible and compatible.
    return float4(filtered.read(uint2(q)));
}

kernel void replaceMetalDeltaBeforeHdr(
        texture2d<half,access::read_write> scene [[texture(0)]],
        texture2d<half,access::read> raw [[texture(1)]],
        texture2d<ushort,access::read> guides [[texture(2)]],
        texture2d<half,access::read> filtered [[texture(3)]],
        texture2d<float,access::read> depth [[texture(4)]],
        constant MetalDeltaParams& p [[buffer(0)]],uint2 pixel [[thread_position_in_grid]]) {
    if(any(pixel>=p.extent)||!metalDeltaQualified(p))return;
    float4 original=float4(scene.read(pixel)),exact=float4(raw.read(pixel));
    uint guide=guides.read(pixel).x;
    float4 blurred=float4(filtered.read(pixel/4u));
    if(exact.w!=1.0f||blurred.w!=1.0f||(guide&7u)>=6u)return;
    // Reconstruct continuously between quarter texel centers. Nearest block lookup creates
    // a four-pixel staircase even on a uniform receiver plane while the camera moves.
    // The own block must remain valid: neighbors can never fill UNKNOWN receiver support.
    int2 receiver=int2(pixel/4u);
    float2 quarterPosition=(float2(pixel)+0.5f)*0.25f-0.5f;
    int2 base=int2(floor(quarterPosition));
    float2 fraction=quarterPosition-float2(base);
    float4 taps[4];bool valid[4];
    for(int y=0;y<2;y++)for(int x=0;x<2;x++) {
        int index=y*2+x;int2 candidate=base+int2(x,y);
        // Own w==1 already certifies every guide/depth sample in this complete block.
        // Native's ordered dispatches keep that SAME pinned depth immutable between kernels.
        taps[index]=all(candidate==receiver)?blurred:
                metalQuarterResolveTap(candidate,pixel,guide,guides,depth,filtered,p);
        valid[index]=taps[index].w==1.0f&&all(isfinite(taps[index].xyz));
    }
    float3 continuous=float3(0.0f);
    int2 own=receiver-base;
    for(int y=0;y<2;y++)for(int x=0;x<2;x++) {
        int index=y*2+x;int2 delta=base+int2(x,y)-receiver;
        bool accepts=valid[index];
        // Both axial connection blocks are already in these four cached taps.
        if(delta.x!=0&&delta.y!=0)accepts=accepts&&valid[own.y*2+x]&&valid[y*2+own.x];
        float weight=(x==0?1.0f-fraction.x:fraction.x)*(y==0?1.0f-fraction.y:fraction.y);
        // Rejected taps preserve the own result; do not renormalize or amplify surviving light.
        continuous+=(accepts?taps[index].xyz:blurred.xyz)*weight;
    }
    float strength=smoothstep(0.10f,0.50f,float((guide>>3u)&31u)/31.0f);
    float3 reconstructed=mix(exact.xyz,continuous,strength);
    float3 corrected=original.xyz+(reconstructed-exact.xyz);
    // Never clamp a negative correction into invented energy; unsafe pixels retain point result.
    if(!all(isfinite(corrected))||any(corrected<0.0f)||any(corrected>60000.0f))return;
    scene.write(half4(float4(corrected,original.w)),pixel);
    // Pointwise in-place write is race-free: no thread reads a neighbor scene pixel.
    // Alpha and all non-reflection scene terms stay at their original pixel.
}
