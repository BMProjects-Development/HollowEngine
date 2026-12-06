package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.events.Event

/** Event posted on [Scene.onChanged] when hierarchy, components, or persisted transforms change. */
class SceneChangedEvent(
    val scene: Scene,
    val kind: Kind,
    val persistent: Boolean = true,
    val node: SceneObject? = null,
) : Event {
    enum class Kind { HIERARCHY, COMPONENT, TRANSFORM }
}