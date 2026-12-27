package ru.hollowhorizon.hollowengine.common.models

import java.util.UUID

enum class PlayerSkinPart { SKIN, CAPE, ELYTRA }

/**
 * Parsed player texture preset such as `#skin`, `#skin:Notch`, `#cape`, `#cape:Notch`, `#elytra`, or `#elytra:<uuid>`.
 *
 * When [player] is null, the preset refers to the local client player.
 */
data class PlayerTexturePreset(
    val part: PlayerSkinPart,
    val player: String? = null,
) {
    internal val playerId = player?.takeIf { '-' in it }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}

/**
 * Syntax helpers for dynamic texture presets usable anywhere a texture path is accepted
 * (`MaterialSpec`, `Decal`, VFX materials, `PlayerSkinComponent`).
 */
object TexturePresets {
    fun isPreset(raw: String?): Boolean = parse(raw) != null

    fun parse(raw: String?): PlayerTexturePreset? {
        val trimmed = raw?.trim() ?: return null
        if (!trimmed.startsWith('#')) return null
        val body = trimmed.substring(1)
        val colon = body.indexOf(':')
        val kind = (if (colon >= 0) body.substring(0, colon) else body).trim()
        val player = if (colon >= 0) body.substring(colon + 1).trim().takeIf(String::isNotEmpty) else null
        val part = when (kind.lowercase()) {
            "skin" -> PlayerSkinPart.SKIN
            "cape" -> PlayerSkinPart.CAPE
            "elytra" -> PlayerSkinPart.ELYTRA
            else -> return null
        }
        return PlayerTexturePreset(part, player)
    }

    fun skin(player: String? = null): String = format("skin", player)

    fun cape(player: String? = null): String = format("cape", player)

    fun elytra(player: String? = null): String = format("elytra", player)

    private fun format(kind: String, player: String?): String {
        val trimmed = player?.trim()
        return if (trimmed.isNullOrEmpty()) "#$kind" else "#$kind:$trimmed"
    }
}
