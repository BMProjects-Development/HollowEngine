package ru.hollowhorizon.hollowengine.client.ui

import net.minecraft.client.gui.screens.Screen.hasShiftDown
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutNode
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutPipeline
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutResult
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollOffset
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.scroll.scrollWheelDelta
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayout
import java.util.*

internal const val NanosPerMillisecond = 1_000_000L
private const val ScrollTargetRangeEpsilon = 0.5f
private const val WheelNotchPixels = 32f
private const val PendingFocusFrames = 10

data class HollowUiFrame(
    val root: UiNode,
    val nodes: List<UiNode>,
    val layout: UiLayoutResult,
    val nowMillis: Long = 0L,
    val materialTime: Float = 0f,
    val textureRequests: Map<String, () -> ResourceLocation?> = emptyMap(),
) {
    internal var profile: UiProfileFrame? = null
    internal var visibleHits = UiVisibleHitCache()

    private val nodesByIdentifier: Map<String, UiNode> by lazy {
        val index = HashMap<String, UiNode>(nodes.size * 2)
        for (node in nodes) {
            node.inputId?.let { index.putIfAbsent(it, node) }
            for (tag in node.tags) index.putIfAbsent(tag, node)
        }
        index
    }

    fun hitTest(x: Float, y: Float): UiHit? = UiHitTester().hitTest(root, layout, x, y)

    /** Whether visible, input-opaque UI geometry is under the point (blocks click-through). */
    fun hitsVisible(x: Float, y: Float): Boolean =
        visibleHits.getOrPut(x, y) { UiHitTester().hitsVisible(root, layout, x, y) }

    /** The node the wheel scrolls: the deepest one under the point that has room to move. */
    fun scrollTargetAt(x: Float, y: Float): UiNode? = wheelChainAt(x, y).scrollTarget()

    /**
     * Node that wheel scrolls. A plain [vertical] notch leaves a node that only moves sideways to whatever moves
     * up and down around it, the way a page keeps scrolling over a wide table.
     */
    internal fun List<UiNode>.scrollTarget(vertical: Boolean = false): UiNode? {
        var fallback: UiNode? = null
        var sideways: UiNode? = null
        for (node in this) {
            if (!node.resolvedSnapshot.scrollable) continue
            val range = layout[node].scrollRange
            if (range.y > ScrollTargetRangeEpsilon) return node
            if (range.x > ScrollTargetRangeEpsilon) {
                if (!vertical) return node
                if (sideways == null) sideways = node
            }
            if (fallback == null) fallback = node
        }
        return sideways ?: fallback
    }

    /**
     * Nodes under the point that care about the wheel, deepest first: scroll containers, plus
     * plain `onScroll` listeners so a handler works without making its node a scroll container.
     */
    internal fun wheelChainAt(x: Float, y: Float): List<UiNode> {
        val stack = ArrayDeque<ScrollTargetTask>()
        stack.add(ScrollTargetTask.Enter(root, ancestorClip = null))
        val candidates = ArrayList<UiNode>()
        while (stack.isNotEmpty()) {
            when (val task = stack.removeLast()) {
                is ScrollTargetTask.Enter -> {
                    val node = task.node
                    if (PassiveSubtree in node.resolvedModifiers) continue
                    val layoutNode = layout.nodes[node] ?: continue
                    val childClip = task.ancestorClip.intersect(layoutNode.clip)
                    stack.add(ScrollTargetTask.Test(node, task.ancestorClip))
                    val children = layout.childrenOf(node)
                    if (children.size == 1) {
                        stack.add(ScrollTargetTask.Enter(children[0], childClip))
                    } else if (children.size > 1) {
                        children.sortedWith(compareBy<UiNode> { it.resolvedSnapshot.layer }.thenBy { layout[it].rect.y })
                            .forEach { child -> stack.add(ScrollTargetTask.Enter(child, childClip)) }
                    }
                }

                is ScrollTargetTask.Test -> {
                    val node = task.node
                    if (!node.resolvedSnapshot.scrollable && !node.listensToScroll()) continue
                    task.ancestorClip?.let { clip ->
                        if (!clip.contains(x, y)) continue
                    }
                    if (!layout[node].inputContains(x, y)) continue
                    candidates += node
                }
            }
        }
        return candidates
    }

    fun nodeByIdentifier(identifier: String): UiNode? = nodesByIdentifier[identifier]

}

