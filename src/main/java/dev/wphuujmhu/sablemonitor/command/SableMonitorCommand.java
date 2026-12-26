package dev.wphuujmhu.sablemonitor.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.api.command.SableCommandHelper;
import dev.ryanhcode.sable.api.command.SubLevelArgumentType;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.physics.impl.rapier.Rapier3D;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import dev.wphuujmhu.sablemonitor.SableMonitorMods;
import dev.wphuujmhu.sablemonitor.lock.SubLevelLockHandler;
import dev.wphuujmhu.sablemonitor.subLevelLoader.SubLevelLoader;
import dev.wphuujmhu.sablemonitor.natives.NativePhysicsProfile;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.*;
import java.util.function.Consumer;

/**
 * {@code /sablemonitor ...} - reads the per-sub-level timings produced inside the physics step.
 * <p>
 * The numbers come from the patched {@code rapier3d} (narrow-phase time per collider pair, solver
 * time per island, split across the island's sublevels) and are exposed through the patched
 * {@code sable_rapier} native library. See {@code native/} for both patches.
 */
public final class SableMonitorCommand {
    /**
     * How many sublevels a single listing shows.
     * List is capped like {@code dump}.
     */
    private static final int TOP_N = 10;
    private static final boolean isSimulatedLoaded = SableMonitorMods.SIMULATED.isLoaded();

    private SableMonitorCommand() {
    }

    public static void register(final CommandDispatcher<CommandSourceStack> dispatcher) {
        final LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("sablemonitor")
                .requires(commandSourceStack -> commandSourceStack.hasPermission(2));

        root.then(Commands.literal("profile")
                .then(Commands.literal("start").executes(ctx -> setEnabled(ctx.getSource(), true)))
                .then(Commands.literal("stop").executes(ctx -> setEnabled(ctx.getSource(), false))));
        root.then(Commands.literal("dump").executes(ctx -> dump(ctx.getSource())));
        root.then(Commands.literal("sublevels")
                .then(Commands.argument("sub_level", SubLevelArgumentType.subLevels())
                        .executes(ctx -> single(ctx.getSource(), SubLevelArgumentType.getSubLevels(ctx, "sub_level")))));
        root.then(Commands.literal("actions")
                .then(Commands.argument("sub_level", UuidArgument.uuid())
                        .then(Commands.literal("teleportTo")
                                .executes(ctx -> teleportTo(ctx.getSource(), UuidArgument.getUuid(ctx, "sub_level"))))
                        .then(Commands.literal("toggleLock")
                                .executes(ctx -> lock(ctx.getSource(), UuidArgument.getUuid(ctx, "sub_level"))).requires(sourceStack -> isSimulatedLoaded))
                        .then(Commands.literal("resetMomentum")
                                .executes(ctx -> resetMomentum(ctx.getSource(), UuidArgument.getUuid(ctx, "sub_level"))))
                        .then(Commands.literal("teleportHere")
                                .executes(ctx -> teleportHere(ctx.getSource(), UuidArgument.getUuid(ctx, "sub_level"))))
                        .then(Commands.literal("delete")
                                .executes(ctx -> delete(ctx.getSource(), UuidArgument.getUuid(ctx, "sub_level"))))));
        dispatcher.register(root);
    }

    private static int setEnabled(final CommandSourceStack source, final boolean enabled) {
        if (!NativePhysicsProfile.setEnabled(enabled)) {
            return fail(source, "Patched rapier natives are not loaded - see the log. " +
                    "Build and install the patched sable_rapier library first");
        }

        return ok(source, "Sub-levels physics profiling " + (enabled ? "started" : "stopped"));
    }

