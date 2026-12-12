package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.events.Event
import java.util.UUID

/** Event posted on [Scene.onChanged] when hierarchy, components, or persisted transforms change. */
class SceneChangedEvent(
    val scene: Scene,
    val kind: Kind,
    val persistent: Boolean = true,
    val node: SceneObject? = null,
    val componentId: UUID? = null,
    val componentPaths: Set<List<String>> = emptySet(),
) : Event {
    enum class Kind { HIERARCHY, COMPONENT, TRANSFORM }
}
