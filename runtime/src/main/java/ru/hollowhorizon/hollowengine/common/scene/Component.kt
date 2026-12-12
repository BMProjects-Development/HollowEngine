package ru.hollowhorizon.hollowengine.common.scene

import java.util.*

/** An instance belongs to a single attachment throughout its lifetime. */
abstract class Component {
    lateinit var owner: ComponentOwner
        private set
    lateinit var componentId: UUID
        private set
    val scene get() = owner.scene
    var isActive = false
        private set
    private var awake = false
    private var destroyed = false

    internal fun bindOwner(owner: ComponentOwner, id: UUID) {
        requireDetached()
        this.owner = owner
        componentId = id
    }

    internal fun requireDetached() {
        check(!::owner.isInitialized) { "A component instance can only be attached once" }
    }

    internal fun awake() {
        check(!awake && !destroyed)
        awake = true
        onAwake()
    }

    internal fun enableComponent() {
        check(awake && !isActive && !destroyed)
        isActive = true
        onEnable()
    }

    internal fun disableComponent() {
        if (!isActive) return
        isActive = false
        onDisable()
    }

    internal fun destroyComponent() {
        if (destroyed) return
        destroyed = true
        try {
            disableComponent()
        } finally {
            onDestroy()
        }
    }

    protected open fun onAwake() = Unit
    protected open fun onEnable() = Unit
    protected open fun onDisable() = Unit
    protected open fun onDestroy() = Unit
}

/** Keep store operations out of the public script receiver, especially SceneObject.remove(). */
internal class ComponentCallbacks(
    private val component: Component,
    private val runtime: ComponentLifecycle?,
) : ComponentLifecycle {
    override fun attach(owner: ComponentOwner, id: UUID) {
        runtime?.attach(owner, id)
        component.awake()
    }

    override fun activate() {
        component.enableComponent()
        runtime?.activate()
    }

    override fun suspend() {
        try {
            runtime?.suspend()
        } finally {
            component.disableComponent()
        }
    }

    override fun remove() {
        try {
            runtime?.remove()
        } finally {
            component.destroyComponent()
        }
    }

    override fun change(value: Any) {
        runtime?.change(value)
    }

    override fun onSerialize(current: Any) = runtime?.onSerialize(current) ?: current
    override fun onDeserialize(value: Any) {
        runtime?.onDeserialize(value)
    }
}
