package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.launch
import ru.hollowhorizon.hollowengine.api.VideoApi
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.api.VideoPlayer
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.style.UiShadow
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonsChangedEvent
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun rememberVideoApi(): VideoApi? {
    var api by remember { mutableStateOf(VideoApi.find(), referentialEqualityPolicy()) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val changes = HollowAddonsChangedEvent.register {
            scope.launch { api = VideoApi.find() }
        }
        api = VideoApi.find()
        onDispose { changes.close() }
    }
    return api
}

/**
 * Inline video playback. Decoding is provided by the video addon through [VideoApi]; when the addon
 * is not installed the widget renders a "no video addon" placeholder.
 */
@Composable
fun Video(
    source: String,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    controls: Boolean = true,
    autoPlay: Boolean = true,
    volume: Float = 1f,
    startSeconds: Double = 0.0,
    fit: UiImageFit = UiImageFit.CONTAIN,
    onEnded: (() -> Unit)? = null,
) {
    val api = rememberVideoApi()
    if (api == null) {
        VideoPlaceholder(id, tags, modifier) {
            Text(Lang.Hollowengine.Gui.Video.MISSING_ADDON.lang, tags = listOf("video-message"))
        }
        return
    }

    var player by remember(api, source) { mutableStateOf<VideoPlayer?>(null) }
    DisposableEffect(api, source) {
        val created = api.createPlayer(
            source,
            VideoPlaybackOptions(
                closeOnEnd = false,
                volume = volume,
                startSeconds = startSeconds,
                autoPlay = autoPlay,
            ),
        )

        player = created
        onDispose {
            if (created != null) RenderSystem.recordRenderCall { created.close() }
        }
    }
    val session = player
    if (session == null) VideoPlaceholder(id, tags, modifier) {}
    else Video(session, id, tags, modifier, controls, fit, onEnded)
}

/** Displays an existing session. The caller retains ownership when the widget leaves composition. */
@Composable
fun Video(
    player: VideoPlayer,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    controls: Boolean = true,
    fit: UiImageFit = UiImageFit.CONTAIN,
    onEnded: (() -> Unit)? = null,
) {
    val state = remember(player) { VideoWidgetState() }
    val endedCallback = rememberUpdatedState(onEnded)
    DisposableEffect(player) {
        val subscription = player.addFrameListener {
            state.texture = player.texture?.toString()
            state.positionSeconds = player.positionSeconds
            state.durationSeconds = player.durationSeconds
            state.playing = player.playing
            state.volume = player.volume
            state.failed = player.error != null
            val finished = player.ended && !state.ended
            state.ended = player.ended
            if (finished) endedCallback.value?.invoke()
        }
        onDispose { subscription.close() }
    }

    var bounds by remember { mutableStateOf(UiRect.Zero) }
    val frameClickModifier = if (controls) {
        Modifier.input(clickable = true).onClick { event ->
            if (player.playing) player.pause() else player.play()
            event.consume()
        }
    } else {
        Modifier
    }

    VideoPlaceholder(id, tags, modifier, Modifier.onPlaced { bounds = it }.then(frameClickModifier)) {
        val texture = state.texture
        if (texture != null) {
            Image(
                texture,
                tags = listOf("video-frame"),
                modifier = Modifier.size(100.percent, 100.percent).imageFit(fit),
            )
        }
        if (state.failed) {
            Text(Lang.Hollowengine.Gui.Video.PLAYBACK_FAILED.lang, tags = listOf("video-message"))
        }

        if (controls && !state.failed) {
            val pointer = LocalPointer.current
            val hovered = pointer.isKnown && bounds.contains(pointer.x, pointer.y)
            AnimatedVisibility(
                visible = hovered,
                modifier = Modifier.size(100.percent, UiLength.Auto).align(vertical = UiAlign.END),
                slideY = 8f,
            ) {
                key(player) { VideoControlsBar(player = player, state = state) }
            }
        }
    }
}

/** Shared black letterbox container for the video, the missing-addon stub and the failure state. */
@Composable
private fun VideoPlaceholder(
    id: String?,
    tags: Iterable<String>,
    modifier: Modifier?,
    extraModifier: Modifier = Modifier,
    content: HollowUiContent,
) {
    Box(
        id = id,
        tags = tags + "video",
        modifier = Modifier.size(100.percent, 100.percent).background(VideoBackgroundColor).clip()
            .alignItems(UiAlign.CENTER, UiAlign.CENTER).then(extraModifier).then(modifier ?: Modifier),
        content = content,
    )
}

