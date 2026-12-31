package ru.hollowhorizon.hollowengine.client.ui.panels

import androidx.compose.runtime.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.render.UiPanelView
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiEvent
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.common.ui.UiPanelDefinition
import ru.hollowhorizon.hollowengine.common.ui.UiPanelScope
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelEventPacket
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface

/** One independent composition, input session and texture for either kind of panel. */
internal class UiPanelInstance private constructor(
    val size: SurfaceResolution,
    private val scale: Int,
    private val definition: UiPanelDefinition?,
    private val source: UiSurface?,
    onEvent: (SceneUiEvent) -> Unit,
) : AutoCloseable {
    private val script = if (definition != null) HollowUiSurface() else null
    private val host = if (source != null) SceneUiHost(onEvent) else null
    private val runtime = script?.runtime ?: requireNotNull(host).runtime
    private val keyboard = definition?.keyboard ?: true
    private var texture: UiPanelTexture? = null
    private var projected: UiPanelTexture? = null
    private var lastFrame: HollowUiFrame? = null
    private var needsView = false
    private var redraw = false
    private var closed = false
    private val cadence = PanelCadence()
    private var isHovered by mutableStateOf(false)

    constructor(definition: UiPanelDefinition, entity: Entity) :
        this(SurfaceResolution(definition.width, definition.height), 2, definition, null, {}) {
        val scope = object : UiPanelScope {
            override val entity = entity
            override val isHovered get() = this@UiPanelInstance.isHovered
            override fun send(payload: CompoundTag) {
                UiPanelEventPacket(entity.id, definition.id.toString(), payload).send()
            }
        }
        requireNotNull(script).setContent { definition.content(scope) }
    }

    constructor(
        source: UiSurface, size: SurfaceResolution, scale: Int, id: String, interactive: Boolean,
        onEvent: (SceneUiEvent) -> Unit,
    ) : this(size, scale, null, source, onEvent) {
        requireNotNull(host).show(id, source, interactive = interactive)
    }

    var worldPlacement: Matrix4f? = null
    var origin = Vec3.ZERO
    var seenFrame = Long.MIN_VALUE
    var reach = 5f
    var interactive = true
    var doubleSided = false
    private var pointerX = -1f
    private var pointerY = -1f
    private var activeButton: Int? = null
    val captured get() = activeButton != null
    private fun invalidate() { cadence.invalidate() }

    /** Whether text the player types goes to the panel. */
    private val isTyping: Boolean get() = runtime.isAnyFocused

    /** Points the player at [x], [y] of the panel, in its pixels, or nowhere when null. */
    fun point(at: Pair<Float, Float>?) {
        val hovered = at != null
        if (isHovered != hovered || at != null && (at.first != pointerX || at.second != pointerY)) {
            isHovered = hovered
            invalidate()
        }
        if (at == null) {
            activeButton = null
            runtime.releaseSubtree()
            pointerX = -1f
            pointerY = -1f
            return
        }
        val (x, y) = at
        val button = activeButton
        if (button != null && (x != pointerX || y != pointerY)) {
            runtime.mouseDragged(x, y, button, x - pointerX, y - pointerY, 0)
        }
        pointerX = x
        pointerY = y
    }

    fun press(button: Int): Boolean {
        if (!isHovered) return false
        invalidate()
        activeButton = button
        runtime.mouseClicked(pointerX, pointerY, button, 0)
        if (!keyboard && isTyping) runtime.unfocus()
        return true
    }

    fun release(button: Int): Boolean {
        if (activeButton != button) return false
        invalidate()
        activeButton = null
        runtime.mouseReleased(pointerX, pointerY, button, 0)
        return true
    }

    fun scroll(scrollX: Double, scrollY: Double): Boolean {
        if (!isHovered) return false
        invalidate()
        runtime.mouseScrolled(pointerX, pointerY, scrollX.toFloat(), scrollY.toFloat(), 0)
        return true
    }

    /** Takes a key while the player types into the panel, when it takes keys at all; Escape stops typing. */
    fun key(key: Int, scanCode: Int, action: Int, modifiers: Int): Boolean {
        if (!keyboard || !isTyping) return false
        if (action != GLFW.GLFW_PRESS && action != GLFW.GLFW_REPEAT) return true
        invalidate()
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            runtime.unfocus()
            return true
        }
        runtime.keyPressed(key, scanCode, modifiers, repeat = action == GLFW.GLFW_REPEAT)
        return true
    }

    fun char(codePoint: Int, modifiers: Int): Boolean {
        if (!keyboard || !isTyping) return false
        invalidate()
        runtime.charTyped(codePoint.toChar(), modifiers)
        return true
    }


    fun render(frameId: Long, now: Long, view: UiPanelView? = null): ResourceLocation? {
        if (closed || !UiPanelTexture.supported(size, scale)) return null
        val rate = definition?.frameRate?.toFloat() ?: source?.refreshRate
        if (cadence.due(frameId, now, rate)) {
            val width = size.width.toFloat()
            val height = size.height.toFloat()
            if (definition?.rebuildEveryFrame == true) script?.advanceFrameTime(now)
            val frame = script?.frame(width, height, pointerX, pointerY, now)
                ?: requireNotNull(host).frame(width, height, pointerX, pointerY, now)
            if (closed) return null
            lastFrame = frame
            redraw = true
            needsView = frame.nodes.any { node ->
                val style = node.resolvedSnapshot
                style.backdropFilter.requiresLayer || style.background is UiPaint.Shader ||
                    style.filter.effects.any { it is UiFilterEffect.Shader }
            }
        }
        val frame = lastFrame ?: return null
        if (view != null && needsView) {
            val output = projected ?: UiPanelTexture().also { projected = it }
            output.draw(frame, size, scale, definition?.background, view)
            return output.location
        }
        if (redraw) {
            val output = texture ?: UiPanelTexture().also { texture = it }
            output.draw(frame, size, scale, definition?.background)
            redraw = false
        }
        return texture?.location
    }

    fun resetTexture() {
        texture?.let(UiPanelTexture::retire)
        texture = null
        projected?.let(UiPanelTexture::retire)
        projected = null
        lastFrame = null
        cadence.invalidate()
    }

    override fun close() {
        if (closed) return
        closed = true
        runtime.releaseSubtree()
        script?.close()
        host?.close()
        resetTexture()
    }
}

internal class PanelCadence {
    private var frame: Long? = null
    private var drawnAt: Long? = null

    fun invalidate() { drawnAt = null }

    fun due(id: Long, now: Long, rate: Float?): Boolean {
        if (frame == id) return false
        frame = id
        val last = drawnAt
        if (last != null && rate != null && rate.isFinite() && rate > 0f &&
            now >= last && now - last < 1_000_000_000.0 / rate
        ) return false
        drawnAt = now
        return true
    }
}
