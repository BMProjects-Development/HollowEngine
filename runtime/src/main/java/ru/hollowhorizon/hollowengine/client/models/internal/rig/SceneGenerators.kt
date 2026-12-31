package ru.hollowhorizon.hollowengine.client.models.internal.rig

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID

/** One component produced by a [SceneGenerator] for placement onto [target]. */
data class GeneratedComponent(
    val target: SceneObject,
    val value: Any,
    val id: UUID = UUID.randomUUID(),
)

/** Generates components directly on a [SceneObject] subtree (such as prefabs or entity scenes). */
fun interface SceneGenerator {
    fun generate(root: SceneObject): List<GeneratedComponent>
}

/** Extension point for prefab/scene component generators offered in the prefab IDE. */
object SceneGenerators {
    val point = ExtensionPoints.create<Entry>("hollowengine:scene/generators".rl)

    class Entry(val id: String, val titleKey: String, val icon: String, val generator: SceneGenerator)

    const val DEFAULT_ICON = "hollowengine:textures/gui/icons/rig/generate.svg"

    init {
        register(
            ColliderSceneGenerator.ID,
            "hollowengine.gui.rig_editor.generate_colliders",
            ColliderSceneGenerator,
            icon = "hollowengine:textures/gui/icons/rig/colliders.svg",
        )
    }

    fun register(id: String, titleKey: String, generator: SceneGenerator, icon: String = DEFAULT_ICON): ExtensionHandle =
        point.register(id.rl, Entry(id, titleKey, icon, generator))

    val all: List<Entry> get() = point.extensions
}
