package ru.hollowhorizon.hollowengine.common.npcs

import kotlinx.serialization.Serializable
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.MontageComponent
import ru.hollowhorizon.hollowengine.common.models.ServerModelAnimationMetadata
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.firstModelLocation
import java.util.*
import kotlin.math.ceil

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class NpcAnimationTransitionPacket(
    val entityId: Int,
    val from: String? = null,
    val to: String? = null,
    val duration: Float = 0.33f,
    val playMode: AnimationPlayMode = AnimationPlayMode.Once,
    val fadeIn: Float = 0.33f,
    val fadeOut: Float = 0.33f,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer) return
        val level = player.level()
        val entity = level.getEntity(entityId) ?: return

        NpcAnimationRuntime.apply(entity, from, to, playMode, duration, fadeIn, fadeOut)
    }
}

@SubscribeEvent
fun onNpcAnimationServerTick(event: TickEvent.Server) {
    NpcAnimationRuntime.tick(event.server)
}

object NpcAnimationRuntime {
    internal val ENTITY_ANIMATOR_ID: UUID = UUID.nameUUIDFromBytes("hollowengine:entity_animator".encodeToByteArray())

    /** Clips already reported missing, so a script playing one in a loop warns once. */
    private val reportedMissing = HashSet<Pair<String, String>>()

    /** The model [entity] shows, when its scene carries one. */
    fun modelOf(entity: Entity): String? =
        entity.sceneObjectOrNull?.firstModelLocation()

    /** The clip names of [entity]'s model, or null when the entity has no model the server can read. */
    fun animationNames(entity: Entity): Set<String>? =
        modelOf(entity)?.let { model -> ServerModelAnimationMetadata.model(model)?.animationsByName?.keys }

    fun animationDuration(entity: Entity, animation: String): Float? {
        val model = modelOf(entity) ?: return null
        return ServerModelAnimationMetadata.animationDuration(model, animation)
    }

    fun apply(
        entity: Entity,
        from: String?,
        to: String?,
        playMode: AnimationPlayMode,
        duration: Float = DEFAULT_FADE_DURATION,
        fadeIn: Float = DEFAULT_FADE_DURATION,
        fadeOut: Float = DEFAULT_FADE_DURATION,
    ) {
        val model = modelOf(entity)
        if (to != null && model != null) warnIfMissing(model, to)
        val gameTime = entity.level().gameTime
        val createIfMissing = !to.isNullOrBlank()
        editAnimator(entity, createIfMissing = createIfMissing) { current ->
            val withoutOld = from?.let { current.fadeOutClip(gameTime, it, duration) } ?: current
            to?.takeIf(String::isNotBlank)?.let { animation ->
                val id = "npc:$animation"
                withoutOld.withLayer(
                    ClipAnimationLayerSpec(
                        id = id,
                        animation = animation,
                        playMode = playMode,
                        fadeIn = fadeIn,
                        fadeOut = fadeOut,
                        removeOnEnd = playMode == AnimationPlayMode.Once,
                        removeAtGameTime = completionGameTime(gameTime, model, animation, playMode, fadeOut),
                        startGameTime = withoutOld.continuedStart(id, playMode) ?: gameTime,
                    )
                )
            } ?: withoutOld
        }
    }

    /** A clip the model lacks plays as nothing at all; say so, with the names that would have worked. */
    private fun warnIfMissing(model: String, animation: String) {
        val clips = ServerModelAnimationMetadata.model(model)?.animationsByName?.keys ?: return
        if (animation in clips || !reportedMissing.add(model to animation)) return
        HollowEngine.LOGGER.warn(
            "Model {} has no animation '{}', so nothing plays. Its animations: {}",
            model, animation, clips.sorted().joinToString(),
        )
    }

    fun removeLayer(entity: Entity, layerId: String) {
        editAnimator(entity, createIfMissing = false) { it.withoutLayer(layerId) }
    }

    fun clear(entity: Entity) {
        editAnimator(entity, createIfMissing = false) { current ->
            val kept = current.layers.filterNot { it is ClipAnimationLayerSpec }
            if (kept.size == current.layers.size) current else current.copy(layers = kept)
        }
    }

