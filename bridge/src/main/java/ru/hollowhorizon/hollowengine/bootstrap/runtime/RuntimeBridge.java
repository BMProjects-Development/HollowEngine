package ru.hollowhorizon.hollowengine.bootstrap.runtime;

import com.google.common.collect.ImmutableMap;
import com.mojang.blaze3d.audio.SoundBuffer;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.datafixers.util.Either;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.model.SkullModelBase;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.Unit;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import ru.hollowhorizon.hollowengine.api.ModList;
import ru.hollowhorizon.hollowengine.api.NetworkManager;
import ru.hollowhorizon.hollowengine.api.RegistryHelper;
import ru.hollowhorizon.hollowengine.api.RegistryProvider;
import ru.hollowhorizon.hollowengine.api.extensions.FakePlayerFactory;
import ru.hollowhorizon.hollowengine.api.extensions.ItemStackHelper;
import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram;
import ru.hollowhorizon.hollowengine.bridge.client.SodiumGraphicsBridge;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisShaderBridge;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;

public interface RuntimeBridge extends AutoCloseable {
    EventBridge events();

    void setPlatform(RuntimePlatform platform);

    void setProduction(boolean production);

    void setClient(boolean physicalClient);

    boolean shouldApplyMixin(String targetClassName, String mixinClassName);

    boolean onPlayerInteractEntity(Player player, InteractionHand hand, Entity target);

    @Nullable ItemEntity onPlayerDrop(ItemStack stack, boolean includeThrowerName, @Nullable ItemEntity dropped, Player player);

    void onBrewedPlayerPotion(Player player, ItemStack stack);

    boolean onBrewPotionPre(NonNullList<ItemStack> stacks);

    void onBrewPotionPost(NonNullList<ItemStack> stacks);

    BreedResult onAnimalBreed(Animal self, Animal mate, @Nullable AgeableMob child);

    void onLivingEntityTick(LivingEntity entity);

    boolean onLivingEntityDeath(LivingEntity entity, DamageSource damageSource);

    RepositorySource[] augmentPackRepositorySources(RepositorySource[] providers);

    void onPlayerRespawn(ServerPlayer original, boolean returnFromEnd);

    /** The server has just sent {@code player} its permission level: on join, op and deop. */
    void onPlayerPermissionsChanged(ServerPlayer player);

    default boolean blocksGameplayInput(Player player) { return false; }
    default void onWorldSound(@Nullable Player excluded, double x, double y, double z, double range,
                              ResourceKey<Level> dimension, Packet<?> packet) {}

    ChatResult onServerChat(ServerPlayer player, Component content);

    void onServerLevelSave(ServerLevel level, boolean skipSave);

    boolean onServerLevelNeighborNotify(ServerLevel level, BlockPos pos, Set<Direction> sides);

    void onPlayerClone(ServerPlayer self, ServerPlayer oldPlayer, boolean wasDeath);

    @Nullable Either<Player.BedSleepingProblem, Unit> onPlayerSleepInBed(ServerPlayer player, BlockPos bedPos);

    void onPlayerWakeup(ServerPlayer player, boolean wakeImmediately, boolean updateLevelForSleepingPlayers);

    boolean onPlayerUseItemOn(ServerPlayer player, InteractionHand hand, BlockHitResult hitResult);

    boolean onPlayerUseItem(ServerPlayer player, InteractionHand hand, ItemStack stack);

    boolean onBlockPlaced(Player player, BlockState blockState, BlockPos pos);

    int onArrowLoose(ItemStack stack, Level level, Player player, int charge, boolean hasAmmo);

    @Nullable ItemStack onArrowNock(ItemStack stack, Level level, Player player, InteractionHand usedHand);

    /** The entries the tags are built from: {@code value} with the additions and removals of the runtime applied. */
    Map<ResourceLocation, List<TagLoader.EntryWithSource>> onRegisterTags(Object registry, Map<ResourceLocation, List<TagLoader.EntryWithSource>> value);

    float getSkySunSize(ClientLevel level, float originalSize);

    float getSkyMoonSize(ClientLevel level, float originalSize);

    boolean shouldHideGui(@Nullable Screen currentScreen);

    Screen onScreenOpen(Screen screen);

    void onScreenClose(Screen screen);

    boolean onScreenRenderPre(Screen screen, GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick);

    void onScreenRenderPost(Screen screen, GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick);

