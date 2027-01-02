package ru.hollowhorizon.hollowengine.client.models.internal.manager

import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.SimplePreparableReloadListener
import net.minecraft.util.profiling.ProfilerFiller
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockModelLoader
import ru.hollowhorizon.hollowengine.client.models.bbmodel.BlockBenchModelLoader
import ru.hollowhorizon.hollowengine.client.models.fbx.FbxModelLoader
import ru.hollowhorizon.hollowengine.client.models.gltf.GltfModelLoader
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.MaterialTexelMasks
import ru.hollowhorizon.hollowengine.client.models.obj.ObjModelLoader
import ru.hollowhorizon.hollowengine.client.render.plainUnpack
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.textures.GlTexture
import ru.hollowhorizon.hollowengine.client.ui.PipelinedUiFrameBuilder
import ru.hollowhorizon.hollowengine.client.utils.stream
import ru.hollowhorizon.hollowengine.common.coroutines.scopeAsync
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.concurrent.ConcurrentHashMap
import ru.hollowhorizon.hollowengine.generated.Assets


object HollowModelManager : SimplePreparableReloadListener<HollowModelManager.Reload>() {
    class Reload internal constructor(
        internal val catalog: ModelResourceCatalog,
        internal val updates: Map<ResourceLocation, PreparedModelUpdate<Model>>,
    )

    lateinit var lightTexture: AbstractTexture
    private val models = ConcurrentHashMap<ResourceLocation, MutableStateFlow<Model>>()
    @Volatile
    private var catalog = ModelResourceCatalog.EMPTY
    var glProgramSkinning = -1
    var glProgramMorphing = -1

    private val loaders = mutableListOf<ModelLoader>().apply {
        RegisterModelLoaderEvent.post(RegisterModelLoaderEvent(this))
    }

    private fun loadIntoFlow(location: ResourceLocation, flow: MutableStateFlow<Model>) {
        scopeAsync {
            val update = prepareModelLoad(location)
            if (update.loaded?.isSuccess == true) publish(location, flow, update)
        }
    }

    fun getOrCreate(location: ResourceLocation): StateFlow<Model> {
        return models.computeIfAbsent(location) {
            val flow = MutableStateFlow(Model.EMPTY)
            loadIntoFlow(location, flow)
            flow
        }
    }

    fun getLoadedOrNull(location: ResourceLocation): Model? =
        models[location]?.value?.takeIf { it !== Model.EMPTY }

    fun hasResource(location: ResourceLocation): Boolean =
        models[location] != null ||
            location in catalog.locations ||
            runCatching { Minecraft.getInstance().resourceManager.getResource(location).isPresent }.getOrDefault(false)

    suspend fun loadModel(location: ResourceLocation): Model {
        val loader = loaderFor(location.path)
            ?: error("No suitable model loader found for $location")

        return loader.load(location)
    }

    override fun prepare(
        manager: ResourceManager,
        profiler: ProfilerFiller,
    ): Reload {
        AnimatorAssets.reload(manager)
        val nextCatalog = ModelResourceCatalog.read(manager, allSupportedFormats.toSet())
        val targets = ModelReloadCoordinator.reloadTargets(models.keys, nextCatalog.preloaded)

        val updates = runBlocking(Dispatchers.IO) {
            targets.map { location ->
                async {
                    location to prepareModelUpdate(manager, location, nextCatalog)
                }
            }.awaitAll().toMap()
        }
        return Reload(nextCatalog, updates)
    }

    override fun apply(
        prepared: Reload,
        manager: ResourceManager,
        profiler: ProfilerFiller,
    ) {
        PipelinedUiFrameBuilder.awaitPendingBuilds()
        catalog = prepared.catalog
        MaterialTexelMasks.invalidate()
        MaterialSources.invalidate()
        ModelPrefabImporter.invalidate(LogicalSide.CLIENT)
        prepared.updates.forEach { (location, update) ->
            publish(location, models.computeIfAbsent(location) { MutableStateFlow(Model.EMPTY) }, update)
        }
    }

    private fun publish(
        location: ResourceLocation,
        flow: MutableStateFlow<Model>,
        update: PreparedModelUpdate<Model>,
    ) {
        if (RenderSystem.isOnRenderThread()) applyModelUpdate(location, flow, update)
        else RenderSystem.recordRenderCall { applyModelUpdate(location, flow, update) }
    }

    /** Commits a completed load on the render thread. */
    internal fun applyModelUpdate(
        location: ResourceLocation,
        flow: MutableStateFlow<Model>,
        update: PreparedModelUpdate<Model>,
    ) {
        PipelinedUiFrameBuilder.awaitPendingBuilds()
        catalog = catalog.withLoadedMetadata(location, update.metadata)
        val previous = flow.value
        val swap = ModelReloadCoordinator.resolveSwap(previous, update, Model.EMPTY)
        flow.value = swap.next
        swap.retired?.let(::destroyLater)
        if (swap.next !== previous) {
            notifyModelPublished(location)
        }

        if (!update.exists && location !in catalog.locations) {
            models.remove(location, flow)
        }
    }

    internal fun notifyModelPublished(location: ResourceLocation) {
        ModelPrefabImporter.invalidate(location, LogicalSide.CLIENT)
        Scene.reloadDependentSources(LogicalSide.CLIENT, location)
        ClientModelMount.syncLocation(location)
    }

    private suspend fun prepareModelUpdate(
        manager: ResourceManager,
        location: ResourceLocation,
        snapshot: ModelResourceCatalog,
    ): PreparedModelUpdate<Model> {
        if (!manager.getResource(location).isPresent) {
            return PreparedModelUpdate(exists = false)
        }

        return prepareModelLoad(location, snapshot)
    }

