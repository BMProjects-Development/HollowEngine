package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForQuatF
import kotlin.math.abs

/** The saved and network representation of a node's local transform. */
internal object SceneTransformSerializer : KSerializer<TrsTransformF> {
    fun writePose(transform: TrsTransformF): CompoundTag =
        NBTFormat.omittingDefaults.serialize(this, transform) as CompoundTag

    fun readPose(tag: CompoundTag, destination: TrsTransformF = TrsTransformF()): TrsTransformF? =
        runCatching { NBTFormat.deserialize(this, tag) }.getOrNull()?.copyValidatedPoseTo(destination)

    @Serializable
    private data class Fields(
        val position: Vec3f = Vec3f.ZERO,
        @Serializable(with = ForQuatF::class) val rotation: QuatF = QuatF.IDENTITY,
        val scale: Vec3f = Vec3f.ONES,
    )

    override val descriptor = Fields.serializer().descriptor

    override fun serialize(encoder: Encoder, value: TrsTransformF) {
        Fields.serializer().serialize(encoder, Fields(value.translation, value.rotation, value.scale))
    }

    override fun deserialize(decoder: Decoder): TrsTransformF {
        val fields = Fields.serializer().deserialize(decoder)
        return TrsTransformF().setCompositionOf(fields.position, fields.rotation, fields.scale)
    }
}

internal fun TrsTransformF.hasSamePoseAs(other: TrsTransformF?): Boolean =
    other != null && translation == other.translation && rotation == other.rotation && scale == other.scale

internal fun TrsTransformF.hasIdentityPose(): Boolean =
    translation == Vec3f.ZERO && rotation == QuatF.IDENTITY && scale == Vec3f.ONES

internal fun TrsTransformF.copyValidatedPoseTo(destination: TrsTransformF): TrsTransformF? {
    val norm = rotation.dot(rotation)
    if (!norm.isFinite() || norm == 0f || !translation.x.isFinite() || !translation.y.isFinite() ||
        !translation.z.isFinite() || !scale.x.isFinite() || !scale.y.isFinite() || !scale.z.isFinite()
    ) return null
    val validatedRotation = if (abs(norm - 1f) <= 1e-6f) rotation else rotation.normed()
    return destination.setCompositionOf(translation, validatedRotation, scale)
}