    /** Before the screen draws anything this frame. */
    void onScreenFrameStart(Screen screen);

    /** After the screen drew its background, before what it draws on it. */
    void onScreenBackgroundRendered(Screen screen, GuiGraphics guiGraphics);

    /** Before a container screen draws the tooltip of the slot under the cursor. */
    void onContainerTooltipPre(Screen screen, GuiGraphics guiGraphics);

    /** After the screen drew everything this frame, tooltips included. */
    void onScreenFrameEnd(Screen screen, GuiGraphics guiGraphics);

    boolean onRenderArm(PoseStack stack, MultiBufferSource multiBufferSource, int packedLight, AbstractClientPlayer player, HumanoidArm arm);

    boolean onRenderItemInHand(Camera camera, float partialTick, Matrix4f projectionMatrix);

    default boolean hideFirstPersonHand(InteractionHand hand) {
        return false;
    }

    void onRegisterParticles(ParticleEngine particleEngine);

    boolean onClientUseItemOn(Player player, InteractionHand hand, BlockHitResult hitResult);

    boolean onClientInteractEntity(Player player, InteractionHand hand, Entity target);

    boolean onClientUseItem(Player player, InteractionHand hand, ItemStack stack);

    void onDebugClientMain();

    @Nullable CompletableFuture<SoundBuffer> onLoadCompleteSound(ResourceLocation soundId, ResourceProvider resourceManager, Map<ResourceLocation, CompletableFuture<SoundBuffer>> cache);

    @Nullable CompletableFuture<AudioStream> onLoadStreamSound(ResourceLocation soundId, ResourceProvider resourceManager, boolean isWrapper);

    @Nullable FileToIdConverter createSoundConverter();

    default void onSoundEngineTick(boolean paused) {}

    default void onSoundEngineReset() {}

    /** The sound engine paused every channel, as the pause menu does, or let them go on. */
    default void onSoundEnginePaused(boolean paused) {}

    default void onSoundFrame(Map<SoundInstance, ChannelAccess.ChannelHandle> channels, Executor executor) {}

    default void onSoundStop(@Nullable ResourceLocation id, @Nullable SoundSource category) {}

    @Nullable String getOpenGlVersionOverride();

    boolean shouldForceAutoGuiScale(@Nullable Screen screen);

    void onServerCreated(MinecraftServer server, Thread serverThread, Path levelRoot);

    void onServerStarting(MinecraftServer server);

    void onServerLevelsCreated(MinecraftServer server);

    void onServerResourcesReloaded(MinecraftServer server);

    void onServerTick(MinecraftServer server);

    void onServerStopping(MinecraftServer server);

    void onServerStopped(MinecraftServer server);

    void onClientCreated(Minecraft client);

    /**
     * Called right before opening a singleplayer world so the runtime can warn the player about missing addon
     * registries before the integrated server starts. Returns {@code true} if the open flow was intercepted.
     */
    default boolean onBeforeOpenSingleplayerWorld(Path levelRoot, Runnable proceed, Runnable onCancel) {
        return false;
    }

    void onClientTick(Minecraft client);

    void onClientRenderTickPre(Minecraft client);

    void onClientRenderTickPost(Minecraft client);

    void onClientStopping(Minecraft client);

    void onLevelCreated(Level level);

    void onLevelUpdateNeighbors(Level level, BlockPos pos);

    void onLevelTickBlockEntities(Level level);

    void onLevelClosed(Level level);

    void onEntitySaved(Entity entity, CompoundTag tag);

    void onEntityLoaded(Entity entity, CompoundTag tag);

    boolean onEntityHurt(Entity entity, DamageSource damageSource, float amount);

    float onLivingEntityHurt(LivingEntity entity, DamageSource damageSource, float amount);

    boolean bodyPushable(Entity entity, boolean vanilla);

    boolean bodyPushesOthers(Entity entity);

    boolean bodySolid(Entity entity, boolean vanilla);

    EntityDimensions bodyDimensions(Entity entity, EntityDimensions vanilla);

    Vec3 collideWithColliders(Entity entity, Vec3 movement, Supplier<Vec3> move);

    Vec3 collideShapesWithColliders(Vec3 movement, AABB box, List<VoxelShape> shapes, Supplier<Vec3> vanilla);

    float[] stepHeightsWithColliders(AABB box, float limit, float[] vanilla);

    void onLivingEntityTickStart(LivingEntity entity);

    boolean isSupportedByColliders(Entity entity);

