package ru.hollowhorizon.hollowengine.common.animation

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** An already resolved owner. The animation never creates or transfers an entity attachment. */
internal class AnimationActor(val root: SceneObject, preview: Boolean) {
    val entity = root.scene.extensionOrNull<Entity>()
    val level = entity?.level()
    private val uuid = entity?.uuid
    val actions = if (preview || root.scene.context.side == LogicalSide.CLIENT) null else
        (entity as? NpcEntity)?.actions ?: root.scene.extensionOrNull<NpcActionController>()

    init {
        require(!preview || entity == null) { "A preview requires an isolated scene, not a live entity" }
        require(isAvailable()) { "Unavailable animation owner: $uuid" }
    }

    fun isAvailable(): Boolean {
        if (root.isRemoved || root.scene.isClosed) return false
        val owner = entity ?: return true
        return owner.isAlive && !owner.isRemoved && owner.uuid == uuid && owner.level() === level &&
            owner.level().isClientSide == (root.scene.context.side == LogicalSide.CLIENT) &&
            owner.sceneObjectOrNull === root
    }
}

internal class AnimationRole(val address: SceneAddress, val actor: AnimationActor) {
    val root get() = actor.root
    val label get() = address.owner?.toString() ?: address.path.joinToString("/").ifEmpty { "<stage>" }
    val claims = linkedSetOf<AnimationChannel>()

    fun claim(node: ComponentOwner, property: String, component: UUID? = null) {
        claims += AnimationChannel(node, component, property)
    }
}

/** A temporary component claims the entire binding. A property track claims its field only. */
internal data class AnimationChannel(val node: ComponentOwner, val component: UUID?, val property: String) {
    fun overlaps(other: AnimationChannel): Boolean =
        node === other.node && component == other.component && (property == other.property ||
            property.isEmpty() || other.property.isEmpty() ||
            property.startsWith(other.property + ".") || other.property.startsWith(property + "."))
}

private class AnimationClaims {
    private val byNode = mutableMapOf<ComponentOwner, MutableMap<AnimationChannel, AnimationRole>>()

    fun acquire(key: AnimationChannel, role: AnimationRole): () -> Unit {
        val channels = byNode.getOrPut(key.node) { mutableMapOf() }
        val conflict = channels.entries.firstOrNull { it.value !== role && key.overlaps(it.key) }
        require(conflict == null) {
            "Conflicting animation roles '${conflict?.value?.label}' and '${role.label}' on ${key.node.ownerAddress}/${key.property}"
        }
        channels[key] = role
        return {
            channels.remove(key, role)
            if (channels.isEmpty()) byNode.remove(key.node)
        }
    }
}

/** Validation and conflict checks finish for the whole cast before the first NPC action is taken. */
internal class AnimationOwnership : AutoCloseable {
    private val releases = mutableListOf<() -> Unit>()
    private val actions = mutableListOf<NpcAction<Unit>>()
    val active get() = actions.all { it.isActive }

    fun acquire(roles: List<AnimationRole>, onLost: () -> Unit) {
        val controllers = linkedSetOf<NpcActionController>()
        for (role in roles) {
            for (key in role.claims) {
                releases += key.node.scene.extension(::AnimationClaims).acquire(key, role)
            }
            if (role.claims.isNotEmpty()) role.actor.actions?.let(controllers::add)
        }
        val channel = NpcActionKeys.ANIMATION
        for (controller in controllers) {
            check(controller.holder(channel) != NpcActionPriority.CUTSCENE) { "NPC animation channel is already in use" }
        }
        val owner = NpcActionOwner(NpcActionPriority.CUTSCENE)
        for (controller in controllers) {
            releases += { controller.release(owner) }
            val action = controller.hold(channel, owner, onLost)
            actions += action
            check(action.isActive) { "NPC animation channel was refused" }
        }
    }

    override fun close() {
        val failures = SceneFailures()
        releases.asReversed().forEach { failures.capture(it) }
        releases.clear()
        actions.clear()
        failures.throwIfAny()
    }
}
