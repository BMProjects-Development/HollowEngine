package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import net.minecraft.core.SectionPos
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.client.render.WorldStandIn
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument.Participant
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID

/** An authored mirror for inspector values and an isolated, posed mirror for the world view. */
internal class ParticipantPreview(val source: Participant, stage: Scene, val label: String) : AutoCloseable {
    private val data = Scene(SceneContext.CLIENT_DATA)
    private val base = stage.context::worldSpace
    private val motion = SceneMotionPreview(base)
    private val display = Scene(ClientSceneContext(preserveUnresolvedBindings = true, placement = base), motion)
    val rest = data.create(source.rootName)
    val root = display.create(source.rootName)
    val player = SceneAnimationPlayback()
    private val trajectory = SceneTrajectory(client = true)
    var visible = source.loaded
        private set

    fun sample(
        asset: AnimationAsset, shown: AnimationAsset, time: Float, data: Map<String, Float>,
        loaded: (SceneWorldSpace) -> Boolean, batch: SceneAnimationPlayback.Batch,
    ) {
        if (!source.loaded) {
            val placement = trajectory.sample(shown, time)
            visible = loaded(placement.from(base()))
            if (!visible) {
                motion.show(placement)
                return
            }
        }
        player.seek(root, asset, time, data, shown, batch)
    }

    init {
        try {
            for (node in listOf(rest, root)) PrefabOverrides.replace(node, source.source, includeScene = true)
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override fun close() {
        player.close()
        display.close()
        data.close()
    }
}

internal fun Participant.initial(property: NodeTrackProperty): Vec3f = when (property) {
    NodeTrackProperty.POSITION -> placement.position.let { Vec3f(it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) }
    NodeTrackProperty.ROTATION -> placement.rotation.eulerDegreesXyz()
    else -> Vec3f(property.rest, property.rest, property.rest)
}

private fun Participant.initialTracks() = listOf(NodeTrackProperty.POSITION, NodeTrackProperty.ROTATION).map { property ->
    val value = initial(property)
    NodeAnimationTrack(property = property, target = SceneAddress.scene(id),
        curves = listOf(value.x, value.y, value.z).mapIndexed { index, v ->
            TrackCurve(index, true, listOf(CurveKey(0f, v)))
        })
}

/** Only document-owned client scenes enter the animation plan. Live entities never receive a pose. */
internal class SceneParticipants(
    private val loaded: (SceneWorldSpace) -> Boolean = { space ->
        val p = space.position
        Minecraft.getInstance()?.level?.chunkSource?.hasChunk(
            SectionPos.blockToSectionCoord(p.x), SectionPos.blockToSectionCoord(p.z),
        ) == true
    },
) : AutoCloseable {
    private var stage: SceneObject? = null
    private var sources: List<Participant> = emptyList()
    private var session: AnimationTimelineSession? = null
    private var compiled: AnimationAsset? = null
    private var plan = emptyMap<SceneObject, AnimationAsset>()
    var actors by mutableStateOf<Map<UUID, ParticipantPreview>>(emptyMap())
        private set
    val hiddenOriginals get() = stage?.scene?.extensionOrNull<WorldSceneBinding>()?.hiddenOriginals.orEmpty()
    var error by mutableStateOf<String?>(null)
        private set

    fun sync(root: SceneObject, next: List<Participant>, timeline: AnimationTimelineSession) {
        if (stage === root && sources === next && session === timeline) return
        close()
        stage = root
        sources = next
        session = timeline
        if (next.isEmpty()) return
        val previews = linkedMapOf<UUID, ParticipantPreview>()
        try {
            val labels = mutableSetOf<String>()
            for (source in next) {
                var name = source.label
                var index = 2
                while (!labels.add(name)) name = "${source.label} (${index++})"
                previews[source.id] = ParticipantPreview(source, root.scene, name)
            }
            actors = previews
            val lookup = previews.mapValues { it.value.root }
            for (node in lookup.values + root) (node.scene.context as? ClientSceneContext)?.externalRoots = lookup
            publishVisible(root)
            timeline.setParticipants(previews)
        } catch (failure: Exception) {
            actors = previews
            releaseActors()
            error = failure.message ?: failure.javaClass.simpleName
        }
    }

    fun invalidate() { compiled = null }

    private fun publishVisible(root: SceneObject) {
        WorldSceneBinding.of(root.scene).replaceEntities(actors.filterValues { it.visible }.mapValues { (_, actor) ->
            WorldStandIn(actor.root.scene, actor.source.npc)
        })
    }

    private fun project(root: SceneObject, asset: AnimationAsset): Map<SceneObject, AnimationAsset> {
        val roles = buildList {
            add(AnimationRole(SceneAddress.self(), AnimationActor(root, true)))
            for ((id, actor) in actors) add(AnimationRole(SceneAddress.external(id), AnimationActor(actor.root, true)))
        }
        val nodes = asset.nodes.toMutableList()
        for (initial in sources.flatMap { it.initialTracks() }) {
            val index = nodes.indexOfFirst { it.target == initial.target && it.property == initial.property }
            if (index < 0) {
                nodes.add(initial)
                continue
            }
            val track = nodes[index]
            if (track.rotationChannels != RotationChannels.XYZ) continue
            val keyed = track.curves.filter { it.visible && it.keys.isNotEmpty() }
            nodes[index] = track.copy(curves = keyed + initial.curves.filter { axis -> keyed.none { it.channel == axis.channel } })
        }
        val result = BoundAnimationPlan(root, roles, isolatedStage = true).compile(asset.copy(nodes = nodes))
        return roles.associate { it.root to (result[it] ?: AnimationAsset(duration = asset.duration)) }
    }

    fun evaluate(player: SceneAnimationPlayback, root: SceneObject, timeline: AnimationTimelineSession, data: Map<String, Float>) {
        if (actors.isEmpty()) return timeline.evaluate(player, root, data)
        val asset = timeline.document.animation
        val held = timeline.withHeldAnimation(asset)
        try {
            if (compiled !== asset) {
                plan = project(root, asset)
                compiled = asset
            }
            val shown = if (held === asset) plan else project(root, held)
            var visibilityChanged = false
            val batch = SceneAnimationPlayback.Batch()
            for (actor in actors.values) {
                val visible = actor.visible
                actor.sample(plan.getValue(actor.root), shown.getValue(actor.root), timeline.time, data, loaded, batch)
                if (visible != actor.visible) visibilityChanged = true
            }
            if (visibilityChanged) publishVisible(root)
            player.seek(root, plan.getValue(root), timeline.time, data, shown.getValue(root), batch)
            batch.evaluate()
            error = null
        } catch (failure: IllegalArgumentException) {
            error = failure.message ?: failure.javaClass.simpleName
        }
    }

    private fun releaseActors() {
        stage?.scene?.takeUnless { it.isClosed }?.let {
            (it.context as? ClientSceneContext)?.externalRoots = emptyMap()
            it.extensionOrNull<WorldSceneBinding>()?.replaceEntities(emptyMap())
        }
        if (actors.isNotEmpty()) session?.setParticipants(emptyMap())
        actors.values.forEach(ParticipantPreview::close)
        actors = emptyMap()
    }

    override fun close() {
        releaseActors()
        stage = null
        sources = emptyList()
        session = null
        compiled = null
        plan = emptyMap()
        error = null
    }
}
