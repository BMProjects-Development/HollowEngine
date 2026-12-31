package ru.hollowhorizon.hollowengine.bridge.client;

import org.joml.Matrix4f;
import org.joml.Vector3d;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Exchange only suppliers actually evaluated by a pass. The second exchange restores the player's state. */
public final class IrisViewUniforms {
    public interface Slot {
        void hollowengine$exchange(IrisViewUniforms view);
    }

    private final Set<Slot> active = Collections.newSetFromMap(new IdentityHashMap<>());
    private final IdentityHashMap<Slot, Position> positions = new IdentityHashMap<>();
    private final IdentityHashMap<Slot, Matrix4f> matrices = new IdentityHashMap<>();
    private final IdentityHashMap<Slot, Smoothing> smoothing = new IdentityHashMap<>();

    public void activate(Slot slot) {
        if (active.add(slot)) slot.hollowengine$exchange(this);
    }

    public void restore() {
        for (Slot slot : active) slot.hollowengine$exchange(this);
        active.clear();
    }

    public Position position(Slot tracker) {
        return positions.computeIfAbsent(tracker, key -> new Position());
    }

    public Matrix4f exchangeMatrix(Slot tracker, Matrix4f matrix) {
        Matrix4f stored = matrices.put(tracker, matrix);
        return stored == null ? new Matrix4f() : stored;
    }

    public Smoothing smoothing(Slot tracker) {
        return smoothing.computeIfAbsent(tracker, key -> new Smoothing());
    }

    public static final class Position {
        public Vector3d current = new Vector3d();
        public Vector3d previous = new Vector3d();
        public Vector3d unshifted = new Vector3d();
        public Vector3d previousUnshifted = new Vector3d();
        public final Vector3d shift = new Vector3d();
    }

    public static final class Smoothing {
        public float value;
        public boolean initialized;
    }
}
