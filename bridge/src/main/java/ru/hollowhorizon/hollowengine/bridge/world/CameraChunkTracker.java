package ru.hollowhorizon.hollowengine.bridge.world;

import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

public interface CameraChunkTracker {
    String EDITOR = "hollowengine:editor";

    void hollowengine$trackCameraChunks(ServerPlayer player, Object owner, List<ChunkTrackingView.Positioned> cameras);

    void hollowengine$cameraChunkSent(ServerPlayer player);
}
