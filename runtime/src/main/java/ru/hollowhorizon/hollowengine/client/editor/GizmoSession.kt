package ru.hollowhorizon.hollowengine.client.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope

interface GizmoTarget {
    val values: GizmoTransformValues

    /** Whether [mode] may move it now: a part with no turn of its own, or a value the timeline drives, says no. */
    fun canEdit(mode: GizmoEditMode): Boolean = true

    /** Writes [values], of which only [mode]'s part has changed. */
    fun place(values: GizmoTransformValues, mode: GizmoEditMode)

    /** Back to how it was when this target was made. */
    fun restore()

    /** Whether it has a place to rest at, which Alt+G, R and S put it back to. */
    val canReset: Boolean get() = false

    /** Puts [mode]'s part where it rests; false when that part has no such place. */
    fun reset(mode: GizmoEditMode): Boolean = false

    /** A drag, a keyboard transform or a reset starts: everything until [endEdit] goes back in one step. */
    fun beginEdit()

    fun endEdit()
}

/**
 * One gizmo over one view (the world's or an offscreen viewport preview's): standard transform handles,
 * extensible custom [tools], component-level handles via [SceneGizmoHost] / [ComponentGizmoRegistry],
 * pointer dragging, keyboard transforms, and transform resets.
 */
class GizmoSession(val projector: GizmoProjector, snapping: GizmoSnapping = GizmoSnapping.WORLD) {
    val geometry = GizmoGeometry(projector)
    val manipulator = GizmoManipulator(projector, snapping)

    /** Custom viewport or editor tools rendered and hit-tested alongside transform handles. */
    val tools: MutableList<GizmoTool> = ArrayList()

    /** The standard transform handle under the pointer, for the view to redraw by. */
    var hovered by mutableStateOf<GizmoHandleId?>(null)
        private set

    /** The custom/component handle ID under the pointer, for the view to redraw by. */
    var hoveredCustom by mutableStateOf<String?>(null)
        private set

    /** The standard handle being dragged, if one is. */
    var drag by mutableStateOf<GizmoDrag?>(null)
        private set

    /** The custom handle being dragged, if one is. */
    var customDrag by mutableStateOf<CustomGizmoDrag?>(null)
        private set

    /** The transform from the keyboard under way, if one is. */
    var keyboard by mutableStateOf<GizmoKeyboardTransform?>(null)
        private set

    private val interactionChanges = ChangeSignal()

    /** Combined revision of pointer/keyboard interaction and shared [GizmoSettings], for draw keys. */
    val drawRevision: Long get() = ChangeSignal.combine(interactionChanges, GizmoSettings.changes)

    private var held: GizmoTarget? = null

    /** How far the pointer of a keyboard transform was moved by wrapping around the view, added back to it. */
    private var shiftX = 0f
    private var shiftY = 0f

    /** Whether any drag or keyboard transform holds the target. */
    val isBusy: Boolean get() = drag != null || customDrag != null || keyboard != null

    fun handles(target: GizmoTarget?): List<GizmoHandle> {
        if (target == null) return emptyList()
        val modes = GizmoSettings.modes.filterTo(HashSet(), target::canEdit)
        if (modes.isEmpty()) return emptyList()
        val values = target.values
        return geometry.buildHandles(values.translation, values.rotation, modes)
    }

    /** Builds all custom guides and interactive handles from [tools] and optional [sceneHost]. */
    fun customFrame(sceneHost: SceneGizmoHost? = null): CustomGizmoFrame {
        val hasComponentHost = sceneHost != null && sceneHost.showComponentHandles && sceneHost.selectedNode != null
        if (tools.isEmpty() && !hasComponentHost) return CustomGizmoFrame.EMPTY
        val builder = GizmoBuilder(projector, manipulator.snapping)
        for (tool in tools) tool.build(builder)
        if (hasComponentHost) ComponentGizmoRegistry.build(builder, checkNotNull(sceneHost))
        return builder.build()
    }

    fun handleAt(target: GizmoTarget?, x: Float, y: Float): GizmoHandle? = GizmoPicker.pick(handles(target), x, y)

