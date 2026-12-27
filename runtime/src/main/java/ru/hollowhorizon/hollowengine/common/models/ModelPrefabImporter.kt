package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelMaterialSlots
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.scene.*
import java.nio.charset.StandardCharsets
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Supplies binary [Model] assets to [ModelPrefabImporter] for a [LogicalSide]. */
fun interface ModelAssetProvider {
    fun resolve(location: ResourceLocation): Model?
    fun metadata(location: ResourceLocation, side: LogicalSide): ModelMetadata = ModelMetadata.read(location, side)
    fun isPending(location: ResourceLocation): Boolean = false
    fun isAsyncAvailable(location: ResourceLocation): Boolean = false
    fun lastModifiedMillis(location: ResourceLocation): Long = EngineAssets.lastModifiedMillis(location)
}

/**
 * Imports 3D model files (`.gltf`, `.glb`, `.bbmodel`, `.geo.json`, `.fbx`, `.obj`) into cached [ScenePrefab] trees
 * whose [Mesh] components reference the shared binary asset without duplicating vertex buffers.
 */
object ModelPrefabImporter {
    internal val MODEL_EXTENSIONS = listOf(".gltf", ".glb", ".bbmodel", ".geo.json", ".fbx", ".obj")
    private val ITEM_SLOT_COMPONENT_ID = UUID.nameUUIDFromBytes("item".toByteArray(StandardCharsets.UTF_8))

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

    private object ServerModelAssetProvider : ModelAssetProvider {
        override fun resolve(location: ResourceLocation): Model? = ServerModelAnimationMetadata.model(location.toString())
    }

    private val caches = LogicalSide.entries.associateWith { SideCache() }
    private val customProviders = EnumMap<LogicalSide, ModelAssetProvider>(LogicalSide::class.java)

    @Volatile
    private var defaultClientProvider: ModelAssetProvider? = null

    fun setProvider(side: LogicalSide, provider: ModelAssetProvider): AutoCloseable {
        val previous = synchronized(customProviders) { customProviders.put(side, provider) }
        invalidate(side)
        return AutoCloseable {
            synchronized(customProviders) {
                if (previous != null) customProviders[side] = previous else customProviders.remove(side)
            }
            invalidate(side)
        }
    }

    fun setProvider(provider: ModelAssetProvider): AutoCloseable {
        val server = setProvider(LogicalSide.SERVER, provider)
        val client = setProvider(LogicalSide.CLIENT, provider)
        return AutoCloseable {
            client.close()
            server.close()
        }
    }

    internal fun installDefaultClientProvider(provider: ModelAssetProvider) {
        defaultClientProvider = provider
    }

    private fun providerFor(side: LogicalSide): ModelAssetProvider {
        synchronized(customProviders) { customProviders[side] }?.let { return it }
        return if (side == LogicalSide.CLIENT) defaultClientProvider ?: ServerModelAssetProvider
        else ServerModelAssetProvider
    }

    internal fun customModelOrNull(location: ResourceLocation, side: LogicalSide): Model? =
        synchronized(customProviders) { customProviders[side] }?.resolve(location)

    internal fun resolveModel(location: ResourceLocation, side: LogicalSide): Model? =
        providerFor(side).resolve(location)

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