    boolean isObstructedByColliders(Level level, VoxelShape shape);

    boolean overlapsSolidColliders(Entity entity, AABB box);

    @Nullable
    PathObstacles pathObstacles(Mob mob);

    DamageSource resolveColliderDamage(Entity entity, DamageSource damageSource);

    boolean hasColliderTargets(Entity entity, boolean projectile);

    @Nullable
    EntityHitResult pickColliders(
            Level level, @Nullable Entity source, Vec3 start, Vec3 end, AABB search,
            Predicate<Entity> predicate, double maxDistanceSquared, @Nullable EntityHitResult vanilla, boolean projectile);

    void onPlayerAttack(Player player, Entity target, Runnable attack);

    void onProjectileHit(Entity projectile, HitResult result, Runnable hit);

    AABB colliderReachBounds(Player player, Entity target, AABB vanilla);

    boolean renderColliderHitbox(Entity entity, float partialTick, PoseStack poseStack, VertexConsumer lines);

    void onClientTargetEntity(Entity target, @Nullable HitResult result);

    void onEntityChangedDimension(Entity original, Entity entity, Level fromLevel, Level toLevel);

    void onEntitySetLevel(Entity entity, Level level);

    void onEntityRemoved(Entity entity, Entity.RemovalReason reason);

    void onChunkEntitiesLoaded(ServerLevel level, long chunkPos);


    void onRecipeManagerCreated(RecipeManager recipeManager);

    void onAddEntityRendererLayers(Map<EntityType<?>, EntityRenderer<?>> renderers, Map<String, EntityRenderer<? extends Player>> playerRenderers, EntityRendererProvider.Context context);

    boolean onRenderEntityPre(Entity entity, float entityYaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int packedLight);

    void onRenderEntityPost(Entity entity, float entityYaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int packedLight);

    AABB extendEntityCullingBounds(Entity entity, AABB vanillaBounds);

    boolean isEntityFrustumCullingDisabled(Entity entity);

    boolean hasExtendedEntityCullingBounds(Entity entity);

    boolean onRenderEntityNameplate(Entity entity, boolean vanillaVisible);

    @Nullable Vec3 entityNameplateAttachment(Entity entity, @Nullable Vec3 vanilla);

    CameraSetup onCameraSetup(GameRenderer gameRenderer, Camera camera, float yaw, float pitch, float roll, float partialTick, boolean positioned);

    CameraOverride getCameraOverride(Camera camera);

    double onCameraFov(GameRenderer gameRenderer, Camera camera, double fov, float partialTick, boolean changingFov);

    void onRegisterLayerDefinitions(Map<ModelLayerLocation, Supplier<LayerDefinition>> definitions);

    void onCreateSkullModels(ImmutableMap.Builder<SkullBlock.Type, SkullModelBase> builder, EntityModelSet entityModelSet);

    boolean onRenderPlayer(AbstractClientPlayer player, float entityYaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int packedLight);

    /**
     * The skin this player should render with, or null to leave the one vanilla worked out alone.
     *
     * @param vanilla what vanilla would have returned, to derive from: overriding a skin should not
     *                cost the player their cape.
     */
    @Nullable PlayerSkin customizePlayerSkin(AbstractClientPlayer player, PlayerSkin vanilla);

    @Nullable LinkedShaderProgram patchVanillaShader(ShaderInstance shader);

    SodiumGraphicsBridge sodiumGraphics();

    @Nullable LinkedShaderProgram patchSodiumShader(String name, int program, Map<String, Integer> attributes,
                                                      Map<String, Integer> outputs, int reservedUnits);

    void onVanillaShadersLoaded(GameRenderer renderer, ResourceProvider resources, Map<String, ShaderInstance> shaders);

    void releaseShaderVariants(Object owner);

    IrisShaderBridge irisShaders();

    void onIrisPipelineDestroyed();

    void onIrisShadowRenderStart();

    void onIrisShadowEntities(PoseStack stack, double x, double y, double z);

    void onIrisShadowRenderBeforeEndBatch();

    void onIrisShadowRenderEnd();

    /**
     * The shader pack has written its final image into the main target. What should look the same
     * with and without a pack is drawn from here, over the finished frame and its depth.
     */
    void onIrisLevelFinished();

