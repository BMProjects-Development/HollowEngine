package ru.hollowhorizon.hollowengine.bridge.client;

import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;

/** Keep optional Sodium types out of the shared runtime entry point. */
public interface SodiumGraphicsBridge {
    void register(ConfigBuilder builder);
}
