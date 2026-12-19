package ru.hollowhorizon.hollowengine.bootstrap.mixins;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTracker;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTrackingView;

@Mixin(PlayerChunkSender.class)
public abstract class CameraChunkSenderMixin {
    @Inject(method = "sendChunk", at = @At("TAIL"))
    private static void hollowengine$observeChunk(ServerGamePacketListenerImpl connection, ServerLevel level,
                                                 LevelChunk chunk, CallbackInfo ci) {
        if (connection.player.getChunkTrackingView() instanceof CameraChunkTrackingView) {
            ((CameraChunkTracker) level.getChunkSource().chunkMap).hollowengine$cameraChunkSent(connection.player);
        }
    }
}
