package ru.hollowhorizon.hollowengine.bootstrap

import com.google.common.collect.ImmutableMap
import com.mojang.blaze3d.audio.SoundBuffer
import com.mojang.blaze3d.platform.Window
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.datafixers.util.Either
import net.minecraft.network.protocol.Packet
import net.minecraft.resources.ResourceKey
import net.minecraft.Util
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.model.SkullModelBase
import net.minecraft.client.model.geom.EntityModelSet
import net.minecraft.client.model.geom.ModelLayerLocation
import net.minecraft.client.model.geom.builders.LayerDefinition
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.resources.PlayerSkin
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.AudioStream
import net.minecraft.client.sounds.ChannelAccess
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.NonNullList
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.FileToIdConverter
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.packs.repository.RepositorySource
import net.minecraft.server.packs.resources.ResourceProvider
import net.minecraft.tags.TagLoader
import net.minecraft.util.Unit
import net.minecraft.world.InteractionHand
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.*
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.RecipeManager
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.*
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Matrix4f
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.ConsoleAppender
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.api.*
import ru.hollowhorizon.hollowengine.api.ModList
import ru.hollowhorizon.hollowengine.api.extensions.FakePlayerFactory
import ru.hollowhorizon.hollowengine.api.extensions.ItemStackHelper
import ru.hollowhorizon.hollowengine.bootstrap.runtime.EventBridge
import ru.hollowhorizon.hollowengine.bootstrap.runtime.PathObstacles
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimeBridge
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimePlatform
import ru.hollowhorizon.hollowengine.client.camera.CameraDirector
import ru.hollowhorizon.hollowengine.client.camera.PlayerCamera
import ru.hollowhorizon.hollowengine.client.colliders.ClientColliderHooks
import ru.hollowhorizon.hollowengine.client.colliders.ClientColliderPoses
import ru.hollowhorizon.hollowengine.client.colliders.ColliderDebugRenderer
import ru.hollowhorizon.hollowengine.client.discord.DiscordRichPresence
import ru.hollowhorizon.hollowengine.client.editor.EditorMode
import ru.hollowhorizon.hollowengine.client.editor.TransformGizmoEditor
import ru.hollowhorizon.hollowengine.client.editor.WorldInspector
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectContextMenu
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.input.ClientKeyWaitManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstanceBatchManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ProceduralWorldMeshes
import ru.hollowhorizon.hollowengine.client.render.CameraFovEvent
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.SodiumGraphicsOptions
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.LocalShadows
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.SodiumTerrainSupport
import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram
import ru.hollowhorizon.hollowengine.bridge.client.SodiumGraphicsBridge
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.HostSamplers
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.LinkedShaderPatches
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.VanillaPipelinePrograms
import ru.hollowhorizon.hollowengine.client.shadergraph.WorldPostInputs
import ru.hollowhorizon.hollowengine.client.sounds.ClientSounds
import ru.hollowhorizon.hollowengine.client.sounds.SoundAttachments
import ru.hollowhorizon.hollowengine.client.sounds.SoundResourceConverter
import ru.hollowhorizon.hollowengine.client.sounds.SoundStreams
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeGameViewport
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTracker
import ru.hollowhorizon.hollowengine.common.network.mayStreamCameraChunks
import ru.hollowhorizon.hollowengine.common.network.trackCameraChunks
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlayPoint
import ru.hollowhorizon.hollowengine.client.ui.notification.NotificationOverlay
import ru.hollowhorizon.hollowengine.client.ui.panels.UiPanels
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.ui.scene.UiHudHost
import ru.hollowhorizon.hollowengine.client.ui.screen.WorldRegistryWarningClient
import ru.hollowhorizon.hollowengine.client.utils.HollowCoreLoader
import ru.hollowhorizon.hollowengine.client.vfx.VfxScenes
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxWorldRenderer
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonRuntimeEnvironment
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerSkinComponent
import ru.hollowhorizon.hollowengine.common.colliders.*
import ru.hollowhorizon.hollowengine.common.compat.util.recipeManagerProtected
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.coroutines.RuntimeDispatcherState
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.entities.EntityBodies
import ru.hollowhorizon.hollowengine.common.events.blocks.BlockEvent
import ru.hollowhorizon.hollowengine.common.events.brew.BrewPotionEvent
import ru.hollowhorizon.hollowengine.common.events.brew.BrewedPlayerPotionEvent
import ru.hollowhorizon.hollowengine.common.events.client.ScreenEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.*
import ru.hollowhorizon.hollowengine.common.events.entity.BabySpawnEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.ItemEntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.LivingEntityDeathEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.events.level.WorldSoundEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerInteractEvent
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.post
import ru.hollowhorizon.hollowengine.common.events.item.ArrowEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterParticlesEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterResourcePacksEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterTagsEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerChatEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.registry.CommonRegistryHelper
import ru.hollowhorizon.hollowengine.common.registry.CommonRegistryProvider
import ru.hollowhorizon.hollowengine.common.runtime.EmptyRuntimeAnnotationIndex
import ru.hollowhorizon.hollowengine.common.runtime.RuntimeAnnotationEnvironment
import ru.hollowhorizon.hollowengine.common.scene.SceneBindingCleanup
import ru.hollowhorizon.hollowengine.common.scene.SceneBindingsLifecycle
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeReplacement
import ru.hollowhorizon.hollowengine.common.scripting.reload.ServerReloadScripts
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.ui.ScreenLevel
import ru.hollowhorizon.hollowengine.common.ui.hud.HudLayerRegistry
import ru.hollowhorizon.hollowengine.common.ui.hud.EngineHudLayers
import ru.hollowhorizon.hollowengine.common.utils.*
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisPreviewPipeline
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisShaderBridge
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisShaderPatches
import ru.hollowhorizon.hollowengine.network.CommonNetworkManager
import ru.hollowhorizon.hollowengine.runtime.bootstrap.ClassGraphRuntimeAnnotationIndex
import java.nio.file.Path
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.function.Predicate
import java.util.function.Supplier
import net.minecraft.sounds.SoundSource as SoundCategory

class RuntimeBridgeEntrypoint : RuntimeBridge {
    init {
        if (RuntimeAnnotationEnvironment.annotationIndex === EmptyRuntimeAnnotationIndex) {
            RuntimeAnnotationEnvironment.annotationIndex = ClassGraphRuntimeAnnotationIndex.create()
        }
    }

    override fun setPlatform(platform: RuntimePlatform) {
        HollowAddonRuntimeEnvironment.platform = platform
    }

    override fun setProduction(production: Boolean) {
        RuntimeFlags.production = production
    }

    override fun setClient(physicalClient: Boolean) {
        RuntimeFlags.physicalClient = physicalClient
    }

    override fun events(): EventBridge = EventBridgeImpl

    override fun shouldApplyMixin(targetClassName: String, mixinClassName: String): Boolean {
        return if (mixinClassName.contains(".client.iris.")) {
            isClassPresent("net.irisshaders.iris.Iris")
        } else if (mixinClassName.contains(".client.sodium.terrain.")) {
            SodiumTerrainSupport.available
        } else if (mixinClassName.contains(".client.sodium.")) {
            isClassPresent("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager")
        } else if (mixinClassName.endsWith(".client.LevelRendererStagesMixin")) {
            !isClassPresent("net.minecraftforge.client.event.RenderLevelStageEvent")
        } else {
            true
        }
    }

