package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.*
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.world.entity.Entity as GameEntity
import net.minecraft.world.entity.LivingEntity
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.scene.activeModelMounts
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.slots.SlotTooltips
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetPickerDialog
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalInspectorSceneOwner
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.screen.HollowComposeUiScreen
import ru.hollowhorizon.hollowengine.client.ui.style.CompiledHss
import ru.hollowhorizon.hollowengine.client.ui.style.MinecraftHssResourceLoader
import ru.hollowhorizon.hollowengine.client.ui.widgets.LocalNumberFieldHistory
import ru.hollowhorizon.hollowengine.client.ui.widgets.formatUiNumber
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.ComponentChange
import ru.hollowhorizon.hollowengine.common.scene.SceneChangedEvent
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.math.hypot
import ru.hollowhorizon.hollowengine.generated.Assets

internal const val EntityEditorStylesheet = Assets.Hollowengine.Ui.Styles.ENTITY_EDITOR_ID
internal const val WidgetStylesheet = Assets.Hollowengine.Ui.Styles.WIDGETS_ID
internal const val EntityEditorSearchInput = "ee-search-input"

private const val SidebarMinWidth = 240f
private const val SidebarMaxWidth = 520f


internal fun editorStylesheet(): CompiledHss {
    val sheets = listOf(WidgetStylesheet, InspectorStylesheet, EntityEditorStylesheet).map(MinecraftHssResourceLoader::load)
    var offset = 0
    return CompiledHss(
        rules = sheets.flatMap { sheet ->
            val shifted = sheet.rules.map { it.copy(order = it.order + offset) }
            offset += (sheet.rules.maxOfOrNull { it.order } ?: -1) + 1
            shifted
        },
        keyframes = buildMap { sheets.forEach { putAll(it.keyframes) } },
    )
}

