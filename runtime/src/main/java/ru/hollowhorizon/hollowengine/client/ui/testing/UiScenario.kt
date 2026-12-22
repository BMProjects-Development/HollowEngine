package ru.hollowhorizon.hollowengine.client.ui.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.layout.shownRect
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import kotlin.math.roundToInt

/** A client console snippet can return this block without launching a detached coroutine. */
class UiScenario(val block: suspend UiProbe.() -> Unit)

data class UiElement(
    val type: String, val id: String?, val tags: Set<String>, val text: String?,
    val bounds: UiRect, val visibleBounds: UiRect, val states: Set<String>, val depth: Int,
) {
    val x get() = bounds.x + bounds.width / 2
    val y get() = bounds.y + bounds.height / 2

    internal fun matches(query: String) = when {
        query.startsWith("#") -> id == query.drop(1)
        query.startsWith(".") -> query.drop(1) in tags
        else -> query == id || query == type || query == text
    }

    override fun toString() = buildString {
        append(type)
        if (id != null) append("#").append(id)
        for (tag in tags) append(".").append(tag)
        if (text != null) append(" '").append(text.take(100).replace('\n', ' ')).append("'")
        with(bounds) { append(" [${x.roundToInt()},${y.roundToInt()} ${width.roundToInt()}x${height.roundToInt()}]") }
        if (visibleBounds != bounds) append(if (visibleBounds.width <= 0 || visibleBounds.height <= 0) " hidden" else " clipped")
        if (states.isNotEmpty()) append(" ").append(states.joinToString())
    }
}

private fun HollowUiFrame.visitElements(visitElement: (UiNode, UiElement) -> Unit) {
    fun visit(node: UiNode, depth: Int, clip: UiRect?) {
        val box = layout.nodes[node] ?: return
        val label = (node as? SpanNode)?.text
        val bounds = box.shownRect()
        visitElement(node, UiElement(node.type, node.inputId, node.tags.toSet(), label, bounds, checkNotNull(bounds.intersect(clip)),
            node.states.mapTo(linkedSetOf()) { it.toString() }, depth))
        val childClip = clip.intersect(box.clip)
        for (child in layout.childrenOf(node)) visit(child, depth + 1, childClip)
    }
    visit(root, 0, layout[root].rect)
}