internal fun UiLayoutNode.inputContains(x: Float, y: Float): Boolean {
    val transform = inputTransform
    if (transform.isAxisAligned) {
        val inverse = transform.inverse() ?: return false
        val localX = inverse.transformX(x)
        val localY = inverse.transformY(y)
        return localX >= 0f && localY >= 0f && localX <= rect.width && localY <= rect.height
    }
    if (!inputQuadContains(x, y)) return false
    val inverse = transform.inverse() ?: return false
    val local = inverse.transform(x, y, 0f)
    return local.x >= 0f && local.y >= 0f && local.x <= rect.width && local.y <= rect.height
}

private fun UiLayoutNode.inputQuadContains(x: Float, y: Float): Boolean {
    val corners = arrayOf(
        inputTransform.transform(0f, 0f),
        inputTransform.transform(0f, rect.height),
        inputTransform.transform(rect.width, rect.height),
        inputTransform.transform(rect.width, 0f),
    )
    return pointInConvexPolygon(x, y, corners)
}

private fun pointInConvexPolygon(x: Float, y: Float, corners: Array<UiVec3>): Boolean {
    if (corners.size < 3) return false
    var sign = 0f
    for (index in corners.indices) {
        val current = corners[index]
        val next = corners[(index + 1) % corners.size]
        val cross = (next.x - current.x) * (y - current.y) - (next.y - current.y) * (x - current.x)
        if (cross == 0f) continue
        if (sign == 0f) {
            sign = cross
        } else if (sign * cross < 0f) {
            return false
        }
    }
    return true
}


private sealed interface ScrollTargetTask {
    data class Enter(
        val node: UiNode,
        val ancestorClip: UiRect?,
    ) : ScrollTargetTask

    data class Test(
        val node: UiNode,
        val ancestorClip: UiRect?,
    ) : ScrollTargetTask
}

/** The last answer for a point, passed along while frames change nothing that could alter it. */
internal class UiVisibleHitCache {
    private var x = Float.NaN
    private var y = Float.NaN
    private var hit = false

    inline fun getOrPut(x: Float, y: Float, compute: () -> Boolean): Boolean {
        if (x != this.x || y != this.y) {
            hit = compute()
            this.x = x
            this.y = y
        }
        return hit
    }
}

fun UiRect?.intersect(other: UiRect?): UiRect? {
    if (this == null) return other
    if (other == null) return this
    val left = maxOf(x, other.x)
    val top = maxOf(y, other.y)
    val right = minOf(x + width, other.x + other.width)
    val bottom = minOf(y + height, other.y + other.height)
    if (right <= left || bottom <= top) return UiRect(left, top, 0f, 0f)
    if (left == x && top == y && right == x + width && bottom == y + height) return this
    if (left == other.x && top == other.y && right == other.x + other.width && bottom == other.y + other.height) {
        return other
    }
    return UiRect(left, top, right - left, bottom - top)
}

