package ru.hollowhorizon.hollowengine.client.models.internal.manager

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.models.SharedAssets
import ru.hollowhorizon.hollowengine.common.models.StandardPlayerAnimatorPreset
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.concurrent.ConcurrentHashMap

/**
 * The animators models and prefabs can wear, by id, shared across client and server.
 */
object AnimatorAssets {
    const val SUFFIX = ".animator"
    val ROOTS = listOf("models", "animations", "vfx", "prefabs", "ui", "cutscenes")

    private val registered = ConcurrentHashMap<ResourceLocation, Animator>().apply {
        put(StandardPlayerAnimatorPreset.ID.rl, StandardPlayerAnimatorPreset.create())
    }
    private val loaded = SharedAssets<Animator>("animator") { AnimatorNbt.read(it.readBytes()) }

    fun register(id: ResourceLocation, animator: Animator) {
        registered[id] = animator
        loaded.put(id, animator)
    }

    fun put(id: ResourceLocation, animator: Animator) {
        loaded.put(id, animator)
    }

    fun unregister(id: ResourceLocation) {
        registered.remove(id)
        loaded.invalidate(id)
    }

    fun get(id: ResourceLocation?, side: LogicalSide = LogicalSide.CLIENT): Animator? {
        if (id == null) return null
        registered[id]?.let { return it }
        return loaded.of(id, client = side == LogicalSide.CLIENT)
    }

    fun ids(): List<String> = buildSet {
        addAll(registered.keys)
        addAll(EngineAssets.list(LogicalSide.CLIENT) { it.path.endsWith(SUFFIX, ignoreCase = true) })
    }.map(ResourceLocation::toString).sorted()

    fun reload(manager: ResourceManager) {
        EngineAssets.onClientReload(manager)
        loaded.clear(client = true)
    }
}
