package ru.hollowhorizon.hollowengine.bridge.client;

import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import org.jetbrains.annotations.Nullable;

/** Reuse resident meshes and tessellations without touching the camera's render lists or draw batches. */
public interface SodiumTerrain {
    @Nullable Sections hollowengine$sections();

    interface Sections {
        @Nullable RenderSection hollowengine$requestSection(long position);
        @Nullable Commands hollowengine$commands();
    }

    interface Commands {
        void hollowengine$append(MultiDrawBatch batch, long mesh, int mask);
        void hollowengine$submit(CommandList list, RenderRegion.DeviceResources resources, MultiDrawBatch batch);
    }
}
