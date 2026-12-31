package ru.hollowhorizon.hollowengine.common.ui.hud

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.InteractionHand
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderArmEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderItemInHandEvent
import ru.hollowhorizon.hollowengine.common.utils.rl

/**
 * Things the engine can hide that vanilla does not call HUD layers, addressed the same way so that
 * one hide list covers them. A caller says `hideHudLayers(EngineHudLayers.HAND)` and never has to
 * know that the hand is drawn by the world renderer rather than by the HUD.
 */
object EngineHudLayers {
    /** The first-person arm and whatever it is holding. */
    val HAND: ResourceLocation = "hollowengine:hand".rl

    val MAIN_HAND: ResourceLocation = "hollowengine:main_hand".rl
    val OFF_HAND: ResourceLocation = "hollowengine:off_hand".rl
    val all: Set<ResourceLocation> = setOf(HAND, MAIN_HAND, OFF_HAND)

    internal fun hides(hand: InteractionHand) = HudLayerRegistry.isHidden(HAND) ||
        HudLayerRegistry.isHidden(if (hand == InteractionHand.MAIN_HAND) MAIN_HAND else OFF_HAND)

    /**
     * Parses a layer name from a script or a story. A bare name is looked up among the engine's own
     * layers first, then treated as vanilla, so `hand` reaches [HAND] rather than becoming
     * `minecraft:hand`, which is nothing.
     */
    fun parse(name: String): ResourceLocation {
        if (':' in name) return ResourceLocation.parse(name)
        return all.firstOrNull { it.path == name } ?: VanillaHudLayers.parse(name)
    }
}

/** The two-handed map path can draw the other arm from inside the main hand pass. */
@ClientOnly
object EngineHudLayerRendering {
    @SubscribeEvent
    fun onRenderHands(event: RenderItemInHandEvent) {
        if (EngineHudLayers.hides(InteractionHand.MAIN_HAND) && EngineHudLayers.hides(InteractionHand.OFF_HAND)) {
            event.isCanceled = true
        }
    }

    @SubscribeEvent
    fun onRenderArm(event: RenderArmEvent) {
        val hand = if (event.player.mainArm == event.arm) InteractionHand.MAIN_HAND else InteractionHand.OFF_HAND
        if (EngineHudLayers.hides(hand)) event.isCanceled = true
    }
}
