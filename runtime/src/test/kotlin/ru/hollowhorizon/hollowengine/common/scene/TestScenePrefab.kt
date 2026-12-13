package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import java.util.UUID

/** A real mount for tests that exercise placement persistence without a project directory. */
internal class TestScenePrefab(value: Any) : PrefabSource, AutoCloseable {
    override val namespace = "fixture_${UUID.randomUUID()}"
    private val id = ResourceLocation.fromNamespaceAndPath(namespace, "root")
    val source = SceneSource(id.toString())
    val componentId: UUID = UUID.randomUUID()
    private val prefab = ScenePrefab.of(ops = listOf(
        PrefabOp.SetComponent(emptyList(), componentId, requireNotNull(SceneComponentData.encode(value, true))),
    ))

    init { ScenePrefabs.register(this) }
    override fun list() = listOf(id)
    override fun read(id: ResourceLocation): ScenePrefab? = prefab.takeIf { this.id == id }
    override fun close() = ScenePrefabs.unregister(namespace)
}
