package ru.hollowhorizon.hollowengine.client.models.internal.manager

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.client.resources.PlayerSkin
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.block.entity.SkullBlockEntity
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.models.PlayerSkinPart
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

@ClientOnly
object MaterialSources {
    private val lookups = ConcurrentHashMap<String, CompletableFuture<PlayerSkin?>>()

    /**
     * Resolves either a `#skin`/`#cape`/`#elytra` preset or a standard resource location string.
     */
    fun resolveTexture(raw: String?): ResourceLocation? {
        val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val preset = TexturePresets.parse(trimmed) ?: return ResourceLocation.tryParse(trimmed)
        val skin = if (preset.player == null) localPlayerSkin() else skinOf(preset.player)
        return when (preset.part) {
            PlayerSkinPart.SKIN -> skin.texture()
            PlayerSkinPart.CAPE -> skin.capeTexture()
            PlayerSkinPart.ELYTRA -> skin.elytraTexture()
        }
    }

    /** The arm shape implied by a `#skin` preset, or null for regular textures. */
    fun armsOfTexture(raw: String?): PlayerArms? {
        val preset = TexturePresets.parse(raw) ?: return null
        val skin = if (preset.player == null) localPlayerSkin() else skinOf(preset.player)
        return when (skin.model()) {
            PlayerSkin.Model.SLIM -> PlayerArms.SLIM
            PlayerSkin.Model.WIDE -> PlayerArms.WIDE
        }
    }

    private fun localPlayerSkin(): PlayerSkin {
        val minecraft = Minecraft.getInstance()
        minecraft.player?.skin?.let { return it }
        val profile = minecraft.gameProfile
        val loading = minecraft.skinManager.getOrLoad(profile)
        return loading.getNow(null) ?: DefaultPlayerSkin.get(profile)
    }

    /**
     * The skin of a player named by nickname or uuid.
     *
     * Someone on this server is known already: the client got their skin with the player list.
     * Anyone else loading using profile lookup.
     */
    private fun skinOf(player: String): PlayerSkin {
        val uuid = player.asUuid()
        val connection = Minecraft.getInstance().connection
        val online = uuid?.let { connection?.getPlayerInfo(it) } ?: connection?.getPlayerInfo(player)
        if (online != null) return online.skin

        val lookup = lookups.computeIfAbsent(player) { lookUp(it, uuid) }
        return lookup.getNow(null) ?: DefaultPlayerSkin.get(uuid ?: offlineUuid(player))
    }

    private fun lookUp(player: String, uuid: UUID?): CompletableFuture<PlayerSkin?> {
        val profile = uuid?.let { SkullBlockEntity.fetchGameProfile(it) } ?: SkullBlockEntity.fetchGameProfile(player)

        return profile.thenCompose { found ->
            found.map(Minecraft.getInstance().skinManager::getOrLoad)
                .orElseGet { CompletableFuture.completedFuture(null) }
        }.exceptionally { null }
    }

    private fun String.asUuid(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()

    private fun offlineUuid(name: String): UUID =
        UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(Charsets.UTF_8))
}
