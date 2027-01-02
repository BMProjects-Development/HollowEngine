package ru.hollowhorizon.hollowengine.client.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.world.level.storage.LevelResource
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.MinecraftHssResourceLoader
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiButtonKind
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.utils.mc
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.registry.MissingRegistryGroup
import ru.hollowhorizon.hollowengine.common.registry.WorldRegistrySnapshotSources
import ru.hollowhorizon.hollowengine.common.registry.WorldRegistrySnapshotStore
import ru.hollowhorizon.hollowengine.common.registry.WorldRegistryWarningEvent
import ru.hollowhorizon.hollowengine.common.utils.mcTranslate
import java.nio.file.Path
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val LANG = "hollowengine.gui.registry_warning"

/**
 * Coordinates missing-registry warnings both before opening a singleplayer world and when joining a server whose
 * snapshot reports missing addon types.
 */
@ClientOnly
internal object WorldRegistryWarningClient {
    @Volatile
    private var pending: List<MissingRegistryGroup>? = null

    private data class Confirmation(val root: Path, val groups: List<MissingRegistryGroup>, val accept: Boolean)
    private var confirmation: Confirmation? = null

    /**
     * Checks a singleplayer save's registry snapshot before the integrated server starts.
     *
     * Returns `true` if a confirmation screen was opened and the world-open flow should wait for the user's choice.
     */
    fun confirmSingleplayerWorldOpen(levelRoot: Path, proceed: Runnable, onCancel: Runnable): Boolean {
        pending = null
        confirmation = null
        val normalizedRoot = levelRoot.toAbsolutePath().normalize()
        val diff = WorldRegistrySnapshotStore.inspect(normalizedRoot)
        if (!diff.hasMissing) return false
        val groups = diff.missingGroups()
        fun open(accept: Boolean) {
            confirmation = Confirmation(normalizedRoot, groups, accept)
            proceed.run()
        }
        mc.setScreen(
            WorldRegistryWarningScreen(
                groups = groups,
                onContinue = { open(false) },
                onAccept = { open(true) },
                onCancel = { onCancel.run() },
            )
        )
        return true
    }

    @SubscribeEvent
    fun onWarning(event: WorldRegistryWarningEvent) {
        if (event.groups.isNotEmpty()) pending = event.groups
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.Client) {
        val groups = pending ?: return
        val client = event.minecraft
        if (client.level == null || client.player == null) return
        val server = client.singleplayerServer
        val choice = confirmation
        if (server != null && choice != null && choice.groups == groups &&
            choice.root == server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()
        ) {
            confirmation = null
            pending = null
            if (choice.accept) server.execute {
                val accepted = ServerRuntimeState.contextOrNull(server)?.registrySnapshots?.acceptChanges(groups) == true
                client.execute {
                    if (client.singleplayerServer === server) {
                        val key = if (accepted) "accepted" else "failed"
                        client.player?.displayClientMessage("hollowengine.commands.registry_$key".mcTranslate(), false)
                    }
                }
            }
            return
        }
        if (client.screen != null) return
        pending = null
        confirmation = null
        client.setScreen(WorldRegistryWarningScreen(groups))
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        if (event.level.isClientSide) {
            pending = null
            confirmation = null
        }
    }
}

/**
 * Warns the player when a world save is missing addon-managed HollowEngine registry types that were present when the
 * world was previously saved.
 *
 * When [onCancel] is provided (singleplayer pre-load confirmation), the player can back out before any world data or
 * chunks are loaded; otherwise (in-game / multiplayer notification) only [onContinue] / dismissal is shown.
 */