    override fun onPlayerInteractEntity(player: Player, hand: InteractionHand, target: Entity): Boolean {
        val collider = ColliderClaims.peek(player, target)?.takeIf { it.spec.modes.interact }?.hit
        val event = PlayerInteractEvent.EntityInteract(player, hand, target, collider)
        PlayerInteractEvent.EntityInteract.post(event)
        return event.isCanceled
    }

    override fun onPlayerDrop(
        stack: ItemStack,
        includeThrowerName: Boolean,
        dropped: ItemEntity?,
        player: Player,
    ): ItemEntity? {
        if (dropped == null) return null

        val event = ItemEntityEvent.Toss(dropped, player)
        ItemEntityEvent.Toss.post(event)
        if (event.isCanceled) return null

        if (!player.level().isClientSide) {
            player.commandSenderWorld.addFreshEntity(event.entity)
        }

        return event.entity
    }

    override fun onBrewedPlayerPotion(player: Player, stack: ItemStack) {
        BrewedPlayerPotionEvent.post(BrewedPlayerPotionEvent(player, stack))
    }

    override fun onBrewPotionPre(stacks: NonNullList<ItemStack>): Boolean {
        val snapshot = NonNullList.withSize(stacks.size, ItemStack.EMPTY)
        for (index in 0 until snapshot.size) snapshot[index] = stacks[index].copy()

        val event = BrewPotionEvent.Pre(snapshot)
        BrewPotionEvent.Pre.post(event)
        if (!event.isCanceled) return false

        var changed = false
        for (index in 0 until stacks.size) {
            changed = changed or ItemStack.matches(snapshot[index], stacks[index])
            stacks[index] = event.getItem(index)
        }

        if (changed) onBrewPotionPost(stacks)
        return true
    }

    override fun onBrewPotionPost(stacks: NonNullList<ItemStack>) {
        BrewPotionEvent.Post.post(BrewPotionEvent.Post(stacks))
    }

    override fun onAnimalBreed(self: Animal, mate: Animal, child: AgeableMob?): RuntimeBridge.BreedResult {
        val event = BabySpawnEvent(self, mate, child)
        BabySpawnEvent.post(event)
        return RuntimeBridge.BreedResult(event.child, event.isCanceled)
    }

    override fun onLivingEntityTick(entity: LivingEntity) {
        TickEvent.Entity.post { TickEvent.Entity(entity) }
    }

    override fun onLivingEntityDeath(entity: LivingEntity, damageSource: DamageSource): Boolean {
        val event = LivingEntityDeathEvent(entity, damageSource)
        LivingEntityDeathEvent.post(event)
        return event.isCanceled
    }

    override fun augmentPackRepositorySources(providers: Array<RepositorySource>): Array<RepositorySource> {
        return (providers.asList() + RepositorySource { source ->
            RegisterResourcePacksEvent.post(
                RegisterResourcePacksEvent(source)
            )
        }).toTypedArray()
    }

    override fun onPlayerRespawn(original: ServerPlayer, returnFromEnd: Boolean) {
        PlayerEvent.Respawn.post(PlayerEvent.Respawn(original, returnFromEnd))
    }

    override fun onPlayerPermissionsChanged(player: ServerPlayer) {
        if (!player.mayStreamCameraChunks()) {
            player.trackCameraChunks(CameraChunkTracker.EDITOR, emptyList())
        }
        PlayerEvent.PermissionsChanged.post(PlayerEvent.PermissionsChanged(player))
    }

    override fun blocksGameplayInput(player: Player) =
        PlayerEvent.GameplayInput.post { PlayerEvent.GameplayInput(player) }?.isCanceled == true

    override fun onWorldSound(excluded: Player?, x: Double, y: Double, z: Double, range: Double,
                              dimension: ResourceKey<Level>, packet: Packet<*>) {
        WorldSoundEvent.post { WorldSoundEvent(excluded, Vec3(x, y, z), range, dimension, packet) }
    }

    override fun onServerChat(player: ServerPlayer, content: Component): RuntimeBridge.ChatResult {
        val event = ServerChatEvent(player, content)
        ServerChatEvent.post(event)
        return RuntimeBridge.ChatResult(event.message, event.isCanceled)
    }

    override fun onServerLevelSave(level: ServerLevel, skipSave: Boolean) {
        LevelEvent.Save.post(LevelEvent.Save(level, skipSave))
    }

    override fun onServerLevelNeighborNotify(level: ServerLevel, pos: BlockPos, sides: MutableSet<Direction>): Boolean {
        return BlockEvent.NeighborNotify.post {
            BlockEvent.NeighborNotify(
                level.getBlockState(pos),
                pos,
                EnumSet.copyOf(sides)
            )
        }?.isCanceled ?: true
    }

    override fun onPlayerClone(self: ServerPlayer, oldPlayer: ServerPlayer, wasDeath: Boolean) {
        PlayerEvent.Clone.post(PlayerEvent.Clone(self, oldPlayer, wasDeath))
    }

    override fun onPlayerSleepInBed(player: ServerPlayer, bedPos: BlockPos): Either<Player.BedSleepingProblem, Unit>? {
        val event = PlayerEvent.SleepInBed(player, null, bedPos)
        PlayerEvent.SleepInBed.post(event)
        return event.problem?.let(Either<Player.BedSleepingProblem, Unit>::left)
    }

    override fun onPlayerWakeup(
        player: ServerPlayer,
        wakeImmediately: Boolean,
        updateLevelForSleepingPlayers: Boolean,
    ) {
        PlayerEvent.Wakeup.post(PlayerEvent.Wakeup(player, wakeImmediately, updateLevelForSleepingPlayers))
    }

    override fun onPlayerUseItemOn(player: ServerPlayer, hand: InteractionHand, hitResult: BlockHitResult): Boolean {
        val event = PlayerInteractEvent.BlockInteract(player, hand, hitResult)
        PlayerInteractEvent.BlockInteract.post(event)
        return event.isCanceled
    }

    override fun onPlayerUseItem(player: ServerPlayer, hand: InteractionHand, stack: ItemStack): Boolean {
        val event = PlayerInteractEvent.ItemInteract(player, hand, stack)
        PlayerInteractEvent.ItemInteract.post(event)
        return event.isCanceled
    }

    override fun onBlockPlaced(player: Player, blockState: BlockState, pos: BlockPos): Boolean {
        BlockEvent.Placed.post { BlockEvent.Placed(player, blockState, pos) }?.let { return it.isCanceled }
        return false
    }

    override fun onArrowLoose(stack: ItemStack, level: Level, player: Player, charge: Int, hasAmmo: Boolean): Int {
        val event = ArrowEvent.Loose(stack, level, player, charge, hasAmmo)
        ArrowEvent.Loose.post(event)
        if (event.isCanceled) event.charge = -10
        return BowItem.getPowerForTime(event.charge).let { _ -> event.charge }
    }

