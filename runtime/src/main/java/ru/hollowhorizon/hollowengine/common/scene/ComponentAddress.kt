package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import net.minecraft.world.entity.Entity
import java.util.UUID

/** Identifies an attachment even if several components on its owner implement the same interface. */
@Serializable
data class ComponentAddress(
    val node: SceneAddress,
    val id: @Serializable(ForUuid::class) UUID,
) : SchemaCopyable {
    override fun copyForSchema() = copy(node = node.copyForSchema())

    fun resolveComponent(from: ComponentOwner): Any? = from.resolveOwner(node)?.bindingOwner(id)?.component(id)

    inline fun <reified T : Any> resolve(from: ComponentOwner): T? =
        resolveComponent(from) as? T
}

fun ComponentOwner.componentAddressOf(component: Component): ComponentAddress {
    val target = requireNotNull(component.ownerOrNull) { "A component reference needs an attached owner" }
    require(!target.isRemoved && target.component(component.componentId) === component)
    return ComponentAddress(addressOf(target), component.componentId)
}

val ComponentOwner.ownerAddress: SceneAddress
    get() = when (this) {
        is Scene -> SceneAddress.scene()
        is SceneObject -> address
        else -> error("Unsupported component owner $this")
    }

internal val ComponentOwner.componentSet: SceneComponentStore
    get() = when (this) {
        is Scene -> componentSet
        is SceneObject -> componentSet
        else -> error("Unsupported component owner $this")
    }

fun ComponentOwner.addressOf(target: ComponentOwner): SceneAddress {
    require(!isRemoved && !target.isRemoved)
    if (scene === target.scene) {
        return if (this is SceneObject && target is SceneObject) targetAddressOf(target) else target.ownerAddress
    }
    val entity = requireNotNull(target.scene.extensionOrNull<Entity>()) { "External scene needs an entity owner" }
    require(scene.context.side == target.scene.context.side && !entity.isRemoved)
    val host = scene.extensionOrNull<Entity>()
    require(host == null || host.level() === entity.level()) { "Cannot reference an entity in another level" }
    return target.ownerAddress.withOwner(entity.uuid)
}

/** A relative node path needs a subtree binding. A scene alone never implies a particular root. */
fun ComponentOwner.resolveOwner(address: SceneAddress): ComponentOwner? = resolveTarget(address)?.let { target ->
    if (this is Scene && target is SceneObject && target.spatialScope != null) return null
    if (target is Scene && this is SceneObject && spatialScope != null) return null
    target
}

internal fun ComponentOwner.resolveTarget(address: SceneAddress): ComponentOwner? {
    if (isRemoved || scene.isClosed) return null
    val id = address.owner
    val externalRoot = if (id != null && address.relative && !address.isScene)
        scene.context.resolveExternalScene(id)?.takeUnless { it.isRemoved } ?: return null else null
    val destination = if (id == null) scene else {
        val target = externalRoot?.scene ?: scene.context.resolveExternalOwner(id)
            ?: scene.context.resolveExternalScene(id)?.scene ?: return null
        if (target.isClosed || target.context.side != scene.context.side) return null
        val host = scene.extensionOrNull<Entity>()
        val entity = target.extensionOrNull<Entity>()
        if (entity != null && (entity.isRemoved || entity.uuid != id ||
                host != null && host.level() !== entity.level())) return null
        target
    }
    val target = when {
        address.isScene -> destination
        !address.relative -> destination.resolve(address.local())
        externalRoot != null -> externalRoot.resolveRelative(address.path)
        this is SceneObject -> enclosingSourceRoot().resolveRelative(address.path)
        else -> null
    } ?: return null
    return target.takeUnless { it.isRemoved }
}
