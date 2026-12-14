package ru.hollowhorizon.hollowengine.client.ui.scene

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentSystem
import ru.hollowhorizon.hollowengine.client.ui.UiHudInput
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.scene.*

/** Per-scene bindings. Only the local player's context is asked to present its owner HUD. */
internal class SceneUiHud : SceneComponentSystem {
    private data class Slot(val layer: ResourceLocation?, val placement: HudPlacement)
    internal class Output : AutoCloseable {
        val host = SceneUiHost { SceneUiEvent.post(it) }
        val input = UiHudInput(host.runtime) { acceptsInput(Minecraft.getInstance()) }
        private val renderer = lazy { MinecraftUiRenderer() }
        val views = mutableMapOf<SceneComponentKey, SceneUiPresentation>()

        fun draw(graphics: GuiGraphics, now: Long) {
            val client = Minecraft.getInstance()
            val width = client.window.guiScaledWidth.toFloat()
            val height = client.window.guiScaledHeight.toFloat()
            if (width <= 0f || height <= 0f) return
            val (x, y) = if (acceptsInput(client)) input.currentPointer(width, height) else -1f to -1f
            graphics.flush()
            renderer.value.render(host.frame(width, height, x, y, now))
        }

        override fun close() {
            host.close()
            if (!renderer.isInitialized()) return
            if (RenderSystem.isOnRenderThread()) renderer.value.close()
            else RenderSystem.recordRenderCall { renderer.value.close() }
        }
    }

    private val bindings = linkedSetOf<SceneComponentKey>()
    private val outputs = mutableMapOf<Slot, Output>()
    private val drawn = mutableListOf<Output>()
    private var subscription: EventSubscription? = null
    private var visibility: EventSubscription? = null
    private var dirty = false
    private var inputEnabled = false

    override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
        if (state == ComponentActivity.ACTIVE) {
            bindings.add(binding)
            if (subscription == null) subscription = binding.owner.scene.onChanged.register { event ->
                if (event is SceneChangedEvent.Hierarchy || event is SceneChangedEvent.Component &&
                    event.change !is ComponentChange.Properties
                ) dirty = true
            }
        } else {
            bindings.remove(binding)
            for (output in outputs.values) output.views.remove(binding)?.close()
            if (bindings.isEmpty()) {
                subscription?.close()
                subscription = null
                visibility?.close()
                visibility = null
                drawn.clear()
                outputs.values.forEach(Output::close)
                outputs.clear()
            }
        }
        dirty = true
    }

    override fun onValueChanged(binding: SceneComponentKey, value: Any) {
        dirty = true
    }

    private fun reconcile() {
        if (!dirty) return
        dirty = false
        if (bindings.isNotEmpty() && visibility == null) {
            visibility = HudLayerRegistry.onVisibilityChanged.register { dirty = true }
        }
        val remaining = outputs.values.associateWith { it.views.keys.toMutableSet() }
        for (binding in bindings) {
            val projection = binding.value as? ScreenProjection ?: continue
            val owner = binding.owner
            if (!owner.isVisible || projection.audience != SurfaceAudience.OWNER || owner.hasEnabledComponent<UiMarker>()) continue
            val id = projection.hudId
            if (HudLayerRegistry.isHidden(id)) continue
            val source = projection.resolveSurface() ?: continue
            val name = projection.hudLayer?.takeIf(String::isNotBlank)
            val layer = if (name == null) null else runCatching { VanillaHudLayers.parse(name) }.getOrNull() ?: continue
            val slot = Slot(layer, if (layer == null) HudPlacement.AFTER else projection.placement)
            val output = outputs.getOrPut(slot, ::Output)
            val view = output.host.show(id.toString(), source, projection.layer, projection.interactive)
            output.views.put(binding, view)?.takeIf { it !== view }?.close()
            remaining[output]?.remove(binding)
        }
        for ((output, stale) in remaining) for (binding in stale) output.views.remove(binding)?.close()
        outputs.values.removeIf { output ->
            if (output.views.isNotEmpty()) return@removeIf false
            drawn.remove(output)
            output.close()
            true
        }
    }

    fun beginFrame(client: Minecraft) {
        val enabled = acceptsInput(client)
        if (inputEnabled && !enabled) outputs.values.toList().forEach { it.input.cancel() }
        inputEnabled = enabled
        drawn.clear()
    }

    internal fun output(layer: ResourceLocation?, placement: HudPlacement): Output? {
        reconcile()
        return outputs[Slot(layer, placement)]
    }

    fun render(graphics: GuiGraphics, layer: ResourceLocation?, placement: HudPlacement, now: Long) {
        val output = output(layer, placement) ?: return
        if (output in drawn) return
        output.draw(graphics, now)
        drawn.add(output)
    }

    private inline fun dispatch(action: (UiHudInput) -> Boolean): Boolean {
        for (output in drawn.asReversed()) if (action(output.input)) return true
        return false
    }

    fun mouseMoved(x: Float, y: Float) = dispatch { it.mouseMoved(x, y) }

    fun mousePressed(x: Float, y: Float, button: Int, action: Int): Boolean {
        val captured = drawn.lastOrNull { it.input.captured(button) }
        if (action == GLFW.GLFW_RELEASE && captured != null) {
            captured.input.mousePressed(x, y, button, action)
            return true
        }
        return dispatch { it.mousePressed(x, y, button, action) }
    }

    fun mouseScrolled(x: Float, y: Float, dx: Double, dy: Double) = dispatch { it.mouseScrolled(x, y, dx, dy) }
    fun keyPressed(key: Int, scan: Int, action: Int, mods: Int) = dispatch { it.keyPressed(key, scan, action, mods) }
    fun charTyped(code: Int, mods: Int) = dispatch { it.charTyped(code, mods) }

    companion object {
        private fun acceptsInput(client: Minecraft) = client.screen == null && !client.mouseHandler.isMouseGrabbed

        fun current(): SceneUiHud? {
            val client = Minecraft.getInstance()
            val player = client.player?.takeIf { !it.isRemoved && it.level() === client.level } ?: return null
            val context = player.sceneObjectOrNull?.scene?.context as? ClientSceneContext ?: return null
            if (context.hostEntity !== player) return null
            return context.systemFor(ScreenProjection::class) as? SceneUiHud
        }
    }
}