    fun tick(server: MinecraftServer) {
        server.allLevels.forEach(::removeExpiredLayers)
    }

    private fun removeExpiredLayers(level: ServerLevel) {
        val now = level.gameTime
        AttachmentRegistry.forEachSceneRoot(level) { _, root ->
            pruneExpiredInBranch(root, now)
        }
    }

    private fun pruneExpiredInBranch(node: SceneObject, now: Long) {
        if (node.isRemoved) return
        for ((id, component) in node.components.entries.toList()) {
            when (component) {
                is AnimatorComponent -> {
                    val remaining = component.layers.filterNot { layer ->
                        layer is ClipAnimationLayerSpec && layer.removeAtGameTime?.let { it <= now } == true
                    }
                    if (remaining.size != component.layers.size) {
                        node.setComponent(id, component.copy(layers = remaining))
                    }
                }

                is MontageComponent -> {
                    val remaining = component.montages.filterNot { montage ->
                        montage.removeAtGameTime?.let { it <= now } == true
                    }
                    if (remaining.size != component.montages.size) {
                        node.setComponent(id, component.copy(montages = remaining))
                    }
                }
            }
        }
        for (child in node.children.toList()) pruneExpiredInBranch(child, now)
    }

    private fun editAnimator(
        entity: Entity,
        createIfMissing: Boolean,
        change: (AnimatorComponent) -> AnimatorComponent,
    ) {
        val root = if (createIfMissing) entity.sceneObject else entity.sceneObjectOrNull ?: return
        val rootAddress = root.address
        val existing = root.components.entries.firstOrNull { (_, value) ->
            value is AnimatorComponent && (value.target == null || value.target == rootAddress)
        }
        if (existing != null) {
            val current = existing.value as AnimatorComponent
            val updated = change(current)
            if (updated != current) root.setComponent(existing.key, updated)
            return
        }
        if (!createIfMissing) return
        val default = AnimatorComponent()
        val updated = change(default)
        if (updated != default) root.attach(updated, id = ENTITY_ANIMATOR_ID)
    }

    /**
     * Where a repeating clip that is already playing started, so playing it again carries on instead of
     * jumping back to the first frame. A one-shot always starts over.
     */
    private fun AnimatorComponent.continuedStart(id: String, playMode: AnimationPlayMode): Long? {
        if (playMode == AnimationPlayMode.Once) return null
        return layers.filterIsInstance<ClipAnimationLayerSpec>()
            .firstOrNull { it.id == id && it.playMode == playMode && it.stopAtGameTime == null }
            ?.startGameTime
    }

    private fun AnimatorComponent.fadeOutClip(
        gameTime: Long,
        animation: String,
        duration: Float,
    ): AnimatorComponent {
        if (duration <= 0f) return withoutClip(animation)
        val removeAt = gameTime + duration.toDouble().secondsToTicksCeil()
        var changed = false
        val updatedLayers = layers.map { layer ->
            if (layer !is ClipAnimationLayerSpec || layer.animation != animation || layer.stopAtGameTime != null) {
                return@map layer
            }
            changed = true
            layer.copy(
                fadeOut = duration,
                stopAtGameTime = gameTime,
                removeOnEnd = false,
                removeAtGameTime = removeAt,
            )
        }
        return if (changed) copy(layers = updatedLayers) else this
    }

    private fun completionGameTime(
        gameTime: Long,
        model: String?,
        animation: String,
        playMode: AnimationPlayMode,
        fadeOut: Float,
    ): Long? {
        if (playMode != AnimationPlayMode.Once || model == null) return null
        val duration = ServerModelAnimationMetadata.animationDuration(model, animation) ?: return null
        return gameTime + (duration + fadeOut.coerceAtLeast(0f)).toDouble().secondsToTicksCeil()
    }

    private fun Double.secondsToTicksCeil(): Long =
        ceil(this * TICKS_PER_SECOND).toLong().coerceAtLeast(1L)

    private const val DEFAULT_FADE_DURATION = 0.33f
    private const val TICKS_PER_SECOND = 20.0
}