    override fun onArrowNock(stack: ItemStack, level: Level, player: Player, usedHand: InteractionHand): ItemStack? {
        val hasAmmo = !player.getProjectile(stack).isEmpty
        val event = ArrowEvent.Nock(stack, level, player, usedHand, hasAmmo)
        ArrowEvent.Nock.post(event)
        return event.stack.takeIf { it != stack }
    }

    override fun onRegisterTags(
        registry: Any,
        value: Map<ResourceLocation, List<TagLoader.EntryWithSource>>,
    ): Map<ResourceLocation, List<TagLoader.EntryWithSource>> {
        val event = RegisterTagsEvent(
            registry as net.minecraft.core.Registry<*>,
            value.mapValuesTo(LinkedHashMap()) { (_, entries) -> entries.toMutableList() },
        )
        RegisterTagsEvent.post(event)
        return event.tags
    }

    override fun getSkySunSize(level: ClientLevel, originalSize: Float): Float {
        SkyRenderEvent.SunSize.post { SkyRenderEvent.SunSize(level, originalSize) }?.let { return it.sunSize }
        return originalSize
    }

    override fun getSkyMoonSize(level: ClientLevel, originalSize: Float): Float {
        SkyRenderEvent.MoonSize.post { SkyRenderEvent.MoonSize(level, originalSize) }?.let { return it.moonSize }
        return originalSize
    }

    override fun shouldHideGui(currentScreen: Screen?): Boolean {
        return currentScreen is HudHideable && currentScreen.canHideHud()
    }

    override fun onScreenOpen(screen: Screen): Screen {
        val event = ScreenEvent.Open(screen)
        ScreenEvent.Open.post(event)
        return event.screen
    }

    override fun onScreenClose(screen: Screen) {
        ScreenEvent.Close.post(ScreenEvent.Close(screen))
    }

    override fun onScreenRenderPre(
        screen: Screen,
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ): Boolean {
        return ScreenEvent.Render.Pre.post {
            ScreenEvent.Render.Pre(
                screen,
                guiGraphics,
                mouseX,
                mouseY,
                partialTick
            )
        }?.isCanceled ?: false
    }

    override fun onScreenRenderPost(
        screen: Screen,
        guiGraphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        ScreenEvent.Render.Post.post { ScreenEvent.Render.Post(screen, guiGraphics, mouseX, mouseY, partialTick) }
        UiHudHost.current()?.renderOnScreen(screen, ScreenLevel.CONTENT, guiGraphics, System.nanoTime())
    }

    override fun onScreenFrameStart(screen: Screen) {
        UiHudHost.current()?.beginScreenFrame()
    }

    override fun onScreenBackgroundRendered(screen: Screen, guiGraphics: GuiGraphics) {
        UiHudHost.current()?.renderOnScreen(screen, ScreenLevel.BACKGROUND, guiGraphics, System.nanoTime())
    }

    override fun onContainerTooltipPre(screen: Screen, guiGraphics: GuiGraphics) {
        UiHudHost.current()?.renderOnScreen(screen, ScreenLevel.CONTENT, guiGraphics, System.nanoTime())
    }

    override fun onScreenFrameEnd(screen: Screen, guiGraphics: GuiGraphics) {
        UiHudHost.current()?.renderOnScreen(screen, ScreenLevel.TOP, guiGraphics, System.nanoTime())
    }

    override fun onRenderArm(
        stack: PoseStack,
        multiBufferSource: MultiBufferSource,
        packedLight: Int,
        player: AbstractClientPlayer,
        arm: HumanoidArm,
    ): Boolean =
        RenderArmEvent.post { RenderArmEvent(stack, multiBufferSource, packedLight, player, arm) }?.isCanceled ?: false

    override fun onRenderItemInHand(camera: Camera, partialTick: Float, projectionMatrix: Matrix4f): Boolean =
        HollowIdeGameViewport.hidden ||
            RenderItemInHandEvent.post { RenderItemInHandEvent(camera, partialTick, projectionMatrix) }?.isCanceled == true

    override fun hideFirstPersonHand(hand: InteractionHand): Boolean = EngineHudLayers.hides(hand)

    override fun onRegisterParticles(particleEngine: ParticleEngine) {
        RegisterParticlesEvent.post { RegisterParticlesEvent(particleEngine) }
    }

    override fun onClientUseItemOn(player: Player, hand: InteractionHand, hitResult: BlockHitResult): Boolean {
        val event = PlayerInteractEvent.BlockInteract(player, hand, hitResult)
        PlayerInteractEvent.BlockInteract.post(event)
        return event.isCanceled
    }

    override fun onClientInteractEntity(player: Player, hand: InteractionHand, target: Entity): Boolean {
        val collider = ClientColliderHooks.interacted(target)
        val event = PlayerInteractEvent.EntityInteract(player, hand, target, collider)
        PlayerInteractEvent.EntityInteract.post(event)
        return event.isCanceled
    }

    override fun onClientUseItem(player: Player, hand: InteractionHand, stack: ItemStack): Boolean {
        val event = PlayerInteractEvent.ItemInteract(player, hand, stack)
        PlayerInteractEvent.ItemInteract.post(event)
        return event.isCanceled
    }

    override fun onDebugClientMain() {
        ConsoleAppender.attach()
        HollowCoreLoader.initialize()

        LOGGER.info(
            "Production: {}, Can attach renderdoc: {}, Platform: {}",
            isProduction,
            HollowCoreLoader.enableRenderDoc,
            Util.getPlatform().name
        )
        if (!HollowCoreLoader.enableRenderDoc || Util.getPlatform() != Util.OS.WINDOWS) {
            return
        }

        val path = System.getProperty("java.library.path")
        val name = System.mapLibraryName("renderdoc")
        var detected = false
        for (folder in path.split(";")) {
            if (java.nio.file.Files.exists(Path.of("$folder/$name"))) {
                detected = true
                break
            }
        }

        LOGGER.info("Is detected renderdoc: {}", detected)

        if (!detected) {
            val renderDoc = Path.of("C:/Program Files/RenderDoc/renderdoc.dll")
            if (java.nio.file.Files.exists(renderDoc)) {
                try {
                    LOGGER.info("Trying load system renderdoc")
                    System.load("C:/Program Files/RenderDoc/renderdoc.dll")
                    LOGGER.info("Renderdoc Loaded")
                } catch (e: Throwable) {
                    LOGGER.info("Failed to load Renderdoc", e)
                }
            }
            return
        }

        try {
            System.loadLibrary("renderdoc")
            LOGGER.info("Renderdoc Loaded")
        } catch (e: Throwable) {
            LOGGER.info("Failed to load Renderdoc", e)
        }
    }

    override fun onLoadCompleteSound(
        soundId: ResourceLocation,
        resourceManager: ResourceProvider,
        cache: Map<ResourceLocation, CompletableFuture<SoundBuffer>>,
    ): CompletableFuture<SoundBuffer>? {
        if (!SoundStreams.handles(soundId)) return null
        @Suppress("UNCHECKED_CAST") return (cache as MutableMap<ResourceLocation, CompletableFuture<SoundBuffer>>).computeIfAbsent(
            soundId
        ) { SoundStreams.complete(it, resourceManager)!! }
    }

