package ru.hollowhorizon.hollowengine.bootstrap.mixins;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkRequests;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTracker;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTrackingView;

import java.util.*;

@Mixin(ChunkMap.class)
public abstract class CameraChunkMapMixin implements CameraChunkTracker {
    @Unique
    private static final TicketType<UUID> CAMERA_TICKET = TicketType.create("hollowengine_camera_preview", UUID::compareTo);

    @Unique
    private static final int SENDABLE_CHUNK_LEVEL = ChunkLevel.byStatus(FullChunkStatus.BLOCK_TICKING);
    @Unique
    private final Map<ServerPlayer, CameraChunkRequests> hollowengine$cameras = new HashMap<>();
    @Unique
    private final Set<ServerPlayer> hollowengine$changedViewers = new HashSet<>();
    @Shadow
    @Final
    private ServerLevel level;

    @Unique
    private static Set<ChunkPos> hollowengine$chunks(List<ChunkTrackingView.Positioned> views) {
        var chunks = new HashSet<ChunkPos>();
        for (var view : views) view.forEach(chunks::add);
        return chunks;
    }

    @Shadow
    public abstract DistanceManager getDistanceManager();

    @Shadow
    abstract int getPlayerViewDistance(ServerPlayer player);

    @Shadow
    private void applyChunkTrackingView(ServerPlayer player, ChunkTrackingView view) {
    }

    @Shadow
    private void markChunkPendingToSend(ServerPlayer player, ChunkPos pos) {
    }

    @Override
    public void hollowengine$trackCameraChunks(ServerPlayer player, Object owner, List<ChunkTrackingView.Positioned> cameras) {
        if (player.level() != level || player.hasDisconnected()) return;
        var requests = hollowengine$cameras.get(player);
        if (requests == null) {
            if (cameras.isEmpty()) return;
            requests = new CameraChunkRequests();
            hollowengine$cameras.put(player, requests);
        }
        var previous = requests.views();
        requests.update(owner, cameras);
        var next = requests.views();
        if (previous.equals(next)) return;
        if (next.isEmpty()) hollowengine$cameras.remove(player);
        hollowengine$updateTickets(player, previous, next);
        applyChunkTrackingView(player, ChunkTrackingView.of(player.chunkPosition(), getPlayerViewDistance(player)));
        hollowengine$changedViewers.add(player);
    }

    @Override
    public void hollowengine$cameraChunkSent(ServerPlayer player) {
        if (hollowengine$cameras.containsKey(player)) hollowengine$changedViewers.add(player);
    }

    @ModifyExpressionValue(method = "tick()V", at = @At(value = "INVOKE", target = "Lcom/google/common/collect/Lists;newArrayList()Ljava/util/ArrayList;", remap = false))
    private ArrayList<ServerPlayer> hollowengine$refreshViewers(ArrayList<ServerPlayer> moved) {
        if (!hollowengine$changedViewers.isEmpty()) {
            moved.addAll(hollowengine$changedViewers);
            hollowengine$changedViewers.clear();
        }
        return moved;
    }

    @Inject(method = "updatePlayerStatus", at = @At("HEAD"))
    private void hollowengine$releaseCameraTickets(ServerPlayer player, boolean track, CallbackInfo ci) {
        if (track) return;
        hollowengine$changedViewers.remove(player);
        var requests = hollowengine$cameras.remove(player);
        if (requests != null) hollowengine$updateTickets(player, requests.views(), List.of());
    }

    @WrapMethod(method = "applyChunkTrackingView")
    private void hollowengine$mergeTrackingViews(ServerPlayer player, ChunkTrackingView next, Operation<Void> original) {
        var previous = player.getChunkTrackingView();
        var requests = hollowengine$cameras.get(player);
        var cameras = requests == null ? null : requests.views();
        if (cameras == null && !(previous instanceof CameraChunkTrackingView)) {
            original.call(player, next);
            return;
        }
        if (player.level() != level) return;

        if (next instanceof ChunkTrackingView.Positioned playerView) {
            if (previous instanceof CameraChunkTrackingView(ChunkTrackingView.Positioned player1, List<ChunkTrackingView.Positioned> cameras1)) {
                if (player1.equals(playerView) && cameras1.equals(cameras)) return;
            }
            var oldPlayerView = previous instanceof CameraChunkTrackingView combined ? combined.player() : previous;
            if (!(oldPlayerView instanceof ChunkTrackingView.Positioned old) || !old.center().equals(playerView.center())) {
                var center = playerView.center();
                player.connection.send(new ClientboundSetChunkCacheCenterPacket(center.x, center.z));
            }
            if (cameras != null) next = new CameraChunkTrackingView(playerView, cameras);
        }
        CameraChunkTrackingView.difference(previous, next, pos -> markChunkPendingToSend(player, pos), pos -> player.connection.chunkSender.dropChunk(player, pos));
        player.setChunkTrackingView(next);
    }

    @Unique
    private void hollowengine$updateTickets(ServerPlayer player, List<ChunkTrackingView.Positioned> previous,
                                            List<ChunkTrackingView.Positioned> cameras) {
        var before = hollowengine$chunks(previous);
        var after = hollowengine$chunks(cameras);
        var distanceManager = getDistanceManager();
        for (var pos : after) {
            if (!before.contains(pos))
                distanceManager.addTicket(CAMERA_TICKET, pos, SENDABLE_CHUNK_LEVEL, player.getUUID());
        }
        for (var pos : before) {
            if (!after.contains(pos))
                distanceManager.removeTicket(CAMERA_TICKET, pos, SENDABLE_CHUNK_LEVEL, player.getUUID());
        }
    }
}
