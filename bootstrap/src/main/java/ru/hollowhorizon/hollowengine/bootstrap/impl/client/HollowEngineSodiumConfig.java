package ru.hollowhorizon.hollowengine.bootstrap.impl.client;

import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPointForge;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

@ConfigEntryPointForge("hollowengine")
public final class HollowEngineSodiumConfig implements ConfigEntryPoint {
    @Override
    public void registerConfigLate(ConfigBuilder builder) {
        BootstrapRuntimeManager.bridge().sodiumGraphics().register(builder);
    }
}