    override fun onLoadStreamSound(
        soundId: ResourceLocation,
        resourceManager: ResourceProvider,
        isWrapper: Boolean,
    ): CompletableFuture<AudioStream>? = SoundStreams.stream(soundId, resourceManager, isWrapper)

    override fun createSoundConverter(): FileToIdConverter = SoundResourceConverter

    override fun onSoundEngineTick(paused: Boolean) = ClientSounds.tick(paused)

    override fun onSoundEngineReset() = ClientSounds.clear()

    override fun onSoundEnginePaused(paused: Boolean) = ClientSounds.enginePaused(paused)

    override fun onSoundFrame(channels: Map<SoundInstance, ChannelAccess.ChannelHandle>, executor: Executor) =
        ClientSounds.frame(channels, executor)

    override fun onSoundStop(id: ResourceLocation?, category: SoundCategory?) = ClientSounds.stopMatching(id, category)

    override fun getOpenGlVersionOverride(): String = HollowCoreLoader.openGlVersion

    override fun shouldForceAutoGuiScale(screen: Screen?): Boolean = screen is AutoScaled

    override fun onBeforeLevelFrame(minecraft: Minecraft, deltaTracker: DeltaTracker) {
        VfxWorldRenderer.prepareFrame(minecraft, deltaTracker.getGameTimeDeltaPartialTick(true))
        WorldCameraPreviewRenderer.render(minecraft, deltaTracker)
        SceneTextures.publishCameras()
    }

    override fun shouldRenderPlayerWorld(): Boolean {
        val visible = !HollowIdeGameViewport.hidden
        val view = PlayerViewEvent.post { PlayerViewEvent(visible) }
        if (WorldPostInputs.pending || (view?.shouldRender ?: visible)) return true
        return visible && (HollowIdeOverlay.showsEditorSurfaces() || EditorMode.isActive() ||
            CameraDirector.heldPose != null || (IrisHelper.areShadersEnabled() && !IrisPreviewPipeline.active))
    }

    override fun isRenderingWorldPreview(): Boolean = WorldCameraPreviewRenderer.isRendering

    override fun markWorldPreviewSectionDirty(x: Int, y: Int, z: Int, immediate: Boolean) =
        WorldCameraPreviewRenderer.markSectionDirty(x, y, z, immediate)

    override fun prepareLocalShadows(partialTick: Float) = LocalShadows.prepare(partialTick)

    override fun getWorldPreviewCamera(): Camera? =
        if (RenderSystem.isOnRenderThread()) WorldCameraPreviewRenderer.activeCamera else null

    override fun onPlayerViewReady(camera: Camera, projection: Matrix4f) {
        if (WorldCameraPreviewRenderer.isRendering || IrisHelper.isShadowRendering()) return
        UiHudHost.current()?.prepareWorld(Minecraft.getInstance(), camera, projection)
        if (!HollowIdeGameViewport.hidden) WorldCameraPreviewRenderer.drawGuides(camera, projection)
    }

    override fun isWorldEntityVisible(entity: Entity): Boolean =
        !RenderManager.isWorldPass || WorldViews.current.visibility.shows(entity)

    override fun worldPreviewEntityBuffers(
        entity: Entity,
        partialTick: Float,
        buffers: MultiBufferSource,
    ): MultiBufferSource = WorldCameraPreviewRenderer.entityBuffers(entity, partialTick, buffers)

    override fun onLevelFrameRendered(minecraft: Minecraft) {
        RenderTickEvent.LevelRendered.post { RenderTickEvent.LevelRendered(minecraft) }
    }

    override fun onBeforeBlitScreen(minecraft: Minecraft) {
        HollowIdeGameViewport.beginWindowPass()
    }

    override fun onBlitScreen(minecraft: Minecraft) {
        HollowIdeGameViewport.restoreWindowViewport()
        try {
            RenderTickEvent.Blit.post { RenderTickEvent.Blit(minecraft) }
        } finally {
            HollowIdeGameViewport.endWindowPass()
        }
    }

    override fun onServerCreated(server: MinecraftServer, serverThread: Thread, levelRoot: Path) {
        currentServer = server
        RuntimeDispatcherState.createServer(server, serverThread)
        ServerRuntimeState.create(server, levelRoot)
    }

    override fun onServerStarting(server: MinecraftServer) {
        currentServer = server
        ServerEvent.Starting.post(ServerEvent.Starting(server))
    }

    override fun onServerLevelsCreated(server: MinecraftServer) {
        ServerRuntimeState.load(server)
        ServerRuntimeState.context(server).checkRegistrySnapshots()
        if (SceneBindingsLifecycle.areResourcesLoaded(LogicalSide.SERVER)) {
            SceneBindingCleanup.cleanupAll(LogicalSide.SERVER)
        }
        server.allLevels.forEach { level -> LevelEvent.Load.post(LevelEvent.Load(level)) }
    }

    override fun onServerTick(server: MinecraftServer) {
        RuntimeDispatcherState.runServerTasks(server)
    }

    override fun onServerResourcesReloaded(server: MinecraftServer) {
        NodeReplacement.refresh(LogicalSide.SERVER, server)
    }

    override fun onServerStopping(server: MinecraftServer) {
        ServerRuntimeState.save(server)
        ServerEvent.Stoping.post(ServerEvent.Stoping(server))
    }

    override fun onServerStopped(server: MinecraftServer) {
        val reloadJobs = runSafely("Failed to stop server reload scripts") {
            ServerReloadScripts.stop()
        }.orEmpty()

        try {
            val context = ServerRuntimeState.contextOrNull(server)
            runSafely("Failed to stop server scripts") {
                context?.stopScripts()
            }

            val nodeStops = context?.nodeStops?.pending().orEmpty()
            if (!RuntimeDispatcherState.awaitServerStop(server, SCRIPT_SHUTDOWN_TIMEOUT_MS, reloadJobs + nodeStops)) {
                LOGGER.warn("Server coroutine cleanup timed out or was interrupted after waiting up to {} ms", SCRIPT_SHUTDOWN_TIMEOUT_MS)
            }
        } finally {
            runSafely("Failed to remove server runtime state") { ServerRuntimeState.remove(server) }
            runSafely("Failed to stop runtime dispatcher") { RuntimeDispatcherState.stopServer(server) }
            runSafely("Failed to clear synced prefab catalog") { ScenePrefabs.clearSyncedCatalog() }
            runSafely("Failed to reset server scene binding lifecycle") { SceneBindingsLifecycle.resetResourcesLoaded(LogicalSide.SERVER) }
            runSafely("Failed to clear current server") { clearCurrentServer(server) }
        }
    }

    private inline fun <T> runSafely(errorMessage: String, block: () -> T): T? =
        try {
            block()
        } catch (e: Exception) {
            LOGGER.error("$errorMessage; continuing server shutdown", e)
            null
        }