    /**
     * Fired around a HUD layer. The layer is identified by its resource-location string
     * (e.g. {@code "minecraft:crosshair"}) rather than a fixed enum, so NeoForge can pass every
     * named layer through {@code RenderGuiLayerEvent.getName()}. Returns whether the
     * vanilla layer should be cancelled.
     */
    boolean onRenderOverlayPre(Window window, GuiGraphics guiGraphics, float partialTick, String layerId);

    void onRenderOverlayPost(Window window, GuiGraphics guiGraphics, float partialTick, String layerId);

    void onRenderHudPost(Window window, GuiGraphics guiGraphics, float partialTick);

    boolean onKeyboardKey(long windowPointer, int key, int scanCode, int action, int modifiers);

    boolean onKeyboardChar(long windowPointer, int codePoint, int modifiers);

    MouseMoveResult onMouseMove(Minecraft minecraft, long windowPointer, double xPos, double yPos);

    boolean onMousePress(Minecraft minecraft, double windowX, double windowY, long windowPointer, int button, int action, int modifiers);

    boolean onMouseScroll(Minecraft minecraft, double windowX, double windowY, long windowPointer, double xOffset, double yOffset);

    /**
     * Whether the game may take the cursor away. The editor overlay keeps it while it is open, and
     * hands it back once the game panel is the one being driven.
     */
    boolean allowMouseGrab();

    /**
     * Virtual framebuffer and GUI dimensions used while the editor embeds the game in a dock.
     * GUI dimensions are always answered; framebuffer dimensions are answered everywhere except
     * the window pass ({@link #isGameViewportWindowPass()}), where the finished frame and the
     * editor are drawn onto the real window.
     */
    @Nullable GameViewportMetrics getGameViewportMetrics();

    boolean isGameViewportWindowPass();

    void onRenderLevelStage(LevelRenderer renderer, Matrix4f viewMatrix, Matrix4f projectionMatrix, int ticks, float partialTick, Camera camera, @Nullable Frustum frustum, RenderLevelStage stage);

    void onCommonInitialize();

    void onClientInitialize();


    @Override
    default void close() {
    }

    void initFakePlayers(FakePlayerFactory factory);

    void initStackHelper(ItemStackHelper helder);

    void initNetwork(NetworkManager networkManager);

    void initModList(ModList modList);

    RegistryHelper getRegistryHelper();

    void initRegistryProvider(RegistryProvider<?> provider);

    default void onBeforeLevelFrame(Minecraft minecraft, DeltaTracker deltaTracker) {}

    default boolean shouldRenderPlayerWorld() { return true; }

    default boolean isRenderingWorldPreview() { return false; }

    default void markWorldPreviewSectionDirty(int x, int y, int z, boolean immediate) {}
    default void prepareLocalShadows(float partialTick) {}

    default @Nullable Camera getWorldPreviewCamera() { return null; }

    default void onPlayerViewReady(Camera camera, Matrix4f projection) {}

    default boolean isWorldEntityVisible(Entity entity) { return true; }

    default MultiBufferSource worldPreviewEntityBuffers(Entity entity, float partialTick, MultiBufferSource buffers) {
        return buffers;
    }

    void onLevelFrameRendered(Minecraft minecraft);

    void onBeforeBlitScreen(Minecraft minecraft);

    void onBlitScreen(Minecraft minecraft);

    enum RenderLevelStage {
        AFTER_LEVEL, AFTER_SKY, AFTER_ENTITIES, AFTER_BLOCK_ENTITIES, AFTER_PARTICLES, AFTER_WEATHER, AFTER_SOLID_BLOCKS, AFTER_CUTOUT_MIPPED_BLOCKS, AFTER_CUTOUT_BLOCKS, AFTER_TRANSLUCENT_BLOCKS, AFTER_TRIPWIRE_BLOCKS
    }

    record BreedResult(@Nullable AgeableMob child, boolean cancelled) {
    }

    record ChatResult(Component message, boolean cancelled) {
    }

    record CameraSetup(float yaw, float pitch, float roll) {
    }

    record CameraOverride(boolean active, double x, double y, double z, float yaw, float pitch, float roll,
                          double fov) {
        public static final CameraOverride NONE = new CameraOverride(false, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0.0F, 70.0D);
    }

    record MouseMoveResult(boolean cancel, boolean resetMousePosition, boolean redirect, double redirectX,
                           double redirectY) {
    }

    record GameViewportMetrics(int framebufferWidth, int framebufferHeight, int guiScaledWidth, int guiScaledHeight,
                               double guiScale) {
    }
}