class HollowUiRuntime(
    theme: CompiledHss? = null,
    stylesheet: CompiledHss? = null,
    private val scrollState: UiScrollState = UiScrollState(),
    private val horizontalScrollModifierDown: () -> Boolean = { hasShiftDown() },
    val profiler: UiProfiler = UiProfiler(),
) {
    private val transitionState = UiTransitionState()
    private val resolver = UiModifierResolver(theme, stylesheet, transitionState)
    private val layoutPipeline = UiLayoutPipeline()
    private val input = HollowUiInputController()
    private val placedBounds = WeakHashMap<UiNode, UiRect>()
    private val shownBounds = WeakHashMap<UiNode, UiRect>()
    private val reportedTextLayouts = WeakHashMap<UiNode, UiTextLayout>()
    private val reportedStyles = WeakHashMap<UiNode, UiComputedStyle>()
    private var lastLayout: UiLayoutResult? = null
    private var lastLayoutKey: FrameLayoutKey? = null
    private var preparedAtMillis: Long? = null
    private var materialStartNanos: Long? = null
    var lastFrame: HollowUiFrame? = null
        private set

    @Volatile
    private var pendingFocus: String? = null
    private var pendingFocusFrames = 0

    val mouseX: Float get() = input.x
    val mouseY: Float get() = input.y
    val focusedKey get() = input.focusedKey
    val isAnyFocused get() = focusedKey != null

    /** Cursor shape for the node under the pointer - apply to the window via [UiCursorManager]. */
    val cursor: UiCursorShape get() = input.hoveredCursor

    /**
     * Puts the whole tree in [UiState.CLOSING] while the host that owns this runtime plays itself
     * out, which is what `:closing` rules select on. The host sets it from its [UiExitWindow], so no
     * content has to carry the state itself.
     */
    var isClosing: Boolean = false
    internal var closingRoots: Set<String> = emptySet()

    fun frame(
        root: UiNode,
        width: Float,
        height: Float,
        mouseX: Float,
        mouseY: Float,
        nowMillis: Long = 0L,
    ): HollowUiFrame = frame(root, width, height, mouseX, mouseY, nowMillis * NanosPerMillisecond, profiler.beginFrame())

    internal fun frame(
        root: UiNode,
        width: Float,
        height: Float,
        mouseX: Float,
        mouseY: Float,
        nowNanos: Long,
        profile: UiProfileFrame?,
    ): HollowUiFrame {
        val nowMillis = nowNanos / NanosPerMillisecond
        input.prepareRoot(root, isClosing, closingRoots)
        if (preparedAtMillis == nowMillis) {
            preparedAtMillis = null
        } else {
            scrollState.update(nowMillis)
        }
        val start = materialStartNanos ?: nowNanos.also { materialStartNanos = it }
        val seconds = ((nowNanos - start) / 1_000_000_000.0).toFloat()
        val frame = buildFrame(root, width, height, nowMillis, seconds, profile)
        val inputStartedAt = if (profile != null) System.nanoTime() else 0L
        input.updateHover(frame, mouseX, mouseY, ::dispatchUiEvent)
        input.dispatchHover(frame, mouseX, mouseY, ::dispatchUiEvent)
        if (profile != null) profile.inputNanos += System.nanoTime() - inputStartedAt
        lastFrame = frame
        applyPendingFocus(frame)
        return frame
    }

    internal fun prepareFrame(nowMillis: Long) {
        applyPendingScrollRequests()
        scrollState.update(nowMillis)
        preparedAtMillis = nowMillis
    }

    private fun buildFrame(
        root: UiNode,
        width: Float,
        height: Float,
        nowMillis: Long,
        materialTime: Float,
        profile: UiProfileFrame?,
    ): HollowUiFrame {
        val styleStartedAt = if (profile != null) System.nanoTime() else 0L
        val nodes = resolver.resolve(root, nowMillis, profile = profile)
        if (profile != null) profile.styleNanos += System.nanoTime() - styleStartedAt

        val layoutKey = FrameLayoutKey(
            width = width,
            height = height,
            scrollRevision = scrollState.revision,
            subtreeLayoutRevision = root.layoutState.subtreeLayoutRevision,
        )

        val previousLayout = lastLayout
        val layoutReused = previousLayout != null && layoutKey == lastLayoutKey
        val layout = when {
            layoutReused -> {
                if (profile != null) profile.layoutReuses++
                lastLayout!!
            }

            else -> scrolledOnly(layoutKey)?.let { previous ->
                layoutPipeline.rescroll(root, previous, scrollState, profile)
            } ?: layoutPipeline.compute(root, width, height, scrollState, profile, reusableLayout(root, layoutKey))
        }.let { placed ->
            if (scrollState.takeSettled()) layoutPipeline.rescroll(root, placed, scrollState, profile) ?: placed else placed
        }
        lastLayout = layout
        lastLayoutKey = layoutKey
        val unchanged = resolver.lastResolveReused && layout === previousLayout
        if (!unchanged) {
            val observed = resolver.observedNodes
            dispatchPlacementCallbacks(layout, observed)
            dispatchTextLayoutCallbacks(layout, observed)
            dispatchResolvedStyleCallbacks(observed)
            publishScrollGeometry(layout, observed)
        }

        return HollowUiFrame(
            root = root,
            nodes = nodes,
            layout = layout,
            nowMillis = nowMillis,
            materialTime = materialTime,
        ).also { frame ->
            frame.profile = profile
            if (unchanged) lastFrame?.let { frame.visibleHits = it.visibleHits }
        }
    }

    private fun reusableLayout(root: UiNode, next: FrameLayoutKey): UiLayoutResult? {
        val previousKey = lastLayoutKey ?: return null
        if (next.width != previousKey.width || next.height != previousKey.height) return null
        if (next.scrollRevision != previousKey.scrollRevision) return null
        return lastLayout?.takeIf { it.root === root }
    }

    private fun scrolledOnly(next: FrameLayoutKey): UiLayoutResult? {
        val previousKey = lastLayoutKey ?: return null
        val previous = lastLayout ?: return null
        return previous.takeIf { next == previousKey.copy(scrollRevision = next.scrollRevision) }
    }

    /**
     * Processes an input against [frame] (always the last presented frame). Input is handled
     * synchronously, not deferred to the next built frame. Only layout rebuild is per-frame;
     * dispatching a handful of events against the existing layout is cheap.
     */
    private fun processInput(frame: HollowUiFrame, input: QueuedUiInput): UiInputResult {
        return when (input) {
            is QueuedUiInput.MouseClicked -> {
                val scrollbarResult = this.input.scrollbarMouseClicked(
                    frame, input.mouseX, input.mouseY, input.button, ::setScrollImmediate,
                )
                if (scrollbarResult.handled) scrollbarResult else this.input.mouseClicked(
                    frame, input.mouseX, input.mouseY, input.button, ::dispatchUiEvent, input.modifiers,
                )
            }

            is QueuedUiInput.MouseReleased -> this.input.mouseReleased(
                frame, input.mouseX, input.mouseY, input.button, ::dispatchUiEvent, input.modifiers,
            )

            is QueuedUiInput.MouseDragged -> {
                val scrollbarResult = this.input.scrollbarMouseDragged(
                    frame, input.mouseX, input.mouseY, ::setScrollImmediate,
                )
                if (scrollbarResult.handled) scrollbarResult else this.input.mouseDragged(
                    frame, input.mouseX, input.mouseY, input.button, input.dragX, input.dragY,
                    input.modifiers, ::dispatchUiEvent,
                )
            }

            is QueuedUiInput.MouseScrolled -> handleQueuedScroll(frame, input)
            is QueuedUiInput.CharTyped -> this.input.charTyped(
                frame, input.codePoint, input.modifiers, ::dispatchUiEvent
            )

            is QueuedUiInput.KeyPressed -> this.input.keyPressed(
                frame, input.keyCode, input.scanCode, input.modifiers, input.repeat, ::dispatchUiEvent,
            )
        }
    }

    private fun dispatchInput(input: QueuedUiInput): Boolean {
        val frame = lastFrame ?: return false
        val result = processInput(frame, input)
        return result.handled || result.changed
    }

    private fun UiInputResult.orConsumed(consumed: Boolean) = handled || changed || consumed

    /**
     * Routes a wheel notch: it walks from the deepest node under the pointer out to the node
     * that would scroll, offering itself to every listener on the way.
     */
    private fun handleQueuedScroll(frame: HollowUiFrame, input: QueuedUiInput.MouseScrolled): UiInputResult {
        val horizontalModifier =
            input.modifiers and GLFW.GLFW_MOD_SHIFT != 0 || input.modifiers == 0 && horizontalScrollModifierDown()
        val chain = frame.wheelChainAt(input.mouseX, input.mouseY)
        val vertical = !horizontalModifier && input.scrollX == 0f
        val target = with(frame) { chain.scrollTarget(vertical) } ?: this.input.focusedScrollableNode(frame)

        for (node in chain) {
            if (node.listensToScroll()) {
                val event = scrollEvent(frame, node, input, horizontalModifier)
                if (dispatchUiEvent(event) && event.consumed) {
                    return UiInputResult(true, node, node.id, changed = event.changed)
                }
            }
            if (node === target) break
        }
        target ?: return UiInputResult(false)

        val handle = target.scrollHandle() ?: return UiInputResult(false)
        val delta = scrollWheelDelta(
            frame.layout[target].scrollRange, input.scrollX, input.scrollY, horizontalModifier,
        )
        scrollState.scroll(handle, delta.x * WheelNotchPixels, delta.y * WheelNotchPixels)
        return UiInputResult(true, target, target.id, changed = true)
    }

    /** The wheel event for [node], with the delta routed against that node's own scroll range. */
    private fun scrollEvent(
        frame: HollowUiFrame,
        node: UiNode,
        input: QueuedUiInput.MouseScrolled,
        horizontalModifier: Boolean,
    ): UiEvent {
        val layout = frame.layout[node]
        val delta = scrollWheelDelta(layout.scrollRange, input.scrollX, input.scrollY, horizontalModifier)
        val local = layout.inputTransform.inverse()?.transform(input.mouseX, input.mouseY, 0f)
        return UiEvent(
            kind = UiEventKind.SCROLL,
            node = node,
            frame = frame,
            x = input.mouseX,
            y = input.mouseY,
            localX = local?.x ?: 0f,
            localY = local?.y ?: 0f,
            width = layout.rect.width,
            height = layout.rect.height,
            scrollX = delta.x,
            scrollY = delta.y,
            rawScrollX = input.scrollX,
            rawScrollY = input.scrollY,
            modifiers = input.modifiers,
        )
    }

    fun setScrollImmediate(handle: UiScrollHandle, offset: UiScrollOffset): UiScrollOffset =
        scrollState.setImmediate(handle, offset.x, offset.y)

    /**
     * Drains the requests queued on each container's [UiScrollHandle] before layout runs, so the
     * bumped scroll revision forces a fresh pass that places content at the requested offset.
     */
    private fun applyPendingScrollRequests() {
        for (node in resolver.observedNodes) {
            scrollState.applyPendingRequests(node.scrollHandle() ?: continue)
        }
    }

    private fun publishScrollGeometry(layout: UiLayoutResult, observed: List<UiNode>) {
        for (node in observed) {
            val handle = node.scrollHandle() ?: continue
            val layoutNode = layout.nodes[node] ?: continue
            handle.viewport = layoutNode.content
            handle.range = layoutNode.scrollRange
            handle.screenTransform = layoutNode.inputTransform
            handle.contentOffsetX = layoutNode.content.x - layoutNode.rect.x
            handle.contentOffsetY = layoutNode.content.y - layoutNode.rect.y
        }
    }

    /**
     * After layout, hands every [OnPlacedModifier] its node's bounds in root coordinates, but only
     * when they changed since the last report. The change guard keeps a callback that writes state
     * (e.g. a popup anchor) from looping: once the bounds settle, it stops firing.
     */
    private fun dispatchPlacementCallbacks(layout: UiLayoutResult, observed: List<UiNode>) {
        for (node in observed) {
            val placed = layout.nodes[node] ?: continue
            var rect: UiRect? = null
            val modifiers = node.resolvedReports
            for (index in modifiers.indices) {
                val modifier = modifiers[index]
                if (modifier is UiDropTargetModifier) {
                    modifier.target.bounds = placed.shownRect()
                    modifier.target.clip = placed.outerClip ?: placed.clip
                    continue
                }
                if (modifier is OnShownModifier) {
                    val shown = placed.shownRect()
                    if (shownBounds[node] != shown) {
                        shownBounds[node] = shown
                        modifier.callback(shown)
                    }
                    continue
                }
                if (modifier !is OnPlacedModifier) continue
                if (rect == null) {
                    val current = placed.rect
                    if (placedBounds[node] == current) continue
                    placedBounds[node] = current
                    rect = current
                }
                modifier.callback(rect)
            }
        }
    }

    /** After resolve, hands every [OnResolvedStyleModifier] its node's computed style, once per change. */
    private fun dispatchResolvedStyleCallbacks(observed: List<UiNode>) {
        for (node in observed) {
            var style: UiComputedStyle? = null
            val modifiers = node.resolvedReports
            for (index in modifiers.indices) {
                val modifier = modifiers[index]
                if (modifier !is OnResolvedStyleModifier) continue
                if (style == null) {
                    val current = node.resolvedSnapshot
                    if (reportedStyles[node] === current) break
                    reportedStyles[node] = current
                    style = current
                }
                modifier.callback(style)
            }
        }
    }

    private fun dispatchTextLayoutCallbacks(layout: UiLayoutResult, observed: List<UiNode>) {
        for (node in observed) {
            val placed = layout.nodes[node] ?: continue
            var textLayout: UiTextLayout? = null
            val modifiers = node.resolvedReports
            for (index in modifiers.indices) {
                val modifier = modifiers[index]
                if (modifier !is OnTextLayoutModifier) continue
                if (textLayout == null) {
                    val current = placed.textLayout ?: break
                    if (reportedTextLayouts[node] == current) break
                    reportedTextLayouts[node] = current
                    textLayout = current
                }
                modifier.callback(textLayout)
            }
        }
    }

    fun mouseClicked(mouseX: Float, mouseY: Float, button: Int, modifiers: Int = 0): Boolean = profileInput {
        val frame = lastFrame ?: return@profileInput false
        processInput(frame, QueuedUiInput.MouseClicked(mouseX, mouseY, button, modifiers)).orConsumed(
            frame.hitsVisible(
                mouseX, mouseY
            )
        )
    }

    fun mouseReleased(mouseX: Float, mouseY: Float, button: Int, modifiers: Int = 0): Boolean =
        profileInput { dispatchInput(QueuedUiInput.MouseReleased(mouseX, mouseY, button, modifiers)) }

    /** Ends a pointer gesture handed to the OS without generating a click or changing keyboard focus. */
    fun cancelPointerInput() {
        input.clearInteraction(clearFocus = false)
        lastFrame?.root?.let { input.prepareRoot(it, isClosing, closingRoots) }
    }

    internal fun releaseSubtree(id: String? = null) {
        val frame = lastFrame ?: return
        val root = if (id == null) frame.root else frame.nodeByIdentifier(id) ?: return
        input.releaseSubtree(frame, root, ::dispatchUiEvent)
    }

    fun mouseDragged(
        mouseX: Float,
        mouseY: Float,
        button: Int,
        dragX: Float,
        dragY: Float,
        modifiers: Int = currentUiKeyModifiers(),
    ): Boolean = profileInput {
        dispatchInput(QueuedUiInput.MouseDragged(mouseX, mouseY, button, dragX, dragY, modifiers))
    }

    fun mouseScrolled(
        mouseX: Float,
        mouseY: Float,
        scrollX: Float,
        scrollY: Float,
        modifiers: Int = currentUiKeyModifiers(),
    ): Boolean = profileInput {
        val frame = lastFrame ?: return@profileInput false
        processInput(
            frame, QueuedUiInput.MouseScrolled(mouseX, mouseY, scrollX, scrollY, modifiers)
        ).orConsumed(input.scrollTargetAt(frame, mouseX, mouseY) != null)
    }

    private fun dispatchUiEvent(event: UiEvent): Boolean {
        var handled = false
        if (!event.consumed && event.node.dispatch(event)) handled = true
        return handled
    }

    fun charTyped(codePoint: Char, modifiers: Int): Boolean = profileInput {
        val frame = lastFrame ?: return@profileInput false
        processInput(frame, QueuedUiInput.CharTyped(codePoint, modifiers)).orConsumed(false)
    }

    fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int, repeat: Boolean = false): Boolean = profileInput {
        val frame = lastFrame ?: return@profileInput false
        val result = processInput(frame, QueuedUiInput.KeyPressed(keyCode, scanCode, modifiers, repeat))
        result.consumed || result.changed
    }

    /**
     * Offers a key to the UI and reports only whether a handler consumed it. For keys the host also has
     * a use for, such as Escape closing the screen, where "the UI changed something" is not a claim.
     */
    fun keyConsumed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean = profileInput {
        val frame = lastFrame ?: return@profileInput false
        processInput(frame, QueuedUiInput.KeyPressed(keyCode, scanCode, modifiers, false)).consumed
    }

    private inline fun profileInput(block: () -> Boolean): Boolean {
        if (!profiler.enabled) return block()
        val startedAt = System.nanoTime()
        return try {
            block()
        } finally {
            profiler.recordInput(System.nanoTime() - startedAt)
        }
    }

    fun reset() {
        input.reset()
        lastLayout = null
        lastLayoutKey = null
    }

    /**
     * Focuses the node with [id] on the first frame that has it, or never if none does within a few
     * frames; for content that is only now being composed, such as a field swapped in for a label.
     */
    fun requestFocus(id: String) {
        pendingFocusFrames = 0
        pendingFocus = id
    }

    private fun applyPendingFocus(frame: HollowUiFrame) {
        val id = pendingFocus ?: return
        when {
            frame.nodeByIdentifier(id) != null -> {
                pendingFocus = null
                input.focus(frame, id, ::dispatchUiEvent)
            }

            ++pendingFocusFrames > PendingFocusFrames -> pendingFocus = null
        }
    }

    fun focus(editorKey: String) {
        input.focus(lastFrame ?: return, editorKey, ::dispatchUiEvent)
    }

    fun unfocus() {
        input.focus(lastFrame ?: return, null, ::dispatchUiEvent)
    }
}

private data class FrameLayoutKey(
    val width: Float,
    val height: Float,
    val scrollRevision: Long,
    val subtreeLayoutRevision: Long,
)