    override fun onClientCreated(client: Minecraft) {
        RuntimeDispatcherState.createClient(client)
        DiscordRichPresence.start()
    }

    override fun onBeforeOpenSingleplayerWorld(levelRoot: Path, proceed: Runnable, onCancel: Runnable): Boolean =
        WorldRegistryWarningClient.confirmSingleplayerWorldOpen(levelRoot, proceed, onCancel)

    override fun onClientTick(client: Minecraft) {
        HollowIdeGameViewport.beginFrame(client)
        WorldCameraPreviewRenderer.beginFrame(client)
        RuntimeDispatcherState.runClientTasks(client)
        DiscordRichPresence.tick(client)
    }

    override fun onClientRenderTickPre(client: Minecraft) {
        UiHudHost.primary.beginFrame(client)
        RenderTickEvent.Pre.post { RenderTickEvent.Pre(client) }
        SceneTextures.beginFrame()
    }

    override fun onClientRenderTickPost(client: Minecraft) {
        RenderTickEvent.Post.post { RenderTickEvent.Post(client) }
        UiHudHost.primary.finishFrame(client)
        SceneUiImages.finishFrame()
    }

    override fun onClientStopping(client: Minecraft) {
        HollowIdeOverlay.flushDocumentAutosaves()
        HollowEngineConfig.flushPending()
        SceneTextures.clear()
        WorldCameraPreviewRenderer.release(client)
        VfxScenes.release()
        WorldViews.release()
        ProceduralWorldMeshes.clear()
        HollowIdeOverlay.closeDetachedWindows()
        DiscordRichPresence.stop()
        RuntimeDispatcherState.stopClient(client)
    }

    override fun onLevelCreated(level: Level) {
        AttachmentRegistry.initLevel(level)
    }

    override fun onLevelUpdateNeighbors(level: Level, pos: BlockPos) {
        BlockEvent.NeighborNotify.post(
            BlockEvent.NeighborNotify(
                level.getBlockState(pos), pos, EnumSet.allOf(Direction::class.java)
            )
        )
    }

    override fun onLevelTickBlockEntities(level: Level) {
        val profiler = level.profiler
        profiler.push("HollowEngine ECS")
        AttachmentRegistry.tick(level)
        profiler.pop()
    }

    override fun onLevelClosed(level: Level) {
        if (level.isClientSide) {
            SceneTextures.clear()
            WorldCameraPreviewRenderer.release(Minecraft.getInstance())
            VfxScenes.release(level)
            WorldViews.release(level)
            ClientSounds.clear()
            SoundAttachments.clear()
        }
        LevelEvent.Unload.post(LevelEvent.Unload(level))
        AttachmentRegistry.close(level)
    }

    override fun onEntitySaved(entity: Entity, tag: CompoundTag) {
        EntityEvent.Saving.post(EntityEvent.Saving(entity))
        AttachmentRegistry.saveEntity(entity, tag)
    }

    override fun onEntityLoaded(entity: Entity, tag: CompoundTag) {
        AttachmentRegistry.loadEntity(entity, tag)
    }

    override fun onEntityHurt(entity: Entity, damageSource: DamageSource, amount: Float): Boolean {
        EntityEvent.Hurt.post { EntityEvent.Hurt(entity, damageSource, amount) }?.let { return it.isCanceled }
        return false
    }

    override fun onLivingEntityHurt(entity: LivingEntity, damageSource: DamageSource, amount: Float): Float {
        EntityEvent.Hurt.post { EntityEvent.Hurt(entity, damageSource, amount) }
            ?.let { return if (it.isCanceled) Float.NaN else it.amount }
        return amount
    }

    override fun bodyPushable(entity: Entity, vanilla: Boolean): Boolean = EntityBodies.isPushable(entity, vanilla)

    override fun bodyPushesOthers(entity: Entity): Boolean = EntityBodies.pushesOthers(entity)

    override fun bodySolid(entity: Entity, vanilla: Boolean): Boolean = EntityBodies.isSolid(entity, vanilla)

    override fun bodyDimensions(entity: Entity, vanilla: EntityDimensions): EntityDimensions =
        EntityBodies.dimensions(entity, vanilla)

    override fun collideWithColliders(entity: Entity, movement: Vec3, move: Supplier<Vec3>): Vec3 {
        val moved = SolidColliders.during(entity, movement, move)
        if (entity.noPhysics || !ColliderContacts.isSimulatedHere(entity)) return moved
        val kept = SolidColliders.keepOutOfBlocks(entity, moved)
        EntityBodies.afterMove(entity, movement, kept)
        return kept
    }

    override fun collideShapesWithColliders(
        movement: Vec3,
        box: AABB,
        shapes: List<VoxelShape>,
        vanilla: Supplier<Vec3>,
    ): Vec3 = SolidColliders.collide(movement, box, shapes, vanilla)

    override fun stepHeightsWithColliders(box: AABB, limit: Float, vanilla: FloatArray): FloatArray =
        SolidColliders.stepHeights(box, limit, vanilla)

    override fun onLivingEntityTickStart(entity: LivingEntity) = ColliderContacts.resolve(entity)

    override fun isSupportedByColliders(entity: Entity): Boolean = SolidColliders.supports(entity)

    override fun isObstructedByColliders(level: Level, shape: VoxelShape): Boolean =
        SolidColliders.obstructs(level, shape)

    override fun overlapsSolidColliders(entity: Entity, box: AABB): Boolean = SolidColliders.overlaps(entity, box)

    override fun pathObstacles(mob: Mob): PathObstacles? = ColliderPathObstacles.of(mob)

    override fun resolveColliderDamage(entity: Entity, damageSource: DamageSource): DamageSource =
        ColliderCombat.resolve(entity, damageSource)

    override fun hasColliderTargets(entity: Entity, projectile: Boolean): Boolean =
        EntityColliders.hasTargets(entity, colliderModes(projectile))

    override fun pickColliders(
        level: Level, source: Entity?, start: Vec3, end: Vec3, search: AABB,
        predicate: Predicate<Entity>, maxDistanceSquared: Double, vanilla: EntityHitResult?, projectile: Boolean,
    ): EntityHitResult? = EntityColliders.pick(
        level,
        source,
        start,
        end,
        search,
        predicate,
        maxDistanceSquared,
        vanilla,
        colliderModes(projectile)
    )

    override fun onPlayerAttack(player: Player, target: Entity, attack: Runnable) =
        ColliderCombat.attack(player, target, attack)

    override fun onProjectileHit(projectile: Entity, result: HitResult, hit: Runnable) =
        ColliderCombat.projectileHit(projectile, result, hit)

    override fun colliderReachBounds(player: Player, target: Entity, vanilla: AABB): AABB =
        ColliderClaims.reachBounds(player, target, vanilla)

    override fun onClientTargetEntity(target: Entity, result: HitResult?) = ClientColliderHooks.claim(result, target)

    override fun renderColliderHitbox(
        entity: Entity,
        partialTick: Float,
        poseStack: PoseStack,
        lines: VertexConsumer,
    ): Boolean = ColliderDebugRenderer.renderHitbox(entity, partialTick, poseStack, lines)

