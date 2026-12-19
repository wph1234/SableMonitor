package dev.wphuujmhu.sablemonitor.mixin;

import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import dev.wphuujmhu.sablemonitor.subLevelLoader.AccessibleLoadedHoldingChunks;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SubLevelHoldingChunkMap.class)
public abstract class SubLevelHoldingChunkMapMixin implements AccessibleLoadedHoldingChunks {
    @Shadow
    @Final
    private Long2ObjectMap<SubLevelHoldingChunk> loadedHoldingChunks;

    @Unique
    public final Long2ObjectMap<SubLevelHoldingChunk> sableMonitor$getLoadedHoldingChunks() {
        return this.loadedHoldingChunks;
    }
}
