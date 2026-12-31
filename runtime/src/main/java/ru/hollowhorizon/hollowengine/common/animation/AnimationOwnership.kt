package ru.hollowhorizon.hollowengine.common.animation

import org.joml.Quaterniond
import org.joml.Vector3d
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
    val placementConstraints = linkedSetOf<UUID>()
    var suppliesPose = false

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

internal fun Scene.unclaimedMotion(motion: SceneMotion): SceneMotion =
    extensionOrNull<AnimationClaims>()?.filter(this, motion) ?: motion

private class AnimationClaims {
    fun filter(scene: Scene, motion: SceneMotion): SceneMotion {
        val claims = byNode[scene]?.keys ?: return motion
        fun claimed(property: NodeTrackProperty) = claims.any { it.component == null && it.property == property.name }
        val translation = !claimed(NodeTrackProperty.POSITION)
        val rotation = !claimed(NodeTrackProperty.ROTATION)
        return SceneMotion(
            if (translation) motion.offset else Vector3d(),
            if (rotation) motion.turn else Quaterniond(),
            if (translation) motion.axes else 0,
            rotation && motion.rotates,
        )
    }

    private val byNode = mutableMapOf<ComponentOwner, MutableMap<AnimationChannel, AnimationRole>>()

    fun validate(key: AnimationChannel, role: AnimationRole, replacing: Collection<AnimationRole>) {
        val channels = byNode[key.node] ?: return
        val conflict = channels.entries.firstOrNull { it.value !== role && it.value !in replacing && key.overlaps(it.key) }
        require(conflict == null) {
            "Conflicting animation roles '${conflict?.value?.label}' and '${role.label}' on ${key.node.ownerAddress}/${key.property}"
        }
    }

    fun acquire(key: AnimationChannel, role: AnimationRole): () -> Unit {
        validate(key, role, emptyList())
        val channels = byNode.getOrPut(key.node) { mutableMapOf() }
        channels[key] = role
        return {
            channels.remove(key, role)
            if (channels.isEmpty()) byNode.remove(key.node)
        }
    }
}

/** Validation and conflict checks finish for the whole cast before the first NPC action is taken. */
internal class AnimationOwnership : AutoCloseable {
    companion object {
        fun validate(roles: List<AnimationRole>, replacing: List<AnimationRole>) {
            val proposed = AnimationClaims()
            for (role in roles) {
                require(role.actor.isAvailable()) { "Unavailable animation owner '${role.label}'" }
                for (key in role.claims) {
                    require(!key.node.isRemoved) { "Removed animation target '${role.label}'" }
                    key.node.scene.extensionOrNull<AnimationClaims>()?.validate(key, role, replacing)
                    proposed.acquire(key, role)
                }
            }
        }
    }

    private val releases = mutableListOf<() -> Unit>()
    private val actions = mutableListOf<NpcAction<Unit>>()
    val active get() = actions.all { it.isActive }

    fun acquire(roles: List<AnimationRole>, npcOwner: NpcActionOwner?, onLost: () -> Unit) {
        val controllers = linkedMapOf<NpcActionController, MutableSet<NpcActionKey>>()
        for (role in roles) {
            for (key in role.claims) {
                releases += key.node.scene.extension(::AnimationClaims).acquire(key, role)
            }
            if (role.claims.isEmpty()) continue
            val controller = role.actor.actions ?: continue
            if (npcOwner != null) {
                check(controller.controlledBy(npcOwner)) { "NPC control was lost for '${role.label}'" }
                continue
            }
            val channels = controllers.getOrPut(controller) { linkedSetOf(NpcActionKeys.ANIMATION) }
            if (role.placementConstraints.isNotEmpty() || role.claims.any { it.node is Scene && it.component == null }) {
                channels += NpcActionKeys.MOVEMENT
            }
        }
        for ((controller, channels) in controllers) {
            for (key in channels) check(controller.holder(key) != NpcActionPriority.CUTSCENE) {
                "NPC channel '${key.id}' is already in use"
            }
        }
        val owner = NpcActionOwner(NpcActionPriority.CUTSCENE)
        for ((controller, channels) in controllers) {
            releases += { controller.release(owner) }
            for (key in channels) {
                val action = controller.hold(key, owner, onLost)
                actions += action
                check(action.isActive) { "NPC channel '${key.id}' was refused" }
            }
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
