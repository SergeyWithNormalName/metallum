package com.metallum.client.compat.sodium;

import org.jspecify.annotations.Nullable;

public interface SodiumTerrainUploadBaselineAccess {
    @Nullable
    SodiumTerrainUploadBaseline metallum$getTerrainUploadBaseline();

    void metallum$setTerrainUploadBaseline(@Nullable SodiumTerrainUploadBaseline baseline);
}
