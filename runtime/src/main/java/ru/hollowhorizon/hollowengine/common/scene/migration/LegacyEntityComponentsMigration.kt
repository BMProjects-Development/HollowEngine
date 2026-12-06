package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.*
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.plus
import kotlinx.serialization.modules.polymorphic
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.HollowAttachments
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerSkinComponent
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.npcs.NpcAnimationRuntime
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import ru.hollowhorizon.hollowengine.common.scripting.nodes.canonicalNodePath
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForQuatF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForVec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

@Serializable
internal data class LegacyMontageLayerSpec(
    val id: String = "",
    val montage: String = "",
    val speed: Float = 1f,
    val weight: AnimationExpression = AnimationExpression.ONE,
    val priority: Int = 200,
    val blendMode: LayerBlendMode = LayerBlendMode.Override,
    val mask: BoneMask = BoneMask.full(),
    val fadeIn: Float = 0f,
    val fadeOut: Float = 0f,
    val startGameTime: Long? = null,
    val stopAtGameTime: Long? = null,
    val removeAtGameTime: Long? = null,
    val anchorGameTime: Long? = null,
    val anchorTime: Float = 0f,
    val anchorEntering: Boolean = true,
) {
    fun toClipLayer(): ClipAnimationLayerSpec = ClipAnimationLayerSpec(
        id = id.ifBlank { "anim:$montage" },
        animation = montage,
        playMode = AnimationPlayMode.Once,
        speed = AnimationExpression(speed.toString()),
        weight = weight,
        priority = priority,
        blendMode = blendMode,
        mask = mask,
        fadeIn = fadeIn,
        fadeOut = fadeOut,
        removeOnEnd = true,
        removeAtGameTime = removeAtGameTime,
        stopAtGameTime = stopAtGameTime,
        startGameTime = startGameTime,
        anchorGameTime = anchorGameTime,
        anchorTime = anchorTime,
        anchorEntering = anchorEntering,
    )
}

@Serializable
@SerialName("hollowengine:animations")
internal data class LegacyAnimationsComponent(
    val clips: List<ClipAnimationLayerSpec> = emptyList(),
    val montages: List<LegacyMontageLayerSpec> = emptyList(),
)

@Serializable
@SerialName("hollowengine:materials")
internal data class LegacyMaterialsComponent(
    val materials: Map<String, MaterialSource> = emptyMap(),
)

@Serializable
@SerialName("hollowengine:player_arms")
internal data class LegacyPlayerArmsComponent(
    val arms: PlayerArms = PlayerArms.WIDE,
)

@Serializable
@SerialName("hollowengine:transform")
private class LegacyModelPose(
    val transform: @Serializable(LegacyTrsSerializer::class) TrsTransformF = TrsTransformF(),
)

