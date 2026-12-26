package dev.ryanhcode.sable.physics.impl.rapier;

/** Minimal JNI declarations for running the patched library without Minecraft. */
public final class Rapier3D {
    public static native long initialize(double x, double y, double z, double drag);
    public static native void dispose(long scene);
    public static native void tick(long scene, double dt);
    public static native void step(long scene, double dt);
    public static native void removeSubLevel(long scene, int id);

    private static native void createSubLevel(long scene, int id, double[] pose);
    private static native void setCenterOfMass(long scene, int id, double x, double y, double z);
    private static native void setMassProperties(long scene, int id, double mass, double[] center, double[] inertia);
    private static native void setLocalBounds(long scene, int id, int x, int y, int z, int maxX, int maxY, int maxZ);

    public static void addBody(long scene, int id) {
        createSubLevel(scene, id, new double[]{id * 10, 64, 0, 0, 0, 0, 1});
        setCenterOfMass(scene, id, 0.5, 0.5, 0.5);
        setMassProperties(scene, id, 1, new double[]{0.5, 0.5, 0.5}, new double[]{1, 0, 0, 0, 1, 0, 0, 0, 1});
        setLocalBounds(scene, id, 0, 0, 0, 0, 0, 0);
    }
}
