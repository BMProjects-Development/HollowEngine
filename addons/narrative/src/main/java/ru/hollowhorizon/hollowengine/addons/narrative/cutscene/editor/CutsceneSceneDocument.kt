package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneAsset
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStorage
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneTemplates
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument

internal class CutsceneSceneDocument(
    private val path: String, asset: CutsceneAsset, bytes: ByteArray,
) : EmbeddedSceneDocument(
    Content(asset.scene, asset.animation), path.substringAfterLast('/').substringBeforeLast('.'), bytes,
) {
    override val widgetTemplates = listOf("caption", "dialogue", "letterbox", "fade").map { name ->
        WidgetTemplate(name, "hollowengine.gui.ide.cutscene.templates.$name") { CutsceneTemplates.widget(name) }
    }

    override fun readContent(bytes: ByteArray): Content {
        val resource = CutsceneStorage.read(bytes, path)
        require(resource is CutsceneAsset) { "Reopen the file to switch cutscene formats" }
        return Content(resource.scene, resource.animation)
    }

    override fun writeContent(content: Content) = CutsceneStorage.encode(CutsceneAsset(content.scene, content.animation))
}
