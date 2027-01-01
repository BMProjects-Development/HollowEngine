package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import net.minecraft.client.Minecraft
import org.glavo.webp.WebPImageReader
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageBytes
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectConnection
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.coroutines.resume

internal data class ExplorerMetadata(
    val size: Long? = null,
    val created: Long? = null,
    val modified: Long? = null,
    val dimensions: Pair<Int, Int>? = null,
)

private val dateFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM)
    .withZone(ZoneId.systemDefault())

private fun ExplorerEntry.localAttributes(): ExplorerMetadata? {
    if (this !is ExplorerEntry.Local || item.payload.isVirtual) return null
    val attributes = Files.readAttributes(path.fromReadablePath().toPath(), BasicFileAttributes::class.java)
    return ExplorerMetadata(
        attributes.size().takeIf { attributes.isRegularFile },
        attributes.creationTime().toMillis(), attributes.lastModifiedTime().toMillis(),
    )
}

private fun ExplorerEntry.stream(): InputStream? = when (this) {
    is ExplorerEntry.Local -> if (item.payload.isVirtual) null else path.fromReadablePath().inputStream()
    is ExplorerEntry.Resource -> file?.let { assetResourceManager(scope)?.getResource(it.location)?.orElse(null)?.open() }
    else -> null
}

private suspend fun ExplorerEntry.remoteBytes(): ByteArray? = suspendCancellableCoroutine { continuation ->
    Minecraft.getInstance().execute {
        if (!continuation.isActive) return@execute
        when (this) {
            is ExplorerEntry.Remote -> RemoteProjectConnection.read(path) { file, _ -> continuation.resume(file?.bytes) }
            is ExplorerEntry.Resource -> if (remote && file != null) {
                RemoteServerAssetState.requestFile(file) { bytes, _ -> continuation.resume(bytes) }
            } else continuation.resume(null)
            else -> continuation.resume(null)
        }
    }
}

private val ExplorerEntry.network: Boolean
    get() = this is ExplorerEntry.Remote || this is ExplorerEntry.Resource && remote

private suspend fun ExplorerEntry.imageBytes(): ByteArray? {
    val bytes = if (network) remoteBytes() else stream()?.use { it.readNBytes(MaxImageBytes + 1) }
    return bytes?.takeIf { it.size <= MaxImageBytes }
}

internal fun imageDimensions(bytes: ByteArray, vector: Boolean): Pair<Int, Int>? {
    if (vector) return markdownVector(bytes.decodeToString())?.let { it.width to it.height }
    if (bytes.size >= 12 && bytes.decodeToString(8, 12) == "WEBP") {
        return WebPImageReader.open(bytes.inputStream()).use { it.sourceWidth to it.sourceHeight }
    }
    return bitmapDimensions(bytes.inputStream())
}

private fun bitmapDimensions(stream: InputStream): Pair<Int, Int>? =
    MemoryCacheImageInputStream(stream).use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use null
        try {
            reader.setInput(input, true, true)
            reader.getWidth(0) to reader.getHeight(0)
        } finally {
            reader.dispose()
        }
    }

private val metadataIo = Dispatchers.IO.limitedParallelism(3)

private suspend fun ExplorerEntry.metadata(image: Boolean): ExplorerMetadata = withContext(metadataIo) {
    val remoteInfo = (this@metadata as? ExplorerEntry.Remote)?.node?.info
    val info = runCatching { localAttributes() }.getOrNull()
        ?: ExplorerMetadata(remoteInfo?.size, remoteInfo?.created, remoteInfo?.modified)
    if (directory) return@withContext info
    try {
        val vector = path.endsWith(".svg", true)
        val readBytes = network || vector || path.endsWith(".webp", true)
        val bytes = if (image && readBytes || network && info.size == null) imageBytes() else null
        val size = info.size ?: bytes?.size?.toLong() ?: stream()?.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
            }
            total
        }
        val dimensions = when {
            !image -> null
            bytes != null -> runCatching { imageDimensions(bytes, vector) }.getOrNull()
            else -> runCatching { stream()?.use(::bitmapDimensions) }.getOrNull()
        }
        info.copy(size = size, dimensions = dimensions)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        info
    }
}

