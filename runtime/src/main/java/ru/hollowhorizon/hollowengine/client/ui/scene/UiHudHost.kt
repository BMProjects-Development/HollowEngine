package ru.hollowhorizon.hollowengine.client.ui.scene

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import org.joml.Matrix4fc
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentSystem
import ru.hollowhorizon.hollowengine.client.ui.UiHudInput
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.client.ui.script.UiOverlaySession
import ru.hollowhorizon.hollowengine.client.ui.script.UiScriptOverlays
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.OverlayAnchor
import ru.hollowhorizon.hollowengine.common.ui.ScreenLevel
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.scene.*

/** A viewport combines the active bindings of all observed scenes at each HUD insertion point. */
internal class UiHudHost(private val localViewport: Boolean = false) : SceneComponentSystem {
    private data class Slot(
        val layer: ResourceLocation? = null,
        val placement: HudPlacement = HudPlacement.AFTER,
        val screenLevel: ScreenLevel? = null,
    )

    internal class Output(val screenLevel: ScreenLevel?) : AutoCloseable {
        val host = SceneUiHost { event ->
            val binding = views.entries.firstOrNull { it.value.id == event.presentation }?.key
            (binding?.value as? ScreenProjection)?.let { routeSceneUiEvent(it, event) }
        }
        val input = UiHudInput(host.runtime) { (Minecraft.getInstance().screen == null) == (screenLevel == null) }
        var scripts: List<UiOverlaySession> = emptyList()
            set(value) {
                field = value
                host.setOverlays(value)
            }
        private val renderer = lazy { MinecraftUiRenderer() }
        val views = mutableMapOf<SceneComponentKey, SceneUiPresentation>()

        fun draw(graphics: GuiGraphics, now: Long) {
            val client = Minecraft.getInstance()
            val width = client.window.guiScaledWidth.toFloat()
            val height = client.window.guiScaledHeight.toFloat()
            if (width <= 0f || height <= 0f) return
            host.sceneInput = client.screen == null
            val pointer = input.currentPointer(width, height)
            val (x, y) = when {
                !accepts(client.screen, pointer.first, pointer.second) -> -1f to -1f
                client.mouseHandler.isMouseGrabbed -> width / 2f to height / 2f
                else -> pointer
            }
            graphics.flush()
            renderer.value.render(host.frame(width, height, x, y, now))
        }

        fun accepts(screen: Screen?, x: Float?, y: Float?): Boolean {
            if (screen == null) return screenLevel == null
            if (screenLevel == null) return false
            if (screenLevel != ScreenLevel.BACKGROUND) return true
            if (x == null || y == null || screen.getChildAt(x.toDouble(), y.toDouble()).isPresent) return false
            return screen !is AbstractContainerScreen<*> || x < screen.leftPos || x >= screen.leftPos + screen.imageWidth || y < screen.topPos || y >= screen.topPos + screen.imageHeight
        }

        fun prepare(client: Minecraft, camera: HudCamera) {
            val width = client.window.guiScaledWidth.toFloat()
            val height = client.window.guiScaledHeight.toFloat()
            for ((binding, view) in views) {
                val projection = binding.value as? ScreenProjection ?: continue
                val next = if (width > 0 && height > 0 && !client.options.hideGui) placement(
                    client,
                    camera,
                    projection,
                    view.source,
                    width,
                    height
                ) else null
                view.place(next, projection.hiddenLayers)
            }
        }

