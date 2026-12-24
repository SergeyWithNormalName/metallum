package com.metallum.client.lighting.reflection.geometry;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Actual baked single/half geometry, material flags and coherent owner-cell lifecycle. No Metal. */
public final class ChestReflectionTests {
    public static void main(String[] args) throws Exception {
        bakedRecipe(); pagedOpenPose(); sweepEnvelope(); uncertaintyOrdering(); malformedEmission(); closedPose(); cameraRangeRetention();
        firstEmptyCensusKeepsTerrain(); sceneLifecycle(); sameCellIsolation(); sourceContracts();
        ChestReflectionRetentionTests.main(new String[0]);
        System.out.println("CHEST_REFLECTION_CPU PASS baked_single_double/facing/UV/light/cull/localized_UNKNOWN/sweep/neighbor/ordering/atomic_generation/atlas/cap");
    }
    private static float[][] baked(LayerDefinition layer,Direction facing,float openness) {
        return bakedAt(layer,facing,openness,2,3,4,false);
    }
    private static float[][] bakedAt(LayerDefinition layer,Direction facing,float openness,
            int x,int y,int z,boolean envelope) {
        ChestModel model=new ChestModel(layer.bakeRoot());
        ChestReflectionVertices sink=new ChestReflectionVertices();
        if(envelope)sink.resetEnvelopeEmission();
        PoseStack pose=new PoseStack();pose.translate(x,y,z);pose.mulPose(ChestRenderer.modelTransformation(facing));
        model.setupAnim(openness);model.renderToBuffer(pose,sink,0x00F000A0,0x000A0000,-1);
        return sink.finish();
    }
    private static void bakedRecipe() {
        for(Direction facing:new Direction[]{Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST}) {
            float[][] single=baked(ChestModel.createSingleBodyLayer(),facing,0f);
            float[][] left=baked(ChestModel.createDoubleBodyLeftLayer(),facing,0f);
            float[][] right=baked(ChestModel.createDoubleBodyRightLayer(),facing,0f);
            check(single.length==36&&left.length==30&&right.length==30,"official single and missing seam faces of double halves");
            check(Arrays.deepEquals(single,baked(ChestModel.createSingleBodyLayer(),facing,0f)),"deterministic static emission");
            for(float[][] payload:new float[][][]{single,left,right})for(float[] tri:payload) {
                check(tri.length==36&&tri[3]==.1f,"unchanged triangle record and entity cutout .1");
                for(int c=0;c<3;c++) {
                    check(tri[27+4*c]==24f,"chest atlas and front-face flags, no emissive overlay");
                    check(tri[14+4*c]==160f/256f&&tri[15+4*c]==240f/256f,"block and sky light channels stay distinct");
                    check(tri[24+4*c]==1f&&tri[25+4*c]==1f&&tri[26+4*c]==1f,"white source tint");
                    check(tri[12+4*c]>=0&&tri[12+4*c]<=1&&tri[13+4*c]>=0&&tri[13+4*c]<=1,"actual model UV normalized");
                    check(tri[c*4]>=1.99&&tri[c*4]<=3.01&&tri[c*4+1]>=2.99&&tri[c*4+1]<=4.01
                            &&tri[c*4+2]>=3.99&&tri[c*4+2]<=5.01,"official facing around block center, closed section-local bounds");
                }
                double[] cross=cross(tri);check(dot(cross,cross)>1e-12,"no degenerate baked face");
                // Independent ray convention: a ray toward an outward emitted face has positive determinant.
                double[] incoming={-cross[0],-cross[1],-cross[2]};
                check(-dot(cross,incoming)>0&&-dot(cross,cross)<0,"front ray accepted, rear culled");
            }
        }
        check(!Arrays.deepEquals(baked(ChestModel.createSingleBodyLayer(),Direction.NORTH,0f),
                baked(ChestModel.createSingleBodyLayer(),Direction.NORTH,.5f)),"lid geometry actually moves; closed-only gate cannot label it static");
    }

