package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID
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

    private class SideCache {
        val entries = ConcurrentHashMap<ResourceLocation, CachedPrefab>()
        val generation = AtomicInteger()
    }

    private val caches = LogicalSide.entries.associateWith { SideCache() }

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
        LogicalSide.entries.forEach(::invalidate)
    }

    fun invalidate(side: LogicalSide) {
        val cache = caches.getValue(side)
        cache.generation.incrementAndGet()
        cache.entries.clear()
    }

    fun invalidate(location: ResourceLocation) {
        LogicalSide.entries.forEach { invalidate(location, it) }
    }

    fun invalidate(location: ResourceLocation, side: LogicalSide) {
        caches.getValue(side).entries.remove(location)
    }

    internal fun isCachedModelStale(location: ResourceLocation, current: Model?): Boolean {
        val cached = caches.getValue(LogicalSide.CLIENT).entries[location] ?: return false
        return cached.modelIdentity !== current
    }

    fun getOrImport(location: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? {
        if (!isModelAsset(location)) return null
        ensureArmatureDescriptor()

        val sideCache = caches.getValue(side)
        val cache = sideCache.entries
        val key = location.toString()
        if (side == LogicalSide.CLIENT && clientPendingCheck?.invoke(location) == true) {
            cache.remove(location)
            return pendingPlaceholder(key)
        }

        val currentGen = sideCache.generation.get()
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
            ops += PrefabOp.AddNode(
                parent = parentPath,
                name = segment.name,
                pose = SceneTreeData.writePose(definition.baseTransform),
                enabled = definition.visible,
            )
            for ((componentId, component) in defaultComponentsFor(assetId, definition)) {
                encodeComponent(component, enabled = true)?.let { tag ->
                    ops += PrefabOp.SetComponent(nodePath, componentId, tag)
                }
            }
            for (child in definition.children) visit(child, nodePath)
        }

        val rootNodes = model.scenes.getOrNull(model.scene)?.nodes.orEmpty()
        for (node in rootNodes) visit(node, emptyList())
        return ScenePrefab.of(base = null, ops = ops)
    }

    /**
     * Binds default `Mesh` and `ItemSlot` components onto direct/in-memory mounted pose nodes (used by raw `mountModelFlow`).
     */
    internal fun bindDirectModelComponents(
        root: SceneObject,
        location: ResourceLocation?,
        model: Model,
        previous: Map<SceneObject, Set<UUID>>,
    ): Map<SceneObject, Set<UUID>> {
        if (model === Model.EMPTY) {
            cleanStaleDirectComponents(previous, emptyMap())
            return emptyMap()
        }
        val assetId = location?.toString().orEmpty()
        val retained = LinkedHashMap<SceneObject, Set<UUID>>()
        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            val definition = node.modelSource as? NodeDefinition
            if (definition != null && !definition.isAddedBone) {
                val ids = LinkedHashSet<UUID>()
                for ((id, component) in defaultComponentsFor(assetId, definition)) {
                    if (!node.accepts(component)) continue
                    node.setDefaultComponent(id, component)
                    ids += id
                }
                if (ids.isNotEmpty()) retained[node] = ids
            }
            for (child in node.physicalChildren) {
                if (child.createdId == null) visit(child)
            }
        }
        for (child in root.physicalChildren) {
            if (child.createdId == null) visit(child)
        }
        cleanStaleDirectComponents(previous, retained)
        return retained
    }

    private fun cleanStaleDirectComponents(
        previous: Map<SceneObject, Set<UUID>>,
        retained: Map<SceneObject, Set<UUID>>,
    ) {
        for ((node, oldIds) in previous) {
            if (node.isRemoved) continue
            val keep = retained[node].orEmpty()
            for (id in oldIds) {
                if (id !in keep) node.removeDefaultComponent(id)
            }
        }
    }

    private fun defaultComponentsFor(assetId: String, definition: NodeDefinition): List<Pair<UUID, Any>> = buildList {
        val poseName = definition.name ?: "Node_${definition.index}"
        definition.mesh?.primitives?.forEachIndexed { index, primitive ->
            val materialName = primitive.material.name
            val material = if (materialName.isNotEmpty()) MaterialRef.Model(materialName) else MaterialRef.Default
            add(
                assetMeshComponentId(index) to Mesh(
                    source = MeshSource.Asset(assetId, poseName, index),
                    material = material,
                ),
            )
        }
        for (slot in defaultItemSlotsFor(poseName)) {
            val itemSlot = slot as? ItemSlot ?: continue
            add(rigComponentId(itemSlot.rigId) to itemSlot)
        }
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