        private fun placement(
            client: Minecraft, camera: HudCamera, projection: ScreenProjection, source: UiSurface,
            width: Float, height: Float,
        ): HudPlacementFrame? {
            val node = projection.sceneObject ?: return null
            val marker = node.componentOfType<UiMarker>()
            val influence = projection.influence
            if (marker == null && influence == ViewInfluence.Unrestricted) return full
            val target = if (marker == null) node else marker.resolveTarget() ?: return null
            val point = target.worldPoint()
            val viewer = client.cameraEntity ?: return null
            val clip = if (marker != null || influence.requireInView) camera.clip(point) else null
            val opacity = influence.visibility(viewer, camera.origin, point) {
                clip != null && HudCamera.inside(clip)
            }
            if (opacity <= 0f) return null
            if (marker == null) return HudPlacementFrame(opacity = opacity)
            val rect = HudCamera.marker(
                clip ?: return null,
                width,
                height,
                source.resolution ?: return null,
                marker.clampToEdge,
                marker.edgeInset
            ) ?: return null
            return HudPlacementFrame(rect, opacity)
        }

        override fun close() {
            host.close()
            if (!renderer.isInitialized()) return
            if (RenderSystem.isOnRenderThread()) renderer.value.close()
            else RenderSystem.recordRenderCall { renderer.value.close() }
        }
    }

    private val hudCamera = HudCamera()
    private val bindings = linkedSetOf<SceneComponentKey>()
    private val observed = mutableSetOf<SceneComponentKey>()
    private val outputs = mutableMapOf<Slot, Output>()
    private val drawn = mutableListOf<Output>()
    private val subscriptions = mutableMapOf<Scene, EventSubscription>()
    private var viewer: Player? = null
    private var visibility: EventSubscription? = null
    private var dirty = false
    private var activeScreen: Screen? = null
    private var mouseGrabbed = false
    private var foreground: UiHudInput? = null
    private var presented = false
    private var wantsCursor = false
    private var restoreGrab = false
    private var freeCursor = false

    fun present(input: UiHudInput, interactive: Boolean, free: Boolean) {
        if (free) wantsCursor = true
        if (!interactive) return
        if (foreground !== input) foreground?.cancel()
        foreground = input
        presented = true
    }

    fun detach(input: UiHudInput) {
        if (foreground === input) {
            input.cancel()
            foreground = null
        }
    }

    fun allowMouseGrab(): Boolean {
        if (!freeCursor) return true
        restoreGrab = true
        return false
    }

    fun finishFrame(client: Minecraft) {
        if (!presented) foreground?.let(::detach)
        freeCursor = wantsCursor && client.screen == null && client.level != null
        val mouse = client.mouseHandler
        if (freeCursor && mouse.isMouseGrabbed) {
            restoreGrab = true
            mouse.releaseMouse()
        } else if (!freeCursor && restoreGrab) {
            if (client.screen == null && client.level != null && !mouse.isMouseGrabbed) {
                if (!client.isWindowActive) return
                mouse.grabMouse()
            }
            restoreGrab = false
        }
    }
    val overlays = UiScriptOverlays { removed ->
        dirty = true
        if (removed != null) outputs.values.filter { removed in it.scripts }.forEach {
            it.host.runtime.releaseSubtree(removed.rootId)
        }
    }

