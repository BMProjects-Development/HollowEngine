package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID

@Serializable
enum class CutsceneAnchorKind {
    WORLD, PLAYER, ENTITY, BLOCK,
}

@Serializable
data class CutsceneAnchor(
    val kind: CutsceneAnchorKind = CutsceneAnchorKind.WORLD,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val yaw: Float = 0f,
    val entityId: Int = -1,
    val entityUuid: String = "",
    val hasFallbackPosition: Boolean = false,
    val rotate: Boolean = true,
    val follow: Boolean = false,
) {
    companion object {
        val WHERE_RECORDED = CutsceneAnchor()
    }
}

object CutsceneAnchors {
    internal fun target(anchor: CutsceneAnchor, level: ServerLevel): CutsceneBasis? {
        if (anchor.kind != CutsceneAnchorKind.ENTITY) return null
        val entity = resolveAnchoredEntity(anchor, level::getEntity, level::getEntity, Entity::getUUID) ?: return null
        return if (entity.isRemoved) null else CutsceneBasis(entity.x, entity.y, entity.z, QuatF((-entity.yRot).deg, Vec3f.Y_AXIS))
    }

    internal fun target(anchor: CutsceneAnchor, player: Player?): CutsceneBasis? {
        val level = player?.level() ?: return null
        val entity = when (anchor.kind) {
            CutsceneAnchorKind.PLAYER -> player
            CutsceneAnchorKind.ENTITY -> resolveAnchoredEntity(
                anchor, level::getEntity,
                { uuid -> if (level is ServerLevel) level.getEntity(uuid) else WorldObjects.find(level, uuid) },
                Entity::getUUID,
            ) ?: return null
            else -> return null
        }
        if (entity.isRemoved) return null
        return CutsceneBasis(entity.x, entity.y, entity.z, QuatF((-entity.yRot).deg, Vec3f.Y_AXIS))
    }

    internal fun place(authored: CutsceneBasis, anchor: CutsceneAnchor, target: CutsceneBasis?): CutsceneBasis {
        fun fallback() = CutsceneBasis.atYaw(anchor.x, anchor.y, anchor.z, anchor.yaw)
        val basis = when (anchor.kind) {
            CutsceneAnchorKind.WORLD -> return authored
            CutsceneAnchorKind.BLOCK -> fallback()
            CutsceneAnchorKind.PLAYER -> target ?: return authored
            CutsceneAnchorKind.ENTITY -> target ?: if (anchor.hasFallbackPosition) fallback() else return authored
        }
        return if (anchor.rotate) basis else basis.copy(rotation = authored.rotation)
    }

    internal fun <E : Any> resolveAnchoredEntity(
        anchor: CutsceneAnchor,
        findById: (Int) -> E?,
        findByUuid: (UUID) -> E?,
        uuidOf: (E) -> UUID,
    ): E? {
        val expectedUuid = anchor.entityUuid.takeIf { it.isNotEmpty() }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (anchor.entityId >= 0) {
            val byId = findById(anchor.entityId)
            if (byId != null && (expectedUuid == null || uuidOf(byId) == expectedUuid)) {
                return byId
            }
        }
        return expectedUuid?.let(findByUuid)
    }

    fun follows(anchor: CutsceneAnchor): Boolean = when (anchor.kind) {
        CutsceneAnchorKind.WORLD, CutsceneAnchorKind.BLOCK -> false
        CutsceneAnchorKind.PLAYER, CutsceneAnchorKind.ENTITY -> anchor.follow
    }
}
