package ru.hollowhorizon.hollowengine.common.scripting

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemStack
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Import
import ru.hollowhorizon.hollowengine.common.scripting.console.ServerConsoleScript
import ru.hollowhorizon.hollowengine.common.scripting.mixins.MixinScript
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.scripting.reload.ReloadScript
import ru.hollowhorizon.hollowengine.common.scripting.reload.ServerReloadContext
import ru.hollowhorizon.hollowengine.common.scripting.startup.StartupScript
import ru.hollowhorizon.hollowengine.common.scripting.ui.UiScript
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.scripting.ScriptClassProvider as Provider

const val NODE_SCRIPT_EXTENSION = "node.kts"
const val UI_SCRIPT_EXTENSION = "ui.kts"
const val RELOAD_SCRIPT_EXTENSION = "reload.kts"
const val STARTUP_SCRIPT_EXTENSION = "startup.kts"
const val CONSOLE_SCRIPT_EXTENSION = "console.kts"
const val SERVER_CONSOLE_SCRIPT_EXTENSION = "server-console.kts"
const val MIXIN_SCRIPT_EXTENSION = "mixin.kts"
private const val CLIENT_RELOAD_CONTEXT = "ru.hollowhorizon.hollowengine.client.scripting.ClientReloadContext"
private const val CONSOLE_SCRIPT = "ru.hollowhorizon.hollowengine.client.scripting.ConsoleScript"

object DefaultScriptDefinitions {
    private val definitions by lazy(::createProviders)

    fun providerFor(fileName: String): Provider? =
        providers().asSequence()
            .filter { fileName.endsWith(it.extension) }
            .maxByOrNull { it.extension.length }

    fun providers(): List<Provider> {
        val registered = definitions.toMutableList()
        ScriptDefinitionsEvent.post(ScriptDefinitionsEvent(registered))
        require(registered.map(Provider::extension).distinct().size == registered.size) {
            "Script suffixes must be unique"
        }
        return registered.map { provider ->
            val imports = provider.defaultImports.toMutableList()
            ScriptDefaultImportsEvent.post(ScriptDefaultImportsEvent(provider.extension, imports))
            provider.copy(defaultImports = imports.distinct())
        }
    }

    /**
     * What a script compiled while mixins are prepared may consist of: mixin scripts and the plain scripts
     * they import. Unlike the rest, building these names no Minecraft class.
     */
    fun earlyProviders(): List<Provider> = listOf(plainProvider(), mixinProvider())

    private fun plainProvider(): Provider = Provider("kts", "kotlin.Any", defaultImports = listOf(Import::class.qualifiedName!!))

    private fun mixinProvider(): Provider = Provider(
        extension = MIXIN_SCRIPT_EXTENSION,
        baseClass = MixinScript::class.qualifiedName!!,
        defaultImports = listOf(
            "ru.hollowhorizon.hollowengine.common.scripting.mixins.*",
            "ru.hollowhorizon.hollowengine.common.scripting.mixins.Point.*",
            Import::class.qualifiedName!!,
        ),
        // Accepts @file:ClientSide: such a script's mixins are left out on a dedicated server.
        clientSideReceivers = emptyList(),
    )