class WorldRegistryWarningScreen(
    private val groups: List<MissingRegistryGroup>,
    private val onContinue: (() -> Unit)? = null,
    private val onCancel: (() -> Unit)? = null,
    private val onAccept: (() -> Unit)? = null,
) : HollowComposeUiScreen(Lang.Hollowengine.Gui.RegistryWarning.TITLE.lang, MinecraftHssResourceLoader.load(STYLESHEET)) {

    private var actionTaken = false

    override fun render(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (mc.level == null) {
            renderPanorama(graphics, partialTick)
        }
        super.render(graphics, mouseX, mouseY, partialTick)
    }

    @Composable
    override fun Content() {
        val totalMissing = groups.sumOf { it.missingIds.size }
        Box(id = "registry-warning-backdrop", tags = listOf("rw-backdrop")) {
            Column(
                id = "registry-warning-card",
                tags = listOf("rw-card"),
                modifier = Modifier.align(UiAlign.CENTER, UiAlign.CENTER),
            ) {
                Column(tags = listOf("rw-header")) {
                    Text(Lang.Hollowengine.Gui.RegistryWarning.TITLE.lang, tags = listOf("rw-title"))
                    Text(Lang.Hollowengine.Gui.RegistryWarning.SUMMARY.lang.format(totalMissing, groups.size), tags = listOf("rw-summary"))
                }

                Text(Lang.Hollowengine.Gui.RegistryWarning.DESCRIPTION.lang, tags = listOf("rw-description"))

                Column(
                    id = "registry-warning-list",
                    tags = listOf("rw-list"),
                    modifier = Modifier.scrollable(horizontal = false),
                ) {
                    groups.forEachIndexed { groupIndex, group ->
                        key("group-$groupIndex-${group.registryId}") {
                            Column(tags = listOf("rw-group")) {
                                Row(tags = listOf("rw-group-header")) {
                                    Text(registryLabel(group.registryId), tags = listOf("rw-group-title"))
                                    Text(group.registryId, tags = listOf("rw-group-id"))
                                }
                                group.missingIds.forEachIndexed { itemIndex, typeId ->
                                    key("item-$groupIndex-$itemIndex-$typeId") {
                                        Text(typeId, tags = listOf("rw-entry"))
                                    }
                                }
                            }
                        }
                    }
                }

                val note = if (onAccept != null) "accept_note" else "preserved_note"
                Text("$LANG.$note".lang, tags = listOf("rw-note"))

                Row(id = "registry-warning-actions", tags = listOf("rw-actions")) {
                    if (onCancel != null) {
                        Button(
                            label = Lang.Hollowengine.Gui.RegistryWarning.BACK.lang,
                            id = "registry-warning-back",
                            kind = UiButtonKind.NORMAL,
                        ) {
                            cancel()
                        }
                    }
                    if (onAccept != null) {
                        Button(
                            label = Lang.Hollowengine.Gui.RegistryWarning.ACCEPT.lang,
                            id = "registry-warning-accept",
                            kind = UiButtonKind.NORMAL,
                        ) {
                            proceed(onAccept)
                        }
                    }
                    Button(
                        label = Lang.Hollowengine.Gui.RegistryWarning.CONTINUE.lang,
                        id = "registry-warning-continue",
                        kind = UiButtonKind.PRIMARY,
                    ) {
                        proceed()
                    }
                }
            }
        }
    }

    override fun onClose() {
        if (onCancel != null) cancel() else super.onClose()
    }

    override fun isPauseScreen(): Boolean = true

    override fun shouldCloseOnEsc(): Boolean = true

    private fun proceed(callback: (() -> Unit)? = onContinue) {
        if (actionTaken) return
        actionTaken = true
        if (callback != null) callback() else mc.setScreen(null)
    }

    private fun cancel() {
        if (actionTaken) return
        actionTaken = true
        val callback = onCancel
        if (callback != null) callback() else mc.setScreen(null)
    }

    private fun registryLabel(registryId: String): String = when (registryId) {
        WorldRegistrySnapshotSources.COMPONENT_DESCRIPTORS -> Lang.Hollowengine.Gui.RegistryWarning.Registry.COMPONENTS.lang
        WorldRegistrySnapshotSources.ANIMATOR_LAYER_TYPES -> Lang.Hollowengine.Gui.RegistryWarning.Registry.ANIMATOR_LAYERS.lang
        WorldRegistrySnapshotSources.ANIMATOR_STATE_TYPES -> Lang.Hollowengine.Gui.RegistryWarning.Registry.ANIMATOR_STATES.lang
        WorldRegistrySnapshotSources.COLLIDER_SHAPE_TYPES -> Lang.Hollowengine.Gui.RegistryWarning.Registry.COLLIDER_SHAPES.lang
        WorldRegistrySnapshotSources.VFX_MODULE_TYPES -> Lang.Hollowengine.Gui.RegistryWarning.Registry.VFX_MODULES.lang
        WorldRegistrySnapshotSources.SOUND_FILTER_TYPES -> Lang.Hollowengine.Gui.RegistryWarning.Registry.SOUND_FILTERS.lang
        else -> registryId
    }

    private companion object {
        const val STYLESHEET = Assets.Hollowengine.Ui.Styles.REGISTRY_WARNING_ID
    }
}
