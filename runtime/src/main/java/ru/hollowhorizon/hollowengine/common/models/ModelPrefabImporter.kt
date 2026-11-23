package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Imports 3D model files (`.gltf`, `.glb`, `.bbmodel`, `.geo.json`, `.fbx`, `.obj`) into cached [ScenePrefab] trees
 * whose [Mesh] components reference the shared binary asset without duplicating vertex buffers.
 */
object ModelPrefabImporter {
    private val MODEL_EXTENSIONS = listOf(".gltf", ".glb", ".bbmodel", ".geo.json", ".fbx", ".obj")

    private class CachedPrefab(
        val generation: Int,
        val lastModifiedMillis: Long,
        val modelIdentity: Model,
        val prefab: ScenePrefab,
    )

    private val cache = ConcurrentHashMap<ResourceLocation, CachedPrefab>()
    private val generation = AtomicInteger(0)

    internal var testModelResolver: ((String) -> Model?)? = null
    internal var clientModelProvider: ((ResourceLocation) -> Model?)? = null
    internal var clientAsyncModelAvailable: ((ResourceLocation) -> Boolean)? = null
    internal var clientPendingCheck: ((ResourceLocation) -> Boolean)? = null

    fun isModelAsset(location: ResourceLocation): Boolean = isModelPath(location.path)

    fun isModelPath(raw: String): Boolean {
        val clean = raw.trim().lowercase()
        return MODEL_EXTENSIONS.any { clean.endsWith(it) }
    }

    fun invalidate() {
        generation.incrementAndGet()
        cache.clear()
    }

    fun invalidate(location: ResourceLocation) {
        cache.remove(location)
    }

    internal fun isCachedModelStale(location: ResourceLocation, current: Model?): Boolean {
        val cached = cache[location] ?: return false
        return cached.modelIdentity !== current
    }

    fun getOrImport(location: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? {
        if (!isModelAsset(location)) return null
        ensureArmatureDescriptor()

        val key = location.toString()
        if (side == LogicalSide.CLIENT && clientPendingCheck?.invoke(location) == true) {
            cache.remove(location)
            return pendingPlaceholder(key)
        }

        val currentGen = generation.get()
        val mtime = ModelResourceIO.lastModifiedMillis(location)
        val cached = cache[location]
        if (cached != null && cached.generation == currentGen && (mtime < 0L || cached.lastModifiedMillis == mtime)) {
            val providerModel = if (side == LogicalSide.CLIENT) clientModelProvider?.invoke(location) else null
            if (providerModel == null || providerModel === cached.modelIdentity) {
                return cached.prefab
            }
        }

        val loaded = if (side == LogicalSide.CLIENT) {
            clientModelProvider?.invoke(location) ?: testModelResolver?.invoke(key)
            ?: ServerModelAnimationMetadata.model(key)
        } else {
            testModelResolver?.invoke(key) ?: ServerModelAnimationMetadata.model(key)
        }

        if (loaded == null) {
            if (side == LogicalSide.CLIENT && clientAsyncModelAvailable?.invoke(location) == true) {
                return pendingPlaceholder(key)
            }
            return null
        }

        val imported = fromModel(location, loaded)
        cache[location] = CachedPrefab(currentGen, mtime, loaded, imported)
        return imported
    }

    private fun pendingPlaceholder(modelLocation: String): ScenePrefab {
        val ops = buildList {
            encodeComponent(ModelArmature(modelLocation), enabled = true)?.let { tag ->
                add(PrefabOp.SetComponent(emptyList(), ModelArmature.COMPONENT_ID, tag))
            }
        }
        return ScenePrefab.pendingModel(ops)
    }

    fun fromModel(location: ResourceLocation, model: Model): ScenePrefab {
        ensureArmatureDescriptor()
        val assetId = location.toString()
        val paths = model.nodePaths
        val ops = ArrayList<PrefabOp>()

        encodeComponent(ModelArmature(assetId), enabled = true)?.let { tag ->
            ops += PrefabOp.SetComponent(emptyList(), ModelArmature.COMPONENT_ID, tag)
        }

        fun visit(definition: NodeDefinition, parentPath: List<ScenePathSegment>) {
            if (definition.isSynthetic) {
                for (child in definition.children) visit(child, parentPath)
                return
            }
            val segment = paths.segment(definition) ?: return
            val nodePath = parentPath + segment
            val poseName = definition.name ?: "Node_${definition.index}"
            ops += PrefabOp.AddNode(
                parent = parentPath,
                name = segment.name,
                pose = SceneTreeData.writePose(definition.baseTransform),
                enabled = definition.visible,
            )
            definition.mesh?.primitives?.forEachIndexed { index, primitive ->
                val materialName = primitive.material.name
                val material = if (materialName.isNotEmpty()) MaterialRef.Model(materialName) else MaterialRef.Default
                encodeComponent(
                    Mesh(source = MeshSource.Asset(assetId, poseName, index), material = material),
                    enabled = true,
                )?.let { tag ->
                    ops += PrefabOp.SetComponent(nodePath, assetMeshComponentId(index), tag)
                }
            }
            for (slot in defaultItemSlotsFor(poseName)) {
                val itemSlot = slot as? ItemSlot ?: continue
                encodeComponent(itemSlot, enabled = true)?.let { tag ->
                    ops += PrefabOp.SetComponent(nodePath, rigComponentId(itemSlot.rigId), tag)
                }
            }
            for (child in definition.children) visit(child, nodePath)
        }

        val rootNodes = model.scenes.getOrNull(model.scene)?.nodes.orEmpty()
        for (node in rootNodes) visit(node, emptyList())
        return ScenePrefab.of(base = null, ops = ops)
    }

    private fun encodeComponent(value: Any, enabled: Boolean) =
        SceneComponentData.encode(value, enabled, syncOnly = false)

    internal fun ensureArmatureDescriptor() {
        if (ComponentDescriptorRegistry.descriptorOrNull(ModelArmature::class) == null && ComponentDescriptorRegistry.descriptorOrNull(
                ModelArmature.TYPE_ID
            ) == null
        ) {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(
                    ModelArmature.TYPE_ID,
                    ModelArmature::class,
                    ModelArmature.serializer(),
                    syncPolicy = ComponentSyncPolicy.SYNC,
                ),
            )
        }
    }
}
