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
fun <T : Component> T.cloneConfig(): T {
    val source = this as GeneratedAccess
    val schema = requireNotNull(ComponentSchema.of(source))
    val canonical = ComponentRegistry.canonicalType(this::class).java
    val ctor = canonical.getDeclaredConstructor().apply { isAccessible = true }
    val copy = ctor.newInstance() as GeneratedAccess
    for (field in schema.configuration) {
        copy.heWrite(field.index, detached(source.heRead(field.index)))
    }
    return copy as T
}

/** Returns a detached configuration copy of this component modified by [block]. */
inline fun <T : Component> T.edited(block: T.() -> Unit): T = cloneConfig().apply(block)
