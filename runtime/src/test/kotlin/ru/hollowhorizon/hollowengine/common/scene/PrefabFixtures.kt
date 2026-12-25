package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.common.files.AssetSource
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.files.filterAssets
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal class TestPrefabSource(val namespace: String) : AssetSource {
    override val id: String = "test-prefabs:$namespace"
    val files = linkedMapOf<ResourceLocation, ScenePrefab>()
    private val reads = mutableMapOf<ResourceLocation, Int>()
    private var registration: AutoCloseable? = null

    fun register(): AutoCloseable {
        unregister()
        val handle = EngineAssets.registerSource(this)
        registration = handle
        ScenePrefabs.invalidateAll()
        return AutoCloseable { unregister() }
    }

    fun unregister() {
        registration?.close()
        registration = null
        ScenePrefabs.invalidateAll()
    }

    override fun exists(location: ResourceLocation): Boolean = location in files

    override fun open(location: ResourceLocation): InputStream? {
        val prefab = files[location] ?: return null
        reads[location] = readsOf(location) + 1
        val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
        return ByteArrayInputStream(bytes)
    }

    override fun list(prefix: String, filter: (ResourceLocation) -> Boolean): Set<ResourceLocation> =
        files.keys.filterAssets(prefix, filter = filter)

    fun readsOf(id: ResourceLocation) = reads[id] ?: 0
}

internal fun assetMesh(materialName: String) = Mesh(
    listOf(Primitive(material = PbrMaterial().apply { name = materialName })),
    floatArrayOf(),
)

internal fun buildModel(vararg roots: NodeDefinition) = Model(0, listOf(ModelScene(roots.toList())), emptySet())

internal fun encodeComponent(value: Any, enabled: Boolean = true) =
    checkNotNull(SceneComponentData.encode(value, enabled, syncOnly = false))
