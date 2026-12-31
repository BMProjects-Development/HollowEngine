package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium.terrain;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.bridge.client.SodiumTerrain;

@Mixin(value = SodiumWorldRenderer.class, remap = false)
public class SodiumWorldRendererMixin implements SodiumTerrain {
    @Shadow private RenderSectionManager renderSectionManager;

    @Override
    public Sections hollowengine$sections() {
        return (Sections) renderSectionManager;
    }
}