    fun getOrImport(location: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? {
        if (!isModelAsset(location)) return null

        val sideCache = caches.getValue(side)
        val cache = sideCache.entries
        val key = location.toString()
        val provider = providerFor(side)
        if (side == LogicalSide.CLIENT && provider.isPending(location)) {
            cache.remove(location)
            return pendingPlaceholder(key)
        }

        val currentGen = sideCache.generation.get()
        val mtime = provider.lastModifiedMillis(location)
        val cached = cache[location]
        if (cached != null &&
            cached.generation == currentGen &&
            (mtime < 0L || cached.lastModifiedMillis == mtime)
        ) {
            val providerModel = if (side == LogicalSide.CLIENT) provider.resolve(location) else null
            if (providerModel == null || providerModel === cached.modelIdentity) return cached.prefab
        }

        val loaded = provider.resolve(location)
        if (loaded == null) {
            if (side == LogicalSide.CLIENT && provider.isAsyncAvailable(location)) {
                return pendingPlaceholder(key)
            }
            return null
        }

        val imported = fromModel(location, loaded, provider.metadata(location, side))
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

    fun fromModel(location: ResourceLocation, model: Model, metadata: ModelMetadata = ModelMetadata.EMPTY): ScenePrefab {
        val assetId = location.toString()
        val paths = model.nodePaths
        val ops = ArrayList<PrefabOp>()

        encodeComponent(ModelArmature(assetId), enabled = true)?.let { tag ->
            ops += PrefabOp.SetComponent(emptyList(), ModelArmature.COMPONENT_ID, tag)
        }

        val materials = model.materialSlots
        for (slot in materials.slots) {
            encodeComponent(slot.create(metadata), enabled = true)?.let { tag ->
                ops += PrefabOp.SetComponent(emptyList(), slot.id, tag)
            }
        }

        fun visit(definition: NodeDefinition, parentPath: List<String>) {
            if (definition.isSynthetic) {
                for (child in definition.children) visit(child, parentPath)
                return
            }
            val segment = paths.segment(definition) ?: return
            val nodePath = parentPath + segment
            ops += PrefabOp.AddNode(
                parent = parentPath,
                name = segment,
                pose = SceneTransformSerializer.writePose(definition.baseTransform),
                enabled = definition.visible,
            )
            for ((componentId, factory) in defaultComponentsFor(assetId, definition, materials)) {
                encodeComponent(factory(), enabled = true)?.let { tag ->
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
        val materials = model.materialSlots
        val side = root.scene.context.side
        val metadata = location?.let { providerFor(side).metadata(it, side) } ?: ModelMetadata.EMPTY
        val rootIds = linkedSetOf<UUID>()
        for (slot in materials.slots) {
            val source = ComponentDefinition { SceneComponentData.Value(slot.create(metadata), true) }
            if (root.setDefaultComponent(slot.id, source)) rootIds += slot.id
        }
        if (rootIds.isNotEmpty()) retained[root] = rootIds

        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            val definition = node.modelSource as? NodeDefinition
            if (definition != null && !definition.isSynthetic) {
                val ids = bindNodeComponents(node, assetId, definition, materials)
                if (ids.isNotEmpty()) retained[node] = ids
            }
            for (child in node.physicalChildren) {
                if (child.isImported) visit(child)
            }
        }
        for (child in root.physicalChildren) {
            if (child.isImported) visit(child)
        }
        cleanStaleDirectComponents(previous, retained)
        return retained
    }

    /** Synthetic transform nodes have no authored path. Their mesh bindings live only as long as the node. */
    internal fun bindNodeComponents(
        node: SceneObject, assetId: String, definition: NodeDefinition, materials: ModelMaterialSlots,
    ): Set<UUID> = buildSet {
        for ((id, factory) in defaultComponentsFor(assetId, definition, materials)) {
            val source = ComponentDefinition { SceneComponentData.Value(factory(), true) }
            if (node.setDefaultComponent(id, source)) add(id)
        }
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

    private fun defaultComponentsFor(
        assetId: String, definition: NodeDefinition, materials: ModelMaterialSlots,
    ): List<Pair<UUID, () -> Component>> = buildList {
        val poseName = definition.name ?: "Node_${definition.index}"
        definition.mesh?.primitives?.forEachIndexed { index, primitive ->
            val target = ComponentAddress(SceneAddress.self(), materials[primitive.material].id)
            add(assetMeshComponentId(index) to {
                Mesh(source = MeshSource.Asset(assetId, poseName, index), material = MaterialRef.Instance(target))
            })
        }
        if (definition.isSynthetic) return@buildList
        val slot = when (poseName) {
            "RightHandItem" -> RigItemSlot.MAINHAND
            "LeftHandItem" -> RigItemSlot.OFFHAND
            else -> null
        }
        if (slot != null) add(ITEM_SLOT_COMPONENT_ID to { ItemSlot(slot = slot) })
    }

    private fun encodeComponent(value: Any, enabled: Boolean) =
        SceneComponentData.encode(value, enabled, syncOnly = false)
}