/** A null surface selects the live IDE. Only immutable element descriptions leave the frame. */
class UiProbe(
    private val surface: HollowUiSurface?,
    private val width: Int,
    private val height: Int,
    private val output: (String) -> Unit,
    private val preparePreview: suspend (HollowUiFrame) -> Unit = {},
    private val captureFrame: (HollowUiFrame, UiRect?, String) -> Unit,
) : AutoCloseable {
    private var pointer = UiPointer(-1f, -1f)
    private var clock = 0L
    private var button: Int? = null
    private var hasContent = false
    private val runtime get() = surface?.runtime ?: HollowIdeOverlay.probeRuntime()
    private val frame get() = checkNotNull(runtime.lastFrame) { "No UI frame yet. Call content first or open the IDE." }

    fun content(body: HollowUiContent) {
        val host = requireNotNull(surface) { "Cannot replace the IDE composition" }
        check(!hasContent) { "Use state to change the composition" }
        host.setContent(body)
        hasContent = true
        buildFrame()
    }

    private fun buildFrame() {
        val host = checkNotNull(surface)
        check(hasContent) { "Call content first" }
        clock += 16_666_667L
        PipelinedUiFrameBuilder.buildSerialized {
            host.advanceFrameTime(clock)
            host.frame(width.toFloat(), height.toFloat(), pointer.x, pointer.y, clock)
        }
    }

    private suspend fun nextBlit(action: () -> Unit = {}) {
        val result = CompletableDeferred<Unit>()
        RenderTickEvent.Blit.register(priority = Int.MIN_VALUE) {
            if (!result.isCompleted) {
                try {
                    action()
                    result.complete(Unit)
                } catch (failure: Exception) {
                    result.completeExceptionally(failure)
                }
            }
        }.use {
            check(withTimeoutOrNull(5_000) { result.await() } != null) { "No IDE frame in five seconds" }
        }
    }

    suspend fun frames(count: Int = 1) {
        require(count in 1..300)
        repeat(count) { if (surface != null) buildFrame() else nextBlit() }
    }

    fun elements() = buildList { frame.visitElements { _, element -> add(element) } }
    fun find(selector: String) = elements().filter { it.matches(selector) }

    private fun select(selector: String): Pair<UiNode, UiElement> {
        val matches = buildList {
            frame.visitElements { node, element -> if (element.matches(selector)) add(node to element) }
        }
        require(matches.size == 1) { "Expected one '$selector', found ${matches.size}. Use find() to disambiguate." }
        return matches.single()
    }

    fun node(selector: String): UiElement = select(selector).second

    private fun visible(selector: String) = node(selector).visibleBounds.also {
        require(it.width > 0 && it.height > 0) { "'$selector' is outside the visible area" }
    }

    fun log(value: Any?) = output(value.toString())

    fun tree(filter: String = "", limit: Int = 80, offset: Int = 0) {
        require(limit in 1..500 && offset >= 0)
        val rows = elements().filter { filter.isEmpty() || it.toString().contains(filter, ignoreCase = true) }
        output("${rows.size} nodes, focus=${runtime.focusedKey}, coordinates in logical pixels")
        for (element in rows.drop(offset).take(limit)) output("  ".repeat(element.depth.coerceAtMost(16)) + element)
    }

    fun hit(x: Float, y: Float): String? = frame.hitTest(x, y)?.node?.let { it.inputId ?: it.type }

    suspend fun hover(x: Float, y: Float) {
        pointer = UiPointer(x, y)
        if (surface == null) HollowIdeOverlay.setProbePointer(pointer)
        frames(if (surface == null) 2 else 1)
    }

    suspend fun press(x: Float, y: Float, button: Int = 0, mods: Int = 0) {
        check(this.button == null) { "A pointer is already pressed" }
        hover(x, y)
        pressHere(button, mods)
    }

    private suspend fun pressHere(button: Int, mods: Int) {
        this.button = button
        runtime.mouseClicked(pointer.x, pointer.y, button, mods)
        frames()
    }

    suspend fun release(mods: Int = 0) {
        runtime.mouseReleased(pointer.x, pointer.y, checkNotNull(button), mods)
        button = null
        frames(if (surface == null) 2 else 1)
    }

    suspend fun click(x: Float, y: Float, button: Int = 0, mods: Int = 0) {
        press(x, y, button, mods)
        release(mods)
    }

    suspend fun click(selector: String, button: Int = 0, mods: Int = 0) {
        check(this.button == null) { "A pointer is already pressed" }
        val rect = visible(selector)
        hover(rect.x + rect.width / 2, rect.y + rect.height / 2)
        val (target, element) = select(selector)
        val hit = frame.hitTest(pointer.x, pointer.y)?.node
        fun UiNode.hasAncestor(other: UiNode) = generateSequence(this) { it.layoutState.parentNode }.any { it === other }
        check(element.visibleBounds.contains(pointer.x, pointer.y) && hit != null &&
            (hit.hasAncestor(target) || target.hasAncestor(hit))) { "'$selector' moved, is disabled or is covered" }
        pressHere(button, mods)
        release(mods)
    }

    suspend fun dragTo(x: Float, y: Float, steps: Int = 6, mods: Int = 0) {
        require(steps in 1..120)
        val start = pointer
        for (step in 1..steps) {
            val next = UiPointer(start.x + (x - start.x) * step / steps, start.y + (y - start.y) * step / steps)
            runtime.mouseDragged(next.x, next.y, checkNotNull(button), next.x - pointer.x, next.y - pointer.y, mods)
            pointer = next
            if (surface == null) HollowIdeOverlay.setProbePointer(next)
            frames()
        }
    }

    suspend fun scroll(x: Float, y: Float, dy: Float, dx: Float = 0f, mods: Int = 0) {
        hover(x, y)
        runtime.mouseScrolled(x, y, dx, dy, mods)
        frames(2)
    }

    suspend fun key(code: Int, mods: Int = 0) {
        runtime.keyPressed(code, 0, mods)
        frames(2)
    }

    suspend fun type(text: String) {
        for (char in text) runtime.charTyped(char, 0)
        frames(2)
    }

    suspend fun capture(label: String = "UI", selector: String? = null) {
        fun read() = captureFrame(frame, selector?.let { visible(it) }, label)
        if (surface != null) {
            preparePreview(frame)
            read()
        } else nextBlit { read() }
    }

    override fun close() {
        if (surface == null) HollowIdeOverlay.setProbePointer(null)
        try {
            if (button != null) runtime.cancelPointerInput()
        } finally {
            surface?.close()
        }
    }
}
