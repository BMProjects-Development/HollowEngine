package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import net.minecraft.world.entity.Entity
import java.util.UUID

/** Identifies an attachment even if several components on its node implement the same interface. */
@Serializable
data class ComponentAddress(
    val node: SceneAddress,
    val id: @Serializable(ForUuid::class) UUID,
) : SchemaCopyable {
    override fun copyForSchema() = copy(node = node.copyForSchema())

    inline fun <reified T : Any> resolve(from: SceneObject): T? =
        from.resolveAddress(node)?.component(id) as? T
}

fun SceneObject.componentAddressOf(component: Component): ComponentAddress {
    val target = requireNotNull(component.sceneObject) { "A component reference needs an attached scene object" }
    require(!target.isRemoved && target.component(component.componentId) === component)
    val address = if (scene === target.scene) targetAddressOf(target) else {
        val entity = requireNotNull(target.scene.extensionOrNull<Entity>()) { "External scene needs an entity owner" }
        SceneAddress.external(entity.uuid, target.address)
    }
    return ComponentAddress(address, component.componentId)
}
