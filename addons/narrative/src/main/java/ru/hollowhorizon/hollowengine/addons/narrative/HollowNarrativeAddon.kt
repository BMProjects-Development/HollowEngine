package ru.hollowhorizon.hollowengine.addons.narrative

import kotlinx.coroutines.CoroutineScope
import ru.hollowhorizon.hollowengine.addons.narrative.client.NarrativeClient
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneStreams
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.registerCutsceneCommands
import ru.hollowhorizon.hollowengine.addons.narrative.scene.DialogueCommands
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryCommands
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryScripts
import ru.hollowhorizon.hollowengine.addons.narrative.story.TeamProviders
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryTeamOwners
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonContext
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEntrypoint
import ru.hollowhorizon.hollowengine.common.addons.extensions
import ru.hollowhorizon.hollowengine.common.commands.onRegisterCommands
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterCommandsEvent
import ru.hollowhorizon.hollowengine.common.scripting.*
import ru.hollowhorizon.hollowengine.common.scripting.reload.ServerReloadScriptsEvent
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptTranslators
import ru.hollowhorizon.hollowengine.common.utils.currentServerOrNull
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient

/**
 * Dialogues, stories and cutscenes. NPCs and their action channels stay in the engine;
 * this addon builds stories on top of them.
 */
class HollowNarrativeAddon : HollowAddonEntrypoint {
    override suspend fun load(context: HollowAddonContext, scope: CoroutineScope) {
        ScriptTranslators.register(StoryScripts.EXTENSION, StoryScripts)
        val teamEvents = TeamProviders.listenFtb()
        context.extensions.onUnload {
            teamEvents.close()
            ScriptTranslators.unregister(StoryScripts.EXTENSION)
            StoryScripts.stop()
            currentServerOrNull()?.let { server -> server.execute {
                StoryTeamOwners.close(server)
                CutsceneStreams.close(server)
            } }
        }
        if (isPhysicalClient) NarrativeClient.register(context.extensions)
    }

    @SubscribeEvent
    fun addDefaultImports(event: ScriptDefaultImportsEvent) {
        when (event.suffix) {
            RELOAD_SCRIPT_EXTENSION -> event.defaultImports += RELOAD_IMPORTS + STORY_PACKAGES
            NODE_SCRIPT_EXTENSION -> event.defaultImports += NODE_IMPORTS + STORY_PACKAGES
            STARTUP_SCRIPT_EXTENSION, SERVER_CONSOLE_SCRIPT_EXTENSION -> event.defaultImports += STORY_PACKAGES
        }
    }

    /** Stories call what scripts declare, so they load after the scripts of this reload. */
    @SubscribeEvent
    fun afterReloadScripts(event: ServerReloadScriptsEvent.Post) = StoryScripts.reload()

    @SubscribeEvent(-1)
    fun registerCommands(event: RegisterCommandsEvent) {
        val root = requireNotNull(event.dispatcher.root.getChild("hollowengine")) {
            "The HollowEngine root command must be registered before addon commands"
        }
        event.dispatcher.onRegisterCommands {
            root.name { registerCutsceneCommands() }
        }
        DialogueCommands.register(root)
        StoryCommands.register(root)
    }

    private companion object {
        const val DIALOGUE_PACKAGE = "ru.hollowhorizon.hollowengine.addons.narrative.scene.*"
        val STORY_PACKAGES = listOf(
            "ru.hollowhorizon.hollowengine.addons.narrative.story.*",
            "ru.hollowhorizon.hollowengine.addons.narrative.npcs.*",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneControlled",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneHandle",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneResult",
            "ru.hollowhorizon.hollowengine.addons.narrative.scene.commands.showCutscene",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.currentCutscene",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.CutsceneParticipantReleased",
            "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.cutsceneRunId",
        )

        val RELOAD_IMPORTS = listOf(DIALOGUE_PACKAGE)

        /** Nodes start dialogues and play cutscenes for players. */
        val NODE_IMPORTS = listOf(DIALOGUE_PACKAGE) + listOf(
            "playCutscene",
            "playCutsceneAt",
            "playCutsceneNear",
            "playCutsceneHere",
            "skipCutscene",
            "stopCutscene",
            "cutscene",
            "onCutsceneEvent"
        ).map { "ru.hollowhorizon.hollowengine.addons.narrative.cutscene.$it" }
    }
}
