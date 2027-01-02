package ru.hollowhorizon.hollowengine.addons.narrative.client

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutscenePlayer
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStorage
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneTemplates
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneFileType
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneIcon
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.CutsceneTemplate
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutscene
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.createCutsceneItem
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.WorldSelection
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryGraphFilePreview
import ru.hollowhorizon.hollowengine.client.camera.CameraDirector
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeLanguageService
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetCreateContext
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetCreationLocation
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetType
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonExtensions
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scripting.ide.JsonScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry

private object CutsceneAssetType : EditorAssetType {
    override val id: String = "cutscene"
    override val extensions: List<String> = listOf(CutsceneStorage.EXTENSION)
    override val supportsCompanionDir: Boolean = true
    override val defaultFileName: String = "cutscene"
    override val creationLocation: AssetCreationLocation = AssetCreationLocation.ProjectAssets(CutsceneStorage.DEFAULT_FOLDER)

    override fun listCandidates(): Collection<String> = CutsceneStorage.names(LogicalSide.CLIENT)

    override fun createBytes(context: AssetCreateContext): ByteArray = CutsceneStorage.encode(CutsceneTemplates.blank())
}

@ClientOnly
internal object NarrativeClient {
    fun register(extensions: HollowAddonExtensions) {
        extensions.registerIdeAssetType(CutsceneAssetType)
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
            val clean = context.path.replace('\\', '/').trim('/')
            if (context.isDirectory && clean.startsWith("assets/") && clean.length > "assets/".length) {
                listOf(
                    HollowIdeProjectAction(
                        id = "cutscene",
                        label = Lang.Hollowengine.Gui.Ide.Cutscene.CATEGORY,
                        icon = CutsceneIcon,
                        section = HollowIdeProjectActionSection.CREATE,
                        children = CutsceneTemplate.entries.map { template ->
                            HollowIdeProjectAction("cutscene_${template.name.lowercase()}", template.label, CutsceneIcon) {
                                createCutscene(it.ide, template, it.path)
                            }
                        },
                    ),
                )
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