    private suspend fun prepareModelLoad(
        location: ResourceLocation,
        snapshot: ModelResourceCatalog = catalog,
    ): PreparedModelUpdate<Model> =
        PreparedModelUpdate(
            exists = true,
            loaded = runCatching { loadModel(location) }.onFailure {
                HollowEngine.LOGGER.error("Can't reload model $location", it)
            },
            metadata = snapshot.readUnindexed(location),
        )

    /** What the model's `.hemeta/index.toml` (or legacy `.hemeta`) says, or empty metadata when it has none. */
    fun metadata(location: ResourceLocation?): ModelMetadata = catalog.metadata(location)

    /** Updates cached [ModelMetadata] in place (e.g. after editing `<model>.hemeta/index.toml` in the IDE). */
    fun updateMetadata(location: ResourceLocation, metadata: ModelMetadata) {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall { updateMetadata(location, metadata) }
            return
        }
        PipelinedUiFrameBuilder.awaitPendingBuilds()
        catalog = catalog.withMetadata(location, metadata)
        notifyModelPublished(location)
    }

    /** The animator this model wears by default, named by its metadata. */
    fun animatorOf(location: ResourceLocation?): Animator? =
        AnimatorAssets.get(metadata(location).animationController ?: return null)

    private fun destroyLater(model: Model) {
        if (RenderSystem.isOnRenderThreadOrInit()) {
            model.destroy()
        } else {
            RenderSystem.recordRenderCall(model::destroy)
        }
    }

    private fun createSkinningProgramGL33() {
        var glShader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER)
        GL20.glShaderSource(
            glShader, Assets.Hollowengine.Shaders.Core.GLTF_SKINNING.stream.readBytes().decodeToString()
        )
        GL20.glCompileShader(glShader)

        glProgramSkinning = GL20.glCreateProgram()
        GL20.glAttachShader(glProgramSkinning, glShader)
        GL20.glDeleteShader(glShader)
        GL30.glTransformFeedbackVaryings(
            glProgramSkinning, arrayOf<CharSequence>("outPosition", "outNormal", "outTangent"), GL30.GL_SEPARATE_ATTRIBS
        )
        GL20.glLinkProgram(glProgramSkinning)


        glShader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER)
        GL20.glShaderSource(
            glShader, Assets.Hollowengine.Shaders.Core.GLTF_MORPHING.stream.readBytes().decodeToString()
        )
        GL20.glCompileShader(glShader)

        glProgramMorphing = GL20.glCreateProgram()
        GL20.glAttachShader(glProgramMorphing, glShader)
        GL20.glDeleteShader(glShader)
        GL30.glTransformFeedbackVaryings(
            glProgramMorphing, arrayOf<CharSequence>("outPosition", "outNormal", "outTangent"), GL30.GL_SEPARATE_ATTRIBS
        )
        GL20.glLinkProgram(glProgramMorphing)
    }

    fun initialize() {
        val textureManager = Minecraft.getInstance().textureManager

        lightTexture = textureManager.getTexture("dynamic/light_map_1".rl)

        val currentTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)

        try {
            plainUnpack {
                MemoryStack.stackPush().use { stack ->
                    fun register(location: ResourceLocation, rgba: Int) {
                        val pixel = stack.malloc(4)
                        for (shift in 24 downTo 0 step 8) pixel.put((rgba ushr shift).toByte())
                        val texture = GL11.glGenTextures()
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
                        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel.flip())
                        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0)
                        textureManager.register(location, GlTexture(texture))
                    }
                    register(PbrMaterial.MISSING_TEXTURE, 0xFFFFFFFF.toInt())
                    register(PbrMaterial.MISSING_NORMAL, 0x8080FFFF.toInt())
                    register(PbrMaterial.MISSING_SPECULAR, 0)
                }
            }
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, currentTexture)
        }

        createSkinningProgramGL33()
    }

    private fun loaderFor(path: String): ModelLoader? = loaders.firstOrNull { loader ->
        loader.supportedFormats.any { path.endsWith(".$it", ignoreCase = true) }
    }

    fun supports(location: ResourceLocation): Boolean = loaderFor(location.path) != null

    fun supports(location: String): Boolean = loaderFor(location) != null

    val allSupportedFormats get() = loaders.flatMap { loader -> loader.supportedFormats }
    val allModels get() = catalog.locations

}

interface ModelLoader {
    val supportedFormats: Set<String>

    suspend fun load(location: ResourceLocation, side: LogicalSide = LogicalSide.CLIENT): Model

    companion object {
        val FALLBACK_MODEL = "$MODID:models/error.gltf".rl
    }
}

class RegisterModelLoaderEvent(private val loaders: MutableList<ModelLoader>) : ClientEvent {
    fun register(loader: ModelLoader) {
        loaders.add(loader)
    }

    fun unregister(loader: ModelLoader) = loaders.removeIf { it == loader }

    fun clear() {
        loaders.clear()
    }

    fun getLoaders(): List<ModelLoader> = loaders.toList()

    companion object : EventHandler<RegisterModelLoaderEvent>()
}

@SubscribeEvent
@ClientOnly
fun registerModelLoaders(event: RegisterModelLoaderEvent) {
    event.register(GltfModelLoader)
    event.register(ObjModelLoader)
    event.register(FbxModelLoader)
    event.register(BedrockModelLoader)
    event.register(BlockBenchModelLoader)
}