    private fun createProviders(): List<Provider> {
        return buildList {
            this += plainProvider()
            this += Provider(
                extension = RELOAD_SCRIPT_EXTENSION,
                baseClass = ReloadScript::class.qualifiedName!!,
                defaultImports = listOf(
                    "ru.hollowhorizon.hollowengine.common.scripting.annotations.*",
                    ResourceLocation::class.qualifiedName!!,
                    ItemStack::class.qualifiedName!!,
                    "net.minecraft.core.component.DataComponentPatch",
                    SubscribeEvent::class.qualifiedName!!,
                    Import::class.qualifiedName!!,
                    "kotlinx.coroutines.launch",
                    "kotlinx.coroutines.delay",
                    "kotlin.time.Duration",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs.item",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs.pos",
                    "ru.hollowhorizon.hollowengine.common.utils.rl",
                    "ru.hollowhorizon.hollowengine.common.utils.literal",
                ),
                implicitReceivers = listOf(ServerReloadContext::class),
                clientSideReceivers = listOf(CLIENT_RELOAD_CONTEXT),
            )
            this += Provider(
                extension = STARTUP_SCRIPT_EXTENSION,
                baseClass = StartupScript::class.qualifiedName!!,
                defaultImports = listOf(
                    "ru.hollowhorizon.hollowengine.common.scripting.annotations.*",
                    "ru.hollowhorizon.hollowengine.common.events.registry.*",
                    "ru.hollowhorizon.hollowengine.common.registry.getValue",
                    "kotlin.time.Duration",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "ru.hollowhorizon.hollowengine.api.AutoModelType",
                    "net.minecraft.world.item.Item",
                    "net.minecraft.world.item.CreativeModeTab",
                    "net.minecraft.world.level.block.Block",
                    "net.minecraft.world.level.block.SoundType",
                    "net.minecraft.world.level.block.state.BlockBehaviour",
                    ResourceLocation::class.qualifiedName!!,
                    ItemStack::class.qualifiedName!!,
                    SubscribeEvent::class.qualifiedName!!,
                    Import::class.qualifiedName!!,
                    "ru.hollowhorizon.hollowengine.common.utils.rl",
                    "ru.hollowhorizon.hollowengine.common.utils.literal",
                ),
                shared = true,
            )
            this += Provider(
                extension = UI_SCRIPT_EXTENSION,
                baseClass = UiScript::class.qualifiedName!!,
                defaultImports = listOf(
                    "androidx.compose.runtime.*",
                    "kotlinx.serialization.*",
                    "ru.hollowhorizon.hollowengine.client.slots.*",
                    Color::class.qualifiedName!!,
                    "ru.hollowhorizon.hollowengine.client.ui.*",
                    "ru.hollowhorizon.hollowengine.client.ui.widgets.*",
                    "ru.hollowhorizon.hollowengine.client.ui.layout.*",
                    "ru.hollowhorizon.hollowengine.client.ui.text.*",
                    "ru.hollowhorizon.hollowengine.client.ui.style.*",
                    "ru.hollowhorizon.hollowengine.common.data.*",
                    "ru.hollowhorizon.hollowengine.common.ui.*",
                    "ru.hollowhorizon.hollowengine.common.textures.*",
                    VideoPlayerComponent::class.qualifiedName!!,
                    "ru.hollowhorizon.hollowengine.common.ui.hud.*",
                    "ru.hollowhorizon.hollowengine.common.ui.net.*",
                    "ru.hollowhorizon.hollowengine.client.ui.script.observe",
                    "ru.hollowhorizon.hollowengine.client.ui.script.LocalReplacedScreen",
                    "kotlin.time.Duration",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "ru.hollowhorizon.hollowengine.common.colliders.collider",
                    "ru.hollowhorizon.hollowengine.common.colliders.colliders",
                    "ru.hollowhorizon.hollowengine.common.scripting.annotations.*",
                    "net.minecraft.nbt.CompoundTag",
                    ResourceLocation::class.qualifiedName!!,
                )
            )
            this += Provider(
                extension = NODE_SCRIPT_EXTENSION,
                baseClass = NodeScript::class.qualifiedName!!,
                defaultImports = listOf(
                    "ru.hollowhorizon.hollowengine.api.Persistent",
                    "ru.hollowhorizon.hollowengine.api.Local",
                    "ru.hollowhorizon.hollowengine.api.Syncable",
                    "ru.hollowhorizon.hollowengine.api.schema.get",
                    "ru.hollowhorizon.hollowengine.api.schema.markChanged",
                    "kotlinx.serialization.*",
                    "ru.hollowhorizon.hollowengine.common.coroutines.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.annotations.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.nodes.*",
                    "ru.hollowhorizon.hollowengine.common.attachments.editor.*",
                    "ru.hollowhorizon.hollowengine.common.ui.scene.*",
                    "ru.hollowhorizon.hollowengine.common.textures.*",
                    VideoPlayerComponent::class.qualifiedName!!,
                    "kotlinx.coroutines.delay",
                    "kotlinx.coroutines.yield",
                    "kotlinx.coroutines.withTimeout",
                    "kotlinx.coroutines.withTimeoutOrNull",
                    "kotlin.time.Duration",
                    "kotlin.time.Duration.Companion.days",
                    "kotlin.time.Duration.Companion.minutes",
                    "kotlin.time.Duration.Companion.seconds",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "java.time.Instant",
                    ResourceLocation::class.qualifiedName!!,
                    "net.minecraft.nbt.CompoundTag",
                    "net.minecraft.world.entity.Entity",
                    "net.minecraft.world.entity.LivingEntity",
                    "net.minecraft.world.entity.player.Player",
                    "net.minecraft.world.entity.EquipmentSlot",
                    "net.minecraft.world.InteractionHand",
                    ItemStack::class.qualifiedName!!,
                    "net.minecraft.core.component.DataComponentPatch",
                    "net.minecraft.world.phys.Vec3",
                    "net.minecraft.core.BlockPos",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.effects.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs.*",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.player.*",
                    "ru.hollowhorizon.hollowengine.common.npcs.query.*",
                    "ru.hollowhorizon.hollowengine.common.npcs.items.*",
                    "ru.hollowhorizon.hollowengine.common.npcs.inventory.*",
                    "ru.hollowhorizon.hollowengine.common.slots.*",
                    "ru.hollowhorizon.hollowengine.common.data.*",
                    "ru.hollowhorizon.hollowengine.common.npcs.actions.*",
                    "ru.hollowhorizon.hollowengine.common.npcs.registry.NpcRef",
                    "ru.hollowhorizon.hollowengine.common.npcs.registry.ref",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.MoveOptions",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.MoveResult",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.Shortfall",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.UnavailableTargetPolicy",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.UnreachablePolicy",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.Facing",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.Zone",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.NavigationComponent",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.FlightSettings",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.FlightMode",
                    "ru.hollowhorizon.hollowengine.common.npcs.navigation.FlightStyle",
                    "ru.hollowhorizon.hollowengine.common.entities.*",
                    "ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity",
                    "ru.hollowhorizon.hollowengine.common.attachments.components.*",
                    "ru.hollowhorizon.hollowengine.common.models.*",
                    "ru.hollowhorizon.hollowengine.common.scene.*",
                    "ru.hollowhorizon.hollowengine.common.colliders.*",
                    "ru.hollowhorizon.hollowengine.common.attachments.api.set",
                    "ru.hollowhorizon.hollowengine.common.utils.rl",
                    "ru.hollowhorizon.hollowengine.common.utils.literal",
                    "ru.hollowhorizon.hollowengine.common.utils.sendToast",
                    "ru.hollowhorizon.hollowengine.common.ui.net.*",
                    "ru.hollowhorizon.hollowengine.common.ui.hud.*",
                ),
                clientSideReceivers = emptyList(),
            )
            this += mixinProvider()
            this += Provider(
                extension = CONSOLE_SCRIPT_EXTENSION,
                baseClass = CONSOLE_SCRIPT,
                defaultImports = listOf(
                    Import::class.qualifiedName!!,
                    ResourceLocation::class.qualifiedName!!,
                    ItemStack::class.qualifiedName!!,
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.world.phys.Vec3",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs.pos",
                    "net.minecraft.world.entity.Entity",
                    "net.minecraft.world.entity.LivingEntity",
                    "kotlinx.coroutines.launch",
                    "kotlinx.coroutines.delay",
                    "kotlin.time.Duration",
                    "kotlin.time.Duration.Companion.seconds",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "ru.hollowhorizon.hollowengine.common.utils.rl",
                    "ru.hollowhorizon.hollowengine.common.utils.literal",
                ),
            )
            this += Provider(
                extension = SERVER_CONSOLE_SCRIPT_EXTENSION,
                baseClass = ServerConsoleScript::class.qualifiedName!!,
                defaultImports = listOf(
                    Import::class.qualifiedName!!,
                    ResourceLocation::class.qualifiedName!!,
                    ItemStack::class.qualifiedName!!,
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.world.phys.Vec3",
                    "ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs.pos",
                    "net.minecraft.world.entity.Entity",
                    "net.minecraft.world.entity.LivingEntity",
                    "net.minecraft.server.level.ServerLevel",
                    "net.minecraft.server.level.ServerPlayer",
                    "kotlinx.coroutines.launch",
                    "kotlinx.coroutines.delay",
                    "kotlin.time.Duration",
                    "kotlin.time.Duration.Companion.seconds",
                    "ru.hollowhorizon.hollowengine.common.time.*",
                    "ru.hollowhorizon.hollowengine.common.utils.rl",
                    "ru.hollowhorizon.hollowengine.common.utils.literal",
                ),
            )
        }
    }
}