    /** Projectiles land only on colliders that take hits; the crosshair also stops at the clickable ones. */
    private fun colliderModes(projectile: Boolean): (ColliderModes) -> Boolean =
        if (projectile) ColliderModes::hit else ColliderModes::isTarget

    override fun onEntityChangedDimension(entity: Entity, resultEntity: Entity?, fromLevel: Level, toLevel: Level) {
        if (resultEntity != null) {
            EntityEvent.ChangeDimension.post(EntityEvent.ChangeDimension(entity, resultEntity, fromLevel, toLevel))
        }
    }

    override fun onEntitySetLevel(entity: Entity, level: Level) {
        AttachmentRegistry.onSetLevel(entity, level)
    }

    override fun onEntityRemoved(entity: Entity, reason: Entity.RemovalReason) {
        if (entity.level().isClientSide) EntityEvent.ClientRemoved.post { EntityEvent.ClientRemoved(entity) }
        else EntityEvent.Removed.post(EntityEvent.Removed(entity, reason))
        AttachmentRegistry.onRemove(entity)
    }

    override fun onChunkEntitiesLoaded(level: ServerLevel, chunkPos: Long) {
        LevelEvent.ChunkEntitiesLoaded.post(LevelEvent.ChunkEntitiesLoaded(level, ChunkPos(chunkPos)))
    }

    override fun onRecipeManagerCreated(recipeManager: RecipeManager) {
        recipeManagerProtected = recipeManager
    }

    override fun onAddEntityRendererLayers(
        renderers: MutableMap<EntityType<*>, EntityRenderer<*>>,
        playerRenderers: MutableMap<String, EntityRenderer<out Player>>,
        context: EntityRendererProvider.Context,
    ) {
        AddEntityRendererLayers.post { AddEntityRendererLayers(renderers, playerRenderers, context) }
    }

    override fun onRenderEntityPre(
        entity: Entity,
        entityYaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
    ): Boolean {
        return RenderEntityEvent.Pre.post {
            RenderEntityEvent.Pre(
                entity,
                entityYaw,
                partialTick,
                poseStack,
                buffer,
                packedLight
            )
        }?.isCanceled ?: false
    }

    override fun onRenderEntityPost(
        entity: Entity,
        entityYaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
    ) {
        RenderEntityEvent.Post.post {
            RenderEntityEvent.Post(
                entity, entityYaw, partialTick, poseStack, buffer, packedLight
            )
        }
    }

    override fun extendEntityCullingBounds(entity: Entity, vanillaBounds: AABB): AABB =
        RenderManager.extendCullingBounds(entity, vanillaBounds)

    override fun isEntityFrustumCullingDisabled(entity: Entity): Boolean =
        RenderManager.isFrustumCullingDisabled(entity)

    override fun hasExtendedEntityCullingBounds(entity: Entity): Boolean =
        RenderManager.hasExtendedCullingBounds(entity)

    override fun onRenderEntityNameplate(entity: Entity, vanillaVisible: Boolean): Boolean {
        return RenderEntityNameplateEvent.post { RenderEntityNameplateEvent(entity, vanillaVisible) }?.isVisible
            ?: vanillaVisible
    }

    override fun entityNameplateAttachment(entity: Entity, vanilla: Vec3?): Vec3? =
        vanilla?.let { ClientColliderPoses.nameplateAttachment(entity, it) }

    override fun onCameraSetup(
        gameRenderer: GameRenderer,
        camera: Camera,
        yaw: Float,
        pitch: Float,
        roll: Float,
        partialTick: Float,
        positioned: Boolean,
    ): RuntimeBridge.CameraSetup {
        if (!shouldApplyCameraPose()) return RuntimeBridge.CameraSetup(yaw, pitch, roll)
        return PlayerCamera.setup(gameRenderer, camera, yaw, pitch, roll, partialTick, positioned)
    }

    override fun getCameraOverride(camera: Camera): RuntimeBridge.CameraOverride =
        if (shouldApplyCameraPose()) PlayerCamera.override(camera) else RuntimeBridge.CameraOverride.NONE

    override fun onCameraFov(
        gameRenderer: GameRenderer,
        camera: Camera,
        fov: Double,
        partialTick: Float,
        changingFov: Boolean,
    ): Double {
        if (!shouldApplyCameraPose()) return fov
        val resolved = PlayerCamera.fov(camera, fov, changingFov)
        CameraFovEvent.post {
            CameraFovEvent(
                gameRenderer = gameRenderer,
                camera = camera,
                partialTick = partialTick,
                changingFov = changingFov,
                fov = resolved,
            )
        }?.let { return it.fov }
        return resolved
    }

    private fun shouldApplyCameraPose(): Boolean {
        return !WorldCameraPreviewRenderer.isRendering && !IrisHelper.isShadowRendering()
    }

    override fun onRegisterLayerDefinitions(definitions: MutableMap<ModelLayerLocation, Supplier<LayerDefinition>>) {
        val eventDefinitions = HashMap<ModelLayerLocation, () -> LayerDefinition>()
        val event = RegisterEntityLayersDefinitions(eventDefinitions)
        RegisterEntityLayersDefinitions.post(event)
        eventDefinitions.forEach { (location, definition) ->
            definitions[location] = Supplier { definition() }
        }
    }

    override fun onCreateSkullModels(
        builder: ImmutableMap.Builder<SkullBlock.Type, SkullModelBase>,
        entityModelSet: EntityModelSet,
    ) {
        CreateEntitySkullModels.post(CreateEntitySkullModels(builder, entityModelSet))
    }

    override fun onRenderPlayer(
        player: AbstractClientPlayer,
        entityYaw: Float,
        partialTicks: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
    ): Boolean {
        return RenderPlayerEvent.post {
            RenderPlayerEvent(
                player,
                entityYaw,
                partialTicks,
                poseStack,
                buffer,
                packedLight
            )
        }?.isCanceled ?: false
    }

    override fun customizePlayerSkin(player: AbstractClientPlayer, vanilla: PlayerSkin): PlayerSkin? {
        val appearance = player.componentOrNull<PlayerSkinComponent>() ?: return null

        val skin = MaterialSources.resolveTexture(appearance.skin)
        val cape = MaterialSources.resolveTexture(appearance.cape)
        val elytra = MaterialSources.resolveTexture(appearance.elytra)
        val arms = appearance.arms ?: MaterialSources.armsOfTexture(appearance.skin)
        if (skin == null && cape == null && elytra == null && arms == null) return null

        return PlayerSkin(
            skin ?: vanilla.texture(),
            vanilla.textureUrl(),
            cape ?: vanilla.capeTexture(),
            elytra ?: vanilla.elytraTexture(),
            when (arms) {
                PlayerArms.SLIM -> PlayerSkin.Model.SLIM
                PlayerArms.WIDE -> PlayerSkin.Model.WIDE
                null -> vanilla.model()
            },
            vanilla.secure(),
        )
    }

    override fun patchVanillaShader(shader: ShaderInstance): LinkedShaderProgram? = VanillaPipelinePrograms.patch(shader)

