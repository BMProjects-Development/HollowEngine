package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import java.util.UUID

/** A real mount for tests that exercise placement persistence without a project directory. */
internal class TestScenePrefab(value: Any) : AutoCloseable {
    private val prefabs = TestPrefabSource("fixture_${UUID.randomUUID()}")
    private val id = ResourceLocation.fromNamespaceAndPath(prefabs.namespace, "root")
    val source = SceneSource(id.toString())
    val componentId: UUID = UUID.randomUUID()

    init {
        prefabs.files[id] = ScenePrefab.of(ops = listOf(
            PrefabOp.SetComponent(emptyList(), componentId, encodeComponent(value)),
        ))
        ScenePrefabs.register(prefabs)
    }

    override fun close() = ScenePrefabs.unregister(prefabs.namespace)
}
