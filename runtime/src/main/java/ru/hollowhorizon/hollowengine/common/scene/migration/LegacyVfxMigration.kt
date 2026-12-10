package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.NodeAnimationTrack
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.animation.PropertyAnimationTrack
import ru.hollowhorizon.hollowengine.common.animation.TrackCurve
import ru.hollowhorizon.hollowengine.common.animation.sceneTargetOf
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxBeamSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxPostEffectSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxSkySpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxSurfaceSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxTransform
import java.util.UUID

/**
 * Migrates legacy JSON `.vfx` files and pre-unification binary/SNBT `.vfx` prefabs into standard
 * [ScenePrefab] hierarchies + `.anim` assets bound via [AnimatorComponent] (with no legacy
 * `VfxComponent` or `VfxCurves`).
 */
internal object LegacyVfxMigration {
    private const val LEGACY_GROUP_TYPE = "hollowengine:vfx/group"
    private const val LEGACY_BEAM_TYPE = "hollowengine:vfx/beam"
    private const val LEGACY_VFX_COMPONENT_TYPE = "hollowengine:vfx"
    private const val LEGACY_VFX_CURVES_TYPE = "hollowengine:vfx/curves"
    private val LEGACY_ANIMATOR_ID =
        UUID.nameUUIDFromBytes("hollowengine:legacy_vfx_animator".toByteArray(Charsets.UTF_8))
    private val LEGACY_NODE_FIELDS = setOf("id", "name", "enabled", "transform", "children")

    @Serializable
    private data class LegacyVfxTrack(
        val node: String = "",
        val property: String = "",
        val curves: List<TrackCurve> = emptyList(),
    )

    @Serializable
    private data class LegacyVfxTimeline(
        val duration: Float = 5f,
        val loop: Boolean = true,
        val tracks: List<LegacyVfxTrack> = emptyList(),
        val events: List<TimelineEvent> = emptyList(),
        val sections: List<PlaybackSection> = emptyList(),
    )

    @Serializable
    private data class LegacyVfxComponent(
        val autoPlay: Boolean = true,
        val timeline: LegacyVfxTimeline = LegacyVfxTimeline(),
    )

    @Serializable
    private data class LegacyNodeCurve(
        val property: String = "",
        val curves: List<TrackCurve> = emptyList(),
        @Serializable(with = ForUuid::class) val binding: UUID? = null,
    )

    @Serializable
    private data class LegacyVfxCurves(
        val tracks: List<LegacyNodeCurve> = emptyList(),
    )

    fun readLegacyPrefab(bytes: ByteArray, text: String = bytes.decodeToString().removePrefix("\uFEFF")): ScenePrefab {
        if (ScenePrefab.isBinaryNbt(bytes)) return migrateLegacyPrefab(ScenePrefab.read(bytes.inputStream()))
        if (text.isBlank()) return ScenePrefab.empty()
        return importJson(text)
    }

