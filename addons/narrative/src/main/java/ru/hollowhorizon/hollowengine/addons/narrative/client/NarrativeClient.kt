package ru.hollowhorizon.hollowengine.addons.narrative.client

import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneCameraSystem
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStorage
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneFileType
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneIcon
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneLang
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutscene
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutsceneItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryGraphFilePreview
import ru.hollowhorizon.hollowengine.client.camera.CameraDirector
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeLanguageService
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonExtensions
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scripting.ide.JsonScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry

/**
 * What the addon adds to the client: the cutscene and dialogue cameras, the cutscene
 * and story editors in the IDE.
 */
@ClientOnly
internal object NarrativeClient {
    /** A cutscene is the more specific instruction, so it holds the camera over a dialogue's own. */
    private const val CUTSCENE_CAMERA_PRIORITY = 10

    fun register(extensions: HollowAddonExtensions) {
        extensions.register(CameraDirector.sources, "cutscene", CutsceneCameraSystem, CUTSCENE_CAMERA_PRIORITY)
        extensions.register(CameraDirector.sources, "story", StoryCameraSystem)
        extensions.registerIdeFileType(CutsceneFileType)
        extensions.register(HollowIdeExtensionPoints.WORLD_SCENE_ACTIONS, "cutscene", WorldSceneAction(::createCutsceneItem))
        extensions.registerIdeProjectActions("cutscene", { context ->
            val root = CutsceneStorage.ROOT_READABLE_PATH
            if (context.isDirectory && (context.path == root || context.path.startsWith("$root/"))) listOf(
                HollowIdeProjectAction("cutscene", CutsceneLang.CREATE.lang, CutsceneIcon) {
                    createCutscene(it.ide, directory = it.path)
                },
                HollowIdeProjectAction("cutscene_example", "hollowengine.gui.ide.cutscene.example".lang, CutsceneIcon) {
                    createCutscene(it.ide, example = true, directory = it.path)
                },
            ) else emptyList()
        })
        extensions.register(UiDefinitionRegistry.builtInOverlays, "speech", DialogueOverlays.speech)
        extensions.register(UiDefinitionRegistry.builtInOverlays, "choice", DialogueOverlays.choice)
        extensions.registerIdePreview(StoryGraphFilePreview)
        extensions.registerIdeLanguage(
            HollowIdeLanguageService.extensions(
                "story",
                listOf("story")
            ) { JsonScriptingAnalyzer })
        extensions.registerIdeScriptTemplate(
            HollowIdeScriptTemplate.fromResource(
                id = "dialogue",
                label = "Dialogue",
                extension = ".story",
                defaultName = "dialogue",
                resource = "dialogue.story",
                owner = NarrativeClient::class.java,
            ),
        )
    }
}
