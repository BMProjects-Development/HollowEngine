package ru.hollowhorizon.hollowengine.bridge.world;

import net.minecraft.server.level.ChunkTrackingView.Positioned;
import net.minecraft.world.level.ChunkPos;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One viewer in one level. Only the server thread owns requests and the published union. */
public final class CameraChunkRequests {
    private final Map<Object, List<Positioned>> requests = new LinkedHashMap<>();
    private List<Positioned> views = List.of();

    public List<Positioned> views() {
        return views;
    }

    public void update(Object owner, List<Positioned> next) {
        if (next.equals(requests.getOrDefault(owner, List.of()))) return;
        if (next.isEmpty()) requests.remove(owner);
        else requests.put(owner, List.copyOf(next));
        var merged = new LinkedHashMap<ChunkPos, Positioned>();
        for (var group : requests.values()) {
            for (var view : group) {
                merged.merge(view.center(), view, (a, b) -> a.viewDistance() >= b.viewDistance() ? a : b);
            }
        }
        views = List.copyOf(merged.values());
    }
}
