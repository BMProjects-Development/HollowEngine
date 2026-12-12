package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.schema.ComponentSpec
import java.util.UUID

/** An instance belongs to a single attachment throughout its lifetime. */
abstract class Component : ComponentSpec {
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

    internal fun saveSection(): CompoundTag = CompoundTag().also(::onSave)
    internal fun loadSection(tag: CompoundTag) = onLoad(tag)

    protected open fun onSave(tag: CompoundTag) = Unit
    protected open fun onLoad(tag: CompoundTag) = Unit
    protected open fun onAwake() = Unit
    protected open fun onEnable() = Unit
    protected open fun onDisable() = Unit
    protected open fun onDestroy() = Unit
}
