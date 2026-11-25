package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.VfxBeamSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxCurves
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeCurve
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxTimelineSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrack
import ru.hollowhorizon.hollowengine.common.vfx.VfxTransform
import java.util.UUID

/** Isolates legacy binary NBT and JSON `.vfx` decoding/import from the scene-native path. */
internal object LegacyVfxMigration {
    private const val LEGACY_GROUP_TYPE = "hollowengine:vfx/group"
    private const val LEGACY_BEAM_TYPE = "hollowengine:vfx/beam"
    private val LEGACY_NODE_FIELDS = setOf("id", "name", "enabled", "transform", "children")

    fun readLegacyPrefab(bytes: ByteArray, text: String = bytes.decodeToString().removePrefix("\uFEFF")): ScenePrefab {
        if (ScenePrefab.isBinaryNbt(bytes)) return ScenePrefab.read(bytes.inputStream())
        if (text.isBlank()) return emptyEffectPrefab()
        return importJson(text)
    }

    private fun emptyEffectPrefab(): ScenePrefab = Scene(SceneContext.CLIENT_DATA).use { scene ->
        val root = scene.create("effect")
        root.attach(VfxComponent(), id = VfxBranch.clockId)
        ScenePrefab.capture(root)
    }

    fun importJson(text: String): ScenePrefab {
        val rootJson = VfxFormat.json.parseToJsonElement(text) as JsonObject
        val nodesArray = rootJson["nodes"]?.jsonArray ?: JsonArray(emptyList())
        val timeline = rootJson["timeline"]?.let {
            VfxFormat.json.decodeFromJsonElement(VfxTimelineSpec.serializer(), it)
        } ?: VfxTimelineSpec()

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
                child.setEnabled(enabled)
                child.localTransform.setCompositionOf(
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

            val tracksByNode = timeline.tracks.groupBy(VfxTrack::node)
            val matchedNodes = HashSet<String>()
            for ((legacyId, targetNode) in nodesByLegacyId) {
                val tracks = tracksByNode[legacyId].orEmpty()
                if (tracks.isEmpty()) continue
                matchedNodes += legacyId
                val settingsId = VfxBranch.settingsBinding(targetNode)
                val curves = tracks.map { track ->
                    VfxNodeCurve(
                        property = track.property,
                        curves = track.curves,
                        binding = if (track.property.isPlacement()) null else settingsId,
                    )
                }
                targetNode.attach(VfxCurves(curves), id = VfxBranch.curvesId)
            }

            val unmatchedTracks = timeline.tracks.filter { it.node !in matchedNodes }
            root.attach(VfxComponent(timeline = timeline.copy(tracks = unmatchedTracks)), id = VfxBranch.clockId)
            ScenePrefab.capture(root)
        }
    }

    private fun VfxProperty.isPlacement(): Boolean =
        this == VfxProperty.POSITION || this == VfxProperty.ROTATION || this == VfxProperty.SCALE || this == VfxProperty.ENABLED
}
