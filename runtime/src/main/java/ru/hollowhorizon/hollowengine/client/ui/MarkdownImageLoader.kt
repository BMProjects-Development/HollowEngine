package ru.hollowhorizon.hollowengine.client.ui

import com.mojang.blaze3d.platform.NativeImage
import kotlinx.coroutines.*
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.ResourceLocation
import org.apache.http.client.config.RequestConfig
import org.apache.http.client.methods.HttpGet
import org.apache.http.impl.client.HttpClients
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageBytes
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageSide
import ru.hollowhorizon.hollowengine.client.ui.render.UiBitmapDecoder
import ru.hollowhorizon.hollowengine.client.ui.render.toNativeImage
import ru.hollowhorizon.hollowengine.client.ui.shape.SvgFileParser
import ru.hollowhorizon.hollowengine.client.ui.shape.UiSvgPathDocument
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val MarkdownImageByteLimit = MaxImageBytes
private val imageIo = Dispatchers.IO.limitedParallelism(4)

internal sealed interface MarkdownImageContent {
    val width: Int
    val height: Int
    fun release()
}

internal class MarkdownTexture(
    val source: String,
    override val width: Int,
    override val height: Int,
    private val dispose: () -> Unit,
) : MarkdownImageContent {
    override fun release() = dispose()
}

internal class MarkdownVector(val document: UiSvgPathDocument) : MarkdownImageContent {
    override val width = ceil(document.intrinsicWidth).toInt()
    override val height = ceil(document.intrinsicHeight).toInt()
    override fun release() = Unit
}

internal fun markdownVector(source: String): MarkdownVector? {
    val vector = MarkdownVector(SvgFileParser.parse(source))
    return vector.takeIf { it.width in 1..MaxImageSide && it.height in 1..MaxImageSide }
}

internal fun interface MarkdownImageLoader {
    suspend fun load(source: String): MarkdownImageContent?
}

internal class MarkdownImages(
    private val projectFile: (suspend (String) -> ByteArray?)? = null,
    private val allowRemote: Boolean = true,
) : MarkdownImageLoader {
    override suspend fun load(source: String): MarkdownImageContent? = loadUiImage {
        when {
            source.startsWith("https://", true) && allowRemote -> downloadImage(URI(source))
            ':' !in source -> projectFile?.invoke(source)
            else -> ResourceLocation.tryParse(source)?.let(::readMarkdownAsset)
        }
    }
}

/** Decodes on the bounded image dispatcher and transfers texture ownership to the caller. */
internal suspend fun loadUiImage(maxSide: Int = MaxImageSide, read: suspend () -> ByteArray?): MarkdownImageContent? {
    val client = Minecraft.getInstance() ?: return null
    var pending: NativeImage? = null
    try {
        val vector = withContext(imageIo) {
            val bytes = read() ?: return@withContext null
            ensureActive()
            val header = bytes.decodeToString(0, minOf(bytes.size, 256)).trimStart('\uFEFF', ' ', '\n', '\t', '\r')
            if (header.startsWith('<')) return@withContext markdownVector(bytes.decodeToString())
            pending = UiBitmapDecoder().decode(bytes)?.fitInside(maxSide)?.toNativeImage { ensureActive() }
            null
        }
        if (vector != null) return vector
        val pixels = pending ?: return null
        pending = null
        return client.upload(pixels)
    } finally {
        pending?.close()
    }
}

private fun BufferedImage.fitInside(maxSide: Int): BufferedImage {
    val scale = maxSide.toDouble() / maxOf(width, height)
    if (scale >= 1.0) return this
    val scaled = BufferedImage(
        (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1),
        BufferedImage.TYPE_INT_ARGB,
    )
    val graphics = scaled.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.drawImage(this, 0, 0, scaled.width, scaled.height, null)
    } finally {
        graphics.dispose()
    }
    return scaled
}

internal fun readMarkdownAsset(location: ResourceLocation): ByteArray? {
    if (location.namespace in setOf("file", "data", "javascript", "http", "https", ".", "..") ||
        location.path.startsWith('/') || ".." in location.path.split('/')) return null
    return EngineAssets.open(location, LogicalSide.CLIENT)?.use { it.readBounded() }
}

private val http by lazy {
    HttpClients.custom()
        .disableCookieManagement()
        .disableRedirectHandling()
        .disableAutomaticRetries()
        .setDefaultRequestConfig(RequestConfig.custom()
            .setConnectionRequestTimeout(5000).setConnectTimeout(5000).setSocketTimeout(10000).build())
        .setDnsResolver { host ->
            InetAddress.getAllByName(host).filter(::isPublicImageAddress).toTypedArray()
                .ifEmpty { throw UnknownHostException(host) }
        }.build()
}

internal fun isPublicImageAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress ||
        address.isLinkLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    val first = bytes[0].toInt() and 255
    val second = bytes[1].toInt() and 255
    if (bytes.size == 16) return first in 0x20..0x3f && !(first == 0x20 && second == 2)
    return first in 1..223 && !(first == 100 && second in 64..127) && !(first == 198 && second in 18..19)
}

private fun InputStream.readBounded() = readNBytes(MarkdownImageByteLimit + 1).takeIf { it.size <= MarkdownImageByteLimit }

private suspend fun downloadImage(initial: URI): ByteArray? {
    var url = initial
    repeat(5) {
        currentCoroutineContext().ensureActive()
        if (!url.scheme.equals("https", true) || url.host.isNullOrBlank() ||
            url.userInfo != null || url.port !in setOf(-1, 443)) return null
        val request = HttpGet(url)
        request.setHeader("Accept", "image/svg+xml,image/webp,image/png,image/jpeg,image/gif")
        http.execute(request).use { response ->
            when (response.statusLine.statusCode) {
                200 -> {
                    val entity = response.entity ?: return null
                    if (entity.contentLength > MarkdownImageByteLimit) return null
                    return entity.content.readBounded()
                }
                301, 302, 303, 307, 308 -> url = url.resolve(response.getFirstHeader("Location")?.value ?: return null)
                else -> return null
            }
        }
    }
    return null
}

private suspend fun Minecraft.upload(pixels: NativeImage): MarkdownTexture = suspendCancellableCoroutine { continuation ->
    execute {
        if (!continuation.isActive) {
            pixels.close()
            return@execute
        }
        try {
            val texture = try {
                DynamicTexture(pixels)
            } catch (failure: Exception) {
                pixels.close()
                throw failure
            }
            val location = try {
                texture.setFilter(true, false)
                textureManager.register("markdown", texture)
            } catch (failure: Exception) {
                texture.close()
                throw failure
            }
            val result = MarkdownTexture(location.toString(), pixels.width, pixels.height) {
                execute { textureManager.release(location) }
            }
            continuation.resume(result) { _, value, _ -> value.release() }
        } catch (failure: Exception) {
            continuation.resumeWithException(failure)
        }
    }
}
