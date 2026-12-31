package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.style.parseColor
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownImage
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownImageLength

internal val LocalMarkdownImageLoader = staticCompositionLocalOf<MarkdownImageLoader> { MarkdownImages() }
internal val LocalMarkdownView = staticCompositionLocalOf<MarkdownViewState> { error("No Markdown view") }

/** Each visible source has one request and one texture, including repeated badges in tables. */
internal class MarkdownViewState(
    val id: String,
    private val loader: MarkdownImageLoader,
    private val scope: CoroutineScope,
) {
    var dark by mutableStateOf<Boolean?>(null)
    private class Entry {
        var texture by mutableStateOf<MarkdownImageContent?>(null)
        var references = 0
        var job: Job? = null
    }

    private val entries = mutableStateMapOf<List<String>, Entry>()

    fun urls(image: MarkdownImage): List<String> {
        val scheme = if (image.sources.isEmpty()) false else dark ?: return emptyList()
        return image.candidates(scheme)
    }

    fun texture(urls: List<String>): MarkdownImageContent? = entries[urls]?.texture

    fun acquire(urls: List<String>) {
        if (urls.isEmpty()) return
        val entry = entries.getOrPut(urls) { Entry() }
        if (entry.references++ == 0) entry.job = scope.launch {
            for (url in urls) {
                val texture = try {
                    loader.load(url)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: continue
                try {
                    entry.texture = texture
                    awaitCancellation()
                } finally {
                    texture.release()
                }
            }
        }
    }

    fun release(urls: List<String>) {
        val entry = entries[urls] ?: return
        if (--entry.references == 0) {
            entries.remove(urls)
            entry.job?.cancel()
        }
    }
}

@Composable
internal fun MarkdownImageView(
    id: String,
    image: MarkdownImage,
    alt: String,
    clickable: Modifier,
    link: Boolean,
) {
    val view = LocalMarkdownView.current
    val urls = view.urls(image)
    DisposableEffect(view, urls) {
        view.acquire(urls)
        onDispose { view.release(urls) }
    }
    val texture = view.texture(urls)
    if (texture == null) {
        if (alt.isNotEmpty()) Span(alt, id = id, modifier = clickable,
            tags = if (link) listOf("markdown-link") else listOf("markdown-image-alt"))
        return
    }

    val background = remember(image.background) {
        image.background?.takeIf { it.length <= 64 }?.let { runCatching { parseColor(it) }.getOrNull() }
    }
    val paddingX = image.horizontalPadding.toLength()
    val paddingY = image.verticalPadding.toLength()
    val ratio = texture.width.toFloat() / texture.height
    val naturalWidth = image.height?.takeUnless { it.percent }?.let { it.value * ratio } ?: texture.width.toFloat()
    val contentWidth = image.width?.toLength() ?: naturalWidth.px
    val width = if (image.width != null && image.borderBox) contentWidth else contentWidth + paddingX + paddingX
    val height = image.height?.takeIf { image.width != null }?.let {
        if (image.borderBox) it.toLength() else it.toLength() + paddingY + paddingY
    }
    Box(
        id = id,
        tags = listOf("markdown-image"),
        attributes = mapOf("alt" to alt),
        modifier = clickable.size(width, height ?: UiLength.Fit).maxSize(width = 100.percent)
            .padding(paddingX, paddingY)
            .then(if (background != null) Modifier.background(background) else Modifier)
            .tooltipOnHover(alt),
    ) {
        val size = if (height == null) Modifier.size(100.percent, UiLength.Fit).aspectRatio(ratio)
            else Modifier.size(100.percent, 100.percent)
        when (texture) {
            is MarkdownVector -> Box(modifier = size.inputTransparent().draw { drawSvg(texture.document) })
            is MarkdownTexture -> Image(texture.source, modifier = size.imageFit(UiImageFit.CONTAIN).inputTransparent())
        }
    }
}

private fun MarkdownImageLength?.toLength(): UiLength = when {
    this == null -> 0.px
    percent -> value.percent
    else -> value.px
}