    /** Returns true if either a custom/component handle or a standard transform handle sits under ([x], [y]). */
    fun hasHandleAt(target: GizmoTarget?, x: Float, y: Float, sceneHost: SceneGizmoHost? = null): Boolean =
        GizmoPicker.pickCustom(customFrame(sceneHost).handles, x, y) != null || handleAt(target, x, y) != null

    fun hover(target: GizmoTarget?, x: Float, y: Float, sceneHost: SceneGizmoHost? = null) {
        if (isBusy) return
        val prevHovered = hovered
        val prevCustom = hoveredCustom
        val custom = GizmoPicker.pickCustom(customFrame(sceneHost).handles, x, y)
        if (custom != null) {
            hoveredCustom = custom.id
            hovered = null
        } else {
            hoveredCustom = null
            hovered = handleAt(target, x, y)?.id
        }
        if (hovered != prevHovered || hoveredCustom != prevCustom) interactionChanges.markChanged()
    }

    fun clearHover() {
        if (hovered == null && hoveredCustom == null) return
        hovered = null
        hoveredCustom = null
        interactionChanges.markChanged()
    }

    /**
     * A button pressed at ([x], [y]). During a keyboard transform it ends it (the right button puts things back);
     * otherwise the left one grabs the custom/component or transform handle under it. True when the press was taken.
     */
    fun press(
        target: GizmoTarget?,
        x: Float,
        y: Float,
        button: Int,
        sceneHost: SceneGizmoHost? = null,
    ): Boolean {
        keyboard?.let { return finish(it.click(button)) }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false
        val customHandle = GizmoPicker.pickCustom(customFrame(sceneHost).handles, x, y)
        if (customHandle != null) {
            val started = customHandle.beginDrag(projector, x, y)
            if (started != null) {
                customDrag = started
                interactionChanges.markChanged()
                return true
            }
        }
        if (target == null) return false
        val handle = handleAt(target, x, y) ?: return false
        held = target
        target.beginEdit()
        drag = manipulator.begin(handle, target.values, x, y)
        interactionChanges.markChanged()
        return true
    }

    /** The dragged handle follows the pointer; false when nothing is dragged. */
    fun dragTo(x: Float, y: Float, modifiers: Int): Boolean {
        customDrag?.let { active ->
            val moved = active.update(projector, manipulator.snapping, x, y, modifiers)
            if (moved) interactionChanges.markChanged()
            return moved
        }
        val activeDrag = drag ?: return false
        val target = held ?: return false
        manipulator.update(activeDrag, x, y, modifiers)?.let {
            target.place(it, activeDrag.handleId.editMode)
            interactionChanges.markChanged()
        }
        return true
    }

    fun release(): Boolean {
        customDrag?.let { active ->
            customDrag = null
            active.end()
            interactionChanges.markChanged()
            return true
        }
        if (drag == null) return false
        drag = null
        held?.endEdit()
        held = null
        interactionChanges.markChanged()
        return true
    }

    /** The pointer moved while a keyboard transform runs; false when none does. */
    fun moveTo(x: Float, y: Float, modifiers: Int): Boolean {
        val transform = keyboard ?: return false
        transform.update(x + shiftX, y + shiftY, modifiers)?.let { held?.place(it, transform.mode) }
        interactionChanges.markChanged()
        return true
    }

    /** The pointer of a keyboard transform was wrapped around the view by ([dx], [dy]); it goes on from where it was. */
    fun shiftPointer(dx: Float, dy: Float) {
        if (keyboard == null) return
        shiftX += dx
        shiftY += dy
        interactionChanges.markChanged()
    }

