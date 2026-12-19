package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace

internal class CutsceneSceneDocument(
    private val path: String, asset: CutsceneAsset, bytes: ByteArray,
) : EmbeddedSceneDocument<CutscenePlacement>(
    Content(asset.scene, asset.animation, asset.placement), path.substringAfterLast('/').substringBeforeLast('.'), bytes,
) {
    override val widgetTemplates = listOf("caption", "dialogue", "letterbox", "fade").map { name ->
        WidgetTemplate(name, "hollowengine.gui.ide.cutscene.templates.$name") { CutsceneTemplates.widget(name) }
    }

    override fun readContent(bytes: ByteArray): Content<CutscenePlacement> {
        val resource = CutsceneStorage.read(bytes, path)
        require(resource is CutsceneAsset) { "Reopen the file to switch cutscene formats" }
        return Content(resource.scene, resource.animation, resource.placement)
    }

    override fun writeContent(content: Content<CutscenePlacement>) =
        CutsceneStorage.encode(CutsceneAsset(content.scene, content.animation, content.settings))

    var location by mutableStateOf<CutsceneLocation?>(null)
        private set
    var trial by mutableStateOf<CutscenePlacement?>(null)
        private set
    val shown get() = trial ?: settings
    private val resolution by derivedStateOf { shown.resolve(location) }
    override val previewSpace: SceneWorldSpace?
        get() = if (location == null) null else resolution.basis?.space

    override val diagnostics: List<String>
        get() = listOfNotNull(resolution.problem?.let {
            "hollowengine.gui.ide.cutscene.placement.${it.name.lowercase()}".lang(
                shown.reference?.uuid?.toString() ?: "", shown.dimension.orEmpty()
            )
        })

    override fun onSettingsChanged() {
        trial = null
    }

    fun refresh(next: CutsceneLocation?) {
        location = next
    }

    fun preview(target: LoadedLandmark) {
        val current = location ?: return
        if (current.landmarks[target.key.uuid] != target) return
        trial = settings.changeBase(current, target, preserveWorld = false).takeUnless { it == settings }
    }

    fun previewMap() {
        val current = location ?: return
        if (settings.reference == null) resetPreview()
        else if (settings.resolve(current).basis != null) trial = settings.changeBase(current, null, preserveWorld = true)
    }

    fun resetPreview() {
        trial = null
    }

    fun commit(target: CutsceneLandmark?, preserveWorld: Boolean) {
        val current = location ?: return
        val actor = if (target == null) null else current.landmarks[target.uuid]?.takeIf { it.key == target } ?: return
        if (preserveWorld && settings.resolve(current).basis == null) return
        changeSettings(settings.changeBase(current, actor, preserveWorld), UndoLabel(CutsceneLang.ORIGIN))
        trial = null
    }

    fun moveToPlayer() {
        val map = currentMapPlacement() ?: return
        changeSettings(map, UndoLabel(CutsceneLang.ORIGIN_MOVE_HERE))
        trial = null
    }

    fun updateMap(offset: CutsceneBasis, axis: String) {
        if (trial != null || settings.reference != null) return
        changeSettings(settings.copy(offset = offset, dimension = settings.dimension ?: location?.dimension), UndoLabel(CutsceneLang.ORIGIN), "origin-$axis")
    }

    fun refreshFromGame() = refresh(Minecraft.getInstance().level?.let { CutsceneLandmarks.capture(it) })

    /** Scene snapshots are taken on the game thread, not from inspector composition. */
    fun observe(): AutoCloseable {
        var previous: ClientLevel? = null
        var dirty = true
        val loaded = EntityLoadedEvent.register { event ->
            if (event.entity.level().isClientSide && CutsceneLandmarks.supports(event.entity)) dirty = true
        }
        val removed = EntityEvent.ClientRemoved.register { if (CutsceneLandmarks.supports(it.entity)) dirty = true }
        val tick = TickEvent.Client.register { event ->
            val level = event.minecraft.level
            if (previous !== level || dirty) {
                previous = level
                dirty = false
                refreshFromGame()
            }
        }
        return AutoCloseable {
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