    /** A referenced surface may arrive after the projection, in a different entity's scene. */
    val sources = object : SceneComponentSystem {
        override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) = observe(binding, state)
        override fun onHostChanged() = this@UiHudHost.onHostChanged()
    }

    override fun onHostChanged() {
        dirty = true
    }

    private fun observe(binding: SceneComponentKey, state: ComponentActivity) {
        val scene = binding.owner.scene
        if (state == ComponentActivity.ACTIVE) {
            observed.add(binding)
            if (scene !in subscriptions) subscriptions[scene] = scene.onChanged.register { event ->
                if (event is SceneChangedEvent.Hierarchy || event is SceneChangedEvent.Activity || event is SceneChangedEvent.Component && event.change !is ComponentChange.Properties) dirty =
                    true
            }
        } else if (observed.remove(binding) && observed.none { it.owner.scene === scene }) {
            subscriptions.remove(scene)?.close()
        }
        dirty = true
    }

    override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
        observe(binding, state)
        if (state == ComponentActivity.ACTIVE) {
            bindings.add(binding)
        } else if (bindings.remove(binding)) {
            for (output in outputs.values) output.views.remove(binding)?.close()
            if (bindings.isEmpty() && overlays.sessions.isEmpty()) releaseEmptyOutputs()
        }
    }

    override fun onValueChanged(binding: SceneComponentKey, value: Any) {
        dirty = true
    }

    private fun reconcile() {
        if (!dirty) return
        dirty = false
        if ((bindings.isNotEmpty() || overlays.sessions.isNotEmpty()) && visibility == null) {
            visibility = HudLayerRegistry.onVisibilityChanged.register { dirty = true }
        }
        val remaining = outputs.values.associateWith { it.views.keys.toMutableSet() }
        for (binding in bindings) {
            val projection = binding.value as? ScreenProjection ?: continue
            val owner = binding.owner
            if (!owner.isVisible) continue
            val entity = owner.scene.extensionOrNull<Entity>()
            if (localViewport) {
                val player = viewer ?: continue
                if (entity == null || entity.isRemoved || entity.level() !== player.level()) continue
                if (entity.sceneObjectOrNull?.scene !== owner.scene) continue
                if (!projection.accepts(entity.uuid, player.uuid)) continue
            } else if (projection.audience != SurfaceAudience.Owner) continue
            val id = projection.hudId
            if (HudLayerRegistry.isHidden(id)) continue
            val source = projection.resolveSurface() ?: continue
            val name = projection.hudLayer?.takeIf(String::isNotBlank)
            val layer = if (name == null) null else runCatching { VanillaHudLayers.parse(name) }.getOrNull() ?: continue
            val slot = Slot(layer, if (layer == null) HudPlacement.AFTER else projection.placement)
            val output = outputs.getOrPut(slot) { Output(null) }
            val view = output.host.show(id.toString(), source, projection.layer, projection.interactive)
            output.views.put(binding, view)?.takeIf { it !== view }?.close()
            remaining[output]?.remove(binding)
        }
        for ((output, stale) in remaining) for (binding in stale) output.views.remove(binding)?.close()
        val scripts = linkedMapOf<Slot, MutableList<UiOverlaySession>>()
        for (session in overlays.sessions) {
            if (HudLayerRegistry.isHidden(session.definition.id)) continue
            val slot = when (val anchor = session.definition.anchorFor(activeScreen?.javaClass)) {
                is OverlayAnchor.HudLayer -> Slot(anchor.layer, anchor.placement)
                is OverlayAnchor.OnScreen -> Slot(screenLevel = anchor.level)
                null -> continue
            }
            scripts.getOrPut(slot, ::ArrayList).add(session)
        }
        for (slot in scripts.keys) outputs.getOrPut(slot) { Output(slot.screenLevel) }
        for ((slot, output) in outputs) output.scripts = scripts[slot].orEmpty()
        releaseEmptyOutputs()
    }

    private fun releaseEmptyOutputs() {
        if (bindings.isEmpty() && overlays.sessions.isEmpty()) {
            visibility?.close()
            visibility = null
        }
        outputs.values.removeIf { output ->
            if (output.views.isNotEmpty() || output.scripts.isNotEmpty()) return@removeIf false
            drawn.remove(output)
            output.close()
            true
        }
    }

    /** Evaluate spatial eligibility after poses and before the hand and vanilla HUD passes. */
    fun prepareWorld(client: Minecraft, camera: Camera, projection: Matrix4fc) {
        reconcile()
        if (bindings.isEmpty()) return
        hudCamera.capture(camera.position, camera.rotation(), projection)
        for (output in outputs.values) output.prepare(client, hudCamera)
    }

    fun beginFrame(client: Minecraft) {
        presented = false
        wantsCursor = false
        val player = client.player?.takeIf { !it.isRemoved && it.level() === client.level }
        if (viewer !== player) {
            viewer = player
            dirty = true
        }
        overlays.finishExits()
        updateScreen(client.screen, client.mouseHandler.isMouseGrabbed)
        drawn.clear()
        if (dirty && (viewer == null || bindings.isEmpty())) reconcile()
    }

    private fun updateScreen(screen: Screen?, grabbed: Boolean) {
        if (activeScreen === screen && mouseGrabbed == grabbed) return
        activeScreen = screen
        mouseGrabbed = grabbed
        foreground?.cancel()
        outputs.values.toList().forEach { it.input.cancel() }
        dirty = true
    }

    fun beginScreenFrame() {
        drawn.removeIf { it.screenLevel != null }
    }

    /** Screens can skip background hooks, so catch up lower levels before the requested one. */
    fun renderOnScreen(screen: Screen, level: ScreenLevel, graphics: GuiGraphics, now: Long) {
        updateScreen(screen, Minecraft.getInstance().mouseHandler.isMouseGrabbed)
        reconcile()
        for (current in ScreenLevel.entries) {
            if (current > level) break
            outputs[Slot(screenLevel = current)]?.let { render(it, graphics, now) }
        }
    }

    internal fun output(layer: ResourceLocation?, placement: HudPlacement): Output? {
        reconcile()
        return outputs[Slot(layer, placement)]
    }

    fun render(graphics: GuiGraphics, layer: ResourceLocation?, placement: HudPlacement, now: Long) {
        output(layer, placement)?.let { render(it, graphics, now) }
    }

    private fun render(output: Output, graphics: GuiGraphics, now: Long) {
        if (output in drawn) return
        if (localViewport && !wantsCursor) wantsCursor = output.views.any { (binding, view) ->
            val projection = binding.value as? ScreenProjection
            projection != null && view.visible && projection.cursor.requestsPointer(projection.interactive)
        }
        output.draw(graphics, now)
        drawn.add(output)
    }

    private inline fun dispatch(x: Float? = null, y: Float? = null, action: (UiHudInput) -> Boolean): Boolean {
        val screen = Minecraft.getInstance().screen
        if (screen !== activeScreen) return false
        if (screen == null && foreground?.let(action) == true) return true
        for (output in drawn.asReversed()) {
            if (output.accepts(screen, x, y) && action(output.input)) return true
        }
        return false
    }

    private inline fun pointer(x: Float, y: Float, action: (Float, Float) -> Boolean): Boolean {
        if (!mouseGrabbed) return action(x, y)
        val window = Minecraft.getInstance().window
        return action(window.guiScaledWidth / 2f, window.guiScaledHeight / 2f)
    }

    fun mouseMoved(x: Float, y: Float) = pointer(x, y) { px, py ->
        dispatch(px, py) { it.mouseMoved(px, py) }
    }

    fun mousePressed(x: Float, y: Float, button: Int, action: Int) = pointer(x, y) { px, py ->
        val captured = foreground?.takeIf { it.captured(button) } ?: drawn.lastOrNull { it.input.captured(button) }?.input
        if (action == GLFW.GLFW_RELEASE && captured != null) {
            captured.mousePressed(px, py, button, action)
            true
        } else dispatch(px, py) { it.mousePressed(px, py, button, action) }
    }

    fun mouseScrolled(x: Float, y: Float, dx: Double, dy: Double) = pointer(x, y) { px, py ->
        dispatch(px, py) { it.mouseScrolled(px, py, dx, dy) }
    }

    fun keyPressed(key: Int, scan: Int, action: Int, mods: Int) = dispatch { it.keyPressed(key, scan, action, mods) }
    fun charTyped(code: Int, mods: Int) = dispatch { it.charTyped(code, mods) }

    companion object {
        private val full = HudPlacementFrame()
        val primary = UiHudHost(localViewport = true)
        fun current() =
            primary.takeIf { it.foreground != null || it.bindings.isNotEmpty() || it.overlays.sessions.isNotEmpty() || it.outputs.isNotEmpty() }
    }
}
