package ru.hollowhorizon.hollowengine.common.sounds

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import kotlin.math.max
import net.minecraft.sounds.SoundSource as SoundCategory
import ru.hollowhorizon.hollowengine.generated.Lang


@Serializable
sealed interface SoundRepeat : SchemaCopyable {
    override fun copyForSchema(): SoundRepeat = this

    @Serializable
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Repeat.ONCE)
    data object Once : SoundRepeat
    @Serializable
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Repeat.COUNT)
    data class Count(
        @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Repeat.PLAYS)
        @EditorRange(min = 1.0)
        val plays: Int = 1,
    ) : SoundRepeat {
        init { require(plays > 0) { "The number of plays must be positive" } }
    }
    @Serializable
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Repeat.FOREVER)
    data object Forever : SoundRepeat

    fun hasNext(completed: Long): Boolean = when (this) {
        Once -> completed < 1
        is Count -> completed < plays
        Forever -> true
    }
}

/** How a sound sits around the listener. */
@Serializable
enum class SoundMode {
    /** Comes from where it is: turned toward it and quieter away from it. */
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Mode.SPATIAL)
    SPATIAL,

    /** Not turned anywhere, as music is, yet quieter away from where it is. */
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Mode.FIXED)
    FIXED,

    /** Not turned anywhere and as loud everywhere, as long as it plays. */
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Mode.GLOBAL)
    GLOBAL,
}

/** How the volume goes from full to nothing across a [SoundFalloff]. */
@Serializable
enum class SoundCurve {
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Curve.LINEAR)
    LINEAR,

    /** Starts and ends gently. */
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Curve.SMOOTH)
    SMOOTH,

    /** Drops fast near the source and lingers far from it, as sound in the open does. */
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Curve.NATURAL)
    NATURAL,
    ;

    /** The volume at [t], from 0 at full volume to 1 where it is gone. */
    fun gain(t: Float): Float {
        val left = 1f - t.coerceIn(0f, 1f)
        return when (this) {
            LINEAR -> left
            SMOOTH -> left * left * (3f - 2f * left)
            NATURAL -> left * left
        }
    }
}

/**
 * Where a sound fades out: over [distance] blocks from the edge of what plays it, its areas or its point.
 * [inside] moves the fade within the areas, so the sound is gone at their edge rather than past it.
 */
@Serializable
@SchemaType
data class SoundFalloff(
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Falloff.DISTANCE)
    @EditorDescription(Lang.Hollowengine.Gui.SoundPlayback.Falloff.Distance.HINT)
    @EditorDefault("16.0")
    val distance: Float? = null,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Falloff.INSIDE)
    @EditorDescription(Lang.Hollowengine.Gui.SoundPlayback.Falloff.Inside.HINT)
    @EditorNotAnimated
    val inside: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.Falloff.CURVE)
    @EditorNotAnimated
    val curve: SoundCurve = SoundCurve.LINEAR,
) {
    init {
        require(distance == null || distance.isFinite() && distance > 0f) { "The falloff distance must be positive" }
    }

    /**
     * The volume at [depth] blocks past the edge, negative inside the areas; [fallback] is the distance when
     * none is set. A point has no inside, and fades from itself.
     */
    fun gain(depth: Float, fallback: Float, hasInside: Boolean): Float {
        val span = max(distance ?: fallback, MIN_FALLOFF)
        val past = if (inside && hasInside) depth + span else depth
        return curve.gain(past / span)
    }
}

/** The shortest a falloff is taken to be, so a sound never ends in a wall of zero width. */
private const val MIN_FALLOFF = 0.01f

/**
 * How a sound plays. What changes how it is read, [repeat], the fades and the [category], starts it over; the
 * rest changes as it plays.
 */
@Serializable
@SchemaType
data class SoundPlayback(
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.REPEAT)
    @EditorNotAnimated
    val repeat: SoundRepeat = SoundRepeat.Once,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.FADE_IN)
    @EditorRange(min = 0.0)
    @EditorNotAnimated
    val fadeIn: Float = 0f,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.FADE_OUT)
    @EditorRange(min = 0.0)
    @EditorNotAnimated
    val fadeOut: Float = 0f,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.FADE_EACH_CYCLE)
    @EditorNotAnimated
    val fadeEachCycle: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.VOLUME)
    @EditorRange(min = 0.0)
    val volume: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.PITCH)
    @EditorRange(min = 0.01)
    val pitch: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.CATEGORY)
    val category: SoundCategory = SoundCategory.MASTER,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.MODE)
    @EditorDescription(Lang.Hollowengine.Gui.SoundPlayback.Mode.HINT)
    @EditorNotAnimated
    val mode: SoundMode = SoundMode.SPATIAL,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.FALLOFF)
    val falloff: SoundFalloff = SoundFalloff(),
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.DOPPLER)
    @EditorDescription(Lang.Hollowengine.Gui.SoundPlayback.Doppler.HINT)
    @EditorRange(min = 0.0)
    val doppler: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.SoundPlayback.FILTERS)
    @EditorDescription(Lang.Hollowengine.Gui.SoundPlayback.Filters.HINT)
    val filters: List<SoundFilter> = emptyList(),
) {
    init {
        require(fadeIn.isFinite() && fadeIn >= 0f && fadeOut.isFinite() && fadeOut >= 0f)
        require(volume.isFinite() && volume >= 0f)
        require(pitch.isFinite() && pitch > 0f)
        require(doppler.isFinite() && doppler >= 0f)
    }

    /** What the stream is read with: a change here starts the sound over. */
    fun structure(): SoundPlayback = SoundPlayback(repeat, fadeIn, fadeOut, fadeEachCycle, category = category)
}