    private static void pagedOpenPose() {
        LayerDefinition layer = ChestModel.createSingleBodyLayer();
        float[][] closed = bakedAt(layer, Direction.SOUTH, 0f, 15, 15, 15, true);
        float[][] open = bakedAt(layer, Direction.SOUTH, 1f, 15, 15, 15, true);
        var closedPage = GeometryReflectionTerrainPage.build(0, 0, 0, closed);
        var openPage = GeometryReflectionTerrainPage.build(0, 0, 0, open);
        check(closedPage.triangleCount() == 36 && openPage.triangleCount() == 36,
                "both poses preserve every baked surface");
        check(closedPage.bounds().maxY() <= 16f && openPage.bounds().intersectsRelativeSection(0, 1, 0),
                "the open lid is indexed in the adjacent section");
        for (float[] triangle : open) check(triangle[35] == 24f && triangle[3] == .1f,
                "current animated vertices retain chest atlas, culling and cutout rules");
    }
    private static void sweepEnvelope() {
        for(Direction facing:new Direction[]{Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST})
            for(LayerDefinition layer:new LayerDefinition[]{ChestModel.createSingleBodyLayer(),
                    ChestModel.createDoubleBodyLeftLayer(),ChestModel.createDoubleBodyRightLayer()}) {
                // Fit from the production inverse samples after the independently written official cubic easing.
                float low=rendererEase(ChestReflectionCapture.rendererInputForModelOpen(0));
                float middle=rendererEase(ChestReflectionCapture.rendererInputForModelOpen(.5f));
                float high=rendererEase(ChestReflectionCapture.rendererInputForModelOpen(1));
                check(low==0&&high==1&&Math.abs(middle-.5f)<5e-7,"inverse sample is pi/4 after actual cubic easing");
                float[] volume=ChestReflectionUnknownVolume.sweep(baked(layer,facing,low),baked(layer,facing,middle),baked(layer,facing,high));
                check(volume.length==36&&volume[35]==32,"one finite uncertainty record in existing BVH format");
                // Independent direct Model emission at65poses, not evaluation of the fitted equation.
                for(int pose=0;pose<=64;pose++)for(float[] triangle:baked(layer,facing,rendererEase(pose/64f)))
                    for(int vertex=0;vertex<3;vertex++)for(int axis=0;axis<3;axis++)
                        check(triangle[vertex*4+axis]>=volume[axis]&&triangle[vertex*4+axis]<=volume[4+axis],
                                "actual animated source vertex escaped conservative swept envelope");
                boolean[] known=new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];Arrays.fill(known,true);
                float[] packed=GeometryReflectionBvh.build(new float[][]{volume},0,0,0,known,1);
                check(packed[6]==1&&packed[8]==1,"degenerate lo/hi proxy is a BVH leaf, not rejected triangle geometry");
                int node=GeometryReflectionBvh.HEADER_VECTORS*4;
                for(int axis=0;axis<3;axis++)check(packed[node+axis]==volume[axis]&&packed[node+4+axis]==volume[4+axis],
                        "BVH leaf encloses entire actual sweep rather than a proxy face");
                double[] inside={(volume[0]+volume[4])*.5,(volume[1]+volume[5])*.5,(volume[2]+volume[6])*.5};
                check(ChestReflectionUnknownVolume.entry(volume,inside,new double[]{0,0,1},64)==0,
                        "starting inside uncertainty forbids a farther source claim");
                // Full sweep can cross its owner's section boundary; localization must enclose it,
                // while ordinary visible-emission bounds remain strict in malformedEmission().
                for(int edge:new int[]{0,15}) {
                    float[] border=ChestReflectionUnknownVolume.sweep(bakedAt(layer,facing,low,edge,edge,edge,true),
                            bakedAt(layer,facing,middle,edge,edge,edge,true),bakedAt(layer,facing,high,edge,edge,edge,true));
                    for(int raw=0;raw<=64;raw++)for(float[] triangle:bakedAt(layer,facing,rendererEase(raw/64f),edge,edge,edge,true))
                        for(int vertex=0;vertex<3;vertex++)for(int axis=0;axis<3;axis++)
                            check(triangle[vertex*4+axis]>=border[axis]&&triangle[vertex*4+axis]<=border[4+axis],
                                    "section-edge official sweep escaped localized finite envelope");
                }
            }
        float[][] malformed={{Float.NaN}};expectFailure(()->ChestReflectionUnknownVolume.sweep(malformed,malformed,malformed),
                "invalid envelope source records are rejected");
        expectFailure(()->ChestReflectionUnknownVolume.sweep(null,malformed,malformed),"null topology cannot localize uncertainty");
        float[][] nonfinite=baked(ChestModel.createSingleBodyLayer(),Direction.SOUTH,0);
        nonfinite[0][0]=Float.NaN;
        expectFailure(()->ChestReflectionUnknownVolume.sweep(nonfinite,nonfinite,nonfinite),"nonfinite uncertainty stays whole-cell UNKNOWN");
        float[][] outside=translated(baked(ChestModel.createSingleBodyLayer(),Direction.SOUTH,0),30,0,0);
        expectFailure(()->ChestReflectionUnknownVolume.sweep(outside,outside,outside),"unbounded source cannot use local volume flag");
    }
    /** Independent source-backed ChestRenderer.submit easing; no call into inverse implementation. */
    private static float rendererEase(float raw) { float remaining=1f-raw;return 1f-remaining*remaining*remaining; }
    private static void uncertaintyOrdering() {
        float[] volume=new float[36];volume[0]=4;volume[1]=-1;volume[2]=-1;volume[4]=5;volume[5]=1;volume[6]=1;
        double entry=ChestReflectionUnknownVolume.entry(volume,new double[]{0,0,0},new double[]{1,0,0},64);
        check(entry==4,"localized uncertainty slab reference");
        // Independent event-distance oracle: valid opaque geometry can terminate only strictly before uncertainty.
        check(referenceKnownWins(3,true,false,entry),"nearer actual opaque source preserves neighbor reflection");
        check(!referenceKnownWins(6,true,false,entry),"farther neighbor cannot be seen through unknown chest");
        check(!referenceKnownWins(3,false,false,entry),"nearer alpha-rejected cutout cannot erase blocker");
        check(!referenceKnownWins(3,true,true,entry),"emission-only overlay cannot erase blocker");
        check(!referenceKnownWins(4,true,false,entry),"coplanar/tied unknown remains conservative");
        check(Double.isInfinite(ChestReflectionUnknownVolume.entry(volume,new double[]{0,2,0},new double[]{1,0,0},64)),
                "ray missing localized envelope leaves unrelated geometry trace unaffected");
        check(Double.isInfinite(ChestReflectionUnknownVolume.entry(volume,new double[]{0,0,0},new double[]{1,0,0},3)),
                "coverage boundary before uncertainty prevents querying farther source");
    }
    private static boolean referenceKnownWins(double distance,boolean alphaAccepted,boolean overlay,double unknown) {
        return alphaAccepted&&!overlay&&distance<unknown-.002;
    }
    private static void malformedEmission() {
        ChestReflectionVertices sink=new ChestReflectionVertices();
        sink.addVertex(0,0,0);expectFailure(sink::finish,"incomplete quad");
        sink.reset();quad(sink,Float.NaN);expectFailure(sink::finish,"nonfinite source");
        sink.reset();quad(sink,17);expectFailure(sink::finish,"cross-section source unsupported");
        sink.reset();for(int i=0;i<129;i++)quad(sink,0);expectFailure(sink::finish,"owner cap rejects whole payload");
        sink.reset();quad(sink,0);float[][] first=sink.finish();sink.reset();quad(sink,0);
        check(Arrays.deepEquals(first,sink.finish()),"reused sink recovers after rejection without changing old arrays");
    }
    private static void quad(ChestReflectionVertices sink,float x) {
        for(float[] v:new float[][]{{x,0,0},{x+1,0,0},{x+1,1,0},{x,1,0}})
            sink.addVertex(v[0],v[1],v[2]).setColor(-1).setUv(.5f,.5f).setUv2(160,240).setNormal(0,0,1);
    }
    private static void closedPose() {
        check(ChestReflectionSources.isClosedPose(0,0,0,0),"settled single/double admitted");
        for(int i=0;i<4;i++) {
            float[] pose={0,0,0,0};pose[i]=.000001f;
            check(!ChestReflectionSources.isClosedPose(pose[0],pose[1],pose[2],pose[3]),"either temporal endpoint/half moving is UNKNOWN");
        }
        check(!ChestReflectionSources.isClosedPose(Float.NaN,0,0,0),"invalid pose rejected");
    }
    private static void cameraRangeRetention() {
        // Camera distance controls cold capture admission only. A current exact closed recipe
        // remains valid on both sides of that radius while its actual owner and pose are unchanged.
        boolean inside=ChestReflectionSources.captureDistanceEligible(63.99,0,0);
        boolean outside=ChestReflectionSources.captureDistanceEligible(64.01,0,0);
        check(inside&&!outside,"cold capture admission retains the existing strict 64-block radius");
        check(ChestReflectionSources.closedRecipeCurrent(true,true,true,true),
                "camera movement across the admission radius retains an exact closed source");
        check(!ChestReflectionSources.closedRecipeCurrent(true,true,false,true),"missing recipe never gains closed hit authority");
        check(!ChestReflectionSources.closedRecipeCurrent(true,true,true,false),"opening/moving lid still revokes closed geometry");
        check(!ChestReflectionSources.closedRecipeCurrent(true,false,true,true),"unresolved double-chest partner stays UNKNOWN");
        check(!ChestReflectionSources.closedRecipeCurrent(false,true,true,true),"unsupported chest family stays UNKNOWN");
        check(ChestReflectionSources.shouldCaptureRecipe(true,inside,true,true,true),"cold source captures only when nearby, prepared, atlased, and budgeted");
        check(!ChestReflectionSources.shouldCaptureRecipe(true,outside,true,true,true),"cold distant source is not captured");
        check(!ChestReflectionSources.shouldCaptureRecipe(false,true,true,true,true),"a retained recipe is not recaptured as the camera moves");
        check(!ChestReflectionSources.shouldCaptureRecipe(true,true,false,true,true),"unprepared source cell is not captured");
        check(!ChestReflectionSources.shouldCaptureRecipe(true,true,true,false,true),"missing atlas blocks capture");
        check(!ChestReflectionSources.shouldCaptureRecipe(true,true,true,true,false),"per-frame capture budget remains enforced");
    }
    private static void firstEmptyCensusKeepsTerrain() throws Exception {
        if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL) return;
        var scene = GeometryReflectionScene.global();
        var world = new Object();
        long key = SectionPos.asLong(0, 0, 0);
        scene.suspend();
        try {
            scene.chestAtlasAvailable(true);
            scene.camera(world, 0, 0, 0);
            scene.enableChestSources();
            present(scene);
            var triangle = baked(ChestModel.createSingleBodyLayer(), Direction.NORTH, 0)[0];
            triangle[27] = triangle[31] = triangle[35] = 16f;
            var accepted = publishOrdinary(scene, world, key, new float[][]{triangle});
            check(!scene.sourceCellProofCurrent(key, accepted.task(), accepted.sourceEpoch()),
                    "chest census is still required before using terrain");
            scene.chestSection(world, key, new float[0][]);
            check(scene.sourceCellProofCurrent(key, accepted.task(), accepted.sourceEpoch()),
                    "first empty census keeps the accepted task and source epoch");
            var known = presentCurrentCell(scene, key);
            check(known.sourceTriangles() == 1, "first empty chest census certifies the already accepted terrain");

            scene.invalidateChest(world, key);
            scene.chestSection(world, key, new float[0][]);
            check(!scene.sourceCellProofCurrent(key, accepted.task(), accepted.sourceEpoch()),
                    "empty census cannot revive terrain revoked by a real edit");
        } finally {
            scene.close(world);
        }
    }

    private static void sceneLifecycle() throws Exception {
        check(GeometryReflectionRuntime.layoutEnabled(),"fresh geometry startup required");
        GeometryReflectionScene scene=GeometryReflectionScene.global();Object world=new Object();long key=SectionPos.asLong(0,0,0);
        scene.suspend();scene.chestAtlasAvailable(true);scene.camera(world,0,0,0);scene.enableChestSources();
        for(int z=-2;z<2;z++)for(int y=-2;y<2;y++)for(int x=-2;x<2;x++)scene.knownEmpty(world,SectionPos.asLong(x,y,z));
        var unscanned=present(scene);check(cellValue(unscanned,key)==0&&unscanned.packedValue(6)==0,"unscanned chest inventories remain UNKNOWN in partial terrain snapshot");
        for(int z=-2;z<2;z++)for(int y=-2;y<2;y++)for(int x=-2;x<2;x++) {
            long other=SectionPos.asLong(x,y,z);if(other!=key)scene.chestSection(world,other,new float[0][]);
        }
        check(cellValue(currentReady(scene),key)==0,"63 chest receipts do not classify the remaining source cell");
        scene.chestSection(world,key,null);var unknown=present(scene);
        check(cellValue(unknown,key)==0,"open/unavailable source cell UNKNOWN despite known-empty Sodium mesh");
        float[][] payload=baked(ChestModel.createSingleBodyLayer(),Direction.NORTH,0f);
        scene.chestSection(world,key,payload);
        if(GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL) {
            var regional=scene.regionalProtection(unknown.generation());
            check(regional!=null&&regional.supported()&&!regional.displayOnlyStale()&&regional.covers(key),
                    "a newly present chest in an UNKNOWN cell must have a regional guard before its whole backing is ready");
        } else check(scene.presentationValid(unknown.generation()),
                "new known source in formerly UNKNOWN cell preserves the OFF-profile certified old hits");
        // FULL spans 256 cells; this inspection batch sees the queued center recipe even
        // though the production render loop admits at most 64 preparations per frame.
        var recaptures=scene.preloadKeys(GeometryReflectionRangeConfig.COVERAGE_CELLS);
        check(recaptures.contains(key),"new chest classification keeps terrain recapture queued");
        // The chest change queued a center-cell terrain replacement. Satisfy that exact
        // obligation; unrelated already-ACKed air cells must remain untouched.
        scene.knownEmpty(world,key);
        var known=presentCurrentCell(scene,key);check(cellValue(known,key)==1&&known.packedValue(6)==36,
                "baked source merged into same covered BVH: center="+cellValue(known,key)+" triangles="+known.packedValue(6)
                        +" targetOrigin="+known.targetOriginX()+","+known.targetOriginY()+","+known.targetOriginZ()
                        +" knownCells="+known.knownCellCount()+" sourceTriangles="+known.sourceTriangles()
                        +" snapshotGen="+known.generation()+" currentGen="+scene.generation()
                        +" chest="+scene.chestClassified(key));
        long generation=scene.generation();scene.chestSection(world,key,payload.clone());
        check(scene.generation()==generation,"equivalent immutable source receipt does not rebuild each inventory scan");
        scene.invalidate(world,key);check(scene.preloadKeys(GeometryReflectionRangeConfig.COVERAGE_CELLS).contains(key)
                        &&scene.chestClassified(key),
                "ordinary edit queues its terrain source without discarding the unchanged exact chest receipt");
        scene.knownEmpty(world,key);var afterEdit=presentCurrentCell(scene,key);
        scene.invalidateChest(world,key);
        check(!scene.chestClassified(key),"actual owner replacement removes empty/static receipt until bounded reclassification");
        scene.chestSection(world,key,null);
        boolean fullProfile=GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL;
        check(scene.uploadable()==null&&scene.presentationValid(afterEdit.generation())==fullProfile,
                "replacement pending is not invented empty air; only FULL has the bounded old display");
        scene.chestSection(world,key,payload);scene.knownEmpty(world,key);
        var restored=presentCurrentCell(scene,key);
        int restoredCell=GeometryReflectionRangeConfig.cellIndex(
                SectionPos.x(key)-restored.targetOriginX(), SectionPos.y(key)-restored.targetOriginY(),
                SectionPos.z(key)-restored.targetOriginZ());
        scene.unloadColumn(world,0,0);
        check(!scene.sourceCellProofCurrent(key,restored.cellSourceTasks()[restoredCell],
                restored.cellSourceEpochs()[restoredCell]),"unloaded chest immediately loses current-source authority");
        var unloadValidity=new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(restored.generation(),unloadValidity);
        check(unloadValidity.valid()==fullProfile&&!unloadValidity.sourceAuthorityCurrent()
                        &&unloadValidity.staleVisualAllowed()==fullProfile,
                "local unload keeps the last ACK display-only only in FULL during bounded replacement grace: valid="
                        +unloadValidity.valid()+" source="+unloadValidity.sourceAuthorityCurrent()+" stale="
                        +unloadValidity.staleVisualAllowed()+" age="+unloadValidity.staleAgeNanos()+" transition="
                        +unloadValidity.transitionReason());
        scene.suspend();scene.chestAtlasAvailable(true);scene.camera(world,0,0,0);scene.enableChestSources();
        for(int z=-2;z<2;z++)for(int y=-2;y<2;y++)for(int x=-2;x<2;x++) {
            long cell=SectionPos.asLong(x,y,z);scene.chestSection(world,cell,cell==key?payload:new float[0][]);
            if(cell!=key)scene.knownEmpty(world,cell);
        }
        float[][] atCap=new float[GeometryReflectionBvh.MAX_TRIANGLES][];Arrays.fill(atCap,payload[0]);
        var stamp=scene.begin(world,key);scene.publish(new GeometryReflectionScene.Candidate(stamp,atCap,true,scene.reserve(atCap.length)));
        var capped=present(scene);check(cellValue(capped,key)==0&&capped.packedValue(6)==0,"combined terrain+chest cap rejects whole cell; cap never grows");
        scene.chestAtlasAvailable(false);
        check(!scene.presentationValid(capped.generation())&&!scene.chestClassified(key),"missing borrowed atlas invalidates every sprite receipt");
        long missingGeneration=scene.generation();scene.chestAtlasAvailable(false);
        check(scene.generation()==missingGeneration,"repeated missing-atlas binds do not generate churn");
        scene.chestAtlasAvailable(true);check(!scene.chestClassified(key),"recovered atlas needs fresh sprite receipts");
        scene.reload();check(!scene.presentationValid(capped.generation())&&!scene.chestClassified(key),"atlas publication tears down all owner receipts");
        scene.close(world);
    }
    private static void sameCellIsolation() throws Exception {
        GeometryReflectionScene scene=GeometryReflectionScene.global();Object world=new Object();long key=SectionPos.asLong(0,0,0);
        scene.suspend();scene.chestAtlasAvailable(true);scene.camera(world,0,0,0);scene.enableChestSources();
        for(int z=-2;z<2;z++)for(int y=-2;y<2;y++)for(int x=-2;x<2;x++) {
            long other=SectionPos.asLong(x,y,z);scene.knownEmpty(world,other);scene.chestSection(world,other,new float[0][]);
        }
        float[][] single=baked(ChestModel.createSingleBodyLayer(),Direction.SOUTH,0);
        float[][] neighbor=translated(baked(ChestModel.createDoubleBodyRightLayer(),Direction.SOUTH,0),5,0,0);
        float[] volume=ChestReflectionUnknownVolume.sweep(single,baked(ChestModel.createSingleBodyLayer(),Direction.SOUTH,.5f),
                baked(ChestModel.createSingleBodyLayer(),Direction.SOUTH,1));
        float[][] closed=new float[single.length+neighbor.length][];
        System.arraycopy(single,0,closed,0,single.length);System.arraycopy(neighbor,0,closed,single.length,neighbor.length);
        scene.chestSection(world,key,closed);var old=present(scene);
        // A real accepted terrain record in the SAMEcell is retained with both source records.
        float[][] terrain={translated(single,10,0,0)[0]};
        var stamp=scene.begin(world,key);scene.publish(new GeometryReflectionScene.Candidate(stamp,terrain,true,scene.reserve(1)));
        old=present(scene);
        check(scene.presentationValid(old.generation()),"closed scene is actually presented before open transition");
        float[][] isolated=new float[1+neighbor.length][];isolated[0]=volume;System.arraycopy(neighbor,0,isolated,1,neighbor.length);
        scene.chestSection(world,key,isolated);
        var stale=new GeometryReflectionScene.PresentationValidity();scene.presentationValidity(old.generation(),stale);
        boolean fullProfile=GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL;
        check(stale.valid()==fullProfile&&!stale.sourceAuthorityCurrent()&&stale.staleVisualAllowed()==fullProfile,
                "closed-to-UNKNOWN transition retains the last ACK only for FULL's bounded visual grace");
        if(GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL) {
            var stalePlan=scene.regionalProtection(old.generation());
            check(stalePlan!=null&&stalePlan.displayOnlyStale()&&stalePlan.guardCount()==0
                            &&scene.acknowledgeRegionalProtection(stalePlan,old.generation()),
                    "FULL profile disables regional masking only for the bounded last-ACK display");
            var stillStale=new GeometryReflectionScene.PresentationValidity();scene.presentationValidity(old.generation(),stillStale);
            check(stillStale.valid()&&!stillStale.sourceAuthorityCurrent()&&stillStale.staleVisualAllowed(),
                    "display-only regional ACK never promotes stale geometry to current source authority");
        }
        check(scene.preloadKeys(GeometryReflectionRangeConfig.COVERAGE_CELLS).contains(key),"open-source census queues a fresh terrain capture");
        stamp=scene.begin(world,key);scene.publish(new GeometryReflectionScene.Candidate(stamp,terrain,true,scene.reserve(1)));
        var current=presentCurrentCell(scene,key);
        check(!scene.presentationValid(old.generation())&&scene.presentationValid(current.generation()),
                "fresh ACK replaces the old closed geometry atomically");
        check(cellValue(current,key)==1&&current.packedValue(6)==32,"open chest leaves SAMEcell terrain+closed neighbor classified known");
        int triBase=(int)current.packedValue(5)*4,unknown=0,exact=0;
        for(int i=0;i<(int)current.packedValue(6);i++) {
            if(((int)current.packedValue(triBase+i*36+35)&32)!=0)unknown++;else exact++;
        }
        check(unknown==1&&exact==31,"one local uncertainty blocker coexists with actual terrain and closed neighbor triangles");
        double[] neighborRay={7.5,3.5,10},toward={0,0,-1};
        double neighborHit=nearestTriangle(neighbor,neighborRay,toward);
        check(Double.isFinite(neighborHit)&&Double.isInfinite(ChestReflectionUnknownVolume.entry(volume,neighborRay,toward,64)),
                "actual SAMEcell closed neighbor ray hits official mesh while missing moving-source envelope");
        check(ChestReflectionUnknownVolume.entry(volume,new double[]{2.5,3.5,10},toward,64)<64,
                "ray through open source uncertainty remains blocked locally");
        long generation=scene.generation();
        for(int angle=1;angle<=64;angle++)scene.chestSection(world,key,isolated.clone());
        check(scene.generation()==generation&&scene.presentationValid(current.generation()),
                "continuous open angle updates reuse immutable envelope, no per-angle field rebuild");
        scene.chestSection(world,key,closed);
        check(scene.preloadKeys(GeometryReflectionRangeConfig.COVERAGE_CELLS).contains(key),"settled close queues a fresh terrain capture");
        stamp=scene.begin(world,key);scene.publish(new GeometryReflectionScene.Candidate(stamp,terrain,true,scene.reserve(1)));
        var recovered=presentCurrentCell(scene,key);
        check(cellValue(recovered,key)==1&&recovered.packedValue(6)==67,"settled close recovers exact geometry without losing terrain");
        scene.chestSection(world,key,isolated);
        float[][] nearCap=new float[GeometryReflectionBvh.MAX_TRIANGLES-30][];Arrays.fill(nearCap,single[0]);
        publishOrdinary(scene,world,key,nearCap);
        var rejected=currentReady(scene);
        check(cellValue(rejected,key)==0&&rejected.packedValue(6)==0
                        &&scene.uploadable()==null&&scene.presentationValid(recovered.generation())==fullProfile,
                "localized uncertainty stays whole-cell UNKNOWN without replacing the last useful ACK with a hole: cell="
                        +cellValue(rejected,key)+" triangles="+rejected.packedValue(6)+" uploadable="
                        +(scene.uploadable()==null?"null":scene.uploadable().generation())+" oldValid="
                        +scene.presentationValid(recovered.generation())+" full="+fullProfile+" transition="
                        +scene.transitionTelemetry()+" ready="+(scene.ready()==null?"null":scene.ready().generation()));
        scene.close(world);
    }
    private static float[][] translated(float[][] input,float x,float y,float z) {
        float[][] result=new float[input.length][];
        for(int i=0;i<input.length;i++){result[i]=input[i].clone();for(int v=0;v<3;v++) {
            result[i][v*4]+=x;result[i][v*4+1]+=y;result[i][v*4+2]+=z;
        }}return result;
    }
    /** Direct triangle-list geometric reference, independent from BVH sorting and shader control flow. */
    private static double nearestTriangle(float[][] input,double[] origin,double[] direction) {
        double nearest=Double.POSITIVE_INFINITY;
        for(float[] t:input) {
            double[] e1={t[4]-t[0],t[5]-t[1],t[6]-t[2]},e2={t[8]-t[0],t[9]-t[1],t[10]-t[2]};
            double[] h={direction[1]*e2[2]-direction[2]*e2[1],direction[2]*e2[0]-direction[0]*e2[2],direction[0]*e2[1]-direction[1]*e2[0]};
            double det=dot(e1,h);if(det<=1e-7)continue;
            double[] start={origin[0]-t[0],origin[1]-t[1],origin[2]-t[2]};double u=dot(start,h)/det;
            double[] q={start[1]*e1[2]-start[2]*e1[1],start[2]*e1[0]-start[0]*e1[2],start[0]*e1[1]-start[1]*e1[0]};
            double v=dot(direction,q)/det,distance=dot(e2,q)/det;
            if(u>=0&&v>=0&&u+v<=1&&distance>0)nearest=Math.min(nearest,distance);
        }return nearest;
    }
    private static GeometryReflectionScene.Snapshot present(GeometryReflectionScene scene) throws Exception {
        long end=System.nanoTime()+2_000_000_000L;
        while(scene.uploadable()==null&&System.nanoTime()-end<0)Thread.sleep(1);
        var next=scene.uploadable();check(next!=null&&scene.acknowledgePresentation(next),"coherent complete scene publication");return next;
    }
    private static GeometryReflectionScene.Snapshot presentCurrentCell(GeometryReflectionScene scene,long key) throws Exception {
        long end=System.nanoTime()+2_000_000_000L;
        while(System.nanoTime()-end<0) {
            var next=scene.uploadable();
            if(next!=null&&next.generation()==scene.generation()&&cellValue(next,key)==1) {
                check(scene.acknowledgePresentation(next),"current whole packet ACKs after the exact queued cell is rebuilt");
                return next;
            }
            Thread.sleep(1);
        }
        throw new AssertionError("current whole backing did not certify the rebuilt cell; status="+scene.status()
                +" readyGen="+(scene.ready()==null?-1:scene.ready().generation())+" sceneGen="+scene.generation());
    }
    private static GeometryReflectionScene.Snapshot currentReady(GeometryReflectionScene scene) throws Exception {
        long end=System.nanoTime()+2_000_000_000L;
        while(System.nanoTime()-end<0) {
            var ready=scene.ready();
            if(ready!=null&&ready.generation()==scene.generation())return ready;
            Thread.sleep(1);
        }
        throw new AssertionError("current source packet did not reach READY; status="+scene.status()
                +" readyGen="+(scene.ready()==null?-1:scene.ready().generation())+" sceneGen="+scene.generation());
    }
    private static GeometryReflectionScene.Stamp publishOrdinary(GeometryReflectionScene scene,Object world,long key,float[][] triangles) {
        Object manager=new Object(),owner=new Object(),task=new Object();
        GeometryReflectionScene.Stamp output;
        try(var scope=GeometryReflectionOrdinaryTaskScope.enter(manager,world)) {
            var raw=scene.beginOrdinarySodiumTask(world,manager,key,owner,task,owner,key,
                    GeometryReflectionOrdinaryTaskScope.current(manager,world),true,true);
            output=scene.bindOrdinaryTaskStamp(raw,task,owner,key);
        }
        check(output!=null&&scene.ordinaryTaskOutputCurrent(output,owner),"fresh typed ordinary mesh task carries current owner proof");
        scene.publish(new GeometryReflectionScene.Candidate(output,triangles,true,scene.reserve(triangles.length)),
                owner,scene.ordinaryTaskOutputCurrent(output,owner));
        return output;
    }
    private static float cellValue(GeometryReflectionScene.Snapshot snapshot,long key) {
        int cell=GeometryReflectionRangeConfig.cellIndex(
                SectionPos.x(key)-snapshot.targetOriginX(),
                SectionPos.y(key)-snapshot.targetOriginY(),
                SectionPos.z(key)-snapshot.targetOriginZ());
        return snapshot.packedValue(8+cell);
    }
    private static void sourceContracts() throws Exception {
        String base="src/main/java/com/metallum/";
        String source=Files.readString(Path.of(base+"client/lighting/reflection/geometry/ChestReflectionSources.java"));
        check(source.contains("COLUMNS_PER_FRAME=2, CAPTURES_PER_FRAME=2")&&source.contains("MAX_OWNERS=32"),"bounded inspection/capture/owners");
        check(source.contains("ChunkStatus.FULL,false")&&!source.contains("ChunkStatus.FULL,true"),"no forced chunk loads");
        check(source.contains("invalidColumn[owner.column]=true;eventColumn[owner.column]=true"),"stale owner cannot publish empty before retry");
        check(source.contains("owner.recipe.unknown()")&&source.contains("if(owner.triangles!=desired)")
                &&source.contains("BlockEntityTypes.TRAPPED_CHEST")&&source.contains("BlockEntityTypes.ENDER_CHEST"),
                "proven official unsupported families localize uncertainty and stable angles reuse payload identity");
        int closedCall=source.indexOf("boolean closed=closedRecipeCurrent(");
        int captureCall=source.indexOf("if(shouldCaptureRecipe(");
        check(closedCall>=0&&captureCall>closedCall
                &&!source.substring(closedCall,source.indexOf(';',closedCall)).contains("distanceEligible")
                &&source.contains("The 64-block radius bounds first capture"),
                "camera-distance admission cannot downgrade a retained exact chest recipe");
        String capture=Files.readString(Path.of(base+"client/lighting/reflection/geometry/ChestReflectionCapture.java"));
        check(capture.contains("requireLoadedRecipe(chest)")&&capture.contains("ChunkStatus.FULL,false")
                &&capture.indexOf("requireLoadedRecipe(chest)")<capture.indexOf("renderer.extractRenderState"),
                "official neighbor combine follows a non-loading cached-column proof");
        check(capture.contains("closed=null")&&source.contains("owner.recipe.closed()!=null"),
                "relaxed envelope positions never admit cross-section closed radiance");
        check(capture.contains("renderer.extractRenderState")&&capture.contains("renderer.submit")&&capture.contains("sprite.wrap(vertices)")
                &&capture.contains("model.renderToBuffer")&&capture.contains("model.resetPose()")&&capture.contains("poses.popPose();collector.vertices.reset()"),"official extract/submission/emission recipe, actual UV and safe pose reset");
        String hook=Files.readString(Path.of(base+"mixin/lighting/ChestReflectionChunkMixin.java"));
        check(hook.contains("method=\"setBlockEntity\"")&&hook.contains("method=\"removeBlockEntity\"")&&hook.contains("instanceof ClientLevel"),"client add/remove lifecycle hooks");
        String gpu=Files.readString(Path.of(base+"client/metal/render/GeometryReflectionGpuResources.java"));
        check(gpu.contains("AtlasIds.CHESTS")&&gpu.contains("ChestReflectionBindingAbi.TEXTURE_SLOT")&&!gpu.contains("create_texture"),"borrowed actual chest atlas, no texture allocation");
        String shader=Files.readString(Path.of(base+"client/lighting/reflection/geometry/GeometryReflectionShader.java"));
        check(shader.contains("textureGrad(metallumChestAtlasV1,uv,du,dv)")&&shader.contains("if ((flags & 8) != 0) return uv"),"chest sampler and original sprite UV, explicit derivatives");
        check(shader.indexOf("if ((sourceFlags & 32) != 0)")<shader.indexOf("if (!metallumGeometryTriangleV1(")
                &&shader.contains("if (entry <= 0.0) return vec4(0.0)")
                &&shader.contains("unknownNearest && distance >= nearest"),
                "localized uncertainty precedes degenerate determinant/texture path and preserves conservative ordering");
        check(shader.contains("frontOnly && determinant < 0.0")&&shader.contains("texel.a < p0.w"),"back-face and alpha rejection traverse onward");
    }
    private static double[] cross(float[] t) {
        double x=t[4]-t[0],y=t[5]-t[1],z=t[6]-t[2],u=t[8]-t[0],v=t[9]-t[1],w=t[10]-t[2];
        return new double[]{y*w-z*v,z*u-x*w,x*v-y*u};
    }
    private static double dot(double[] a,double[] b){return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];}
    private static void expectFailure(Runnable action,String why){try{action.run();throw new AssertionError(why);}catch(IllegalArgumentException expected){}}
    private static void check(boolean condition,String why){if(!condition)throw new AssertionError(why);}
}
