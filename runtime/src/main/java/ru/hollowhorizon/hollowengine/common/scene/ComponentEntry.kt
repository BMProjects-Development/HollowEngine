package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.SnapshotMode
import ru.hollowhorizon.hollowengine.api.schema.published
import java.util.UUID

/** One attachment owns the input, optional persisted override and lazily published view. */
internal class ComponentEntry(
    override val owner: ComponentOwner,
    override val id: UUID,
    val store: SceneComponentStore,
    initial: Any,
    var enabled: Boolean,
    val persistent: Boolean,
    val unknown: Boolean,
) : ComponentHandle {
    private var stored = initial
    private var publication: Any? = null
    var binding: ComponentBinding? = null
        private set
    private var component: Component? = null
    var lifecycle = prepare(initial)
        private set

    private fun prepare(value: Any): ComponentLifecycle? {
        component = value as? Component
        component?.bindOwner(owner, id)
        if (!owner.scene.context.runsLifecycles) component = null
        return owner.scene.context.createLifecycle(owner, id, value)
    }

    var waitingForLoad = false

    fun attach() {
        lifecycle?.attach(owner, id)
        component?.awake()
    }

    fun replaceUnbound(value: Any) {
        replaceInput(value)
        lifecycle = prepare(value)
    }

    var persistedData: Any? = null
    var persistedEnabled: Boolean? = null
    var drivenData: EvaluatedComponent<Any>? = null
    var drivenEnabled: EvaluatedComponent<Boolean>? = null

    override val type = initial::class

    fun validate() {
        check(store.contains(this) && !owner.isRemoved && !owner.scene.isClosed) { "Stale component reference $id" }
    }

    override fun snapshot(): Any {
        validate()
        return data
    }

    val view get() = drivenData?.output ?: stored
    private val unboundInput get() = if (binding == null) drivenData?.input else null
    val input get() = unboundInput ?: stored
    val inputEnabled get() = drivenEnabled?.input ?: enabled
    val saved get() = persistedData ?: unboundInput ?: publishInput()
    val data get() = if (binding == null) stored else drivenData?.output ?: publishInput()

    private fun publishInput(): Any {
        if (binding == null || stored is Component) return stored
        return publication ?: published(stored).also { publication = it }
    }

    fun bind(): ComponentBinding? {
        binding?.let { return it }
        val value = input as? GeneratedAccess ?: return null
        if (unknown || value is Updatable<*> || value is ComponentLifecycle) return null
        val live = if (value is Component) value else SnapshotMode.OWNED.node(value)
        val result = ComponentBinding(this, live)
        stored = live
        publication = value
        binding = result
        return result
    }

    val live get() = stored as GeneratedAccess

    fun replaceInput(value: Any) {
        stored = value
        publication = null
    }

    fun invalidatePublication() {
        publication = null
    }

    var active = false

    fun refresh(ownerActive: Boolean, failures: SceneFailures) {
        if (waitingForLoad) return
        val next = enabled && ownerActive
        if (active == next) return
        active = next
        val context = owner.scene.context
        if (!next) {
            suspend(context, failures)
        } else {
            owner.scene.trackActiveComponent(type, owner, id)
            if (!failures.capture {
                component?.enableComponent()
                lifecycle?.activate()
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
        failures.capture { lifecycle?.suspend() }
        failures.capture { component?.disableComponent() }
        failures.capture { context.onComponentStateChanged(owner, id, data, ComponentActivity.SUSPENDED) }
    }

    fun finish(failures: SceneFailures) {
        owner.scene.extensionOrNull<SceneWorldState>()?.untrack(this)
        refresh(false, failures)
        failures.capture { lifecycle?.remove() }
        failures.capture { component?.destroyComponent() }
        failures.capture { owner.scene.context.onComponentStateChanged(owner, id, data, ComponentActivity.REMOVED) }
    }
}