@Composable
private fun VideoControlsBar(
    player: VideoPlayer,
    state: VideoWidgetState,
) {
    Column(
        tags = listOf("video-controls"),
        modifier = Modifier.size(100.percent, UiLength.Auto).background(ScrimAngleDegrees, ScrimStops)
            .padding(10.px, 6.px).gap(2.px)
            // Swallow clicks on the bar's empty areas so they don't reach the frame play/pause toggle.
            .input(clickable = true).onClick { it.consume() },
    ) {
        VideoTimeline(player, state)
        Row(
            tags = listOf("video-controls-row"),
            modifier = Modifier.size(100.percent, UiLength.Auto).alignItems(vertical = UiAlign.CENTER).gap(10.px),
        ) {
            val playing = state.playing
            VideoIconButton(
                source = if (playing) PauseIcon else PlayIcon,
                tag = "video-controls-toggle",
            ) {
                if (playing) player.pause() else player.play()
            }
            VideoVolumeControl(player, state)
            Text(
                "${formatTime(state.positionSeconds)} / ${formatTime(state.durationSeconds)}",
                tags = listOf("video-controls-time"),
                modifier = Modifier.fontSize(9f).foreground(TimeTextColor),
            )
        }
    }
}

@Composable
private fun VideoIconButton(
    source: String,
    tag: String,
    extraModifier: Modifier = Modifier,
    onClick: (UiEvent) -> Unit,
) {
    var hovered by remember { mutableStateOf(false) }
    Image(
        source,
        tags = listOf("video-icon-button", tag),
        modifier = Modifier.size(13.px, 13.px).cursor(UiCursorShape.HAND).opacity(if (hovered) 1f else 0.78f)
            .onEnter { hovered = true }.onExit { hovered = false }.onClick { event ->
                onClick(event)
                event.consume()
            }.then(extraModifier),
    )
}

@Composable
private fun VideoTimeline(player: VideoPlayer, state: VideoWidgetState) {
    var seekPreview by remember { mutableStateOf<Double?>(null) }
    val lastSeekNanos = remember { longArrayOf(0L) }
    val duration = state.durationSeconds
    val position = state.positionSeconds
    seekPreview?.let { preview ->
        if (abs(position - preview) < SeekPreviewReleaseSeconds) seekPreview = null
    }
    val shown = seekPreview ?: position
    val fraction = if (duration > 0.0) (shown / duration).toFloat() else 0f
    VideoBarSlider(
        fraction = fraction,
        tag = "video-timeline",
        onScrub = { fraction ->
            if (duration > 0.0) {
                val target = fraction * duration
                seekPreview = target
                val now = System.nanoTime()
                if (now - lastSeekNanos[0] >= LiveSeekIntervalNanos) {
                    lastSeekNanos[0] = now
                    player.seek(target)
                }
            }
        },
        onCommit = { fraction ->
            if (duration > 0.0) {
                val target = fraction * duration
                player.seek(target)
                seekPreview = target
                lastSeekNanos[0] = System.nanoTime()
            }
        },
    )
}

@Composable
private fun VideoBarSlider(
    fraction: Float,
    tag: String,
    modifier: Modifier? = null,
    onScrub: (Float) -> Unit,
    onCommit: (Float) -> Unit,
) {
    var bounds by remember { mutableStateOf(UiRect.Zero) }
    var dragging by remember { mutableStateOf(false) }
    var lastScrubbed by remember { mutableStateOf(0f) }
    val pointer = LocalPointer.current
    val hovered = pointer.isKnown && bounds.contains(pointer.x, pointer.y)
    val active = hovered || dragging
    val clamped = fraction.coerceIn(0f, 1f)

    fun fractionAt(event: UiEvent): Float = (event.localX / event.width.coerceAtLeast(1f)).coerceIn(0f, 1f)

    Box(
        tags = listOf("video-slider", tag),
        modifier = Modifier.size(100.percent, 12.px).cursor(UiCursorShape.HAND).onPlaced { bounds = it }
            .onPress { event ->
                dragging = true
                lastScrubbed = fractionAt(event)
                onScrub(lastScrubbed)
            }.onDrag { event ->
                lastScrubbed = fractionAt(event)
                onScrub(lastScrubbed)
            }.onRelease {
                if (dragging) onCommit(lastScrubbed)
                dragging = false
            }.then(modifier ?: Modifier),
    ) {
        val trackHeight = if (active) 4.px else 2.px
        Box(
            tags = listOf("video-slider-track"),
            modifier = Modifier.size(100.percent, trackHeight).align(vertical = UiAlign.CENTER)
                .background(SliderTrackColor).borderRadius(2f),
        )
        Box(
            tags = listOf("video-slider-fill"),
            modifier = Modifier.size((clamped * 100f).percent, trackHeight).align(vertical = UiAlign.CENTER)
                .background(AccentColor).borderRadius(2f),
        )
        if (active) {
            Box(
                tags = listOf("video-slider-thumb"),
                modifier = Modifier.size(9.px, 9.px).align(vertical = UiAlign.CENTER)
                    .position((clamped * 100f).percent - 4.px, 0.px).background(ThumbColor).borderRadius(4.5f)
                    .shadow(UiShadow(offset = UiVec3(0f, 1f, 0f), blur = 1.2f, color = Color(0f, 0f, 0f, 0.5f))),
            )
        }
    }
}

