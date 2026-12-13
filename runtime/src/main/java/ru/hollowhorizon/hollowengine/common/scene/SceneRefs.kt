package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.schema
import kotlin.reflect.KClass
import kotlin.reflect.KProperty

/**
 * Property delegate on a [Component] that serializes as a [SceneAddress] and resolves lazily to a live [SceneObject].
 */
class NodeRef internal constructor(
    private val owner: Component,
    initial: SceneAddress? = null,
) {
    var address: SceneAddress? = initial
        private set
    private var fieldIndex: Int = -1
    private var cached: SceneObject? = null

    fun bindIndex(index: Int) {
        fieldIndex = index
        cached?.let { target -> address = resolveAddressFor(owner, target) }
    }

    fun applyAddress(next: SceneAddress?) {
        address = next
        cached = null
    }

    operator fun getValue(thisRef: Any?, property: KProperty<*>): SceneObject? {
        val addr = address ?: return null
        val current = cached
        if (current != null && !current.isRemoved && !current.scene.isClosed) return current
        val host = owner.sceneObject ?: return null
        return host.resolveAddress(addr).also { cached = it }
    }

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: SceneObject?) {
        val next = value?.let { resolveAddressFor(owner, it) }
        if (fieldIndex >= 0 && owner is GeneratedAccess) {
            owner.heAssign(fieldIndex, next)
        } else {
            applyAddress(next)
        }
        cached = value
    }
}

/**
 * Property delegate on a [Component] that serializes as a [SceneAddress] and resolves lazily to a live [Component] of type [T].
 */
class ComponentRef<T : Component> @PublishedApi internal constructor(
    private val owner: Component,
    private val type: KClass<T>,
    initial: SceneAddress? = null,
) {
    var address: SceneAddress? = initial
        private set
    private var fieldIndex: Int = -1
    private var cached: T? = null

    fun bindIndex(index: Int) {
        fieldIndex = index
        cached?.sceneObject?.let { target -> address = resolveAddressFor(owner, target) }
    }

    fun applyAddress(next: SceneAddress?) {
        address = next
        cached = null
    }

    @Suppress("UNCHECKED_CAST")
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T? {
        val addr = address ?: return null
        val current = cached
        if (current != null && current.sceneObject != null && !current.owner.isRemoved && !current.scene.isClosed &&
            current.owner.component(current.componentId) === current
        ) {
            return current
        }
        val host = owner.sceneObject ?: return null
        val targetNode = host.resolveAddress(addr) ?: return null
        return targetNode.components.values.firstOrNull { type.java.isInstance(it) }
            ?.let { it as T }
            .also { cached = it }
    }

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T?) {
        val targetNode = value?.sceneObject
        val next = targetNode?.let { resolveAddressFor(owner, it) }
        if (fieldIndex >= 0 && owner is GeneratedAccess) {
            owner.heAssign(fieldIndex, next)
        } else {
            applyAddress(next)
        }
        cached = value
    }
}

fun Component.nodeRef(initial: SceneAddress? = null): NodeRef = NodeRef(this, initial)

inline fun <reified T : Component> Component.componentRef(initial: SceneAddress? = null): ComponentRef<T> =
    ComponentRef(this, T::class, initial)

fun Component.refAddress(propertyName: String): SceneAddress? =
    (this as? GeneratedAccess)?.heRead(schema().property(propertyName).index) as? SceneAddress

fun Component.setRefAddress(propertyName: String, address: SceneAddress?) {
    (this as? GeneratedAccess)?.heAssign(schema().property(propertyName).index, address)
}

internal fun resolveAddressFor(component: Component, target: SceneObject): SceneAddress {
    val host = component.sceneObject ?: return target.address
    if (target.scene === host.scene) return host.targetAddressOf(target)
    val externalEntity = target.scene.extensionOrNull<Entity>()
    return if (externalEntity != null) SceneAddress.external(externalEntity.uuid, target.address) else target.address
}
