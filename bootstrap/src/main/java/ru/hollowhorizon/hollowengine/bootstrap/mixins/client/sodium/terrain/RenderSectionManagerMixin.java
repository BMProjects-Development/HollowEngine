package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium.terrain;

import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateTypes;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.UploadResourceBudget;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionInfo;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bridge.client.SodiumTerrain;
import ru.hollowhorizon.hollowengine.bridge.client.TerrainSectionEvents;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public abstract class RenderSectionManagerMixin implements SodiumTerrain.Sections {
    @Shadow @Final private Long2ReferenceMap<RenderSection> sectionByPosition;
    @Shadow @Final private ChunkRenderer chunkRenderer;
    @Shadow protected abstract void submitSectionTask(ChunkJobCollector collector, RenderSection section, int update, UploadResourceBudget budget, boolean immediate);
    @Unique private final ReferenceLinkedOpenHashSet<RenderSection> hollowengine$requests = new ReferenceLinkedOpenHashSet<>();

    @Override
    public RenderSection hollowengine$requestSection(long position) {
        var section = sectionByPosition.get(position);
        if (section == null || section.isDisposed()) return null;
        int update = section.getPendingUpdate();
        if (ChunkUpdateTypes.isInitialBuild(update) || ChunkUpdateTypes.isRebuild(update)) {
            hollowengine$requests.add(section);
        }
        return section.isBuilt() ? section : null;
    }

    @Override
    public SodiumTerrain.Commands hollowengine$commands() {
        return chunkRenderer instanceof SodiumTerrain.Commands commands ? commands : null;
    }

    // Let the camera use its entire budget first. Missing off-screen meshes use the same deferred collector.
    @Inject(method = "submitSectionTasks(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;" +
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;" +
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;" +
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;)V", at = @At("RETURN"))
    private void hollowengine$submitRequests(ChunkJobCollector immediate, ChunkJobCollector next, ChunkJobCollector deferred,
                                              UploadResourceBudget budget, CallbackInfo ci) {
        if (hollowengine$requests.isEmpty()) return;
        var entries = hollowengine$requests.iterator();
        while (entries.hasNext() && deferred.hasBudgetRemaining() && budget.isAvailable()) {
            var section = entries.next();
            if (section.getRunningJob() != null && !section.isDisposed()) continue;
            entries.remove();
            int update = section.getPendingUpdate();
            if (!section.isDisposed() && (ChunkUpdateTypes.isInitialBuild(update) || ChunkUpdateTypes.isRebuild(update))) {
                submitSectionTask(deferred, section, update, budget, false);
            }
        }
    }

    @Inject(method = {"onSectionAdded", "onSectionRemoved"}, at = @At("RETURN"))
    private void hollowengine$notifyPresence(int x, int y, int z, CallbackInfo ci) {
        TerrainSectionEvents.changed(SectionPos.asLong(x, y, z));
    }

    @Inject(method = "scheduleRebuild", at = @At("RETURN"))
    private void hollowengine$notifyRebuild(int x, int y, int z, boolean important, CallbackInfo ci) {
        TerrainSectionEvents.changed(SectionPos.asLong(x, y, z));
    }

    @Inject(method = "updateSectionInfo", at = @At("RETURN"))
    private void hollowengine$notifyUpload(RenderSection section, BuiltSectionInfo info, CallbackInfoReturnable<Boolean> cir) {
        TerrainSectionEvents.changed(SectionPos.asLong(section.getChunkX(), section.getChunkY(), section.getChunkZ()));
    }

}