    private static int dump(final CommandSourceStack source) throws CommandSyntaxException {
        if (!NativePhysicsProfile.getEnabled()) {
            return fail(source, "Profiling is stopped. Run /sablemonitor profile start first");
        }

        final NativePhysicsProfile.Snapshot snapshot = snapshot(source);

        if (snapshot == null) {
            return 0;
        }

        // Resolve the sublevel lookup *before* printing anything. Sable's helper throws when the
        // level has no sublevel container, and printing first would leave a half-finished table
        // in the chat followed by the error.
        final ServerSubLevelContainer container = SableCommandHelper.requireSubLevelContainer(source);
        final Map<Integer, UUID> UUIDsByRuntimeId = new HashMap<>();

        for (final ServerSubLevel subLevel : container.getAllSubLevels()) {
            UUIDsByRuntimeId.put(subLevel.getRuntimeId(), subLevel.getUniqueId());
        }

        source.sendSuccess(() -> Component.literal("-".repeat(50)).setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        source.sendSuccess(() -> Component.translatable("commands.sablemonitor.dump.general1",
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.stepMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%d", snapshot.substeps())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.stepMsPerSubstep())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)))
                .setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        source.sendSuccess(() -> Component.translatable("commands.sablemonitor.dump.general2",
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.broadMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.narrowMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.islandMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.solverMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                        Component.literal(String.format(Locale.ROOT, "%.3f", snapshot.ccdMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)))
                .setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);

        final List<NativePhysicsProfile.Entry> entries = snapshot.entries();
        int printed = 0;

        if (entries.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No sub-level samples in this tick").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        } else {
            /*
             The per-sub-level columns are thread-time sums: every contact pair is timed on
             whichever rayon worker ran it, and one game tick runs several substeps. They rank
             sublevels against each other; they are not wall-clock and do not add up to the
             line above.
             */
            final MutableComponent hoverText = Component.literal("*summed over substeps x worker threads").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY));
            final MutableComponent asteriskComponent = Component.literal("*").setStyle(Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hoverText)));
            source.sendSuccess(() -> Component.translatable("commands.sablemonitor.dump.label", asteriskComponent, asteriskComponent, asteriskComponent).setStyle(Style.EMPTY.withColor(ChatFormatting.GOLD)), false);

            for (final NativePhysicsProfile.Entry entry : entries) {
                if (printed >= TOP_N) {
                    break;
                }

                final UUID subLevelId = UUIDsByRuntimeId.get(entry.id());

                // The sublevel was removed between the tick that produced this sample and now.
                if (subLevelId == null) {
                    continue;
                }

                final SubLevel subLevel = container.getSubLevel(subLevelId);

                if (subLevel == null) {
                    continue;
                }

                processAndSendSubLevelIdComponent(source, subLevel);
                source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "%.3fms %9.3fms %7.3fms %4d %7d",
                        entry.narrowMs(), entry.solverMs(), entry.totalMs(),
                        entry.pairs(), entry.islandMax())), false);
                printed++;
            }

            final int hidden = entries.size() - printed;

            if (hidden > 0) {
                source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "... %d more", hidden)).setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
            }
        }
        return printed;
    }

    private static int single(final CommandSourceStack source, Collection<ServerSubLevel> subLevels) {
        if (!NativePhysicsProfile.getEnabled()) {
            return fail(source, "Profiling is stopped. Run /sablemonitor profile start first");
        }

        if (subLevels.isEmpty()) {
            return fail(source, "No sub-levels found.");
        }

        final NativePhysicsProfile.Snapshot snapshot = snapshot(source);
        if (snapshot == null) {
            return 0;
        }

        // Keyed by the id the native side reports. A selector can resolve to the same sublevel
        // more than once, so the map also de-duplicates the request.
        final Map<Integer, ServerSubLevel> subLevelsByRuntimeId = new LinkedHashMap<>();

        for (final ServerSubLevel subLevel : subLevels) {
            subLevelsByRuntimeId.put(subLevel.getRuntimeId(), subLevel);
        }

        // The snapshot is already ordered "most expensive first"; only keep what was asked for.
        final List<NativePhysicsProfile.Entry> entries = new ArrayList<>();

        for (final NativePhysicsProfile.Entry entry : snapshot.entries()) {
            if (subLevelsByRuntimeId.containsKey(entry.id())) {
                entries.add(entry);
            }
        }

        source.sendSuccess(() -> Component.literal("-".repeat(50)).setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);

        if (entries.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No samples for these sub-levels in this tick.").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        }

        int printed = 0;

        for (final NativePhysicsProfile.Entry entry : entries) {
            if (printed >= TOP_N) {
                break;
            }

            final ServerSubLevel subLevel = subLevelsByRuntimeId.get(entry.id());

            if (subLevel == null) {
                continue;
            }

            processAndSendSubLevelIdComponent(source, subLevel);
            source.sendSuccess(() -> Component.translatable("commands.sablemonitor.sublevels.stats",
                            Component.literal(String.format(Locale.ROOT, "%.2f", entry.narrowMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                            Component.literal(String.format(Locale.ROOT, "%.2f", entry.solverMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                            Component.literal(String.format(Locale.ROOT, "%.2f", entry.totalMs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                            Component.literal(String.format(Locale.ROOT, "%d", entry.pairs())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)),
                            Component.literal(String.format(Locale.ROOT, "%d", entry.islandMax())).setStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)))
                    .setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
            printed++;
        }

        final int hidden = entries.size() - printed;

        if (hidden > 0) {
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "... %d more", hidden)).setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        }

        // Requested sublevels that produced no sample at all (idle, or not stepped this tick).
        // When nothing at all was sampled the message above already says so.
        final int withoutSamples = subLevelsByRuntimeId.size() - entries.size();

        if (!entries.isEmpty() && withoutSamples > 0) {
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%d requested sub-level(s) had no samples in this tick", withoutSamples)).setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)), false);
        }

        return printed;
    }

    private static int teleportTo(final CommandSourceStack source, UUID subLevelUUID) {
        return runWithSubLevel(source, subLevelUUID, subLevel -> {
            Vector3d subLevelPos = subLevel.logicalPose().position();
            if (source.getEntity() != null) {
                source.getEntity().teleportTo(subLevelPos.x, subLevelPos.y, subLevelPos.z);
            }
        }, "Teleported to the sub-level");
    }

    private static int lock(final CommandSourceStack source, UUID subLevelUUID) {
        return runWithSubLevel(source, subLevelUUID, SubLevelLockHandler::toggleLock, "Toggled the lock state");
    }

    private static int resetMomentum(final CommandSourceStack source, UUID subLevelUUID) {
        return runWithSubLevel(source, subLevelUUID, subLevel -> {
            SubLevelPhysicsSystem physicsSystem = SubLevelPhysicsSystem.get(source.getLevel());
            //noinspection UnstableApiUsage
            for (SubLevel connectedSubLevel : SubLevelHelper.getConnectedChain(subLevel)) {
                ServerSubLevel serverSubLevel = (ServerSubLevel) connectedSubLevel;
                RigidBodyHandle physicsHandle = physicsSystem.getPhysicsHandle(serverSubLevel);
                physicsHandle.addLinearAndAngularVelocity(physicsHandle.getLinearVelocity(new Vector3d()).negate(), physicsHandle.getAngularVelocity(new Vector3d()).negate());
            }
        }, "Reset the momentum");
    }

    private static int teleportHere(final CommandSourceStack source, UUID subLevelUUID) {
        return runWithSubLevel(source, subLevelUUID, subLevel -> {
            ServerSubLevel serverSubLevel = (ServerSubLevel) subLevel;
            //noinspection UnstableApiUsage
            Collection<SubLevel> relatedSubLevels = SubLevelHelper.getConnectedChain(serverSubLevel);
            relatedSubLevels.remove(subLevel);
            SubLevelPhysicsSystem physicsSystem = SubLevelPhysicsSystem.get(source.getLevel());
            RigidBodyHandle physicsHandle = physicsSystem.getPhysicsHandle(serverSubLevel);
            Entity entity = source.getEntity();
            if (entity != null) {
                Vector3d subLevelPos = serverSubLevel.logicalPose().position();
                Vector3d entityPos = new Vector3d(entity.getX(), entity.getY(), entity.getZ());
                for (SubLevel relatedSubLevel : relatedSubLevels) {
                    Vector3d relativePos = relatedSubLevel.logicalPose().position().sub(subLevelPos, new Vector3d());
                    physicsSystem.getPhysicsHandle((ServerSubLevel) relatedSubLevel).teleport(entityPos.add(relativePos, new Vector3d()), relatedSubLevel.logicalPose().orientation());
                }
                physicsHandle.teleport(entityPos, serverSubLevel.logicalPose().orientation());
            }
        }, "Teleported the sub-level to you");
    }

    private static int delete(final CommandSourceStack source, UUID subLevelUUID) {
        return runWithSubLevel(source, subLevelUUID, subLevel -> {
            ServerSubLevelContainer subLevelContainer = ServerSubLevelContainer.getContainer(source.getLevel());
            if (subLevelContainer == null) return;
            //noinspection UnstableApiUsage
            for (SubLevel relatedSubLevel : SubLevelHelper.getConnectedChain(subLevel)) {
                subLevelContainer.removeSubLevel(relatedSubLevel, SubLevelRemovalReason.REMOVED);
            }
        }, "Deleted the sub-level");
    }

    private static int runWithSubLevel(final CommandSourceStack source, final UUID subLevelUUID,
                                    final Consumer<SubLevel> action, final String successMessage) {
        final SubLevelLoader loader = SubLevelLoader.getSubLevelLoader(source.getLevel());
        if (loader == null) {
            return 0;
        }

        if (loader.loadAndRun(subLevelUUID, action) == SubLevelLoader.Result.SUCCEED) {
            return ok(source, successMessage);
        }

        return fail(source, "Invalid sub-level");
    }

    private static void processAndSendSubLevelIdComponent(CommandSourceStack source, SubLevel subLevel) {
        MutableComponent subLevelIdComponent = Component.literal(subLevel.getName() == null ? subLevel.getUniqueId().toString() : subLevel.getName());
        Vector3dc subLevelPos = subLevel.logicalPose().position();
        Vector3d subLevelSize = subLevel.boundingBox().size();
        //noinspection UnstableApiUsage
        subLevelIdComponent.setStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(String.format(Locale.ROOT, "Position: %.1f %.1f %.1f\nSize: %.0f x %.0f x %.0f\nVelocity: %.4f m/s\nUUID: %s\n§7Click to copy to clipboard",
                        subLevelPos.x(), subLevelPos.y(), subLevelPos.z(), subLevelSize.x, subLevelSize.y, subLevelSize.z, ((ServerSubLevel) subLevel).latestLinearVelocity.length(), subLevel.getUniqueId()
                ))))
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, subLevel.getUniqueId().toString())));

        MutableComponent teleportTo = Component.literal("[TP]").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Teleport to the sub-level")))
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, String.format("/sablemonitor actions %s teleportTo", subLevel.getUniqueId()))));

        Style teleportHereStyle = Style.EMPTY.withColor(ChatFormatting.GRAY)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(isSimulatedLoaded
                        ? "Teleport the sub-level here, include sublevels that connected to it"
                        : "This action requires Simulated")));
        MutableComponent teleportHere = Component.literal("[TH]").setStyle(isSimulatedLoaded
                ? teleportHereStyle.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, String.format("/sablemonitor actions %s teleportHere", subLevel.getUniqueId())))
                : teleportHereStyle.withStrikethrough(true));

        MutableComponent resetMomentum = Component.literal("[RM]").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Stop the sub-level's movement, include sublevels that connected to it")))
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, String.format("/sablemonitor actions %s resetMomentum", subLevel.getUniqueId()))));

        MutableComponent toggleLock = Component.literal("[TL]").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Toggle the lock state of the sub-level")))
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, String.format("/sablemonitor actions %s toggleLock", subLevel.getUniqueId()))));

        MutableComponent delete = Component.literal("[DEL]").setStyle(Style.EMPTY.withColor(ChatFormatting.RED)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Delete the sub-level, include sublevels that connected to it (will NOT create any backup)")
                        .withStyle(Style.EMPTY.withUnderlined(true))))
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, String.format("/sablemonitor actions %s delete", subLevel.getUniqueId()))));

        MutableComponent actions = Component.translatable("commands.sablemonitor.actions", teleportTo, teleportHere, resetMomentum, toggleLock, delete);

        source.sendSuccess(() -> subLevelIdComponent, false);
        source.sendSuccess(() -> actions, false);
    }

    private static NativePhysicsProfile.Snapshot snapshot(final CommandSourceStack source) {
        final ServerLevel level = source.getLevel();

        final long handle;

        try {
            //noinspection UnstableApiUsage
            handle = Rapier3D.getSceneHandle(level);
        } catch (final RuntimeException e) {
            // Sable throws "ServerLevel does not use the Rapier physics pipeline" (and a missing
            // physics system) as IllegalStateException. Errors are left alone so a real problem
            // is not reported as "wrong dimension".
            fail(source, "This level does not use Sable's Rapier physics pipeline");
            return null;
        }

        if (handle == 0L) {
            fail(source, "Sable's physics scene for this level is not initialised yet");
            return null;
        }

        final NativePhysicsProfile.Snapshot snapshot = NativePhysicsProfile.take(handle);

        if (snapshot == null) {
            fail(source, "Patched rapier natives are not loaded - see the log");
            return null;
        }

        return snapshot;
    }

    private static int ok(final CommandSourceStack source, final String message) {
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int fail(final CommandSourceStack source, final String message) {
        source.sendFailure(Component.literal(message));
        return 0;
    }
}
