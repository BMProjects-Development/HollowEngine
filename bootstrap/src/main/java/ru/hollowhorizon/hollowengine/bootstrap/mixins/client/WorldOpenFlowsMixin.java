package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

import java.nio.file.Path;

@Mixin(WorldOpenFlows.class)
public abstract class WorldOpenFlowsMixin {
    @Shadow
    @Final
    private LevelStorageSource levelSource;

    @Shadow
    public abstract void openWorld(String levelName, Runnable onCancel);

    @Unique
    private boolean hollowengine$bypassRegistryCheck;

    @Inject(method = "openWorld", at = @At("HEAD"), cancellable = true)
    private void hollowengine$checkWorldRegistrySnapshot(String levelName, Runnable onCancel, CallbackInfo ci) {
        if (hollowengine$bypassRegistryCheck) {
            hollowengine$bypassRegistryCheck = false;
            return;
        }
        Path levelRoot = levelSource.getLevelPath(levelName);
        Runnable proceed = () -> {
            hollowengine$bypassRegistryCheck = true;
            try {
                openWorld(levelName, onCancel);
            } finally {
                hollowengine$bypassRegistryCheck = false;
            }
        };
        if (BootstrapRuntimeManager.bridge().onBeforeOpenSingleplayerWorld(levelRoot, proceed, onCancel)) {
            ci.cancel();
        }
    }
}
