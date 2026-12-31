package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium.terrain;

import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gl.tessellation.GlTessellation;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.bridge.client.SodiumTerrain;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class DefaultChunkRendererMixin implements SodiumTerrain.Commands {
    @Shadow @Final private SharedQuadIndexBuffer sharedIndexBuffer;
    @Shadow private static void addSharedIndexedDrawCommands(MultiDrawBatch batch, long mesh, int mask) { throw new AssertionError(); }
    @Shadow private static void executeDrawBatch(CommandList list, GlTessellation tessellation, MultiDrawBatch batch) { throw new AssertionError(); }
    @Shadow protected abstract GlTessellation prepareTessellation(CommandList list, RenderRegion.DeviceResources resources);

    @Override
    public void hollowengine$append(MultiDrawBatch batch, long mesh, int mask) {
        addSharedIndexedDrawCommands(batch, mesh, mask);
    }

    @Override
    public void hollowengine$submit(CommandList list, RenderRegion.DeviceResources resources, MultiDrawBatch batch) {
        sharedIndexBuffer.ensureCapacity(list, batch.getIndexBufferSize());
        executeDrawBatch(list, prepareTessellation(list, resources), batch);
    }
}
