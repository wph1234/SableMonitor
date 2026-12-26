package dev.wphuujmhu.sablemonitor.natives;

import java.nio.file.Path;
import java.util.Arrays;

import static dev.ryanhcode.sable.physics.impl.rapier.Rapier3D.*;

/** Standalone JNI regression tests. These classes are never included in the mod jar. */
public final class NativePhysicsProfile {
    private static native void setEnabled0(boolean enabled);
    private static native double[] takeProfile0(long scene);

    public static void main(String[] args) {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        setEnabled0(true);
        try {
            publishedSnapshotKeepsItsOwner();
            pendingSamplesDoNotFollowReusedSlots();
            largeIslandCreditsAllBodies();
            drainsAfterStopBeforeFirstTick();
        } finally {
            setEnabled0(false);
        }
        System.out.println("Profiling JNI tests passed");
    }

    private static void publishedSnapshotKeepsItsOwner() {
        long scene = initialize(0, -9.81, 0, 0);
        try {
            addBody(scene, 101);
            tick(scene, 0.05);
            step(scene, 0.05);
            tick(scene, 0.05);
            double[] before = takeProfile0(scene);
            check(before[8] == 1 && before[9] == 101 && before[12] > 0, "Missing original sample");
            removeSubLevel(scene, 101);
            addBody(scene, 202);
            check(Arrays.equals(before, takeProfile0(scene)), "Slot reuse changed a published tick");
        } finally {
            dispose(scene);
        }
    }

    private static void pendingSamplesDoNotFollowReusedSlots() {
        long a = initialize(0, -9.81, 0, 0);
        long b = initialize(0, -9.81, 0, 0);
        try {
            addBody(a, 101);
            tick(a, 0.05);
            step(a, 0.05);
            step(b, 0.05); // No bodies in B during its only step.
            removeSubLevel(a, 101);
            addBody(b, 202);
            tick(b, 0.05);
            double[] empty = takeProfile0(b);
            check(empty[7] == 1 && empty[8] == 0, "B inherited A's pending counters");

            step(b, 0.05);
            setEnabled0(false);
            removeSubLevel(b, 202);
            addBody(b, 303);
            setEnabled0(true);
            tick(b, 0.05);
            check(takeProfile0(b)[8] == 0, "Counters survived removal with profiling disabled");
            step(b, 0.05);
            tick(b, 0.05);
            double[] fresh = takeProfile0(b);
            check(fresh[8] == 1 && fresh[9] == 303 && fresh[12] > 0, "New owner was never sampled");
        } finally {
            dispose(a);
            dispose(b);
        }
    }

    private static void largeIslandCreditsAllBodies() {
        long scene = initialize(0, -9.81, 0, 0);
        try {
            // The pinned Rapier optimizer groups these 32 active bodies in one island.
            for (int id = 0; id < 32; id++) addBody(scene, id);
            tick(scene, 0.05);
            step(scene, 0.025);
            step(scene, 0.025);
            tick(scene, 0.05);
            double[] raw = takeProfile0(scene);
            check(raw[7] == 2 && raw[8] == 32 && raw.length == 9 + 32 * 5, "Unexpected tick layout");
            boolean[] seen = new boolean[32];
            for (int i = 9; i < raw.length; i += 5) {
                int id = (int) raw[i];
                check(!seen[id], "Duplicate body " + id);
                seen[id] = true;
                check(raw[i + 2] > 0 && raw[i + 4] == 32, "Missing solver credit for body " + id);
            }
        } finally {
            dispose(scene);
        }
    }
    private static void drainsAfterStopBeforeFirstTick() {
        long scene = initialize(0, -9.81, 0, 0);
        try {
            addBody(scene, 404);
            step(scene, 0.05);
            setEnabled0(false);
            tick(scene, 0.05);
            tick(scene, 0.05);
            setEnabled0(true);
            tick(scene, 0.05);
            double[] stopped = takeProfile0(scene);
            check(stopped[0] > 0 && stopped[9] == 404 && stopped[12] > 0, "Stopped snapshot lost");
            step(scene, 0.05);
            tick(scene, 0.05);
            double[] fresh = takeProfile0(scene);
            check(fresh[0] > 0 && fresh[9] == 404 && fresh[12] > 0, "Restart did not sample");

        } finally {
            dispose(scene);

        }
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