internal class EntityEditorScreen(
    val session: EntityEditorSession,
) : HollowComposeUiScreen(EntityEditorLang.title, editorStylesheet()) {

    @Composable
    override fun Content() {
        DisposableEffect(session) {
            onDispose { session.close() }
        }
        session.sceneRevision
        CompositionLocalProvider(
            LocalEntityEditorSession provides session,
            LocalNumberFieldHistory provides session.history,
            LocalInspectorHost provides session,
            LocalInspectorSceneOwner provides (session.entity?.sceneObjectOrNull ?: session.sceneRoot),
        ) {
            val sidebarLimit = (LocalUiViewport.current.width * 2f / 3f).coerceIn(SidebarMinWidth, SidebarMaxWidth)
            var preferredWidth by remember { mutableFloatStateOf(320f) }
            val sidebarWidth = preferredWidth.coerceAtMost(sidebarLimit)

            Row(tags = listOf("ee-root"), modifier = Modifier.size(100.percent, 100.percent)) {
                EntityViewport(session)
                SidebarSplitter(sidebarWidth) { preferredWidth = it.coerceIn(SidebarMinWidth, sidebarLimit) }
                EntitySidebar(session, sidebarWidth)
            }

            session.pendingPicker?.let { picker -> AssetPickerDialog(picker) { session.pendingPicker = null } }
            if (session.slotSessionId != null) InventoryDialog(session)
        }
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (HollowKeys.FIND.matches(keyCode, modifiers)) {
            session.searchOpen = true
            Minecraft.getInstance().execute { focusInput(EntityEditorSearchInput) }
            return true
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (session.pendingPicker != null) {
                session.pendingPicker = null
                return true
            }
            if (session.slotSessionId != null) {
                session.closeSlots()
                return true
            }
            if (session.searchOpen && session.query.isNotEmpty()) {
                session.query = ""
                return true
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun removed() {
        session.close()
        super.removed()
    }

    override fun renderAfterUi(graphics: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (session.slotSessionId != null) SlotTooltips.render(graphics, mouseX, mouseY)
    }

    override fun isPauseScreen(): Boolean = false
}

@Composable
private fun SidebarSplitter(width: Float, onWidthChange: (Float) -> Unit) {
    val dragStart = remember { floatArrayOf(width) }
    Box(
        id = "ee-splitter",
        tags = listOf("ee-splitter"),
        modifier = Modifier.size(5.px, 100.percent)
            .input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress { dragStart[0] = width }
            .onDrag { event ->
                onWidthChange(dragStart[0] - event.dragTotalX)
                event.consume()
            },
    )
}

@Composable
private fun EntityViewport(session: EntityEditorSession) {
    var viewport by remember { mutableStateOf(UiRect.Zero) }
    Column(tags = listOf("ee-viewport"), modifier = Modifier.onPlaced { viewport = it }) {
        ViewportHeader(session, viewport)
        EntityPortrait(session)
    }
}

@Composable
private fun EntityPortrait(session: EntityEditorSession) {
    val entity = session.entity
    var area by remember { mutableStateOf(UiRect.Zero) }
    var dragStart by remember(session) { mutableStateOf<UiEntityView?>(null) }

    LaunchedEffect(session) {
        while (true) {
            withFrameNanos { }
            if (session.autoRotate) {
                session.view = session.view.copy(yaw = (session.view.yaw + 0.35f) % 360f)
            }
        }
    }

    Box(
        id = "ee-viewport-${session.entityId}",
        tags = listOf("ee-portrait"),
        modifier = Modifier.onPlaced { area = it }
            .input(hoverable = true, draggable = true)
            .onPress {
                session.autoRotate = false
                dragStart = session.view
            }
            .onDrag { event ->
                val start = dragStart ?: return@onDrag
                session.autoRotate = false
                session.view = if (event.button == 1) {
                    start.copy(
                        offsetX = start.offsetX + event.dragTotalX,
                        offsetY = start.offsetY + event.dragTotalY,
                    )
                } else {
                    start.copy(
                        yaw = (start.yaw - event.dragTotalX / 2f) % 360f,
                        pitch = (start.pitch - event.dragTotalY / 2f).coerceIn(-75f, 75f),
                    )
                }
                event.consume()
            }
            .onRelease {
                dragStart = null
            }
            .onScroll { event ->
                val factor = if (event.scrollY > 0f) 0.9f else 1.1f
                session.view = session.view.copy(zoom = (session.view.zoom * factor).coerceIn(0.2f, 8f))
                event.consume()
            },
    ) {
        if (entity == null) {
            Text(EntityEditorLang.noPreview, tags = listOf("insp-hint"))
        } else {
            val bounds = portraitBounds(entity)
            if (area.width > 0f && area.height > 0f) {
                Entity(entity, view = session.view.fitted(entity, area, bounds), modifier = Modifier.size(100.percent, 100.percent))
            }
        }
    }
}

/** Keep the framing stable during animation. Refit on authored geometry changes and model loads. */
@Composable
private fun portraitBounds(entity: GameEntity): Bounds3f? {
    val scene = entity.sceneOrNull ?: return null
    var revision by remember(scene) { mutableIntStateOf(0) }
    DisposableEffect(scene) {
        val changes = scene.onChanged.register { event ->
            when (event) {
                is SceneChangedEvent.Activity, is SceneChangedEvent.Hierarchy, is SceneChangedEvent.Transform -> revision++
                is SceneChangedEvent.Component -> {
                    if (event.change == ComponentChange.Removed || event.owner.components[event.id] is Bounded) revision++
                }
                else -> Unit
            }
        }
        onDispose { changes.close() }
    }
    val bounds by produceState<Bounds3f?>(null, scene, revision) {
        withContext(Minecraft.getInstance().asCoroutineDispatcher()) {
            fun measure() {
                if (scene.isClosed) return
                scene.children.forEach { it.ensureModelsReady() }
                value = scene.children.mapNotNull { it.calculateBounds() }.reduceOrNull(Bounds3f::merge)
            }
            val models = scene.children.flatMap { it.activeModelMounts() }.map { it.flow }.distinct()
            if (models.isEmpty()) measure() else combine(models) { Unit }.collect { measure() }
        }
    }
    return bounds
}

/** The renderer anchors a portrait at the feet. Orbit and zoom around its visual center instead. */
private fun UiEntityView.fitted(entity: GameEntity, area: UiRect, bounds: Bounds3f?): UiEntityView {
    val center = bounds?.center
    val size = bounds?.size
    val diameter = hypot(size?.x ?: entity.bbWidth, size?.z ?: entity.bbWidth)
    val height = hypot(size?.y ?: entity.bbHeight, diameter)
    val original = UiEntityView.Portrait.scale(area.width, area.height, entity.bbWidth, entity.bbHeight)
    val fitted = scale(area.width, area.height, diameter, height)
    if (!original.isFinite() || !fitted.isFinite() || original <= 0f || fitted <= 0f) return this

    val yawAngle = yaw.deg
    val pitchAngle = pitch.deg
    val x = center?.x ?: 0f
    val y = center?.y ?: (entity.bbHeight * 0.5f)
    val z = center?.z ?: 0f
    val centerX = x * yawAngle.cos - z * yawAngle.sin
    val centerZ = x * yawAngle.sin + z * yawAngle.cos
    val centerY = y * pitchAngle.cos - centerZ * pitchAngle.sin
    return copy(
        zoom = fitted / original,
        offsetX = offsetX + fitted * centerX,
        offsetY = offsetY + fitted * centerY - area.height * 0.5f,
    )
}

@Composable
private fun ViewportHeader(session: EntityEditorSession, viewport: UiRect) {
    val snapshot = session.snapshot
    val showStats = viewport.width >= 500f && viewport.height >= 300f
    if (viewport.width < 220f) {
        Column(tags = listOf("ee-compact-heading")) {
            Text(snapshot.title, tags = listOf("ee-title"))
            if (viewport.width < 106f) {
                Column(tags = listOf("ee-toolbar")) { ViewportControls(session, showInfo = true) }
            } else {
                Row(tags = listOf("ee-toolbar")) { ViewportControls(session, showInfo = true) }
            }
        }
    } else {
        Row(tags = listOf("ee-viewport-heading")) {
            val tags = if (showStats) listOf("ee-toolbar", "wide") else listOf("ee-toolbar")
            Row(tags = tags) { ViewportControls(session, showInfo = false) }
            Column(
                id = "ee-viewport-title",
                tags = listOf("ee-viewport-title"),
                modifier = Modifier.tooltipOnHover("${snapshot.title}\n${snapshot.typeId}"),
            ) {
                Text(snapshot.title, tags = listOf("ee-title"))
                Text(snapshot.typeId, tags = listOf("ee-subtitle"))
            }
            if (showStats) ViewportStats(session) else ViewportInfo(session)
        }
    }
}

@Composable
private fun ViewportControls(session: EntityEditorSession, showInfo: Boolean) {
    ToolbarToggle("ee-rotate", EntityEditorIcons.RELOAD, EntityEditorLang.autoRotate, session.autoRotate) {
        session.autoRotate = !session.autoRotate
    }
    ToolbarToggle("ee-reset", EntityEditorIcons.ZOOM_RESET, EntityEditorLang.resetView, false) {
        session.autoRotate = false
        session.view = UiEntityView.Portrait
    }
    if (showInfo) ViewportInfo(session)
}

@Composable
private fun ViewportInfo(session: EntityEditorSession) {
    Box(
        id = "ee-viewport-info",
        tags = listOf("ee-chip", "info"),
        modifier = Modifier.tooltipOnHover(enabled = true) {
            Column(tags = listOf("ee-viewport-info")) {
                Text(session.snapshot.title, tags = listOf("ee-title"))
                Text(session.snapshot.typeId, tags = listOf("ee-subtitle"))
                ViewportStats(session)
            }
        },
    ) {
        Image(Assets.Hollowengine.Textures.Gui.Icons.INFO_ID, tags = listOf("ee-chip-icon"))
    }
}

@Composable
private fun ToolbarToggle(id: String, icon: String, tooltip: String, active: Boolean, onToggle: () -> Unit) {
    Box(
        id = id,
        tags = if (active) listOf("ee-chip", "selected") else listOf("ee-chip"),
        modifier = Modifier.input(hoverable = true, clickable = true)
            .cursor(UiCursorShape.HAND)
            .tooltipOnHover(tooltip)
            .onClick { onToggle() },
    ) {
        Image(icon, tags = listOf("ee-chip-icon"))
    }
}

@Composable
private fun ViewportStats(session: EntityEditorSession) {
    val entity = session.entity
    Column(tags = listOf("ee-stats")) {
        if (session.totalSceneNodes > 1) {
            StatRow(EntityEditorLang.statNodes, session.totalSceneNodes.toString())
        }
        StatRow(EntityEditorLang.statComponents, session.entries.size.toString())
        StatRow(EntityEditorLang.statScripts, session.attachedScripts.size.toString())
        (entity as? LivingEntity)?.let { living ->
            StatRow(
                EntityEditorLang.statHealth,
                "${formatUiNumber(living.health.toDouble(), false)} / ${formatUiNumber(living.maxHealth.toDouble(), false)}",
            )
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(tags = listOf("ee-stat-row")) {
        Text(label, tags = listOf("ee-stat-label"), modifier = Modifier.grow(1f))
        Text(value, tags = listOf("ee-stat-value"))
    }
}
