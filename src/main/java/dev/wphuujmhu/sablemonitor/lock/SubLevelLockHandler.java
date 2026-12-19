package dev.wphuujmhu.sablemonitor.lock;

import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.content.physics_staff.PhysicsStaffServerHandler;
import dev.wphuujmhu.sablemonitor.SableMonitorMods;
import net.minecraft.server.level.ServerLevel;

public class SubLevelLockHandler {
    public static void toggleLock(SubLevel subLevel) {
        if (!SableMonitorMods.SIMULATED.isLoaded()) {
            throw new IllegalStateException("SubLevelLockHandler was called, but Simulated isn't installed!");
        }
        PhysicsStaffServerHandler staffHandler = PhysicsStaffServerHandler.get((ServerLevel) subLevel.getLevel());
        staffHandler.toggleLock(subLevel.getUniqueId());
    }
}
