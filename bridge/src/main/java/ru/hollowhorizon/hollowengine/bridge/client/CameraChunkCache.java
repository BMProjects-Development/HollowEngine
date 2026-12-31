package ru.hollowhorizon.hollowengine.bridge.client;

import net.minecraft.world.level.ChunkPos;

import java.util.List;
import java.util.function.BiConsumer;

public interface CameraChunkCache {
    void hollowengine$enableCameraChunks();
    AutoCloseable hollowengine$watchCameraChunks(BiConsumer<ChunkPos, Boolean> listener);
    List<ChunkPos> hollowengine$tiledChunks();
}