private object LegacyTrsSerializer : KSerializer<TrsTransformF> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("hollowengine:transform") {
        element("translation", ForVec3f.descriptor)
        element("rotation", ForQuatF.descriptor)
        element("scale", ForVec3f.descriptor)
    }

    override fun serialize(encoder: Encoder, value: TrsTransformF) {
        encoder.encodeStructure(descriptor) {
            encodeSerializableElement(descriptor, 0, ForVec3f, Vec3f(value.translation))
            encodeSerializableElement(descriptor, 1, ForQuatF, QuatF(value.rotation))
            encodeSerializableElement(descriptor, 2, ForVec3f, Vec3f(value.scale))
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun deserialize(decoder: Decoder): TrsTransformF {
        val dec = decoder.beginStructure(descriptor)
        if (dec.decodeSequentially()) {
            val translation = dec.decodeSerializableElement(descriptor, 0, ForVec3f)
            val rotation = dec.decodeSerializableElement(descriptor, 1, ForQuatF)
            val scale3d = dec.decodeSerializableElement(descriptor, 2, ForVec3f)
            dec.endStructure(descriptor)
            return TrsTransformF().apply {
                translate(translation)
                rotate(rotation)
                scale(scale3d)
            }
        }

        var translation: Vec3f? = null
        var rotation: QuatF? = null
        var scale3d: Vec3f? = null
        loop@ while (true) {
            when (val index = dec.decodeElementIndex(descriptor)) {
                CompositeDecoder.DECODE_DONE -> break@loop
                0 -> translation = dec.decodeSerializableElement(descriptor, index, ForVec3f)
                1 -> rotation = dec.decodeSerializableElement(descriptor, index, ForQuatF)
                2 -> scale3d = dec.decodeSerializableElement(descriptor, index, ForVec3f)
                else -> throw SerializationException("Unknown legacy model pose field index: $index")
            }
        }
        dec.endStructure(descriptor)
        return TrsTransformF().apply {
            translate(translation ?: Vec3f.ZERO)
            rotate(rotation ?: QuatF.IDENTITY)
            scale(scale3d ?: Vec3f.ONES)
        }
    }
}

private object LegacyComponentListSerializer : KSerializer<List<Any>> {
    private val componentSerializer = PolymorphicSerializer(Any::class)
    override val descriptor: SerialDescriptor = ListSerializer(componentSerializer).descriptor

    override fun serialize(encoder: Encoder, value: List<Any>) {
        encoder.encodeCollection(descriptor, value.size) {
            value.forEachIndexed { index, component ->
                encodeSerializableElement(descriptor, index, componentSerializer, component)
            }
        }
    }

    override fun deserialize(decoder: Decoder): List<Any> {
        val result = ArrayList<Any>()
        val composite = decoder.beginStructure(descriptor)
        fun decodeComponent(index: Int) {
            runCatching {
                composite.decodeSerializableElement(descriptor, index, componentSerializer)
            }.onSuccess { result += it }.onFailure { exception ->
                HollowEngine.LOGGER.warn(
                    "Failed to deserialize legacy component at index {}: {}",
                    index,
                    exception.message,
                    exception,
                )
            }
        }

        val size = composite.decodeCollectionSize(descriptor)
        if (size >= 0) {
            for (index in 0 until size) decodeComponent(index)
        } else {
            while (true) {
                val index = composite.decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                decodeComponent(index)
            }
        }
        composite.endStructure(descriptor)
        return result
    }
}

@Serializable
private data class LegacySnapshot(
    @Serializable(with = LegacyComponentListSerializer::class) val components: List<@Polymorphic Any> = emptyList(),
    @Serializable(with = SceneTransformSerializer::class) val modelPose: TrsTransformF? = null,
)

/**
 * Read-only migration for retired entity-level `EntitySnapshot`, `hollowengine:model`,
 * `hollowengine:animations`, `hollowengine:materials`, `hollowengine:player_arms`, and
 * `NodeAttachments` NBT into scene-native components on the root [SceneObject].
 */
internal object LegacyEntityComponentsMigration {
    val serializersModule: SerializersModule = SerializersModule {
        polymorphic(Any::class) {
            subclass(LegacyModelPose::class, LegacyModelPose.serializer())
            subclass(Model::class, Model.serializer())
            subclass(LegacyAnimationsComponent::class, LegacyAnimationsComponent.serializer())
            subclass(LegacyMaterialsComponent::class, LegacyMaterialsComponent.serializer())
            subclass(LegacyPlayerArmsComponent::class, LegacyPlayerArmsComponent.serializer())
        }
    }

    fun migrateNbt(entity: Entity, state: HollowAttachments, tag: CompoundTag, applyPose: Boolean) {
        val (components, pose) = decodeLegacyNbt(tag)
        if (applyPose && pose != null) state.setModelPose(pose)
        if (components.isNotEmpty()) {
            migrateInto(state.sceneObject, components, isPlayer = entity is Player)
        }
    }

    internal fun migrateNbtInto(
        root: SceneObject,
        tag: CompoundTag,
        isPlayer: Boolean = false,
        applyPose: Boolean = true,
    ) {
        val (components, pose) = decodeLegacyNbt(tag)
        if (applyPose && pose != null && root.persistedTransformOrNull == null) {
            pose.copyValidatedPoseTo(root.persistedTransform)
        }
        if (components.isNotEmpty()) {
            migrateInto(root, components, isPlayer = isPlayer)
        }
    }

    internal fun decodeLegacyNbt(tag: CompoundTag): Pair<List<Any>, TrsTransformF?> {
        val decoded = NBTFormat(ComponentDescriptorRegistry.serializersModule() + serializersModule).deserialize(
                LegacySnapshot.serializer(),
                tag
            )
        val legacyPose = decoded.components.filterIsInstance<LegacyModelPose>().firstOrNull()
        val cleaned = decoded.components.filterNot { it is LegacyModelPose }
        return cleaned to (decoded.modelPose ?: legacyPose?.transform)
    }

    internal fun migrateInto(root: SceneObject, components: List<Any>, isPlayer: Boolean) {
        var legacyModel: Model? = null
        var legacyAnimations: LegacyAnimationsComponent? = null
        var legacyMaterials: LegacyMaterialsComponent? = null
        var legacyArms: LegacyPlayerArmsComponent? = null
        var existingSkin: PlayerSkinComponent? = null
        val kept = ArrayList<Any>(components.size)

        for (component in components) {
            when (component) {
                is Model -> legacyModel = component
                is LegacyAnimationsComponent -> legacyAnimations = component
                is LegacyMaterialsComponent -> legacyMaterials = component
                is LegacyPlayerArmsComponent -> legacyArms = component
                is PlayerSkinComponent -> {
                    existingSkin = component
                    kept += component
                }

                else -> kept += component
            }
        }

        legacyModel?.let { migrateModel(root, it) }
        legacyAnimations?.let { migrateAnimations(root, it) }

        if (isPlayer && (legacyMaterials != null || legacyArms != null)) {
            val base = existingSkin ?: PlayerSkinComponent()
            val migrated = PlayerSkinComponent(
                skin = base.skin.ifBlank { legacyMaterials?.materials?.get("skin")?.toTextureString().orEmpty() },
                cape = base.cape.ifBlank { legacyMaterials?.materials?.get("cape")?.toTextureString().orEmpty() },
                elytra = base.elytra.ifBlank { legacyMaterials?.materials?.get("elytra")?.toTextureString().orEmpty() },
                arms = base.arms ?: legacyArms?.arms,
            )
            if (!migrated.isEmpty) {
                if (existingSkin != null) kept[kept.indexOf(existingSkin)] = migrated else kept += migrated
            }
        }

        for (component in kept) {
            if (root.accepts(component) && root.components.values.none { it::class == component::class }) {
                root.attach(component)
            }
        }
    }

    private fun migrateModel(root: SceneObject, model: Model) {
        if (model.isEmpty || root.sceneModels(includeDisabled = true).isNotEmpty()) return
        model.model.takeIf(String::isNotBlank)?.let { root.setSceneSource(SceneSource(it)) }
    }

    private fun migrateAnimations(root: SceneObject, legacy: LegacyAnimationsComponent) {
        if (legacy.clips.isEmpty() && legacy.montages.isEmpty()) return
        val rootAddress = root.address
        val allLayers = legacy.clips + legacy.montages.map(LegacyMontageLayerSpec::toClipLayer)
        val existing = root.components.entries.firstOrNull { (_, value) ->
            value is AnimatorComponent && (value.target == null || value.target == rootAddress)
        }
        val base = existing?.value as? AnimatorComponent ?: AnimatorComponent()
        val merged = allLayers.fold(base) { acc, clip -> acc.withLayer(clip) }
        if (existing != null) root.setComponent(existing.key, merged)
        else root.attach(merged, id = NpcAnimationRuntime.ENTITY_ANIMATOR_ID)
    }

    fun migrateNodes(state: HollowAttachments, nodes: CompoundTag) {
        if (nodes.isEmpty) return
        val root = state.sceneObject
        for (rawPath in nodes.allKeys) {
            if (rawPath.isBlank()) continue
            val canonicalPath = canonicalNodePath(rawPath)
            val exists = root.components.values.any { value ->
                value is NodeScriptComponent && value.path.isNotBlank() && canonicalNodePath(value.path) == canonicalPath
            }
            if (!exists) {
                root.attach(NodeScriptComponent(canonicalPath, nodes.getCompound(rawPath).copy()))
            }
        }
    }

    private fun MaterialSource.toTextureString(): String = when (this) {
        is MaterialSource.Texture -> texture.toString()
        is MaterialSource.Player -> when (part) {
            PlayerSkinPart.SKIN -> TexturePresets.skin(player)
            PlayerSkinPart.CAPE -> TexturePresets.cape(player)
            PlayerSkinPart.ELYTRA -> TexturePresets.elytra(player)
        }
    }
}
