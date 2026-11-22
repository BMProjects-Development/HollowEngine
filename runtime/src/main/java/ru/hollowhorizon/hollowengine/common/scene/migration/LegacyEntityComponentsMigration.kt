package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.attachments.api.HollowAttachments
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerSkinComponent
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.migrateStandaloneRig
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.montages.MontagePlayback
import ru.hollowhorizon.hollowengine.common.npcs.NpcAnimationRuntime
import ru.hollowhorizon.hollowengine.common.scene.ROOT_MODEL_COMPONENT_ID
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.sceneModels

@Serializable
@SerialName("hollowengine:animations")
internal data class LegacyAnimationsComponent(
    val clips: List<ClipAnimationLayerSpec> = emptyList(),
    val montages: List<MontageLayerSpec> = emptyList(),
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

/**
 * Read-only migration for retired entity-level `hollowengine:animations`, `hollowengine:materials`,
 * and `hollowengine:player_arms` components into scene-native [AnimatorComponent], [MontageComponent],
 * and [PlayerSkinComponent].
 */
internal object LegacyEntityComponentsMigration {
    val serializersModule: SerializersModule = SerializersModule {
        polymorphic(Any::class) {
            subclass(LegacyAnimationsComponent::class, LegacyAnimationsComponent.serializer())
            subclass(LegacyMaterialsComponent::class, LegacyMaterialsComponent.serializer())
            subclass(LegacyPlayerArmsComponent::class, LegacyPlayerArmsComponent.serializer())
        }
    }

    fun migrate(entity: Entity, state: HollowAttachments, components: List<Any>): List<Any> {
        val normalized = if (entity is WorldObjectEntity) {
            entity.migrateStandaloneRig(components, state.modelTransformOrNull)
        } else {
            components
        }
        var legacyModel: Model? = null
        var legacyAnimations: LegacyAnimationsComponent? = null
        var legacyMaterials: LegacyMaterialsComponent? = null
        var legacyArms: LegacyPlayerArmsComponent? = null
        var existingSkin: PlayerSkinComponent? = null
        val kept = ArrayList<Any>(normalized.size)

        for (component in normalized) {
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

        legacyModel?.let { migrateModel(state, it) }
        legacyAnimations?.let { migrateAnimations(state, it) }

        if (entity is Player && (legacyMaterials != null || legacyArms != null)) {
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

        return kept
    }

    private fun migrateModel(state: HollowAttachments, model: Model) {
        if (model.isEmpty && model.rig == ModelRig.EMPTY) return
        val existing = state.sceneObjectOrNull?.sceneModels(includeDisabled = true).orEmpty()
        if (existing.isNotEmpty()) return
        val root = state.sceneObject
        if (model.rig == ModelRig.EMPTY) {
            root.setSceneSource(model.model.takeIf(String::isNotBlank)?.let(SceneSource::Model))
        } else {
            root.attach(model, ROOT_MODEL_COMPONENT_ID)
        }
    }

    private fun migrateAnimations(state: HollowAttachments, legacy: LegacyAnimationsComponent) {
        if (legacy.clips.isEmpty() && legacy.montages.isEmpty()) return
        val root = state.sceneObject
        val rootAddress = root.address

        if (legacy.clips.isNotEmpty()) {
            val existing = root.components.entries.firstOrNull { (_, value) ->
                value is AnimatorComponent && (value.target == null || value.target == rootAddress)
            }
            val base = existing?.value as? AnimatorComponent ?: AnimatorComponent()
            val merged = legacy.clips.fold(base) { acc, clip -> acc.withLayer(clip) }
            if (existing != null) root.setComponent(existing.key, merged)
            else root.attach(merged, id = NpcAnimationRuntime.ENTITY_ANIMATOR_ID)
        }

        if (legacy.montages.isNotEmpty()) {
            val existing = root.components.entries.firstOrNull { (_, value) ->
                value is MontageComponent && (value.target == null || value.target == rootAddress)
            }
            val base = existing?.value as? MontageComponent ?: MontageComponent()
            val merged = legacy.montages.fold(base) { acc, montage -> acc.withMontage(montage) }
            if (existing != null) root.setComponent(existing.key, merged)
            else root.attach(merged, id = MontagePlayback.ENTITY_MONTAGE_ID)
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
