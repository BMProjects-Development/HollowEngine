package ru.hollowhorizon.hollowengine.common.attachments.snapshot

import io.netty.buffer.Unpooled
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.plus
import kotlinx.serialization.modules.polymorphic
import net.minecraft.nbt.Tag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.entity.Entity
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyEntityComponentsMigration
import ru.hollowhorizon.hollowengine.common.utils.bytebuf.ByteBufFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.yaml.YamlFormat

object EntitySerialization {
    private val LOGGER: Logger = LogManager.getLogger(EntitySerialization::class.java)
    private val legacy = SerializersModule {
        polymorphic(Any::class) { subclass(LegacyModelPose::class, LegacyModelPose.serializer()) }
    } + LegacyEntityComponentsMigration.serializersModule

    fun serializersModule() = ComponentDescriptorRegistry.serializersModule()
    fun nbtFormat() = NBTFormat(serializersModule())
    fun byteBufFormat() = ByteBufFormat(serializersModule())

    fun extract(entity: Entity): EntitySnapshot = snapshotOf(entity)
    fun apply(target: Entity, snapshot: EntitySnapshot) = applySnapshot(target, snapshot)

    fun serializeToNbt(snapshot: EntitySnapshot): Tag = nbtFormat().serialize(EntitySnapshot.serializer(), snapshot)
    fun deserializeFromNbt(tag: Tag): EntitySnapshot =
        NBTFormat(serializersModule() + legacy).deserialize(EntitySnapshot.serializer(), tag).migratePose()

    fun serializeToByteBuf(snapshot: EntitySnapshot, buf: FriendlyByteBuf = FriendlyByteBuf(Unpooled.buffer())): FriendlyByteBuf =
        byteBufFormat().serialize(EntitySnapshot.serializer(), snapshot, buf)
    fun deserializeFromByteBuf(buf: FriendlyByteBuf): EntitySnapshot =
        byteBufFormat().deserialize(EntitySnapshot.serializer(), buf)

    // Kept for backward compatibility with existing UI/files, now encoded as JSON text.
    fun serializeToYaml(snapshot: EntitySnapshot): String =
        YamlFormat.encodeToString(EntitySnapshot.serializer(), snapshot, serializersModule())
    fun deserializeFromYaml(text: String): EntitySnapshot =
        YamlFormat.decodeFromString(EntitySnapshot.serializer(), text, serializersModule() + legacy).migratePose()
    fun tryDeserializeFromYaml(text: String, source: String = "YAML entity snapshot"): EntitySnapshot? =
        softDeserialize(source) { deserializeFromYaml(text) }

    private inline fun softDeserialize(source: String, decode: () -> EntitySnapshot): EntitySnapshot? {
        return runCatching(decode).onFailure { throwable ->
            LOGGER.error("Failed to deserialize $source", throwable)
        }.getOrNull()
    }

    private fun EntitySnapshot.migratePose(): EntitySnapshot {
        val previous = components.filterIsInstance<LegacyModelPose>().firstOrNull() ?: return this
        return copy(
            components = components.filterNot { it is LegacyModelPose },
            modelPose = modelPose ?: previous.transform,
        )
    }
}

/**
 * The entity's components as a snapshot. Reuses the snapshot cached alongside the components, so the
 * repeated calls behind every `sendTrackingEntityAndSelf` do not each copy the component list.
 */
fun snapshotOf(entity: Entity): EntitySnapshot =
    AttachmentRegistry.entitySnapshot(entity.level(), entity.uuid) ?: EntitySnapshot().withEntity(entity)

fun applySnapshot(target: Entity, snapshot: EntitySnapshot) {
    AttachmentRegistry.attachments(target).setModelPose(snapshot.modelPose)
    val desired = snapshot.componentById()
    val all = AttachmentRegistry.componentsById(target)
    all.keys.removeIf { it !in desired.keys }
    desired.forEach { (id, component) -> all[id] = component }
}
