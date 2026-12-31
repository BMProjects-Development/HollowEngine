package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.common.animation.ClipClock
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import java.util.UUID

/** Owns one attachment and its lifecycle. Editor scenes bind the owner without running callbacks. */
internal class ComponentEntry(
    override val owner: ComponentOwner,
    override val id: UUID,
    val store: SceneComponentStore,
    initial: Any,
    var enabled: Boolean,
    val unknown: Boolean,
) : ComponentHandle {
    val clipClock = if (initial is ClipTimed) ClipClock() else null
    var data = initial
        private set
    val component: Component?
        get() = if (owner.scene.context.runsLifecycles) data as? Component else null

    init {
        (initial as? Component)?.bindOwner(owner, id)
    }

    val binding = if (initial is Component && initial is GeneratedAccess) ComponentBinding(this, initial) else null
    var waitingForLoad = false

    fun attach() {
        component?.awake()
    }

    fun replaceUnbound(value: Any, failures: SceneFailures) {
        destroy(failures)
        (value as? Component)?.bindOwner(owner, id)
        data = value
    }

    override val type = ComponentRegistry.canonicalType(initial.componentClass.kotlin)

    fun validate() {
        check(store.contains(this) && !owner.isRemoved && !owner.scene.isClosed) { "Stale component reference $id" }
    }

    override fun snapshot(): Any {
        validate()
        return data
    }

    /** Stop handlers can still write fields until their binding is released. */
    fun validateAccess() {
        if (data !is NodeScript) validate()
    }

    var active = false

    fun refresh(ownerActive: Boolean, failures: SceneFailures) {
        if (waitingForLoad) return
        val shared = data is SharedTemplateComponent && owner is SceneObject && owner.branchEnabled && owner.isTemplate
        val next = enabled && (ownerActive || shared) && ComponentHierarchy.permitsActivation(owner, data)
        if (active == next) return
        active = next
        val context = owner.scene.context
        if (!next) {
            suspend(context, failures)
        } else {
            owner.scene.trackActiveComponent(type, owner, id)
            if (!failures.capture {
                component?.enableComponent()
                context.onComponentStateChanged(owner, id, data, ComponentActivity.ACTIVE)
            }) {
                active = false
                enabled = false
                suspend(context, failures)
            }
        }
    }

    private fun suspend(context: SceneContext, failures: SceneFailures) {
        owner.scene.untrackActiveComponent(type, owner, id)
        failures.capture { component?.disableComponent() }
        failures.capture { context.onComponentStateChanged(owner, id, data, ComponentActivity.SUSPENDED) }
    }

    fun finish(failures: SceneFailures) {
        owner.scene.extensionOrNull<SceneWorldState>()?.untrack(this)
        destroy(failures)
        (data as? NodeScript)?.binding?.stop?.completion?.invokeOnCompletion { binding?.release() }
    }

    private fun destroy(failures: SceneFailures) {
        if (active) {
            active = false
            suspend(owner.scene.context, failures)
        }
        failures.capture { component?.destroyComponent() }
        failures.capture { owner.scene.context.onComponentStateChanged(owner, id, data, ComponentActivity.REMOVED) }
    }
}
