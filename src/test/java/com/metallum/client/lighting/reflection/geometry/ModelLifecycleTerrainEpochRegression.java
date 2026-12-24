package com.metallum.client.lighting.reflection.geometry;
import java.lang.reflect.*;
import java.util.*;
import it.unimi.dsi.fastutil.longs.*;
import net.minecraft.core.SectionPos;
public final class ModelLifecycleTerrainEpochRegression {
 static Object get(Object target,String name)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
 static void set(Object target,String name,Object value)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
 static void check(boolean value,String name){if(!value)throw new AssertionError(name);}
 static GeometryReflectionScene fixture()throws Exception{
  Constructor<GeometryReflectionScene> ctor=GeometryReflectionScene.class.getDeclaredConstructor();ctor.setAccessible(true);var s=ctor.newInstance();
  Object world=new Object(),owner=new Object();long key=SectionPos.asLong(5,4,-7);
  set(s,"world",world);set(s,"atlas",5L);set(s,"originValid",true);set(s,"originX",2);set(s,"originY",2);set(s,"originZ",-10);
  ((Long2LongOpenHashMap)get(s,"sourceEpochs")).put(key,41L);
  var stamp=new GeometryReflectionScene.Stamp(world,5,key,17,owner,new Object(),0,null,41);
  var candidate=new GeometryReflectionScene.Candidate(stamp,new float[0][],true,null);
  ((Long2ObjectOpenHashMap<GeometryReflectionScene.Candidate>)get(s,"sections")).put(key,candidate);
  Class<?> record=Class.forName(GeometryReflectionScene.class.getName()+"$AcceptedSource");Constructor<?> ac=record.getDeclaredConstructors()[0];ac.setAccessible(true);
  ((Long2ObjectOpenHashMap<Object>)get(s,"acceptedSources")).put(key,ac.newInstance(world,5L,17L,41L,owner,candidate.contentSignature()));
  set(s,"presentedWorld",world);set(s,"presentedAtlas",5L);set(s,"presentedGeneration",1L);
  set(s,"presentationCertified",true);set(s,"presentedSourceAuthorityCurrent",true);
  return s;
 }
 static void invalidate(GeometryReflectionScene s,GeometryReflectionScene.HardInvalidationReason reason)throws Exception{
  Method m=GeometryReflectionScene.class.getDeclaredMethod("hardInvalidate",GeometryReflectionScene.HardInvalidationReason.class);m.setAccessible(true);m.invoke(s,reason);
 }
 public static void main(String[]args)throws Exception{
  long key=SectionPos.asLong(5,4,-7);var model=fixture();
  check(model.sourceCellProofCurrent(key,17,41) && (boolean)get(model,"presentationCertified") && (long)get(model,"presentedGeneration")==1,"fixture starts with terrain proof and old GPU presentation certificate");
  invalidate(model,GeometryReflectionScene.HardInvalidationReason.MODEL_SOURCE_LIFECYCLE);
  long after=((Long2LongOpenHashMap)get(model,"sourceEpochs")).get(key);boolean proof=model.sourceCellProofCurrent(key,17,41);
  System.out.println("MODEL_EPOCH_RESULT epoch_after="+after+" terrain_proof_after="+proof+" hard_floor="+get(model,"hardFloor")+" presented_generation="+get(model,"presentedGeneration"));
  check(after==41&&proof,"model-only invalidation must preserve current terrain source epoch/proof");
  check((long)get(model,"presentedGeneration")==-1 && !(boolean)get(model,"presentationCertified") && (long)get(model,"hardFloor")>1,"model lifecycle still revokes prior GPU presentation");
  for(var reason:List.of(GeometryReflectionScene.HardInvalidationReason.ATLAS_RELOAD,GeometryReflectionScene.HardInvalidationReason.WORLD_CLOSE)){
   var s=fixture();invalidate(s,reason);check(((Long2LongOpenHashMap)get(s,"sourceEpochs")).get(key)==0&&!s.sourceCellProofCurrent(key,17,41),reason+" must still clear old world/atlas proof");
  }
  var dirty=fixture();((Long2LongOpenHashMap)get(dirty,"sourceEpochs")).put(key,42L);
  check(!dirty.sourceCellProofCurrent(key,17,41),"edited terrain begins revoked");
  invalidate(dirty,GeometryReflectionScene.HardInvalidationReason.MODEL_SOURCE_LIFECYCLE);
  check(((Long2LongOpenHashMap)get(dirty,"sourceEpochs")).get(key)==42&&!dirty.sourceCellProofCurrent(key,17,41),"model lifecycle cannot restore a revoked terrain proof");
  System.out.println("MODEL_LIFECYCLE_TERRAIN_EPOCH_REGRESSION PASS checks=7");
 }
}
