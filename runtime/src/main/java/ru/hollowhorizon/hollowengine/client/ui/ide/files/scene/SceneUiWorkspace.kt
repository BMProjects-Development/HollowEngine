package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeGameViewport
import ru.hollowhorizon.hollowengine.client.ui.layout.*
import ru.hollowhorizon.hollowengine.client.ui.style.opacity
import ru.hollowhorizon.hollowengine.client.ui.widgets.DoubleClickTracker
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneScreen
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.*

internal enum class SurfaceMode {
    WORLD, UI, RESULT, VIEW;

    val spatial get() = this == WORLD || this == VIEW
}

/** Logical pixels of the visible canvas, preserving the requested frame aspect as the dock resizes. */
internal fun SurfaceResolution.fitInside(bounds: UiRect): SurfaceResolution {
    val scale = min(bounds.width / width, bounds.height / height)
    return SurfaceResolution((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

internal data class SurfaceView(
    val size: SurfaceResolution, val scale: Float, val x: Float, val y: Float,
    val aspect: SurfaceResolution? = null,
) {
    val rect get() = UiRect(x, y, size.width * scale, size.height * scale)
    val renderBounds get() = UiRect(0f, 0f, size.width.toFloat(), size.height.toFloat())
    fun local(px: Float, py: Float) = UiVec3((px - x) / scale, (py - y) / scale)
    fun visibleWindow(bounds: UiRect) = UiRect(-x / scale, -y / scale, bounds.width / scale, bounds.height / scale)
    fun canvas(point: UiVec3) = UiVec3(x + point.x * scale, y + point.y * scale)
}

internal class EditorSurfaceFrame(
    val frame: HollowUiFrame,
    val view: SurfaceView,
    val layouts: Map<SceneAddress, UiLayoutNode>,
    val parent: UiLayoutNode?,
) {
    fun parentOf(node: SceneObject): UiLayoutNode? = layouts[node.parent?.address] ?: parent

    private val addresses = layouts.entries.associate { it.value.node to it.key }

    fun pick(point: UiVec3, below: SceneAddress? = null): SceneAddress? {
        val x = point.x
        val y = point.y
        if (x < 0 || y < 0 || x >= view.size.width || y >= view.size.height) return null
        var first: SceneAddress? = null
        var passed = below == null
        return UiHitTester().findTopmost(
            frame.root, null, frame.layout, x, y,
            skipSubtree = { it.resolvedSnapshot.opacity <= 0f },
            includePassive = true,
        ) { node, item ->
            val address = addresses[node] ?: return@findTopmost null
            if (item === parent || !item.inputContains(x, y)) return@findTopmost null
            if (passed) return@findTopmost address
            if (first == null) first = address
            if (address == below) passed = true
            null
        } ?: first
    }
}

/** Only preview nodes are mounted. All edits and selections use the corresponding authored address. */
internal class SceneUiWorkspace(private val state: SceneEditorState) {
    var mode by mutableStateOf(SurfaceMode.WORLD)
        private set
    var surfaces by mutableStateOf(emptyList<SceneAddress>())
        private set
    var address by mutableStateOf<SceneAddress?>(null)
        private set
    var current by mutableStateOf<EditorSurfaceFrame?>(null)
        private set
    var viewport = UiRect.Zero
    var scaling by mutableStateOf(false)
    private var orbitEnabled by mutableStateOf(false)
    var orbit: Boolean
        get() = orbitEnabled && state.selectedAddress?.let(state.vfxDocument::node)
            ?.config<UiSceneView>()?.let { it.refAddress("camera") == null } == true
        set(value) { orbitEnabled = value }
    var checker by mutableStateOf(true)
    private val worldBackground get() = state.animations.embedded?.previewWorldBackground != false
    val showsStage get() = state.animations.hasPrimary && when (mode) {
        SurfaceMode.WORLD -> true
        SurfaceMode.VIEW -> false
        SurfaceMode.UI -> worldBackground && !checker
        SurfaceMode.RESULT -> worldBackground
    }
    var snapping by mutableStateOf(true)
    var keep by mutableStateOf(false)
    var targeting by mutableStateOf(false)
    var warning by mutableStateOf<String?>(null)
    var manual by mutableStateOf<SurfaceResolution?>(null)
    var viewportSize by mutableStateOf(false)
    var pan = UiVec3.Zero
    private data class CanvasView(val pan: UiVec3, val zoom: Float)
    private val canvases = mutableMapOf<Pair<SurfaceMode, SceneAddress?>, CanvasView>()
    private val zoomSpring = SpringZoom(1f, 0.05f, 64f, ModelZoomPerNotch)
    private var zoomOrigin = UiVec3.Zero
    var zoom: Float
        get() = zoomSpring.value
        set(value) = zoomSpring.snapTo(value)
    val hoverRadius = SpringFloat(SurfaceKnob.RADIUS)
    var bounds = UiRect.Zero
    var pointer = UiVec3(Float.NaN, Float.NaN)
    private var revision = -1
    private var widgets = emptyList<Pair<SceneAddress, SceneObject>>()
    private var indexedRoot: SceneObject? = null
    private var host: SceneUiHost? = null
    private var screen: SceneScreen? = null
    val runtime get() = host?.runtime
    val edits = SurfaceEdits(state)
    private val clicks = DoubleClickTracker()
    private var cameraButton: Int? = null
    val navigatesStage get() = mode == SurfaceMode.RESULT && showsStage && screen?.interactive != true
    private var clickTarget: SceneAddress? = null
    private var lastClick: UiVec3? = null
    var textEdit by mutableStateOf<TextFieldState?>(null)
        private set
    private var editing: SceneAddress? = null

    fun finishText(commit: Boolean) {
        val draft = textEdit ?: return
        val node = editing?.let(state.vfxDocument::node)
        textEdit = null
        editing = null
        if (!commit || node == null || state.prefabDocument.readOnly) return
        val id = node.configEntry<UiWidget>()?.key ?: return
        val current = state.config(node, id) ?: return
        val next = when (current.type.type) {
            UiText::class -> current.with(UiText::text, draft.text)
            UiButton::class -> current.with(UiButton::label, draft.text)
            else -> return
        }
        edits.change(node, id, next)
    }

    private fun beginText(address: SceneAddress): Boolean {
        val node = state.vfxDocument.node(address) ?: return false
        val id = node.configEntry<UiWidget>()?.key ?: return false
        val shown = state.config(node, id)?.takeIf { it.complete } ?: return false
        val value = when (shown.type.type) {
            UiText::class -> shown[UiText::text]
            UiButton::class -> shown[UiButton::label]
            else -> return false
        }
        editing = address
        textEdit = TextFieldState(initialText = value, multiline = shown.isType<UiText>()).also { it.selectAll() }
        return true
    }

    var gesture: SurfaceGesture? = null
        private set
    private var panning: UiVec3? = null

    fun fit() {
        pan = UiVec3.Zero
        zoom = 1f
    }

    fun actual() {
        val scale = current?.view?.scale ?: return
        pan = UiVec3.Zero
        zoom /= scale
    }

    fun focusSelected() {
        val frame = current ?: return
        val rect = frame.layouts[state.selectedAddress]?.shownRect()
        if (navigatesStage || rect == null) {
            if (showsStage) state.frameSelection()
            return
        }
        if (rect.width <= 0f || rect.height <= 0f) return
        val ratio = min(bounds.width / rect.width, bounds.height / rect.height)
        val scale = min(max(frame.view.scale, 1f), ratio * 0.75f)
        zoom *= scale / frame.view.scale
        pan = UiVec3((frame.view.size.width * 0.5f - rect.x - rect.width * 0.5f) * scale,
            (frame.view.size.height * 0.5f - rect.y - rect.height * 0.5f) * scale)
    }

    private fun viewOf(node: SceneObject): SceneObject? =
        if (node.hasType<UiSceneView>(true)) node else node.spatialBoundary?.takeIf { it.hasType<UiSceneView>(true) }

    val selectedView get() = viewOf(state.selectedAddress?.let(state.vfxDocument::node) ?: state.root)

    var viewAddress by mutableStateOf<SceneAddress?>(null)
        private set

    fun switch(next: SurfaceMode, surface: SceneAddress? = address, view: SceneObject? = selectedView) {
        if (next == SurfaceMode.VIEW && view == null) return
        val target = if (next == SurfaceMode.VIEW) view?.address else null
        if (next == mode && surface == address && viewAddress == target) return
        finishText(true)
        state.gizmo.settle()
        cancel()
        if (mode != next || viewAddress != target) state.changeView(target)
        viewAddress = target
        if (!mode.spatial) canvases[mode to address] = CanvasView(pan, zoom)
        if (mode == SurfaceMode.RESULT) state.preview.invalidateSource()
        state.preview.runsScripts = next == SurfaceMode.RESULT
        closeHost()
        current = null
        indexedRoot = null
        widgets = emptyList()
        warning = null
        if (!next.spatial) {
            val saved = canvases[next to surface]
            pan = saved?.pan ?: UiVec3.Zero
            zoom = saved?.zoom ?: 1f
        }
        address = surface
        mode = next
    }

    fun select(next: SceneAddress?): Boolean {
        if (next?.isExternal == true) {
            if (!mode.spatial || mode == SurfaceMode.VIEW) switch(SurfaceMode.WORLD)
            return false
        }
        val node = next?.let(state.vfxDocument::node) ?: state.root
        if (targeting) {
            targeting = false
            edits.retarget(node)
            return true
        }
        if (next != state.selectedAddress) {
            finishText(true)
            cancel()
            orbit = false
        }
        val surface = UiHierarchy.surfaceOf(node) ?: node.config<UiProjection>(true)?.refAddress("source")?.let(node::resolveAddress)
        if (next == null && mode == SurfaceMode.VIEW) return false
        val view = node.spatialBoundary?.takeIf { it.hasType<UiSceneView>(true) }
        when {
            view != null && surface == null -> switch(SurfaceMode.VIEW, UiHierarchy.surfaceOf(view)?.address ?: address, view)
            mode == SurfaceMode.VIEW -> switch(
                if (surface != null) SurfaceMode.UI else SurfaceMode.WORLD, surface?.address ?: address
            )
            surface != null -> switch(mode, surface.address)
        }
        return false
    }

    private fun refreshSources() {
        val index = surfaces.indexOf(address)
        surfaces = buildList {
            fun visit(node: SceneObject) {
                if (node.hasType<UiSurface>(true) ||
                    node === state.root && node.hasType<UiWidget>(true)
                ) add(node.address)
                node.children.forEach(::visit)
            }
            visit(state.root)
        }
        if (mode == SurfaceMode.VIEW && viewAddress?.let(state.vfxDocument::node)?.hasType<UiSceneView>(true) != true)
            switch(SurfaceMode.WORLD)
        if (address !in surfaces) {
            val nearest = surfaces.getOrNull(index.coerceAtMost(surfaces.lastIndex).coerceAtLeast(0))
            switch(if (nearest == null) SurfaceMode.WORLD else mode, nearest)
        }
    }

    fun update(time: Long) {
        if (revision != state.prefabDocument.targetsRevision) {
            revision = state.prefabDocument.targetsRevision
            indexedRoot = null
            refreshSources()
        }
        if (mode.spatial || bounds.width < 1f || bounds.height < 1f) return
        val editor = address?.let(state.vfxDocument::node)
        val root = address?.let(state.preview::node)
        val carrier = if (root?.componentOfType<UiWidget>(true) != null) root.parent else root
        val source = carrier?.componentOfType<UiSurface>()
        val stagePreview = mode == SurfaceMode.RESULT && state.animations.hasPrimary
        if (!stagePreview && (editor == null || root == null || source == null)) {
            cancel()
            current = null
            return
        }
        val available = viewport.takeIf { it.width >= 1 && it.height >= 1 } ?: bounds
        val window = SurfaceResolution(available.width.roundToInt(), available.height.roundToInt())
        val adaptive = state.animations.hasPrimary
        val game = if (adaptive) HollowIdeGameViewport.metrics()?.let {
            SurfaceResolution(it.framebufferWidth(), it.framebufferHeight()).takeIf(SurfaceResolution::valid)
        } else null
        val requested = manual ?: source?.resolution?.takeIf { !viewportSize && it.valid() } ?: game ?: window
        if (!requested.valid()) return
        val aspect = requested.takeIf { adaptive }
        val size = aspect?.fitInside(bounds) ?: requested
        val fitScale = min(bounds.width / size.width, bounds.height / size.height)
        val before = zoom
        zoomSpring.advance(time)
        hoverRadius.advance(time)
        if (before != zoom) {
            val delta = fitScale * (zoom - before)
            pan = UiVec3(pan.x - (zoomOrigin.x - size.width / 2f) * delta,
                pan.y - (zoomOrigin.y - size.height / 2f) * delta)
        }
        val scale = fitScale * zoom
        val view = SurfaceView(size, scale, (bounds.width - size.width * scale) / 2 + pan.x,
            (bounds.height - size.height * scale) / 2 + pan.y, aspect)
        if (stagePreview) {
            val stage = state.preview.previewRoot ?: return
            if (screen?.root !== stage) {
                closeHost()
                screen = SceneScreen(stage, gameHud = false)
                host = screen?.host?.apply { editorPreview = true }
            }
            val result = checkNotNull(screen)
            result.publish()
            result.host.backdrop = Color.BLACK.takeUnless { worldBackground }
            val mouse = view.local(pointer.x, pointer.y)
            val live = result.host.frame(size.width.toFloat(), size.height.toFloat(), mouse.x, mouse.y, time)
            val frame = state.animations.session?.timeline?.let { live.copy(materialTime = it.currentTime) } ?: live
            current = EditorSurfaceFrame(frame, view, emptyMap(), null)
            return
        }
        if (editor == null || root == null || source == null) return
        val preview = host ?: SceneUiHost().also { it.editorPreview = true; host = it }
        preview.backdrop = Color.BLACK.takeUnless { worldBackground || mode == SurfaceMode.UI && checker }
        val interactive = mode == SurfaceMode.RESULT
        val mount = preview.show("editor", source, interactive = interactive)
        val mouse = if (interactive) view.local(pointer.x, pointer.y) else UiVec3(Float.NaN, Float.NaN)
        val live = preview.frame(size.width.toFloat(), size.height.toFloat(), mouse.x, mouse.y, time)
        val frame = state.animations.session?.timeline?.let { live.copy(materialTime = it.currentTime) } ?: live
        if (indexedRoot !== root) {
            indexedRoot = root
            widgets = buildList {
                fun visit(node: SceneObject, path: SceneAddress) {
                    add(path to node)
                    if (node.childScope is UiSceneView) return
                    for (child in node.children) visit(child, path.child(child.name))
                }
                visit(root, editor.address)
            }
        }
        val layouts = buildMap {
            for ((path, display) in widgets) mount.layoutOf(frame, display)?.let { put(path, it) }
        }
        current = EditorSurfaceFrame(frame, view, layouts, mount.layoutOf(frame, carrier))
        if (gesture?.let { it.address !in layouts || !it.valid() } == true) cancel()
    }

    fun handleAt(image: EditorSurfaceFrame, point: UiVec3, handles: List<SurfaceKnob>): SurfaceHandle? {
        if (targeting) return null
        return handles.minByOrNull {
            hypot(it.point.x - point.x, it.point.y - point.y)
        }?.takeIf {
            hypot(it.point.x - point.x, it.point.y - point.y) * image.view.scale < SurfaceKnob.HIT_RADIUS
        }?.kind
    }

    fun pick(image: EditorSurfaceFrame, point: UiVec3): SceneAddress? {
        val selected = state.selectedAddress
        val size = image.view.size
        val outside = point.x < 0f || point.y < 0f || point.x >= size.width || point.y >= size.height
        if (!targeting && outside && image.layouts[selected]?.inputContains(point.x, point.y) == true) return selected
        return image.pick(point)
    }

    private fun selectHit(hit: SceneAddress) {
        val node = state.vfxDocument.node(hit) ?: return
        var parent = node.parent
        while (parent != null) {
            state.revealNode(parent.address.takeUnless { parent === state.root })
            parent = parent.parent
        }
        state.selectNode(hit)
    }

    fun press(event: UiEvent) {
        clickTarget = null
        if (event.button != 0) lastClick = null
        finishText(true)
        val image = current ?: return
        val point = image.view.local(event.localX, event.localY)
        if (mode == SurfaceMode.RESULT) {
            if (!image.view.rect.contains(event.localX, event.localY)) return
            if (runtime?.mouseClicked(point.x, point.y, event.button, event.modifiers) != true && showsStage) {
                cameraButton = event.button
                state.beginCameraDrag(event, image.view.rect)
            }
        } else if (event.button != 0) {
            zoomSpring.snapTo(zoom)
            panning = pan
        } else {
            zoomSpring.snapTo(zoom)
            warning = null
            val handle = handleAt(image, point, edits.handles(image))
            val hit = if (handle != null) state.selectedAddress else pick(image, point)
            if (hit == null || !targeting && image.layouts[hit] === image.parent) {
                state.clearSelection()
                return
            }
            if (targeting) {
                selectHit(hit)
                return
            }
            val selected = state.selectedAddress
            val repeated = handle == null && selected != null && !orbit && lastClick?.let {
                hypot(it.x - event.localX, it.y - event.localY) <= 3f
            } == true && image.layouts[selected]?.inputContains(point.x, point.y) == true
            if (state.prefabDocument.readOnly) {
                selectHit(if (repeated) image.pick(point, selected) ?: hit else hit)
                lastClick = UiVec3(event.localX, event.localY)
                return
            }
            val keepParent = selected != null && selected != hit && !orbit &&
                image.layouts[selected]?.inputContains(point.x, point.y) == true &&
                generateSequence(state.vfxDocument.node(hit)?.parent) { it.parent }.any { it.address == selected }
            val dragTarget = if (repeated || keepParent) {
                clickTarget = if (repeated) image.pick(point, selected) else hit
                checkNotNull(selected)
            } else {
                if (hit != selected) selectHit(hit)
                hit
            }
            if (handle == null && !keepParent && clicks.isDoubleClick(dragTarget) && beginText(dragTarget)) {
                clickTarget = null
                lastClick = null
                return
            }
            lastClick = if (handle == null) UiVec3(event.localX, event.localY) else null
            gesture = edits.begin(image, dragTarget, point, handle ?: if (orbit) SurfaceHandle.ORBIT else SurfaceHandle.MOVE)
            if (gesture != null) state.beginGesture()
        }
    }

    fun drag(event: UiEvent) {
        clickTarget = null
        lastClick = null
        clicks.reset()
        val view = current?.view ?: return
        val point = view.local(event.localX, event.localY)
        if (cameraButton != null) {
            cameraButton?.let { state.dragCamera(it == GLFW.GLFW_MOUSE_BUTTON_RIGHT, event) }
        } else if (mode == SurfaceMode.RESULT) {
            runtime?.mouseDragged(point.x, point.y, event.button, event.deltaX / view.scale,
                event.deltaY / view.scale, event.modifiers)
        } else panning?.let { pan = UiVec3(it.x + event.dragTotalX, it.y + event.dragTotalY) }
            ?: gesture?.drag(event.dragTotalX, event.dragTotalY, event.isAltDown() || event.isCtrlDown(), event.isShiftDown())
    }

    fun release(event: UiEvent) {
        if (cameraButton != null) {
            cameraButton = null
            return
        }
        current?.view?.local(event.localX, event.localY)?.let {
            if (mode == SurfaceMode.RESULT) runtime?.mouseReleased(it.x, it.y, event.button, event.modifiers)
        }
        panning = null
        gesture?.let {
            gesture = null
            if (it.valid()) state.endGesture() else state.prefabDocument.history.rollback()
        }
        val hit = clickTarget
        clickTarget = null
        if (hit != null && hit != state.selectedAddress) {
            selectHit(hit)
            clicks.isDoubleClick(hit)
            lastClick = UiVec3(event.localX, event.localY)
        }
    }

    fun scroll(event: UiEvent) {
        val view = current?.view ?: return
        val point = view.local(event.localX, event.localY)
        if (mode == SurfaceMode.RESULT) {
            if (cameraButton != null || !view.rect.contains(event.localX, event.localY)) return
            val handled = runtime?.mouseScrolled(point.x, point.y, event.rawScrollX, event.rawScrollY, event.modifiers)
            if (handled != true && showsStage) state.zoomCamera(event, view.rect)
        } else if (orbit && gesture == null) {
            val node = state.selectedAddress?.let(state.vfxDocument::node) ?: return
            val id = node.configEntry<UiSceneView>()?.key ?: return
            val camera = state.config(node, id)?.takeIf { it.complete } ?: return
            edits.change(node, id, camera.with(UiSceneView::fov, (camera[UiSceneView::fov] + event.scrollY * 2f).coerceIn(1f, 179f)))
        } else if (gesture == null && panning == null) {
            zoomOrigin = point
            zoomSpring.scroll(event.scrollY)
        }
    }

    fun cancel(): Boolean {
        val active = gesture != null || panning != null || targeting || textEdit != null || cameraButton != null
        cameraButton = null
        clickTarget = null
        lastClick = null
        clicks.reset()
        finishText(false)
        panning = null
        targeting = false
        if (gesture != null) {
            gesture = null
            state.prefabDocument.history.rollback()
        }
        runtime?.cancelPointerInput()
        return active
    }

    private fun closeHost() {
        screen?.close() ?: host?.close()
        screen = null
        host = null
    }

    fun close() {
        cancel()
        state.preview.runsScripts = false
        closeHost()
        current = null
        widgets = emptyList()
        indexedRoot = null
    }
}
