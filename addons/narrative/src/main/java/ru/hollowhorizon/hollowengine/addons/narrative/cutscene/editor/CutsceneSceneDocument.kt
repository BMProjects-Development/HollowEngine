package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.entity.EntityEditorClient
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace

internal data class CutsceneSettings(
    val placement: CutscenePlacement, val playerBackground: Boolean, val participants: List<CutsceneLandmark>,
)

private fun CutsceneAsset.settings() = CutsceneSettings(placement, playerBackground, participants)

internal class CutsceneSceneDocument(
    private val path: String, asset: CutsceneAsset, bytes: ByteArray,
) : EmbeddedSceneDocument<CutsceneSettings>(
    Content(asset.scene, asset.animation, asset.settings()), path.substringAfterLast('/').substringBeforeLast('.'), bytes,
) {
    override val widgetTemplates = listOf("caption", "dialogue", "letterbox", "fade").map { name ->
        WidgetTemplate(name, "hollowengine.gui.ide.cutscene.templates.$name") { CutsceneTemplates.widget(name) }
    }

    override fun readContent(bytes: ByteArray): Content<CutsceneSettings> {
        val resource = CutsceneStorage.read(bytes, path)
        return Content(resource.scene, resource.animation, resource.settings())
    }

    private fun Content<CutsceneSettings>.asset() =
        CutsceneAsset(scene, animation, settings.placement, settings.playerBackground, settings.participants)

    override fun writeContent(content: Content<CutsceneSettings>) = CutsceneStorage.encode(content.asset())

    val bindings = BindingSession(this)
    val filePath get() = path
    val asset get() = content.asset()

    fun applyBindings(next: CutsceneAsset) {
        changeContent(Content(next.scene, next.animation, next.settings()), UndoLabel(BINDINGS + "title"))
    }

    fun requestCopy(row: BindingEntry): Boolean {
        val origin = shown.resolve(location).basis ?: return false
        val pose = row.basis?.relativeTo(origin)?.space ?: return false
        val name = row.name.ifBlank { row.rootName ?: return false }
        requestVisualCopy(row.key.uuid, row.source ?: return false, name, pose)
        return true
    }

    override fun configureVisualCopy(copy: VisualCopy) = bindings.configureCopy(copy)

    fun confirmCopy(name: String, hideOriginal: Boolean): Boolean {
        val copy = bindings.pendingCopy ?: return false
        if (!insertVisualCopy(copy, name, hideOriginal)) return false
        bindings.dismiss()
        return true
    }

    override fun autosaveSnapshot() = if (bindings.blocked) null else super.autosaveSnapshot()

    var location by mutableStateOf<CutsceneLocation?>(null)
        private set
    var trial by mutableStateOf<CutscenePlacement?>(null)
        private set
    init {
        history.cancelPreview = {
            val active = trial != null
            if (active) resetPreview()
            active
        }
    }
    val placement get() = settings.placement
    override val participantGroup get() = (BINDINGS + "actors").lang
    override fun participantActions(id: UUID?) = bindings.actions(id)
    override val pickingParticipant get() = bindings.pipette
    override val pickingSurface get() = bindings.pipette && bindings.dialog == Pick.ORIGIN
    override fun pickParticipant(id: UUID?) = bindings.hit(id)

    override fun pickSurface(point: Vec3) {
        if (!pickingSurface) return
        val dimension = location?.dimension ?: return
        val basis = resolution.basis ?: return
        val offset = basis.copy(x = point.x, y = point.y, z = point.z)
        bindings.dismiss()
        changePlacement(CutscenePlacement(dimension, offset = offset), UndoLabel(CutsceneLang.ORIGIN))
        trial = null
    }

    override val participants by derivedStateOf {
        val base = resolution.basis
        if (base == null) emptyList() else settings.participants.mapNotNull { key ->
            val row = bindings.entry(key) ?: return@mapNotNull null
            val name = row.rootName ?: return@mapNotNull null
            Participant(key.uuid, row.name.ifBlank { name }, name,
                row.source ?: return@mapNotNull null, row.body?.relativeTo(base)?.space ?: return@mapNotNull null,
                row.state == BodyState.LIVE, key.kind == LandmarkKind.NPC)
        }
    }
    override val previewWorldBackground get() = settings.playerBackground
    val shown get() = trial ?: placement

    fun setPlayerBackground(enabled: Boolean) {
        changeSettings(settings.copy(playerBackground = enabled), UndoLabel(Lang.Hollowengine.Gui.Ide.Cutscene.PLAYER_BACKGROUND))
    }

    private fun changePlacement(next: CutscenePlacement, label: UndoLabel, key: String? = null) {
        changeSettings(settings.copy(placement = next), label, key)
    }
    private val resolution by derivedStateOf { shown.resolve(location) }
    override val previewSpace: SceneWorldSpace?
        get() = if (location == null) null else resolution.basis?.space

    override val diagnostics: List<String>
        get() = buildList {
            if (bindings.pipette) add(bindingText(if (pickingSurface) "pick_surface" else "pick_hint"))
            resolution.problem?.let {
                add("hollowengine.gui.ide.cutscene.placement.${it.name.lowercase()}".lang(
                    shown.reference?.uuid?.toString() ?: "", shown.dimension.orEmpty()
                ))
            }
        }

    override fun onSettingsChanged() {
        trial = null
        bindings.invalidateBindings()
    }

    fun refresh(next: CutsceneLocation?) {
        location = next
    }

    fun preview(target: LoadedLandmark) {
        val current = location ?: return
        if (current.landmarks[target.key.uuid] != target) return
        trial = placement.changeBase(current, target, preserveWorld = false).takeUnless { it == placement }
    }

    fun previewMap() {
        val current = location ?: return
        if (placement.reference == null) resetPreview()
        else if (placement.resolve(current).basis != null) trial = placement.changeBase(current, null, preserveWorld = true)
    }

    fun resetPreview() {
        trial = null
    }

    fun commit(target: CutsceneLandmark?, preserveWorld: Boolean) {
        val current = location ?: return
        val actor = if (target == null) null else current.landmarks[target.uuid]?.takeIf { it.key == target } ?: return
        if (preserveWorld && placement.resolve(current).basis == null) return
        changePlacement(placement.changeBase(current, actor, preserveWorld), UndoLabel(CutsceneLang.ORIGIN))
        trial = null
    }

    fun moveToPlayer() {
        val map = currentMapPlacement() ?: return
        changePlacement(map, UndoLabel(CutsceneLang.ORIGIN_MOVE_HERE))
        trial = null
    }

    fun resetOrigin() {
        changePlacement(CutscenePlacement(location?.dimension), UndoLabel(CutsceneLang.ORIGIN))
        trial = null
    }

    fun updateMap(offset: CutsceneBasis, axis: String) {
        if (trial != null || placement.reference != null) return
        changePlacement(placement.copy(offset = offset, dimension = placement.dimension ?: location?.dimension), UndoLabel(CutsceneLang.ORIGIN), "origin-$axis")
    }

    fun refreshFromGame() = refresh(Minecraft.getInstance().level?.let { bindings.location(it) })

    /** Scene snapshots are taken on the game thread, not from inspector composition. */
    fun observe(): AutoCloseable {
        bindings.observe()
        var previous: ClientLevel? = null
        var dirty = true
        var refreshRegistry = false
        val edits = EntityEditorClient.snapshots.register { event ->
            if (bindings.uses(event.state.entityUuid)) bindings.refresh()
        }
        val loaded = EntityLoadedEvent.register { event ->
            if (event.entity.level().isClientSide && CutsceneLandmarks.supports(event.entity)) {
                dirty = true
                if (bindings.uses(event.entity.uuid)) refreshRegistry = true
            }
        }
        val removed = EntityEvent.ClientRemoved.register {
            if (CutsceneLandmarks.supports(it.entity)) {
                dirty = true
                if (bindings.uses(it.entity.uuid)) refreshRegistry = true
            }
        }
        val tick = TickEvent.Client.register { event ->
            val level = event.minecraft.level
            if (previous !== level || dirty) {
                val changed = previous !== level
                previous = level
                dirty = false
                if (changed) bindings.enter(level)
                else if (refreshRegistry) bindings.refresh()
                refreshRegistry = false
                refreshFromGame()
            }
        }
        return AutoCloseable {
            bindings.leave()
            edits.close()
            tick.close()
            loaded.close()
            removed.close()
        }
    }

    @Composable
    override fun RootInspector() = PlacementInspector(this)
}

internal fun currentMapPlacement(): CutscenePlacement? {
    val player = Minecraft.getInstance().player ?: return null
    return CutscenePlacement(
        dimension = player.level().dimension().location().toString(),
        offset = CutsceneBasis(player.x, player.y, player.z),
    )
}
