package ru.hollowhorizon.hollowengine.bridge.world;

import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

public record CameraChunkTrackingView(Positioned player, List<Positioned> cameras) implements ChunkTrackingView {
    public CameraChunkTrackingView {
        cameras = List.copyOf(cameras);
    }

    /** Entity tracking uses horizontal distance. A camera subscribes to the whole center chunk. */
    public Vec3 nearestOffset(Vec3 playerOffset, Vec3 entity) {
        var best = playerOffset;
        double distance = best.horizontalDistanceSqr();
        for (var camera : cameras) {
            var center = camera.center();
            double x = Math.clamp(entity.x, center.getMinBlockX(), center.getMinBlockX() + 16) - entity.x;
            double z = Math.clamp(entity.z, center.getMinBlockZ(), center.getMinBlockZ() + 16) - entity.z;
            double candidate = x * x + z * z;
            if (candidate < distance) {
                best = new Vec3(x, playerOffset.y, z);
                distance = candidate;
            }
        }
        return best;
    }

    public static void difference(ChunkTrackingView previous, ChunkTrackingView next, Consumer<ChunkPos> add, Consumer<ChunkPos> drop) {
        if (previous.equals(next)) return;
        previous.forEach(pos -> {
            if (!next.contains(pos)) drop.accept(pos);
        });
        next.forEach(pos -> {
            if (!previous.contains(pos)) add.accept(pos);
        });
    }

    @Override
    public boolean contains(int x, int z, boolean includeOuterChunks) {
        if (player.contains(x, z, includeOuterChunks)) return true;
        for (var camera : cameras) {
            if (camera.contains(x, z, includeOuterChunks)) return true;
        }
        return false;
    }

    @Override
    public void forEach(Consumer<ChunkPos> action) {
        player.forEach(action);
        var seen = new HashSet<ChunkPos>();
        for (var camera : cameras) {
            camera.forEach(pos -> {
                if (!player.contains(pos) && seen.add(pos)) action.accept(pos);
            });
        }
    }
}
