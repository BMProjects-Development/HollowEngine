package ru.hollowhorizon.hollowengine.client.models.internal.manager

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.client.resources.PlayerSkin
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.block.entity.SkullBlockEntity
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.models.PlayerSkinPart
import ru.hollowhorizon.hollowengine.common.models.PlayerTexturePreset
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture

@ClientOnly
object MaterialSources {
    private const val MAX_LOOKUPS = 1024
    private class Lookup(val skin: PlayerSkin)

    // Both UI previews and render passes can request a profile. Only the active request may publish it.
    private val lookups = Collections.synchronizedMap(object : LinkedHashMap<String, Lookup>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lookup>) = size > MAX_LOOKUPS
    })

    internal fun invalidate() = lookups.clear()

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        if (event.level.isClientSide) invalidate()
    }

    /**
     * Resolves either a `#skin`/`#cape`/`#elytra` preset or a standard resource location string.
     */
    fun resolveTexture(raw: String?): ResourceLocation? {
        val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val preset = TexturePresets.parse(trimmed) ?: return ResourceLocation.tryParse(trimmed)
        return resolveTexture(preset)
    }

    internal fun resolveTexture(preset: PlayerTexturePreset): ResourceLocation? {
        val skin = skinOf(preset)
        return when (preset.part) {
            PlayerSkinPart.SKIN -> skin.texture()
            PlayerSkinPart.CAPE -> skin.capeTexture()
            PlayerSkinPart.ELYTRA -> skin.elytraTexture()
        }
    }

    /** The arm shape implied by a `#skin` preset, or null for regular textures. */
    fun armsOfTexture(raw: String?): PlayerArms? {
        val preset = TexturePresets.parse(raw) ?: return null
        val skin = skinOf(preset)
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

    /** Online player entries stay authoritative when a profile joins or changes its skin. */
    private fun skinOf(preset: PlayerTexturePreset): PlayerSkin {
        val player = preset.player ?: return localPlayerSkin()
        val uuid = preset.playerId
        val connection = Minecraft.getInstance().connection
        val online = uuid?.let { connection?.getPlayerInfo(it) } ?: connection?.getPlayerInfo(player)
        if (online != null) return online.skin

        lookups[player]?.let { return it.skin }
        val pending = Lookup(DefaultPlayerSkin.get(uuid ?: offlineUuid(player)))
        lookups.putIfAbsent(player, pending)?.let { return it.skin }
        lookUp(player, uuid).thenAcceptAsync({ skin ->
            if (skin != null) lookups.replace(player, pending, Lookup(skin))
        }, Minecraft.getInstance())
        return pending.skin
    }

    private fun lookUp(player: String, uuid: UUID?): CompletableFuture<PlayerSkin?> {
        val profile = uuid?.let { SkullBlockEntity.fetchGameProfile(it) } ?: SkullBlockEntity.fetchGameProfile(player)

        return profile.thenCompose { found ->
            found.map(Minecraft.getInstance().skinManager::getOrLoad)
                .orElseGet { CompletableFuture.completedFuture(null) }
        }.exceptionally { null }
    }

    private fun offlineUuid(name: String): UUID =
        UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(Charsets.UTF_8))
}
