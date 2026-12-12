package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.post
import java.util.UUID
import kotlin.reflect.KClass

/** A read-only view of the current attachment, including components without a generated schema. */
interface ComponentHandle {
    val owner: ComponentOwner
    val id: UUID
    val type: KClass<*>
    fun snapshot(): Any
}

sealed interface ComponentChange {
    data object Added : ComponentChange
    data object Removed : ComponentChange
    data object Replaced : ComponentChange
    data class Enabled(val value: Boolean) : ComponentChange
    data class Properties(val paths: Set<SchemaPath>) : ComponentChange
}

sealed interface SceneChangedEvent : Event {
    val owner: ComponentOwner
    val scene get() = owner.scene
    val persistent: Boolean

    class Hierarchy(override val owner: ComponentOwner, override val persistent: Boolean) : SceneChangedEvent

    class Transform(override val owner: SceneObject) : SceneChangedEvent {
        override val persistent = true
    }

    class Component(
        override val owner: ComponentOwner,
        val id: UUID,
        val change: ComponentChange,
        override val persistent: Boolean,
    ) : SceneChangedEvent

    /** Prefab removal overrides can change even when no component is attached. */
    class RemovedDefaults(override val owner: SceneObject, val ids: Set<UUID>) : SceneChangedEvent {
        override val persistent = owner.isPersistent
    }
}

internal fun ComponentOwner.hierarchyChanged(persistent: Boolean) {
    scene.onChanged.post { SceneChangedEvent.Hierarchy(this, persistent) }
}

internal fun SceneObject.transformChanged() {
    scene.onChanged.post { SceneChangedEvent.Transform(this) }
}

internal inline fun SceneObject.removedDefaultsChanged(ids: () -> Set<UUID>) {
    scene.onChanged.post { SceneChangedEvent.RemovedDefaults(this, ids()) }
}
