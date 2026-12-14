package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

internal class TestPrefabSource(override val namespace: String) : PrefabSource {
    val files = linkedMapOf<ResourceLocation, ScenePrefab>()
    private val reads = mutableMapOf<ResourceLocation, Int>()

    override fun list() = files.keys.toList()

    override fun read(id: ResourceLocation): ScenePrefab? {
        reads[id] = readsOf(id) + 1
        return files[id]
    }

    fun readsOf(id: ResourceLocation) = reads[id] ?: 0
}

internal fun assetMesh(materialName: String) = Mesh(
    listOf(Primitive(material = PbrMaterial().apply { name = materialName })),
    floatArrayOf(),
)

internal fun buildModel(vararg roots: NodeDefinition) = Model(0, listOf(ModelScene(roots.toList())), emptySet())

internal fun encodeComponent(value: Any, enabled: Boolean = true) =
    checkNotNull(SceneComponentData.encode(value, enabled, syncOnly = false))
