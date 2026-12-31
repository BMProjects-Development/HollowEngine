package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.migration

import kotlinx.serialization.Serializable

@Serializable
internal enum class CutsceneNodeKind { GROUP, PROPERTY }

@Serializable
internal data class CutsceneOrigin(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val yaw: Float = 0f,
)

@Serializable
internal data class CutsceneKeyData(
    val time: Float,
    val value: Float,
    val interpolation: String = "bezier",
    val handles: String = "auto",
    val inTime: Float = 0f,
    val inValue: Float = 0f,
    val outTime: Float = 0f,
    val outValue: Float = 0f,
)

@Serializable
internal data class CutsceneCurveData(
    val channel: String,
    val visible: Boolean = true,
    val keyframes: List<CutsceneKeyData> = emptyList(),
)

@Serializable
internal data class CutscenePropertyData(
    val type: String,
    val rotationMode: String = "euler",
    val visible: Boolean = true,
    val locked: Boolean = false,
    val curves: List<CutsceneCurveData> = emptyList(),
)

@Serializable
internal data class CutsceneNodeData(
    val id: String,
    val name: String,
    val kind: CutsceneNodeKind,
    val children: List<CutsceneNodeData> = emptyList(),
    val property: CutscenePropertyData? = null,
)

@Serializable
internal data class CutsceneData(
    val name: String = "New Cutscene",
    val duration: Float = 10f,
    val origin: CutsceneOrigin = CutsceneOrigin(),
    val nodes: List<CutsceneNodeData> = emptyList(),
)
