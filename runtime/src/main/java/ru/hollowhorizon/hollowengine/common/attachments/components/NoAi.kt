package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresCapability
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import java.util.*

@Registerable
@RootOnly
@RequiresCapability(Entity::class)
@SerialName("hollowengine:no_ai")
class NoAi : Component()

object NoAiRuntime {
    private val applied = hashSetOf<UUID>()

    fun apply(entity: Entity, hasNoAiComponent: Boolean) {
        val mob = entity as? Mob ?: return
        if (hasNoAiComponent) {
            mob.isNoAi = true
            applied += entity.uuid
        } else if (applied.remove(entity.uuid)) {
            mob.isNoAi = false
        }
    }

    fun cleanup(entity: Entity) {
        val mob = entity as? Mob ?: return
        if (applied.remove(entity.uuid)) {
            mob.isNoAi = false
        }
    }
}
