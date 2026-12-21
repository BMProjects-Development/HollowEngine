package ru.hollowhorizon.hollowengine.addons.narrative.client

import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutscenePlayer
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStorage
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneFileType
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneIcon
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneTemplate
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutscene
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutsceneItem
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.bindingAction
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.WorldSelection
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.isCutscenePath
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryGraphFilePreview
import ru.hollowhorizon.hollowengine.client.camera.CameraDirector
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeLanguageService
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonExtensions
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scripting.ide.JsonScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry

@ClientOnly
internal object NarrativeClient {
    fun register(extensions: HollowAddonExtensions) {
        extensions.onUnload {
            Minecraft.getInstance().execute {
                WorldSelection.cancel()
                CutscenePlayer.unload()
            }
        }
        extensions.register(CameraDirector.sources, "story", StoryCameraSystem)
        extensions.registerIdeFileType(CutsceneFileType)
        extensions.register(HollowIdeExtensionPoints.WORLD_SCENE_ACTIONS, "cutscene", WorldSceneAction(::createCutsceneItem))
        extensions.registerIdeProjectActions("cutscene", { context ->
            val root = CutsceneStorage.ROOT_READABLE_PATH
            if (context.isDirectory && (context.path == root || context.path.startsWith("$root/"))) {
                CutsceneTemplate.entries.map { template ->
                    HollowIdeProjectAction("cutscene_${template.name.lowercase()}", template.label, CutsceneIcon) {
                        createCutscene(it.ide, template, it.path)
                    }
                }
            } else if (!context.isDirectory && isCutscenePath(context.path)) {
                listOf(bindingAction())
            } else emptyList()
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