    /**
     * Strips removed `hollowengine:vfx` and `hollowengine:vfx/curves` components from a pre-unification
     * [ScenePrefab] and converts any stored curves/events/sections into a registered [AnimationAsset]
     * bound via [AnimatorComponent].
     */
    fun migrateLegacyPrefab(prefab: ScenePrefab): ScenePrefab {
        val hasLegacy = prefab.ops.any { op ->
            op is PrefabOp.SetComponent && op.component.getString("type").let {
                it == LEGACY_VFX_COMPONENT_TYPE || it == LEGACY_VFX_CURVES_TYPE
            }
        }
        if (!hasLegacy) return prefab

        var timeline: LegacyVfxTimeline? = null
        var autoPlay = true
        val curvesByPath = LinkedHashMap<List<ScenePathSegment>, MutableList<LegacyNodeCurve>>()
        val specsByPath = HashMap<List<ScenePathSegment>, Pair<UUID, VfxNodeSpec>>()
        val keptOps = ArrayList<PrefabOp>(prefab.ops.size)

        for (op in prefab.ops) {
            if (op is PrefabOp.SetComponent) {
                val type = op.component.getString("type")
                when (type) {
                    LEGACY_VFX_COMPONENT_TYPE -> {
                        val decoded = runCatching {
                            NBTFormat.deserialize(LegacyVfxComponent.serializer(), op.component.getCompound("data"))
                        }.getOrNull()
                        if (decoded != null) {
                            timeline = decoded.timeline
                            autoPlay = decoded.autoPlay
                        }
                        continue
                    }

                    LEGACY_VFX_CURVES_TYPE -> {
                        val decoded = runCatching {
                            NBTFormat.deserialize(LegacyVfxCurves.serializer(), op.component.getCompound("data"))
                        }.getOrNull()
                        if (decoded != null && decoded.tracks.isNotEmpty()) {
                            curvesByPath.getOrPut(op.path, ::ArrayList) += decoded.tracks
                        }
                        continue
                    }

                    else -> {
                        val decodedSpec =
                            runCatching { SceneComponentData.readPrefab(op.component).data as? VfxNodeSpec }.getOrNull()
                        if (decodedSpec != null) specsByPath.putIfAbsent(op.path, op.id to decodedSpec)
                    }
                }
            }
            keptOps += op
        }

        val nodeTracks = ArrayList<NodeAnimationTrack>()
        val propertyTracks = ArrayList<PropertyAnimationTrack>()
        for ((path, curves) in curvesByPath) {
            val nodeName = path.lastOrNull()?.name ?: "effect"
            val specEntry = specsByPath[path]
            for (curve in curves) {
                if (curve.curves.isEmpty()) continue
                val nodeProp = mapNodeProperty(curve.property)
                if (nodeProp != null) {
                    nodeTracks += NodeAnimationTrack(
                        node = nodeName,
                        property = nodeProp,
                        curves = curve.curves,
                        absoluteOrigin = nodeProp != NodeTrackProperty.ENABLED,
                        target = sceneTargetOf(path),
                    )
                } else {
                    val componentId = curve.binding ?: specEntry?.first ?: continue
                    val fieldPath = mapLegacyPropertyPath(curve.property, specEntry?.second) ?: continue
                    propertyTracks += PropertyAnimationTrack(
                        target = sceneTargetOf(path),
                        componentId = componentId,
                        property = fieldPath,
                        curves = curve.curves,
                    )
                }
            }
        }

        val events = timeline?.events.orEmpty()
        val sections = timeline?.sections.orEmpty()
        if (autoPlay && (nodeTracks.isNotEmpty() || propertyTracks.isNotEmpty() || events.isNotEmpty() || sections.isNotEmpty())) {
            val animation = AnimationAsset(
                duration = timeline?.duration ?: 5f,
                nodes = nodeTracks,
                properties = propertyTracks,
                events = events,
                sections = sections,
            )
            val animKey = UUID.nameUUIDFromBytes(animation.toString().toByteArray(Charsets.UTF_8))
            val animId = "hollowengine:legacy_vfx/$animKey.anim"
            AnimationAssets.put(animId, animation)
            val animator = AnimatorComponent(
                layers = listOf(
                    ClipAnimationLayerSpec(
                        id = "legacy_vfx",
                        animation = animId,
                        playMode = if (timeline?.loop != false) AnimationPlayMode.Loop else AnimationPlayMode.Once,
                    ),
                ),
            )
            val encoded = SceneComponentData.encode(animator, enabled = true) ?: CompoundTag().apply {
                putString("type", "hollowengine:animator")
                putBoolean("enabled", true)
                put("data", NBTFormat.serialize(AnimatorComponent.serializer(), animator))
            }
            keptOps += PrefabOp.SetComponent(emptyList(), LEGACY_ANIMATOR_ID, encoded)
        }

        return prefab.withOps(keptOps)
    }

