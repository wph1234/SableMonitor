package dev.wphuujmhu.sablemonitor.subLevelLoader;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.HoldingSubLevel;
import dev.ryanhcode.sable.sublevel.storage.holding.GlobalSavedSubLevelPointer;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.Consumer;

public class SubLevelLoader {

    private final ServerLevel level;

    public SubLevelLoader(final ServerLevel level) {
        this.level = level;
    }

    public static @Nullable SubLevelLoader getSubLevelLoader(final Level level) {
        if (level instanceof SubLevelLoaderHolder subLevelLoaderHolder) return subLevelLoaderHolder.sableMonitor$getSubLevelLoader();
        return null;
    }

    public Result loadAndRun(UUID subLevelId, Consumer<SubLevel> task) {
        ServerSubLevelContainer container = SubLevelContainer.getContainer(this.level);
        if (container == null) return Result.NO_CONTAINER;

        SubLevelHoldingChunkMap holdingChunkMap = container.getHoldingChunkMap();

        if (container.getSubLevel(subLevelId) == null) {
            HoldingSubLevel holdingSubLevel = holdingChunkMap.getHoldingSubLevel(subLevelId);
            if (holdingSubLevel == null) return Result.NO_SUBLEVEL;

            // HoldingSubLevel.pointer() is the last *saved* location, which is not necessarily the holding
            // chunk it currently sits in (moveToUnloaded/processUnload put it in the current-pos chunk while
            // reusing the old pointer). snatchAndLoad looks the chunk up by pointer.chunkPos(), so use the
            // chunk that actually contains this sub-level.

            //noinspection UnstableApiUsage
            SubLevelHoldingChunk holdingChunk = findHoldingChunk(holdingChunkMap, subLevelId);
            if (holdingChunk == null) return Result.NO_SUBLEVEL;

            GlobalSavedSubLevelPointer old = holdingSubLevel.pointer();
            //noinspection UnstableApiUsage
            GlobalSavedSubLevelPointer actual = new GlobalSavedSubLevelPointer(
                    holdingChunk.getChunkPos(),
                    old != null ? old.storageIndex() : 0,
                    old != null ? old.subLevelIndex() : 0);

            holdingChunkMap.snatchAndLoad(actual, subLevelId);
        }

        ServerSubLevel subLevel = (ServerSubLevel) container.getSubLevel(subLevelId);
        if (subLevel == null) return Result.NO_SUBLEVEL;
        task.accept(subLevel);

        return Result.SUCCEED;
    }

    private static @Nullable SubLevelHoldingChunk findHoldingChunk(final SubLevelHoldingChunkMap map, final UUID subLevelId) {
        if (!(map instanceof AccessibleLoadedHoldingChunks accessible)) return null;
        //noinspection UnstableApiUsage
        for (final SubLevelHoldingChunk chunk : accessible.sableMonitor$getLoadedHoldingChunks().values()) {
            //noinspection UnstableApiUsage
            for (final HoldingSubLevel held : chunk.getLoadedHoldingSubLevels()) {
                if (held.data().uuid().equals(subLevelId)) return chunk;
            }
        }
        return null;
    }

    public ServerLevel getLevel() {
        return this.level;
    }

    public enum Result {
        SUCCEED,
        NO_CONTAINER,
        NO_SUBLEVEL,
    }
}
