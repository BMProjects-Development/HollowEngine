package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.TerrainSectionEvents;

@Mixin(LayerLightSectionStorage.class)
public abstract class ClientLightStorageMixin {
    @Shadow @Final protected LightChunkGetter chunkSource;
    @Shadow @Final protected LongSet changedSections;

    @Inject(method = "swapSectionMap", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongSet;clear()V", ordinal = 0, remap = false))
    private void hollowengine$publishLight(CallbackInfo ci) {
        if (chunkSource instanceof ClientChunkCache && chunkSource.getLevel() instanceof ClientLevel level) {
            TerrainSectionEvents.lightChanged(level, changedSections);
        }
    }
}
