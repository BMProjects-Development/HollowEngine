package ru.hollowhorizon.hollowengine.common.playback

import kotlinx.serialization.Serializable

/** A named moment scripts can observe or seek to, in seconds. */
@Serializable
data class TimelineEvent(
    val time: Float,
    val name: String,
)
