package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs

/** Resolve source links before applying overrides or binding animation tracks to imported bones. */
internal fun ScenePrefab.cutsceneModels(resolve: (ResourceLocation) -> ScenePrefab?): Set<ResourceLocation> {
    val models = linkedSetOf<ResourceLocation>()
    val visited = hashSetOf<ResourceLocation>()
    val queue = ArrayDeque<ScenePrefab>()
    queue.add(this)
    fun visit(source: String?) {
        val id = source?.let(ScenePrefabs::parse) ?: return
        if (!visited.add(id)) return
        if (ModelPrefabImporter.isModelAsset(id)) models.add(id)
        else resolve(id)?.let(queue::addLast)
    }
    while (queue.isNotEmpty()) {
        val next = queue.removeFirst()
        visit(next.base)
        for (op in next.ops) when (op) {
            is PrefabOp.AddNode -> visit(op.source)
            is PrefabOp.SetSource -> visit(op.source)
            else -> Unit
        }
    }
    return models
}

internal suspend fun ScenePrefab.awaitCutsceneModels() {
    val models = cutsceneModels { ScenePrefabs.get(it, LogicalSide.CLIENT) }
    val requests = models.associateWith(HollowModelManager::getOrCreate)
    // All loads run concurrently. Fail before the server's 15-second viewer timeout.
    val ready = withTimeoutOrNull(12_000) {
        for (flow in requests.values) flow.first { it !== Model.EMPTY }
        true
    }
    check(ready == true) { "Models unavailable: ${requests.filterValues { it.value === Model.EMPTY }.keys}" }
}