    /**
     * A key with the pointer at ([x], [y]): cancels a custom drag on Escape, updates a keyboard transform,
     * or starts a transform/reset on [target]. True when the gizmo took it.
     */
    fun key(target: GizmoTarget?, key: Int, modifiers: Int, x: Float, y: Float): Boolean {
        customDrag?.let { active ->
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                customDrag = null
                active.cancel()
                interactionChanges.markChanged()
                return true
            }
            return false
        }
        keyboard?.let { transform ->
            val mode = GizmoKeyboardTransform.modeFor(key, modifiers)
            if (mode != null && mode != transform.mode) {
                val held = held ?: return false
                if (!held.canEdit(mode)) return true
                held.restore()
                shiftX = 0f
                shiftY = 0f
                keyboard = GizmoKeyboardTransform(mode, transform.start, x, y, projector, geometry, manipulator)
                interactionChanges.markChanged()
                return true
            }
            val result = transform.key(key, modifiers)
            if (result == GizmoKeyResult.CHANGED) {
                held?.restore()
                moveTo(x, y, modifiers)
            }
            return finish(result) || result == GizmoKeyResult.CHANGED
        }
        if (drag != null) {
            if (key != GLFW.GLFW_KEY_ESCAPE) return false
            cancel()
            return true
        }
        if (HollowKeys.ORIENTATION.matches(key, modifiers)) {
            GizmoSettings.nextOrientation()
            return true
        }
        if (target == null) return false
        resetMode(key, modifiers)?.let { mode -> return reset(target, mode) }
        val mode = GizmoKeyboardTransform.modeFor(key, modifiers) ?: return false
        if (!target.canEdit(mode)) return true
        held = target
        shiftX = 0f
        shiftY = 0f
        target.beginEdit()
        keyboard = GizmoKeyboardTransform(mode, target.values, x, y, projector, geometry, manipulator)
        interactionChanges.markChanged()
        return true
    }

    /** Ends whatever is under way where it got to; for when the view moves on to another target. */
    fun settle() {
        if (keyboard != null) finish(GizmoKeyResult.CONFIRMED)
        release()
        clearHover()
    }

    /** Cancels the current gesture, including ordinary pointer drags. */
    fun cancel() {
        if (keyboard != null) finish(GizmoKeyResult.CANCELLED)
        customDrag?.let { active ->
            customDrag = null
            active.cancel()
            interactionChanges.markChanged()
        }
        if (drag != null) held?.restore()
        release()
        clearHover()
    }

    /** Renders custom guides, transform handles (or active keyboard guide), and custom/component handles. */
    fun draw(scope: UiCanvasDrawScope, target: GizmoTarget?, sceneHost: SceneGizmoHost? = null) {
        val custom = customFrame(sceneHost)
        GizmoRenderer.drawGuides(scope, custom.guides)
        keyboard?.let { transform ->
            transform.draw(scope)
            return
        }
        drag?.let { GizmoRenderer.drawRotationSector(scope, geometry, projector, it) }
        GizmoRenderer.drawHandles(scope, handles(target), hovered, drag?.handleId)
        GizmoRenderer.drawCustomHandles(scope, custom.handles, hoveredCustom, customDrag?.handleId)
    }

    /** Screen-space readout for the currently dragged custom or standard handle, or null when idle. */
    fun readout(): GizmoReadout? {
        customDrag?.let { return it.readout(projector) }
        val activeDrag = drag ?: return null
        val screen = projector.project(activeDrag.origin).takeIf { it.onScreen } ?: return null
        return GizmoReadout(screen.x, screen.y, formatGizmoNumber(activeDrag.labelValue))
    }

    private fun reset(target: GizmoTarget, mode: GizmoEditMode): Boolean {
        if (!target.canReset) return false
        if (!target.canEdit(mode)) return true
        target.beginEdit()
        val done = target.reset(mode)
        target.endEdit()
        if (done) interactionChanges.markChanged()
        return done
    }

    private fun finish(result: GizmoKeyResult): Boolean {
        if (keyboard == null) return false
        when (result) {
            GizmoKeyResult.CONFIRMED -> Unit
            GizmoKeyResult.CANCELLED -> held?.restore()
            else -> return false
        }
        keyboard = null
        held?.endEdit()
        held = null
        interactionChanges.markChanged()
        return true
    }

    private fun resetMode(key: Int, modifiers: Int): GizmoEditMode? = when {
        HollowKeys.RESET_LOCATION.matches(key, modifiers) -> GizmoEditMode.TRANSLATE
        HollowKeys.RESET_ROTATION.matches(key, modifiers) -> GizmoEditMode.ROTATE
        HollowKeys.RESET_SCALE.matches(key, modifiers) -> GizmoEditMode.SCALE
        else -> null
    }
}