    override fun sodiumGraphics(): SodiumGraphicsBridge = SodiumGraphicsOptions

    override fun patchSodiumShader(
        name: String, program: Int, attributes: Map<String, Int>, outputs: Map<String, Int>, reservedUnits: Int,
    ): LinkedShaderProgram? {
        if (IrisHelper.shaderPackInUse()) return null
        val samplers = HostSamplers((0 until reservedUnits).toSet())
        return LinkedShaderPatches.patch(name, program, ShaderBackend.SODIUM, attributes, outputs, samplers)
    }

    override fun onVanillaShadersLoaded(
        renderer: GameRenderer, resources: ResourceProvider, shaders: Map<String, ShaderInstance>,
    ) {
        LocalShadows.release()
        VanillaPipelinePrograms.create(renderer, resources, shaders)
    }

    override fun releaseShaderVariants(owner: Any) = ShaderVariants.clear(owner)

    override fun irisShaders(): IrisShaderBridge = IrisShaderPatches

    override fun onIrisPipelineDestroyed() {
        LocalShadows.release()
        WorldCameraPreviewRenderer.invalidateShaderPipelines()
    }

    override fun onIrisLevelFinished() {
        VfxWorldRenderer.onShaderPackFrameFinished()
    }

    override fun onIrisShadowRenderStart() {
        InstanceBatchManager.clear()
        RenderManager.prepareModelFrames(TickHandler.partialTick, frustum = null)
    }

    override fun onIrisShadowEntities(stack: PoseStack, x: Double, y: Double, z: Double) {
        RenderManager.drawWorldScenes(stack, x, y, z)
    }

    override fun onIrisShadowRenderBeforeEndBatch() {
        InstanceBatchManager.flush()
    }

    override fun onIrisShadowRenderEnd() {
        InstanceBatchManager.clear()
    }

    override fun onRenderOverlayPre(
        window: Window,
        guiGraphics: GuiGraphics,
        partialTick: Float,
        layerId: String,
    ): Boolean {
        val layer = ResourceLocation.parse(layerId)
        val event = RenderOverlayEvent.Pre(window, guiGraphics, partialTick, layer)
        RenderOverlayEvent.Pre.post(event)

        val nowNanos = System.nanoTime()
        renderHudLayers(guiGraphics, layer, HudPlacement.BEFORE, nowNanos)

        val skip = event.isCanceled || HudLayerRegistry.isHidden(layer)
        if (skip) renderHudLayers(guiGraphics, layer, HudPlacement.AFTER, nowNanos)
        return skip
    }

    override fun onRenderOverlayPost(
        window: Window,
        guiGraphics: GuiGraphics,
        partialTick: Float,
        layerId: String,
    ) {
        val layer = ResourceLocation.parse(layerId)
        RenderOverlayEvent.Post.post { RenderOverlayEvent.Post(window, guiGraphics, partialTick, layer) }
        renderHudLayers(guiGraphics, layer, HudPlacement.AFTER, System.nanoTime())
    }

    private fun renderHudLayers(graphics: GuiGraphics, layer: ResourceLocation, placement: HudPlacement, now: Long) {
        UiHudHost.current()?.render(graphics, layer, placement, now)
    }

    override fun onRenderHudPost(window: Window, guiGraphics: GuiGraphics, partialTick: Float) {
        UiHudHost.current()?.render(guiGraphics, null, HudPlacement.AFTER, System.nanoTime())
        RenderHudEvent.post { RenderHudEvent(window, guiGraphics, partialTick) }
    }

    override fun onKeyboardKey(windowPointer: Long, key: Int, scanCode: Int, action: Int, modifiers: Int): Boolean {
        ClientKeyWaitManager.handleKey(key, action)
        if (HollowIdeOverlay.handleKey(key, scanCode, action, modifiers)) return true
        if (WorldObjectContextMenu.handleKey(key, scanCode, action, modifiers)) return true
        if (TransformGizmoEditor.handleKey(key, scanCode, action, modifiers)) return true
        if (UiHudHost.current()?.keyPressed(key, scanCode, action, modifiers) == true) return true
        if (UiPanels.handleKey(key, scanCode, action, modifiers)) return true
        return false
    }

    override fun onKeyboardChar(windowPointer: Long, codePoint: Int, modifiers: Int): Boolean {
        if (HollowIdeOverlay.handleChar(codePoint, modifiers)) return true
        if (TransformGizmoEditor.handleChar(codePoint, modifiers)) return true
        if (UiHudHost.current()?.charTyped(codePoint, modifiers) == true) return true
        if (UiPanels.handleChar(codePoint, modifiers)) return true
        return false
    }

    override fun onMouseMove(
        minecraft: Minecraft,
        windowPointer: Long,
        xPos: Double,
        yPos: Double,
    ): RuntimeBridge.MouseMoveResult {
        val pointer = mainTargetPointer(minecraft, xPos, yPos)
        val convertedX = pointer.x
        val convertedY = pointer.y

        val isNotificationCaptured = NotificationOverlay.handleMouseMove(convertedX, convertedY)
        val isOverlayInputCaptured = HollowIdeOverlay.handleMouseMove(convertedX, convertedY)

        val world = HollowIdeOverlay.worldPointer(convertedX, convertedY)
        var isGizmoInputCaptured = false
        var isHudCaptured = false
        var isGizmoBlocking = false
        if (world != null) {
            WorldInspector.handleMouseMove(world.x, world.y)
            isGizmoInputCaptured = WorldObjectContextMenu.handleMouseMove(world.x, world.y)
            isGizmoInputCaptured = isGizmoInputCaptured || TransformGizmoEditor.handleMouseMove(world.x, world.y)
            val (guiX, guiY) = hudPointer(minecraft, world.x, world.y)
            isHudCaptured = UiHudHost.current()?.mouseMoved(guiX, guiY) == true
            isGizmoBlocking = TransformGizmoEditor.shouldBlockScreenInput(world.x, world.y)
        } else {
            TransformGizmoEditor.releasePointer()
        }

        val isScreenOpen = minecraft.screen != null
        val shouldCancel =
            isNotificationCaptured || isOverlayInputCaptured || isGizmoInputCaptured || isHudCaptured || isGizmoBlocking && isScreenOpen
        val shouldResetMousePosition = isGizmoBlocking && isScreenOpen
        val redirect = if (shouldCancel) null else HollowIdeOverlay.gameWindowPointer(convertedX, convertedY)
        return RuntimeBridge.MouseMoveResult(
            shouldCancel,
            shouldResetMousePosition,
            redirect != null,
            redirect?.x?.toDouble() ?: 0.0,
            redirect?.y?.toDouble() ?: 0.0,
        )
    }

    /** Converts a main render target position to the GUI-scaled space script overlays render in. */
    private fun hudPointer(minecraft: Minecraft, x: Float, y: Float): Pair<Float, Float> {
        val window = minecraft.window
        val target = minecraft.mainRenderTarget
        if (target == null || target.width <= 0 || target.height <= 0) return x to y
        return x * window.guiScaledWidth / target.width to y * window.guiScaledHeight / target.height
    }

