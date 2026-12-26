package ru.hollowhorizon.hollowengine.bridge.client;

import org.jetbrains.annotations.Nullable;

/** The handle and uniform updates are published together before the host looks up any locations. */
public record LinkedShaderProgram(int id, @Nullable Runnable bindings) {}
