package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.commands.arguments.EntityArgument
import net.minecraft.commands.arguments.ResourceLocationArgument
import net.minecraft.commands.arguments.UuidArgument
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.common.commands.CommandExtension
import ru.hollowhorizon.hollowengine.common.commands.arg
import ru.hollowhorizon.hollowengine.common.commands.sendFailure
import ru.hollowhorizon.hollowengine.common.commands.sendSuccess
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import ru.hollowhorizon.hollowengine.common.utils.mcTranslate
import java.util.UUID

private typealias Context = CommandContext<CommandSourceStack>

internal fun CommandExtension.registerCutsceneCommands() {
    "cutscene" {
        requires { hasPermission(PlayerPermissions.GAMEMASTER) }

        "play"(nameArgument()) {
            executes { play(listOf(source.playerOrException)) }
        }
        "play"(nameArgument(), arg("viewers", EntityArgument.players())) {
            executes { play(viewers()) }
            "shared" {
                executes { play(viewers(), shared = true) }
            }
        }
        "list" {
            executes {
                val runs = CutsceneStreams.active(source.level)
                for (run in runs) sendSuccess(false) { run.entry() }
                if (runs.isEmpty()) sendSuccess(false) { Lang.Hollowengine.Commands.Cutscene.EMPTY.mcTranslate }
                runs.size
            }
        }
        "join"(runArgument()) {
            executes { join(listOf(source.playerOrException)) }
        }
        "join"(runArgument(), arg("viewers", EntityArgument.players())) {
            executes { join(viewers()) }
        }
        viewerCommand("stop", skip = false)
        viewerCommand("skip", skip = true)
        "cancel"(runArgument()) {
            executes { report(if (handle()?.stop() == true) 1 else 0) }
        }
        "finish"(runArgument()) {
            executes { report(if (handle()?.skip() == true) 1 else 0) }
        }
    }
}

private fun CommandExtension.viewerCommand(name: String, skip: Boolean) {
    name {
        executes { end(listOf(source.playerOrException), skip) }
    }
    name(arg("viewers", EntityArgument.players())) {
        executes { end(viewers(), skip) }
    }
}

private fun nameArgument() = arg<ResourceLocation, CommandSourceStack>("name", ResourceLocationArgument.id()).suggests { _, builder ->
    SharedSuggestionProvider.suggest(CutsceneStorage.names(LogicalSide.SERVER), builder)
}

private fun runArgument() = arg<UUID, CommandSourceStack>("id", UuidArgument.uuid()).suggests { context, builder ->
    SharedSuggestionProvider.suggest(CutsceneStreams.active(context.source.level).map { it.id.toString() }, builder)
}

private fun Context.viewers() = EntityArgument.getPlayers(this, "viewers")

private fun Context.handle(): CutsceneHandle? {
    val id = UuidArgument.getUuid(this, "id")
    return CutsceneStreams.active(source.level).firstOrNull { it.id == id }
}

private fun CutsceneHandle.entry() = Lang.Hollowengine.Commands.Cutscene.ENTRY.mcTranslate(id.toString(), path, viewers.size)

private fun Context.play(viewers: Collection<ServerPlayer>, shared: Boolean = false): Int = try {
    val path = ResourceLocationArgument.getId(this, "name").toString()
    val run = CutsceneStreams.start(source.level, path, viewers, false, CutsceneAnchor.WHERE_RECORDED, shared)
    sendSuccess { run.entry() }
    viewers.size
} catch (failure: Exception) {
    sendFailure(Lang.Hollowengine.Commands.Cutscene.FAILED.mcTranslate(failure.message ?: failure.javaClass.simpleName))
}

private fun Context.join(viewers: Collection<ServerPlayer>): Int {
    val run = handle() ?: return report(0)
    return report(viewers.count(run::addViewer))
}

private fun Context.end(viewers: Collection<ServerPlayer>, skip: Boolean) =
    report(viewers.count { CutsceneStreams.endShow(it, skip) })

private fun Context.report(count: Int): Int {
    if (count == 0) return sendFailure(Lang.Hollowengine.Commands.Cutscene.REFUSED.mcTranslate)
    sendSuccess { Lang.Hollowengine.Commands.Cutscene.CHANGED.mcTranslate(count) }
    return count
}