@Composable
internal fun Modifier.explorerTooltip(row: ExplorerRow, type: String): Modifier = tooltipOnHover(
    enabled = row.payload !is ExplorerEntry.Group, tags = listOf("ui-tooltip", "explorer-tooltip"),
) {
    val entry = row.payload
    val metadata by produceState<ExplorerMetadata?>(null, row.id) { value = entry.metadata(type == "texture") }
    Column(tags = listOf("explorer-details"), modifier = Modifier.style(ExplorerStyle)) {
        Row(tags = listOf("explorer-details-title")) {
            row.icon?.let { Image(it, tags = listOf("explorer-details-icon")) }
            Text(row.label, tags = listOf("explorer-details-name"), modifier = Modifier.size(0.px, UiLength.Fit).grow(1f))
        }
        Box(tags = listOf("explorer-details-rule"))
        val extension = row.label.substringAfterLast('.', "").uppercase()
        val kind = if (type == "texture") "$ExplorerLang.image".lang else typeLabel(type)
        Attribute("file_type", if (entry.directory || extension.isEmpty() || extension == kind) kind else "$kind ($extension)")
        metadata?.size?.let { Attribute("size", "$ExplorerLang.bytes".lang(it)) }
        metadata?.dimensions?.let { (w, h) -> Attribute("dimensions", "$ExplorerLang.pixels".lang(w, h)) }
        metadata?.created?.let { Attribute("created", dateFormat.format(Instant.ofEpochMilli(it))) }
        metadata?.modified?.let { Attribute("modified", dateFormat.format(Instant.ofEpochMilli(it))) }
        val location = entry.location
        if (location != null) Attribute("location", location.toString())
        else if ('/' in entry.path) Attribute("path", entry.path.substringBeforeLast('/'))
        (entry as? ExplorerEntry.Resource)?.file?.let { file ->
            Attribute("source", file.sourcePackId)
            if (file.lowerPackIds.isNotEmpty()) Attribute("lower", file.lowerPackIds.asReversed().joinToString(", "))
        }
    }
}

@Composable
private fun Attribute(key: String, value: String) {
    Row(tags = listOf("explorer-attribute")) {
        Text("$ExplorerLang.$key".lang, tags = listOf("explorer-property"))
        Text(value, tags = listOf("explorer-value"), modifier = Modifier.size(0.px, UiLength.Fit).grow(1f))
    }
}

@Composable
internal fun ExplorerThumbnail(row: ExplorerRow, type: String, revision: Long, tile: Float) {
    val entry = row.payload
    val image = type == "texture"
    val fit = Modifier.size(100.percent, 100.percent).imageFit(UiImageFit.CONTAIN).inputTransparent()
    if (image && entry is ExplorerEntry.Resource && entry.scope == AssetResourceScope.CLIENT) {
        val atlas = entry.location?.let(::atlasTexturePreview)
        if (atlas != null) {
            Image(atlas.atlas.toString(), modifier = fit.imageUv(atlas.uv))
            return
        }
    }
    var preview by remember(row.id, revision) { mutableStateOf<MarkdownImageContent?>(null) }
    if (image) LaunchedEffect(row.id, revision) {
        val loaded = try {
            loadUiImage(MaxTileSize.toInt() * 2) { entry.imageBytes() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return@LaunchedEffect
        try {
            preview = loaded
            awaitCancellation()
        } finally {
            loaded.release()
        }
    }
    when (val loaded = preview) {
        is MarkdownVector -> Box(modifier = fit.draw { drawSvg(loaded.document) })
        is MarkdownTexture -> Image(loaded.source, modifier = fit)
        null -> row.icon?.let {
            val side = (tile * if (entry.directory) 0.62f else 0.53f).px
            val icon = if (entry.directory) IconHelper.forPath(entry.path, isFolder = true).toString() else it
            Image(icon, tags = listOf("explorer-icon"), modifier = Modifier.size(side, side).inputTransparent())
        }
    }
}
