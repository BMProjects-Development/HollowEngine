package ru.hollowhorizon.hollowengine.common.items

import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.core.dispenser.BlockSource
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.stats.Stats
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.InteractionResultHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.DispenserBlock
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.attachments.editor.canEditEntities
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.item.BuildTabContentsEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerEvent
import ru.hollowhorizon.hollowengine.common.registry.ModDataComponents
import ru.hollowhorizon.hollowengine.common.registry.ModItems
import ru.hollowhorizon.hollowengine.common.registry.ModTabs
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import kotlin.math.roundToInt
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Spawn-egg-style item that places a [WorldObjectEntity] linked to a discovered [ScenePrefabs] asset.
 */
class PrefabSpawnEggItem : Item(Properties()) {
    override fun useOn(context: UseOnContext): InteractionResult {
        val stack = context.itemInHand
        val prefabId = prefabIdOf(stack) ?: return InteractionResult.PASS
        val level = context.level as? ServerLevel ?: return InteractionResult.SUCCESS
        val player = context.player
        if (player != null && !player.canEditEntities()) {
            denied(player)
            return InteractionResult.FAIL
        }

        val clickedPos = context.clickedPos
        val blockState = level.getBlockState(clickedPos)
        val spawnPos = if (blockState.getCollisionShape(level, clickedPos).isEmpty) {
            clickedPos
        } else {
            clickedPos.relative(context.clickedFace)
        }
        val position = Vec3(spawnPos.x + 0.5, spawnPos.y.toDouble(), spawnPos.z + 0.5)
        if (spawn(level, prefabId, position, player) == null) {
            player?.let(::spawnFailed)
            return InteractionResult.FAIL
        }

        stack.consume(1, player)
        player?.awardStat(Stats.ITEM_USED.get(this))
        return InteractionResult.CONSUME
    }

    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResultHolder<ItemStack> {
        val stack = player.getItemInHand(hand)
        val hit = getPlayerPOVHitResult(level, player, ClipContext.Fluid.SOURCE_ONLY)
        if (hit.type != HitResult.Type.BLOCK) return InteractionResultHolder.pass(stack)

        val prefabId = prefabIdOf(stack) ?: return InteractionResultHolder.pass(stack)
        if (level !is ServerLevel) return InteractionResultHolder.success(stack)

        val blockPos = hit.blockPos
        if (level.getBlockState(blockPos).block !is LiquidBlock) {
            return InteractionResultHolder.pass(stack)
        }
        if (!level.mayInteract(player, blockPos) || !player.mayUseItemAt(blockPos, hit.direction, stack)) {
            return InteractionResultHolder.fail(stack)
        }
        if (!player.canEditEntities()) {
            denied(player)
            return InteractionResultHolder.fail(stack)
        }

        val position = Vec3(blockPos.x + 0.5, blockPos.y.toDouble(), blockPos.z + 0.5)
        if (spawn(level, prefabId, position, player) == null) {
            spawnFailed(player)
            return InteractionResultHolder.fail(stack)
        }

        stack.consume(1, player)
        player.awardStat(Stats.ITEM_USED.get(this))
        return InteractionResultHolder.consume(stack)
    }

    override fun getName(stack: ItemStack): Component {
        val prefabId = prefabIdOf(stack) ?: return super.getName(stack)
        return Component.translatable(Lang.Item.Hollowengine.PrefabSpawnEgg.NAMED, displayNameOf(prefabId))
    }

    override fun appendHoverText(
        stack: ItemStack,
        context: TooltipContext,
        tooltip: MutableList<Component>,
        flag: TooltipFlag,
    ) {
        val prefabId = prefabIdOf(stack)
        if (prefabId != null) {
            tooltip += Component.literal(prefabId.toString()).withStyle(ChatFormatting.GRAY)
        } else {
            tooltip += Component.translatable(Lang.Item.Hollowengine.PrefabSpawnEgg.EMPTY).withStyle(ChatFormatting.GRAY)
        }
    }