@Composable
private fun VideoVolumeControl(player: VideoPlayer, state: VideoWidgetState) {
    var groupBounds by remember { mutableStateOf(UiRect.Zero) }
    val level = state.volume
    var dragging by remember { mutableStateOf(false) }
    val lastAudibleLevel = remember { floatArrayOf(if (level > 0f) level else 1f) }

    fun setLevel(value: Float) {
        if (value > 0f) lastAudibleLevel[0] = value
        state.volume = value
        player.setVolume(value)
    }

    val pointer = LocalPointer.current
    val hovered = pointer.isKnown && groupBounds.contains(pointer.x, pointer.y)
    val expanded = hovered || dragging
    val reveal by animateFloatAsState(if (expanded) 1f else 0f, durationMillis = 150L)
    val revealWidth = reveal * VolumeSliderWidth

    Row(
        tags = listOf("video-volume"),
        modifier = Modifier.size(UiLength.Auto, 12.px).alignItems(vertical = UiAlign.CENTER)
            .gap(if (revealWidth > 0.5f) 4.px else 0.px).input(hoverable = true).onPlaced { groupBounds = it },
    ) {
        VideoIconButton(
            source = VolumeIcon,
            tag = "video-controls-volume",
            extraModifier = Modifier.opacity(if (level > 0f) 1f else 0.5f),
        ) {
            if (level > 0f) {
                lastAudibleLevel[0] = level
                setLevel(0f)
            } else {
                setLevel(lastAudibleLevel[0])
            }
        }
        Box(modifier = Modifier.size(revealWidth.px, 14.px).clip()) {
            if (revealWidth > 0.5f) {
                VideoBarSlider(
                    fraction = level,
                    tag = "video-volume-slider",
                    modifier = Modifier.size(VolumeSliderWidth.px, 14.px).padding(VolumeThumbInset.px, 0.px)
                        .align(vertical = UiAlign.CENTER),
                    onScrub = {
                        dragging = true
                        setLevel(it)
                    },
                    onCommit = {
                        dragging = false
                        setLevel(it)
                    },
                )
            }
        }
    }
}

@Stable
private class VideoWidgetState {
    var texture by mutableStateOf<String?>(null)
    var positionSeconds by mutableStateOf(0.0)
    var durationSeconds by mutableStateOf(0.0)
    var playing by mutableStateOf(false)
    var volume by mutableStateOf(1f)
    var ended by mutableStateOf(false)
    var failed by mutableStateOf(false)
}

private fun formatTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val hours = total / 3600
    val minutes = total % 3600 / 60
    val secs = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, secs)
    } else {
        "%d:%02d".format(minutes, secs)
    }
}

private val VideoBackgroundColor = Color(0f, 0f, 0f, 1f)

private val AccentColor = Color(1f, 1f, 1f, 0.92f)
private val SliderTrackColor = Color(1f, 1f, 1f, 0.25f)
private val ThumbColor = Color(1f, 1f, 1f, 1f)
private val TimeTextColor = Color(1f, 1f, 1f, 0.85f)

private const val ScrimAngleDegrees = 180f
private val ScrimStops = listOf(
    UiGradientStop(0f, Color(0f, 0f, 0f, 0f)),
    UiGradientStop(1f, Color(0f, 0f, 0f, 0.8f)),
)

private const val PlayIcon = Assets.Hollowengine.Textures.Gui.Icons.PLAY_ID
private const val PauseIcon = Assets.Hollowengine.Textures.Gui.Icons.PAUSE_ID
private const val VolumeIcon = Assets.Hollowengine.Textures.Gui.Icons.VOLUME_ID
private const val SeekPreviewReleaseSeconds = 0.12
private const val VolumeSliderWidth = 68f
private const val VolumeThumbInset = 6f
private const val LiveSeekIntervalNanos = 40_000_000L
