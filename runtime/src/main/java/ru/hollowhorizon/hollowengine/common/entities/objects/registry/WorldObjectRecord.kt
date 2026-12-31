package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import net.minecraft.core.SectionPos
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.DoubleTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.util.UUID

/**
 * Persistent metadata known about a [ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity]
 * without reading its entity NBT or loading its chunk.
 *
 * @property id optional unique author identifier (e.g. `tavern:mug`), null for anonymous objects.
 */
data class WorldObjectRecord(
    val uuid: UUID,
    val name: String,
    val dimension: ResourceKey<Level>,
    val position: Vec3,
    val id: String? = null,
) {
    val chunk: Long
        get() = ChunkPos.asLong(SectionPos.blockToSectionCoord(position.x), SectionPos.blockToSectionCoord(position.z))

    fun save(): CompoundTag {
        val tag = CompoundTag()
        tag.putUUID(UUID_KEY, uuid)
        id?.takeIf(String::isNotBlank)?.let { tag.putString(ID_KEY, it) }
        if (name.isNotEmpty()) tag.putString(NAME_KEY, name)
        tag.putString(DIMENSION_KEY, dimension.location().toString())
        tag.put(POSITION_KEY, ListTag().apply {
            add(DoubleTag.valueOf(position.x))
            add(DoubleTag.valueOf(position.y))
            add(DoubleTag.valueOf(position.z))
        })
        return tag
    }

    companion object {
        private const val UUID_KEY = "uuid"
        private const val ID_KEY = "id"
        private const val NAME_KEY = "name"
        private const val DIMENSION_KEY = "dimension"
        private const val POSITION_KEY = "pos"

        /** Reads a metadata record, or returns null when [tag] is malformed. */
        fun load(tag: CompoundTag): WorldObjectRecord? {
            if (!tag.hasUUID(UUID_KEY)) return null
            val dimensionId = ResourceLocation.tryParse(tag.getString(DIMENSION_KEY)) ?: return null
            val position = tag.getList(POSITION_KEY, Tag.TAG_DOUBLE.toInt())
            if (position.size != 3) return null
            val x = position.getDouble(0)
            val y = position.getDouble(1)
            val z = position.getDouble(2)
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
            return WorldObjectRecord(
                uuid = tag.getUUID(UUID_KEY),
                name = tag.getString(NAME_KEY),
                dimension = ResourceKey.create(Registries.DIMENSION, dimensionId),
                position = Vec3(x, y, z),
                id = tag.getString(ID_KEY).ifEmpty { null },
            )
        }
    }
}
