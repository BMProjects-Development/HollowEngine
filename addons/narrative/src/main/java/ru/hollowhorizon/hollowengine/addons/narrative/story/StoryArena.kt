package ru.hollowhorizon.hollowengine.addons.narrative.story

import net.minecraft.core.BlockPos
import net.minecraft.core.Vec3i
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory

/**
 * Captures a deliberately bounded, loaded arena at a checkpoint and restores its blocks/block entities on rewind.
 * Ordinary entities, drops, scheduled ticks, and unrelated world state are not part of this snapshot.
 * This is an absolute restoration of an author's reserved arena, not a conflict-aware world transaction.
 */
@EditorCategory(StoryCategory.STORY)
@Action("arena")
suspend fun CheckpointScope.arena(level: ServerLevel, first: BlockPos, second: BlockPos) = label(this, level, first, second) {
    val region = ArenaRegion.of(first, second)
    val snapshot = capture {
        if (!region.isAvailable(level)) throw StoryException("Arena must be within build limits and fully loaded")
        StructureTemplate().apply { fillFromWorld(level, region.min, region.size, false, null) }.save(CompoundTag())
    }
    undo {
        if (!region.isAvailable(level)) conflict("Arena is outside build limits or not fully loaded")
        val template = StructureTemplate().apply { load(level.holderLookup(Registries.BLOCK), snapshot) }
        if (template.size != region.size) conflict("Saved arena size does not match the checkpoint bounds")
        if (!template.placeInWorld(level, region.min, region.min, StructurePlaceSettings().setIgnoreEntities(true).setBoundingBox(BoundingBox.fromCorners(region.min, region.max)), level.random, Block.UPDATE_CLIENTS)) {
            conflict("Could not place the arena snapshot")
        }
    }
}

internal data class ArenaRegion(val min: BlockPos, val max: BlockPos, val size: Vec3i) {
    fun isAvailable(level: ServerLevel): Boolean =
        level.isInWorldBounds(min) && level.isInWorldBounds(max) &&
            level.hasChunksAt(min.offset(-1, 0, -1), max.offset(1, 0, 1))

    companion object {
        const val MAX_BLOCKS = 262_144L
        const val MAX_SIDE = 256L
        fun of(first: BlockPos, second: BlockPos): ArenaRegion {
            val min = BlockPos(minOf(first.x, second.x), minOf(first.y, second.y), minOf(first.z, second.z))
            val max = BlockPos(maxOf(first.x, second.x), maxOf(first.y, second.y), maxOf(first.z, second.z))
            val x = max.x.toLong() - min.x + 1
            val y = max.y.toLong() - min.y + 1
            val z = max.z.toLong() - min.z + 1
            if (x > MAX_SIDE || y > MAX_SIDE || z > MAX_SIDE || x * y > MAX_BLOCKS || x * y * z > MAX_BLOCKS) {
                throw StoryException("An arena snapshot may contain at most $MAX_BLOCKS blocks and $MAX_SIDE blocks per side")
            }
            return ArenaRegion(min, max, Vec3i(x.toInt(), y.toInt(), z.toInt()))
        }
    }
}
