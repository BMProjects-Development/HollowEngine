package ru.hollowhorizon.hollowengine.common.scene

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
    private var pending: SceneObject? = null

    fun bindIndex(index: Int) {
        fieldIndex = index
        pending?.let { target -> address = resolveAddressFor(owner, target) }
        pending = null
    }

    fun applyAddress(next: SceneAddress?) {
        address = next
        pending = null
    }

    operator fun getValue(thisRef: Any?, property: KProperty<*>): SceneObject? {
        val addr = address ?: return null
        val host = owner.ownerOrNull ?: return pending?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (host.component(owner.componentId) !== owner) return null
        return host.resolveOwner(addr) as? SceneObject
    }

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: SceneObject?) {
        val next = value?.let { resolveAddressFor(owner, it) }
        if (fieldIndex >= 0 && owner is GeneratedAccess) {
            owner.heAssign(fieldIndex, next)
        } else {
            applyAddress(next)
        }
        pending = value.takeIf { owner.ownerOrNull == null }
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
    private var pending: T? = null

    fun bindIndex(index: Int) {
        fieldIndex = index
        pending?.ownerOrNull?.let { target -> address = resolveAddressFor(owner, target) }
        pending = null
    }

    fun applyAddress(next: SceneAddress?) {
        address = next
        pending = null
    }

    @Suppress("UNCHECKED_CAST")
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T? {
        val addr = address ?: return null
        val host = owner.ownerOrNull ?: return pending?.takeIf {
            val target = it.ownerOrNull
            target != null && !target.isRemoved && target.component(it.componentId) === it
        }
        if (host.component(owner.componentId) !== owner) return null
        val target = host.resolveOwner(addr) ?: return null
        val source = if (target is SceneObject && target.parent == null && ComponentRules.of(type.java).formerlyOnRoot)
            target.scene else target
        return source.components.values.firstOrNull { type.java.isInstance(it) } as? T
    }

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T?) {
        val targetNode = value?.ownerOrNull
        val next = targetNode?.let { resolveAddressFor(owner, it) }
        if (fieldIndex >= 0 && owner is GeneratedAccess) {
            owner.heAssign(fieldIndex, next)
        } else {
            applyAddress(next)
        }
        pending = value.takeIf { owner.ownerOrNull == null }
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

internal fun resolveAddressFor(component: Component, target: ComponentOwner): SceneAddress =
    component.ownerOrNull?.addressOf(target) ?: target.ownerAddress
