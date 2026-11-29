package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import java.nio.charset.StandardCharsets
import java.util.IdentityHashMap
import java.util.UUID
import java.util.WeakHashMap

internal fun assetMeshComponentId(primitiveIndex: Int): UUID =
    UUID.nameUUIDFromBytes("hollowengine:asset_mesh:$primitiveIndex".toByteArray(StandardCharsets.UTF_8))

internal fun defaultItemSlotsFor(boneName: String): List<ItemSlot> = when (boneName) {
    "RightHandItem" -> listOf(ItemSlot(slot = RigItemSlot.MAINHAND))
    "LeftHandItem" -> listOf(ItemSlot(slot = RigItemSlot.OFFHAND))
    else -> emptyList()
}

/**
 * Server-side lifecycle for [ModelArmature]: binds prefab-imported bone nodes to the shared binary [Model] asset.
 */
internal class ServerModelArmature(
    private val owner: SceneObject,
    private var spec: ModelArmature,
) : ComponentLifecycle {
    private var active = false
    private var removed = false
    private var instance: ModelSceneInstance? = null

    internal val sceneInstance: ModelSceneInstance?
        get() = instance?.takeUnless { it.root.isRemoved }

    override fun activate() {
        active = true
        track(this)
        if (!removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mount)
        }
    }

    override fun change(value: Any) {
        val next = value as? ModelArmature ?: return
        if (next.model == spec.model) return
        spec = next
        if (active && !removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mount)
        }
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        untrack(this)
        instance = null
        owner.hasMountedModel = false
    }

    internal fun ensureMounted(): ModelSceneInstance? {
        sceneInstance?.let { return it }
        mount()
        return sceneInstance
    }

    private fun mount() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        if (spec.model.isNotBlank() && owner.physicalParent?.hasSourceCycle(SceneSource(spec.model)) == true) {
            HollowEngine.LOGGER.warn("Skipping recursive model armature '{}' under '{}'", spec.model, owner.name)
            return
        }
        val asset = ServerSceneModels.resolveModel(spec.model)
        if (asset == null) {
            HollowEngine.LOGGER.warn("Could not load model '{}' for server scene node '{}'", spec.model, owner.name)
            return
        }
        val existing = instance?.takeUnless { it.root.isRemoved }
        if (existing != null) {
            existing.reload(asset)
        } else {
            instance = ModelSceneInstance.mount(owner, asset)
        }
        owner.hasMountedModel = true
    }

    companion object {
        private val live = WeakHashMap<ServerModelArmature, Boolean>()
        private val byRoot = IdentityHashMap<SceneObject, ServerModelArmature>()

        private fun track(armature: ServerModelArmature) {
            synchronized(live) {
                live[armature] = true
                byRoot[armature.owner] = armature
            }
        }

        private fun untrack(armature: ServerModelArmature) {
            synchronized(live) {
                live.remove(armature)
                if (byRoot[armature.owner] === armature) byRoot.remove(armature.owner)
            }
        }

        internal fun ofRoot(root: SceneObject): ServerModelArmature? = synchronized(live) { byRoot[root] }

        internal fun syncAll() {
            val entries = synchronized(live) { live.keys.toList() }
            for (armature in entries) {
                if (armature.active && !armature.removed) armature.mount()
            }
        }
    }
}

/** Resolves server-side binary model metadata without client render allocations. */
internal object ServerSceneModels {
    internal fun resolveModel(location: String): Model? {
        if (location.isBlank()) return Model.EMPTY
        val parsed = ResourceLocation.tryParse(location) ?: return ServerModelAnimationMetadata.model(location)
        return ModelPrefabImporter.resolveModel(parsed, LogicalSide.SERVER)
    }
}