    override fun onMousePress(
        minecraft: Minecraft,
        windowX: Double,
        windowY: Double,
        windowPointer: Long,
        button: Int,
        action: Int,
        modifiers: Int,
    ): Boolean {
        val (x, y) = mainTargetPointer(minecraft, windowX, windowY)
        if (action == GLFW.GLFW_RELEASE && UiPanels.releaseCaptured(button)) return true
        if (NotificationOverlay.handleMouseButton(x, y, button, action)) return true
        if (HollowIdeOverlay.handleMouseButton(x, y, button, action)) return true
        val world = HollowIdeOverlay.worldPointer(x, y) ?: return true
        val (guiX, guiY) = hudPointer(minecraft, world.x, world.y)
        return WorldObjectContextMenu.handleMouseButton(
            world.x,
            world.y,
            button,
            action
        ) || TransformGizmoEditor.handleMouseButton(world.x, world.y, button, action) || WorldInspector.pickAt(
            world.x,
            world.y,
            button,
            action
        ) || UiHudHost.current()?.mousePressed(guiX, guiY, button, action) == true ||
            minecraft.screen == null && UiPanels.handleMouseButton(button, action) ||
            TransformGizmoEditor.shouldBlockScreenInput(world.x, world.y)
    }

    override fun onMouseScroll(
        minecraft: Minecraft,
        windowX: Double,
        windowY: Double,
        windowPointer: Long,
        xOffset: Double,
        yOffset: Double,
    ): Boolean {
        val (x, y) = mainTargetPointer(minecraft, windowX, windowY)
        if (NotificationOverlay.handleMouseScroll(x, y, xOffset, yOffset)) return true
        if (HollowIdeOverlay.handleMouseScroll(x, y, xOffset, yOffset)) return true
        val world = HollowIdeOverlay.worldPointer(x, y) ?: return true
        val (guiX, guiY) = hudPointer(minecraft, world.x, world.y)
        return TransformGizmoEditor.handleMouseScroll(
            world.x,
            world.y,
            xOffset,
            yOffset
        ) || UiHudHost.current()?.mouseScrolled(guiX, guiY, xOffset, yOffset) == true ||
            minecraft.screen == null && UiPanels.handleMouseScroll(xOffset, yOffset) ||
            TransformGizmoEditor.shouldBlockScreenInput(world.x, world.y)
    }

    override fun allowMouseGrab(): Boolean = HollowIdeOverlay.allowMouseGrab() && UiHudHost.primary.allowMouseGrab()

    /**
     * A cursor position in the window's own framebuffer pixels. The main target follows the
     * editor's game panel when there is one, so the window is what the pointer is measured in.
     */
    private fun mainTargetPointer(minecraft: Minecraft, windowX: Double, windowY: Double): HollowIdeOverlayPoint {
        val window = minecraft.window
        return HollowIdeOverlayPoint(
            (windowX * HollowIdeGameViewport.windowWidth() / window.screenWidth.coerceAtLeast(1)).toFloat(),
            (windowY * HollowIdeGameViewport.windowHeight() / window.screenHeight.coerceAtLeast(1)).toFloat(),
        )
    }

    override fun getGameViewportMetrics(): RuntimeBridge.GameViewportMetrics? = HollowIdeGameViewport.metrics()

    override fun isGameViewportWindowPass(): Boolean = HollowIdeGameViewport.isWindowPass()

    override fun onRenderLevelStage(
        renderer: LevelRenderer,
        viewMatrix: Matrix4f,
        projectionMatrix: Matrix4f,
        ticks: Int,
        partialTick: Float,
        camera: Camera,
        frustum: Frustum?,
        stage: RuntimeBridge.RenderLevelStage,
    ) {
        RenderLevelStageEvent.post {
            RenderLevelStageEvent(
                renderer, viewMatrix, projectionMatrix, ticks, partialTick, camera, frustum, stage.toRenderStage()
            )
        }
    }

    override fun onCommonInitialize() {
        ru.hollowhorizon.hollowengine.fabric.HCInit.onCommonInitialize()
    }

    override fun onClientInitialize() {
        ru.hollowhorizon.hollowengine.fabric.HCInit.onClientInitialize()
    }

    override fun initFakePlayers(factory: FakePlayerFactory) {
        FakePlayer.init(factory)
    }

    override fun initStackHelper(helder: ItemStackHelper) {
        ItemStackUtil.init(helder)
    }

    override fun initNetwork(networkManager: NetworkManager) {
        CommonNetworkManager.init(networkManager)
    }

    override fun initModList(modList: ModList) {
        ru.hollowhorizon.hollowengine.common.utils.ModList.init(modList)
    }

    @Suppress("UNCHECKED_CAST")
    override fun initRegistryProvider(provider: RegistryProvider<*>) {
        CommonRegistryProvider.init(provider as RegistryProvider<Any>)
    }

    override fun getRegistryHelper(): RegistryHelper = CommonRegistryHelper

    override fun close() {
        val index = RuntimeAnnotationEnvironment.annotationIndex
        RuntimeAnnotationEnvironment.annotationIndex = EmptyRuntimeAnnotationIndex
        if (index is AutoCloseable) {
            index.close()
        }
    }

    private fun isClassPresent(name: String): Boolean {
        val classPath = name.replace('.', '/') + ".class"
        return javaClass.classLoader.getResource(classPath) != null
    }

    private fun RuntimeBridge.RenderLevelStage.toRenderStage(): RenderStage = when (this) {
        RuntimeBridge.RenderLevelStage.AFTER_LEVEL -> RenderStage.AFTER_LEVEL
        RuntimeBridge.RenderLevelStage.AFTER_SKY -> RenderStage.AFTER_SKY
        RuntimeBridge.RenderLevelStage.AFTER_ENTITIES -> RenderStage.AFTER_ENTITIES
        RuntimeBridge.RenderLevelStage.AFTER_BLOCK_ENTITIES -> RenderStage.AFTER_BLOCK_ENTITIES
        RuntimeBridge.RenderLevelStage.AFTER_PARTICLES -> RenderStage.AFTER_PARTICLES
        RuntimeBridge.RenderLevelStage.AFTER_WEATHER -> RenderStage.AFTER_WEATHER
        RuntimeBridge.RenderLevelStage.AFTER_SOLID_BLOCKS -> RenderStage.AFTER_SOLID_BLOCKS
        RuntimeBridge.RenderLevelStage.AFTER_CUTOUT_MIPPED_BLOCKS -> RenderStage.AFTER_CUTOUT_MIPPED_BLOCKS
        RuntimeBridge.RenderLevelStage.AFTER_CUTOUT_BLOCKS -> RenderStage.AFTER_CUTOUT_BLOCKS
        RuntimeBridge.RenderLevelStage.AFTER_TRANSLUCENT_BLOCKS -> RenderStage.AFTER_TRANSLUCENT_BLOCKS
        RuntimeBridge.RenderLevelStage.AFTER_TRIPWIRE_BLOCKS -> RenderStage.AFTER_TRIPWIRE_BLOCKS
    }
}

private const val SCRIPT_SHUTDOWN_TIMEOUT_MS = 5_000L