    companion object {
        private const val DEFAULT_PRIMARY_COLOR = 0x2D2A4A
        private const val DEFAULT_SECONDARY_COLOR = 0x7AD7F0

        fun createStack(prefabId: ResourceLocation): ItemStack = ItemStack(ModItems.PREFAB_SPAWN_EGG).apply {
            set(ModDataComponents.PREFAB_ID, prefabId)
        }

        fun prefabIdOf(stack: ItemStack): ResourceLocation? = stack.get(ModDataComponents.PREFAB_ID)

        fun colorFor(stack: ItemStack, tintIndex: Int): Int {
            val (primary, secondary) = colorsOf(prefabIdOf(stack))
            return if (tintIndex == 0) primary else secondary
        }

        fun colorsOf(prefabId: ResourceLocation?): Pair<Int, Int> {
            if (prefabId == null) return DEFAULT_PRIMARY_COLOR to DEFAULT_SECONDARY_COLOR
            val text = prefabId.toString()
            var hash = 0x811C9DC5.toInt()
            for (ch in text) {
                hash = hash xor ch.code
                hash *= 0x01000193
            }
            val hue1 = (hash and 0xFF) / 255f
            val sat1 = 0.45f + (((hash ushr 8) and 0x3F) / 63f) * 0.35f
            val val1 = 0.42f + (((hash ushr 14) and 0x3F) / 63f) * 0.28f
            val hue2 = (hue1 + 0.28f + (((hash ushr 20) and 0x3F) / 63f) * 0.44f) % 1f
            val sat2 = 0.65f + (((hash ushr 26) and 0x1F) / 31f) * 0.30f
            val val2 = 0.78f + (((hash ushr 29) and 0x07) / 7f) * 0.20f
            return hsvToRgb(hue1, sat1, val1) to hsvToRgb(hue2, sat2, val2)
        }

        fun formatPrefabName(prefabId: ResourceLocation): String {
            val raw = prefabId.path.substringAfterLast('/').removeSuffix(ScenePrefab.EXTENSION)
            val formatted = raw.split('_', '-', ' ').filter(String::isNotEmpty).joinToString(" ") { part ->
                    part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
                }
            return formatted.ifBlank { prefabId.path }
        }

        fun displayNameOf(prefabId: ResourceLocation): Component {
            val cleanPath = prefabId.path.removeSuffix(ScenePrefab.EXTENSION)
            val key = "prefab.${prefabId.namespace}.${cleanPath.replace('/', '.')}"
            return if (Language.getInstance().has(key)) Component.translatable(key)
            else Component.literal(formatPrefabName(prefabId))
        }

        fun spawn(
            level: ServerLevel,
            prefabId: ResourceLocation,
            position: Vec3,
            actor: Player? = null,
        ): WorldObjectEntity? {
            if (ScenePrefabs.get(prefabId, LogicalSide.SERVER) == null) return null
            val created = WorldObjectEntity(level)
            created.moveTo(position.x, position.y, position.z, 0f, 0f)
            if (runCatching { created.sceneObject.setSceneSource(SceneSource(prefabId.toString())) }.isFailure) {
                created.closeScene()
                return null
            }
            created.customName = displayNameOf(prefabId)
            level.server.worldObjects.spawn(created)
            if (!level.server.worldObjects.isLoaded(created.uuid)) {
                level.server.worldObjects.despawn(created.uuid)
                return null
            }
            level.gameEvent(actor, GameEvent.ENTITY_PLACE, BlockPos.containing(position))
            return created
        }

        private fun denied(player: Player) {
            player.displayClientMessage(Component.translatable(Lang.Hollowengine.Gui.EntityEditor.NO_PERMISSION), true)
        }

        private fun spawnFailed(player: Player) {
            player.displayClientMessage(
                Component.translatable(Lang.Hollowengine.Gui.Ide.Objects.PREFAB_SPAWN_FAILED),
                true
            )
        }

        private fun hsvToRgb(hue: Float, saturation: Float, value: Float): Int {
            val h = ((hue % 1f) + 1f) % 1f * 6f
            val sector = h.toInt() % 6
            val f = h - h.toInt()
            val p = value * (1f - saturation)
            val q = value * (1f - f * saturation)
            val t = value * (1f - (1f - f) * saturation)
            val (r, g, b) = when (sector) {
                0 -> Triple(value, t, p)
                1 -> Triple(q, value, p)
                2 -> Triple(p, value, t)
                3 -> Triple(p, q, value)
                4 -> Triple(t, p, value)
                else -> Triple(value, p, q)
            }
            val ri = (r * 255f).roundToInt().coerceIn(0, 255)
            val gi = (g * 255f).roundToInt().coerceIn(0, 255)
            val bi = (b * 255f).roundToInt().coerceIn(0, 255)
            return (ri shl 16) or (gi shl 8) or bi
        }
    }
}

private object PrefabDispenseBehavior : DefaultDispenseItemBehavior() {
    override fun execute(source: BlockSource, stack: ItemStack): ItemStack {
        val prefabId = PrefabSpawnEggItem.prefabIdOf(stack) ?: return stack
        val facing = source.state().getValue(DispenserBlock.FACING)
        val targetPos = source.pos().relative(facing)
        val position = Vec3(targetPos.x + 0.5, targetPos.y.toDouble(), targetPos.z + 0.5)
        if (PrefabSpawnEggItem.spawn(source.level(), prefabId, position) != null) {
            stack.shrink(1)
            source.level().gameEvent(null, GameEvent.ENTITY_PLACE, targetPos)
        }
        return stack
    }
}

@SubscribeEvent
fun onServerStartingRegisterPrefabDispenser(@Suppress("UNUSED_PARAMETER") event: ServerEvent.Starting) {
    DispenserBlock.registerBehavior(ModItems.PREFAB_SPAWN_EGG, PrefabDispenseBehavior)
}

@SubscribeEvent
fun onBuildPrefabTabContents(event: BuildTabContentsEvent) {
    if (event.tab != ModTabs.PREFABS) return
    for (prefabId in ScenePrefabs.list()) {
        event.accept(PrefabSpawnEggItem.createStack(prefabId))
    }
}
