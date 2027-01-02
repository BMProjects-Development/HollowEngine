package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.platform.TextureUtil
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder
import net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import ru.hollowhorizon.hollowengine.bridge.client.SodiumGraphicsBridge
import ru.hollowhorizon.hollowengine.client.ui.ide.LogoIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.reserveIdeLauncherCorner
import ru.hollowhorizon.hollowengine.client.ui.render.UiSvgRasterizer
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import ru.hollowhorizon.hollowengine.common.config.ScreenReflectionQuality
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.reflect.KMutableProperty0
import ru.hollowhorizon.hollowengine.generated.Lang

internal object SodiumGraphicsOptions : SodiumGraphicsBridge {
    private const val PAGE = Lang.Hollowengine.Gui.GRAPHICS
    private val storage = StorageEventHandler(HollowEngineConfig::markDirty)

    override fun register(builder: ConfigBuilder) {
        reserveIdeLauncherCorner(VideoSettingsScreen::class.java)
        val page = builder.createOptionPage().setName(Component.translatable(PAGE))
        page.addOption(builder.quality("shadows", LocalShadowQuality.DEFAULT, HollowEngineConfig::localShadowQuality))
        page.addOption(builder.quality("volumes", VolumeQuality.DEFAULT, HollowEngineConfig::volumeQuality))
        page.addOption(builder.quality("reflections", ScreenReflectionQuality.DEFAULT, HollowEngineConfig::screenSpaceReflections))
        val logo = LogoIcon.rl
        Minecraft.getInstance().textureManager.register(logo, LogoTexture(logo))
        builder.registerOwnModOptions().setNonTintedIcon(logo).addPage(page)
    }

    /** Sodium uses one texture for the header and sidebar at all GUI scales. */
    private class LogoTexture(private val source: ResourceLocation) : AbstractTexture() {
        override fun load(resourceManager: ResourceManager) {
            val size = 128
            val lastLevel = size.countTrailingZeroBits()
            TextureUtil.prepareImage(getId(), lastLevel, size, size)
            for (level in 0..lastLevel) {
                val side = size shr level
                UiSvgRasterizer.rasterize(source, side, side).use { it.upload(level, 0, 0, false) }
            }
            setFilter(true, true)
        }
    }

    private fun <E : Enum<E>> ConfigBuilder.quality(name: String, default: E, setting: KMutableProperty0<E>) =
        createEnumOption(ResourceLocation.fromNamespaceAndPath(MODID, name), default.declaringJavaClass)
            .setName(Component.translatable("$PAGE.$name"))
            .setTooltip(Component.translatable("$PAGE.$name.hint"))
            .setElementNameProvider { Component.translatable("$PAGE.$name.${it.name.lowercase()}") }
            .setDefaultValue(default)
            .setBinding(setting::set, setting::get)
            .setStorageHandler(storage)
            .setImpact(OptionImpact.VARIES)
}
