package ru.hollowhorizon.hollowengine.client.ui.script

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.scene.UiHudHost
import ru.hollowhorizon.hollowengine.common.ui.*

/** Session lifetime is independent of the HUD slot or screen currently showing the content. */
internal class UiOverlaySession(
    val definition: UiOverlayDefinition,
    override val data: UiData,
    override val sessionId: Int?,
    private val dismiss: (UiOverlaySession) -> Unit,
) : UiScope {
    val rootId = "overlay/${definition.id}"
    val exit = UiExitWindow(definition.exitDuration)
    override val isClosing get() = exit.isClosing

    override fun send(payload: CompoundTag) {
        if (!isClosing) sessionId?.let { UiScriptClient.send(it, payload) }
    }

    override fun close() = dismiss(this)

    @Composable
    fun Content(host: SceneUiHost) {
        var modifier = Modifier.size(100.percent, 100.percent).layer(definition.layer)
            .alignItems(UiAlign.STRETCH, UiAlign.STRETCH)
        if (!definition.isInteractive || isClosing) modifier = modifier then PassiveSubtree
        Box(rootId, UiBoxMode.STACK, modifier = modifier) {
            CompositionLocalProvider(LocalOverlayManager provides remember { OverlayManager() }) {
                UiInputScope(rootId) {
                    if (definition.rebuildEveryFrame) {
                        CompositionLocalProvider(LocalUiFrameTimeNanos provides host.nowNanos) {
                            definition.content(this@UiOverlaySession)
                        }
                    } else definition.content(this@UiOverlaySession)
                }
                OverlayHost()
            }
        }
    }
}

/** Owns script documents and sessions. The shared HUD host owns composition, rendering and input. */
class UiScriptOverlays internal constructor(private val invalidate: (UiOverlaySession?) -> Unit) {
    private val shown = linkedMapOf<ResourceLocation, UiOverlaySession>()
    internal val sessions get() = shown.values

    fun show(definition: UiOverlayDefinition, sessionId: Int? = null, initialState: CompoundTag = CompoundTag()) =
        show(definition, sessionId, UiData(initialState))

    fun show(definition: UiOverlayDefinition, sessionId: Int?, data: UiData) {
        onRenderThread { mount(definition, sessionId, data) }
    }

    internal fun mount(definition: UiOverlayDefinition, sessionId: Int?, data: UiData): UiOverlaySession {
        val session = UiOverlaySession(definition, data, sessionId) { expected ->
            onRenderThread {
                if (shown[definition.id] !== expected || expected.isClosing) return@onRenderThread
                beginExit(expected)
                sessionId?.let(UiScriptClient::notifyClosed)
            }
        }
        invalidate(shown.put(definition.id, session))
        return session
    }

    fun show(id: ResourceLocation, sessionId: Int? = null, initialState: CompoundTag = CompoundTag()) {
        val definition = UiDefinitionRegistry.overlay(id) ?: run {
            HollowEngine.LOGGER.warn("No UI overlay declared with id {}", id)
            return
        }
        show(definition, sessionId, initialState)
    }

    fun isShown(id: ResourceLocation) = id in shown

    fun applyPatch(sessionId: Int, patch: CompoundTag, removed: Collection<String>) = onRenderThread {
        sessions.firstOrNull { it.sessionId == sessionId }?.data?.applyPatch(patch, removed)
    }

    fun closeSession(sessionId: Int) = onRenderThread {
        sessions.filter { it.sessionId == sessionId }.forEach(::beginExit)
    }

    fun hide(id: ResourceLocation) = onRenderThread { shown[id]?.let(::beginExit) }

    internal fun beginExit(session: UiOverlaySession) {
        if (shown[session.definition.id] !== session || session.isClosing) return
        if (!session.exit.begin()) shown.remove(session.definition.id)
        invalidate(session)
    }

    internal fun finishExits(nowMillis: Long = System.currentTimeMillis()) {
        if (shown.isEmpty()) return
        val expired = sessions.filter { it.exit.isFinished(nowMillis) }
        for (session in expired) remove(session.definition.id)
    }

    /** Adaptive host switches keep the document and skip the exit animation. */
    fun drop(id: ResourceLocation) = onRenderThread { remove(id) }

    private fun remove(id: ResourceLocation) {
        shown.remove(id)?.let(invalidate)
    }

    fun hideAll() = onRenderThread { shown.keys.toList().forEach(::remove) }

    fun reload() = onRenderThread {
        shown.keys.toList().forEach(::remove)
        UiDefinitionRegistry.allOverlays.filter { it.autoShow }.forEach { mount(it, null, UiData()) }
    }

    private inline fun onRenderThread(crossinline action: () -> Unit) {
        if (RenderSystem.isOnRenderThreadOrInit()) action()
        else RenderSystem.recordRenderCall { action() }
    }

    companion object {
        val primary: UiScriptOverlays get() = UiHudHost.primary.overlays
    }
}
