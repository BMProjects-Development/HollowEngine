package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.schema.*
import java.util.UUID

/** An instance belongs to a single attachment throughout its lifetime. */
abstract class Component : ComponentSpec {
    lateinit var owner: ComponentOwner
        private set
    internal val ownerOrNull: ComponentOwner? get() = if (::owner.isInitialized) owner else null
    val sceneObject: SceneObject? get() = ownerOrNull as? SceneObject
    internal fun idOn(candidate: ComponentOwner): UUID? =
        if (::owner.isInitialized && owner === candidate) componentId else null
    lateinit var componentId: UUID
        private set
    val scene get() = owner.scene
    var isActive = false
        private set
    private var awake = false
    internal var isDestroyed = false
        private set

    internal fun bindOwner(owner: ComponentOwner, id: UUID) {
        requireDetached()
        this.owner = owner
        componentId = id
    }

    internal fun requireDetached() {
        check(!::owner.isInitialized) { "A component instance can only be attached once" }
    }

    internal fun awake() {
        check(!awake && !isDestroyed)
        awake = true
        onAwake()
    }

    internal fun enableComponent() {
        check(awake && !isActive && !isDestroyed)
        isActive = true
        onEnable()
    }

    internal fun disableComponent() {
        if (!isActive) return
        isActive = false
        onDisable()
    }

    internal fun destroyComponent() {
        if (isDestroyed) return
        isDestroyed = true
        if (!awake) return
        try {
            disableComponent()
        } finally {
            onDestroy()
        }
    }

    internal fun notifyChanged(paths: Set<SchemaPath>) = onChanged(paths)

    internal fun saveSection(): CompoundTag = CompoundTag().also(::onSave)
    internal fun loadSection(tag: CompoundTag) = onLoad(tag)

    protected open fun onSave(tag: CompoundTag) = Unit
    protected open fun onLoad(tag: CompoundTag) = Unit
    protected open fun onAwake() = Unit
    protected open fun onEnable() = Unit
    protected open fun onChanged(paths: Set<SchemaPath>) = Unit
    protected open fun onDisable() = Unit
    protected open fun onDestroy() = Unit
}

/** Creates a detached copy of this component's configuration fields for editor edits and previews. */
@Suppress("UNCHECKED_CAST")
fun <T : Component> T.cloneConfig(): T = (this as GeneratedComponentConfig).heCopyConfig() as T

/** Returns a detached configuration copy of this component modified by [block]. */
inline fun <T : Component> T.edited(block: T.() -> Unit): T = cloneConfig().apply(block)

/** Runs once on the shared template, independently of per-instance rendering. */
interface SharedTemplateComponent
