package dev.wphuujmhu.sablemonitor.subLevelLoader;

import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

public interface AccessibleLoadedHoldingChunks {
    Long2ObjectMap<SubLevelHoldingChunk> sableMonitor$getLoadedHoldingChunks();
}