    fun importJson(text: String): ScenePrefab {
        val rootJson = VfxFormat.json.parseToJsonElement(text) as JsonObject
        val nodesArray = rootJson["nodes"]?.jsonArray ?: JsonArray(emptyList())
        val timeline = rootJson["timeline"]?.let {
            VfxFormat.json.decodeFromJsonElement(LegacyVfxTimeline.serializer(), it)
        }

        return Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            val usedIds = HashSet<UUID>()
            val nodesByLegacyId = HashMap<String, SceneObject>()
            val pendingBeamTargets = ArrayList<Pair<SceneObject, String>>()

            fun importNode(parent: SceneObject, obj: JsonObject) {
                val legacyId = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rawName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val preferredName = rawName.ifBlank { legacyId.ifBlank { "node" } }
                var name = preferredName
                var suffix = 2
                while (parent.children.any { it.name == name }) name = "$preferredName (${suffix++})"

                val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
                val transform = obj["transform"]?.let {
                    VfxFormat.json.decodeFromJsonElement(VfxTransform.serializer(), it)
                } ?: VfxTransform.IDENTITY

                val preferredId = runCatching { UUID.fromString(legacyId) }.getOrElse {
                    UUID.nameUUIDFromBytes("vfx:$legacyId".encodeToByteArray())
                }
                var nodeId = preferredId
                var occurrence = 2
                while (nodeId == root.createdId || !usedIds.add(nodeId)) {
                    nodeId = UUID.nameUUIDFromBytes("$preferredId/${occurrence++}".encodeToByteArray())
                }

                val child = parent.create(name, nodeId)
                child.persistedEnabled = enabled
                child.persistedTransform.setCompositionOf(
                    transform.position,
                    eulerRotationXyz(transform.rotation),
                    transform.scale,
                )
                if (legacyId.isNotBlank()) nodesByLegacyId.putIfAbsent(legacyId, child)

                val type = obj["type"]?.jsonPrimitive?.contentOrNull
                if (type != null && type != LEGACY_GROUP_TYPE) {
                    val beamTarget = if (type == LEGACY_BEAM_TYPE) {
                        (obj["target"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
                    } else null
                    val specJson = JsonObject(buildMap {
                        for ((key, value) in obj) {
                            if (key in LEGACY_NODE_FIELDS) continue
                            if (key == "target" && beamTarget != null) continue
                            put(key, value)
                        }
                    })
                    val spec = VfxFormat.json.decodeFromJsonElement(PolymorphicSerializer(VfxNodeSpec::class), specJson)
                    child.attach(spec, id = VfxBranch.settingsId)
                    VfxBranch.mesh(spec)?.let { child.attach(it, id = VfxBranch.meshId) }
                    if (beamTarget != null) pendingBeamTargets += child to beamTarget
                }

                val children = obj["children"]?.jsonArray
                if (children != null) {
                    for (element in children) {
                        val childObj = element as? JsonObject ?: continue
                        importNode(child, childObj)
                    }
                }
            }

            for (element in nodesArray) {
                val obj = element as? JsonObject ?: continue
                importNode(root, obj)
            }

            for ((beamNode, targetLegacyId) in pendingBeamTargets) {
                val beam = beamNode.component(VfxBranch.settingsId) as? VfxBeamSpec ?: continue
                val targetNode = nodesByLegacyId[targetLegacyId] ?: continue
                beamNode.setComponent(VfxBranch.settingsId, beam.copy(target = root.selfAddressOf(targetNode)))
            }

            if (timeline != null && (timeline.tracks.isNotEmpty() || timeline.events.isNotEmpty() || timeline.sections.isNotEmpty())) {
                val animation = convertTimeline(root, nodesByLegacyId, timeline)
                val animId = "hollowengine:legacy_vfx/${UUID.nameUUIDFromBytes(text.toByteArray(Charsets.UTF_8))}.anim"
                AnimationAssets.put(animId, animation)
                root.attach(
                    AnimatorComponent(
                        layers = listOf(
                            ClipAnimationLayerSpec(
                                id = "legacy_vfx",
                                animation = animId,
                                playMode = if (timeline.loop) AnimationPlayMode.Loop else AnimationPlayMode.Once,
                            )
                        )
                    )
                )
            }
            ScenePrefab.capture(root)
        }
    }

    private fun convertTimeline(
        root: SceneObject,
        nodesByLegacyId: Map<String, SceneObject>,
        timeline: LegacyVfxTimeline,
    ): AnimationAsset {
        val nodeTracks = ArrayList<NodeAnimationTrack>()
        val propertyTracks = ArrayList<PropertyAnimationTrack>()

        for (track in timeline.tracks) {
            if (track.curves.isEmpty()) continue
            val targetNode = nodesByLegacyId[track.node] ?: continue
            val path = relativePath(root, targetNode)
            val nodeProperty = mapNodeProperty(track.property)
            if (nodeProperty != null) {
                nodeTracks += NodeAnimationTrack(
                    node = targetNode.name,
                    property = nodeProperty,
                    curves = track.curves,
                    absoluteOrigin = nodeProperty != NodeTrackProperty.ENABLED,
                    target = sceneTargetOf(path),
                )
                continue
            }
            val settingsId = VfxBranch.settingsBinding(targetNode) ?: continue
            val spec = VfxBranch.settings(targetNode)
            val fieldPath = mapLegacyPropertyPath(track.property, spec) ?: continue
            propertyTracks += PropertyAnimationTrack(
                target = sceneTargetOf(path),
                componentId = settingsId,
                property = fieldPath,
                curves = track.curves,
            )
        }

        return AnimationAsset(
            duration = timeline.duration,
            nodes = nodeTracks,
            properties = propertyTracks,
            events = timeline.events,
            sections = timeline.sections,
        )
    }

    private fun mapNodeProperty(property: String): NodeTrackProperty? = when (property) {
        "transform.position" -> NodeTrackProperty.POSITION
        "transform.rotation" -> NodeTrackProperty.ROTATION
        "transform.scale" -> NodeTrackProperty.SCALE
        "enabled" -> NodeTrackProperty.ENABLED
        else -> null
    }

    private fun mapLegacyPropertyPath(property: String, spec: VfxNodeSpec?): String? = when {
        property == "emission.rate" -> "emission.rate"
        property == "shape.radius" -> "shape.radius"
        property == "shape.extents" -> "shape.extents"
        property == "shape.angle" -> "shape.angle"
        property == "shape.thickness" -> "shape.thickness"
        property == "spawn.lifetime" -> "spawn.lifetime"
        property == "spawn.speed" -> "spawn.speed"
        property == "spawn.offset" -> "spawn.offset"
        property == "spawn.inherit_velocity" -> "spawn.inheritVelocity"
        property == "appearance.size" -> "particle.size"
        property == "appearance.rotation" -> "particle.rotation"
        property == "appearance.color" -> "particle.color"
        property == "motion.gravity" -> "motion.gravity"
        property == "motion.drag" -> "motion.drag"
        property == "tint" -> "tint"
        property == "width" -> "width"
        property == "beam.end" -> "end"
        property == "beam.noise" -> "noise"
        property == "shake.strength" -> "strength"
        property == "shake.frequency" -> "frequency"
        property == "sound.volume" -> "volume"
        property == "sound.pitch" -> "pitch"
        property == "decal.opacity" -> "opacity"
        property.startsWith("modules.") -> {
            val rest = property.removePrefix("modules.")
            val dot = rest.indexOf('.')
            if (dot <= 0) null else {
                val modId = rest.substring(0, dot)
                val field = rest.substring(dot + 1)
                val index = (spec as? VfxEmitterSpec)?.modules?.indexOfFirst { it.id == modId } ?: -1
                if (index >= 0) "modules.$index.$field" else null
            }
        }

        property.startsWith("uniforms.") -> {
            val name = property.removePrefix("uniforms.")
            val uniforms = when (spec) {
                is VfxSurfaceSpec -> spec.material.uniforms
                is VfxPostEffectSpec -> spec.uniforms
                is VfxSkySpec -> spec.uniforms
                else -> emptyList()
            }
            val prefix = if (spec is VfxSurfaceSpec) "material.uniforms" else "uniforms"
            val index = uniforms.indexOfFirst { it.name == name }
            if (index >= 0) "$prefix.$index.value" else null
        }

        else -> null
    }

    private fun relativePath(root: SceneObject, node: SceneObject): List<ScenePathSegment> {
        val segments = ArrayList<ScenePathSegment>()
        var cursor: SceneObject? = node
        while (cursor != null && cursor !== root) {
            segments += ScenePathSegment(cursor.name)
            cursor = cursor.parent
        }
        return segments.asReversed()
    }
}
