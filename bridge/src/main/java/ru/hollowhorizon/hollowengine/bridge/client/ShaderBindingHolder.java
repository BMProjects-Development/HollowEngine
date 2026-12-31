package ru.hollowhorizon.hollowengine.bridge.client;

import org.jetbrains.annotations.Nullable;

/** Binding callbacks belong to one linked GL program and expire with it. */
public interface ShaderBindingHolder {
    void hollowengine$setBindings(@Nullable Runnable bindings);

    /** A binding which owns draw state until the host clears the program. */
    interface Scoped extends Runnable {
        void release();
    }
}
