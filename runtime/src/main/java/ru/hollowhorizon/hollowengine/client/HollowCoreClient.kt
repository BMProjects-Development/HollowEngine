package ru.hollowhorizon.hollowengine.client

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.color.item.ItemColor
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraft.util.FastColor
import net.minecraft.world.item.CreativeModeTabs
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.particles.BedrockParticles
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.entity.EmptyEntityRenderer
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeReloadListener
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.sounds.SceneSounds
import ru.hollowhorizon.hollowengine.client.ui.PipelinedUiFrameBuilder
import ru.hollowhorizon.hollowengine.client.ui.ide.recipe.RecipeEditorsReloadListener
import ru.hollowhorizon.hollowengine.client.ui.render.UiPathTileResources
import ru.hollowhorizon.hollowengine.client.ui.scene.UiHudHost
import ru.hollowhorizon.hollowengine.client.ui.panels.SceneUiImages
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.ui.screen.HollowUiDemoScreen
import ru.hollowhorizon.hollowengine.client.ui.text.UiFontResources
import ru.hollowhorizon.hollowengine.client.utils.HollowPack
import ru.hollowhorizon.hollowengine.client.utils.open
import ru.hollowhorizon.hollowengine.client.vfx.VfxAssets
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterEntityRenderersEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterItemColorsEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterKeyBindingsEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterReloadListenersEvent
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterResourcePacksEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.items.PrefabSpawnEggItem
import ru.hollowhorizon.hollowengine.common.registry.ModEntities
import ru.hollowhorizon.hollowengine.common.registry.ModItems
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneBindingCleanup
import ru.hollowhorizon.hollowengine.common.scene.SceneBindingsLifecycle
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.ui.scene.ScreenProjection
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface

@ClientOnly
object HollowCoreClient {

    init {
        RenderSystem.recordRenderCall(RenderManager::onInitialize)
        ClientSceneContext.registerSystem(Sound::class, ::SceneSounds)
        ClientSceneContext.registerSystem(ScreenProjection::class) { UiHudHost.primary }
        ClientSceneContext.registerSystem(UiSurface::class) { UiHudHost.primary.sources }
        ScenePrefabs.onCatalogChanged(::invalidateCreativeTabs)
    }

    private fun invalidateCreativeTabs() {
        runCatching { Minecraft.getInstance() }.getOrNull()?.execute {
            CreativeModeTabs.CACHED_PARAMETERS = null
        }
    }

    @SubscribeEvent
    fun onRegisterItemColors(event: RegisterItemColorsEvent) {
        event.register(
            ItemColor { stack, tintIndex -> FastColor.ARGB32.opaque(PrefabSpawnEggItem.colorFor(stack, tintIndex)) },
            ModItems.PREFAB_SPAWN_EGG,
        )
    }

    @SubscribeEvent
    fun onRegisterReloadListener(event: RegisterReloadListenersEvent.Client) {
        EngineAssets.setClientManagerFallback { Minecraft.getInstance()?.resourceManager }
        event.register(HollowModelManager)
        event.register(BedrockParticles)
        event.register(ShaderNodeReloadListener)
        event.register(RecipeEditorsReloadListener)
        event.register(UiPathTileResources)
        event.register(UiFontResources)
        event.register(ResourceManagerReloadListener { manager: ResourceManager ->
            PipelinedUiFrameBuilder.awaitPendingBuilds()
            EngineAssets.onClientReload(manager)
            ShaderMaterials.reload()
            SceneTextures.reload()
            SceneUiImages.reload()
            ScenePrefabs.invalidate(LogicalSide.CLIENT)
            ScenePrefabs.notifyCatalogChanged()
            VfxAssets.onAssetsReloaded()
            Scene.reloadAll(LogicalSide.CLIENT)
            SceneBindingsLifecycle.markResourcesLoaded(LogicalSide.CLIENT)
            SceneBindingCleanup.cleanupAll(LogicalSide.CLIENT)
        })
    }

    @SubscribeEvent
    fun onRegisterResourcePacks(event: RegisterResourcePacksEvent) {
        event.addPack(HollowPack)
    }

    @SubscribeEvent
    fun onRegisterRenderers(event: RegisterEntityRenderersEvent) {
        event.registerEntity(ModEntities.NPC_ENTITY, ::EmptyEntityRenderer)
        event.registerEntity(ModEntities.SEAT, ::EmptyEntityRenderer)
        event.registerEntity(ModEntities.OBJECT, ::EmptyEntityRenderer)
    }

    val KEY_V = KeyMapping("key.v", GLFW.GLFW_KEY_V, "key.v1")

    @SubscribeEvent
    fun onRegisterKeys(event: RegisterKeyBindingsEvent) {
        if (HollowEngineConfig.debugMode) event.registerKeyMapping(KEY_V)
    }

    @SubscribeEvent
    fun onTick(event: TickEvent.Client) {
        if (HollowEngineConfig.debugMode && KEY_V.isDown) {
            HollowUiDemoScreen().open()
        }
    }
}
