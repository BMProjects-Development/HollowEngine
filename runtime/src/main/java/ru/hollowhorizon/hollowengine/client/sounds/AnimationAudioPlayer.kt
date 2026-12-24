package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AudioSpan
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import kotlin.math.abs

/** Transport belongs to the pose owner. Only immutable samples cross to the Minecraft audio client. */
class AnimationAudioPlayer(private val preview: Boolean = false) : AutoCloseable {
    private val cursor = AnimationAudioCursor()
    private var dirty = false
    private val voices = AudioVoices(preview)

    fun update(
        root: SceneObject, asset: AnimationAsset, time: Float, playing: Boolean, speed: Float = 1f,
        weight: Float = 1f, seek: Boolean = false, loops: Int = 0,
        previewView: (() -> Matrix4f)? = null, audible: (SceneAddress) -> Boolean = { true },
    ) {
        if (asset.audio.isEmpty() && asset.clips.isEmpty()) {
            close()
            return
        }
        if (seek || !playing && cursor.time != time) {
            if (!playing && time == 0f) close() else seek(time)
        }
        if (!playing && !dirty) return
        val spans = if (playing) cursor.advance(time, asset.duration, loops) else emptyList()
        val frame = AnimationAudioFrame(audible)
        frame.sample(root, asset, time, weight, speed, spans)
        if (!dirty && frame.samples.isEmpty()) return
        dirty = true
        val listeners = if (preview) CameraAudio.preview(root.scene, previewView) else null
        dispatch { voices.apply(frame.samples, listeners, playing, loops > 0) }
    }

    /** Release the old mix and start counting crossings from the destination, even between frames. */
    fun seek(time: Float) {
        close()
        cursor.seek(time)
    }

    override fun close() {
        cursor.reset()
        if (!dirty) return
        dirty = false
        dispatch { voices.close() }
    }

    private fun dispatch(task: () -> Unit) {
        val client = Minecraft.getInstance() ?: return
        if (client.isSameThread) task() else client.execute(task)
    }
}

internal class AnimationAudioCursor {
    var time = 0f
        private set
    private var entering = true

    fun reset() {
        time = 0f
        entering = true
    }

    fun seek(seconds: Float) {
        time = seconds
        entering = false
    }

    fun advance(seconds: Float, duration: Float, loops: Int): List<AudioSpan> {
        val spans = buildList {
            if (loops > 0) {
                add(AudioSpan(time, duration, entering))
                repeat(loops - 1) { add(AudioSpan(0f, duration, true)) }
                add(AudioSpan(0f, seconds, true))
            } else if (entering || time != seconds) {
                add(AudioSpan(time, seconds, entering))
            }
        }
        seek(seconds)
        return spans
    }
}

private class AudioVoices(private val preview: Boolean) {
    private class Voice(val key: AudioKey, val sound: ManagedSound, var last: AudioSample) {
        fun stop() = ClientSounds.stop(sound.id, 0f)
        fun pause(paused: Boolean) {
            if (paused) sound.pause() else sound.resume()
        }
    }

    private val media = mutableMapOf<AudioKey, Voice>()
    private val events = mutableListOf<Voice>()

    fun close() {
        media.values.forEach(Voice::stop)
        events.forEach(Voice::stop)
        media.clear()
        events.clear()
    }

    private fun start(sample: AudioSample, listeners: List<ListeningPoint>?): Voice {
        val sound = ClientSounds.playSource(sample.source, sample.playback, sample.emitter(),
            start = sample.seconds.toDouble(), pauseWithGame = !preview, region = sample.region, previewListeners = listeners)
        return Voice(sample.key, sound, sample)
    }

    private fun AudioSample.emitter(): SoundEmitter {
        val state = point?.let { SoundEmitterState.Available(it) } ?: SoundEmitterState.Listener
        return SoundEmitter { state }
    }

    fun apply(samples: List<AudioSample>, listeners: List<ListeningPoint>?, playing: Boolean, wrapped: Boolean) {
        val byKey = samples.associateBy { it.key }
        media.entries.removeIf { (key, voice) ->
            val next = byKey[key]
            val remove = wrapped || next == null || !next.active || next.source != voice.last.source ||
                next.region != voice.last.region || next.seconds < voice.last.seconds
            if (remove) voice.stop()
            remove
        }
        events.removeAll { voice ->
            voice.sound.previewListeners = listeners
            val current = byKey[voice.key]
            when {
                ClientSounds.find(voice.sound.id) !== voice.sound -> true
                current == null && !voice.last.natural -> { voice.stop(); true }
                else -> {
                    if (current != null && current.active && current.source == voice.last.source) {
                        voice.sound.reconfigure(current.source, current.playback, current.emitter())
                    }
                    voice.pause(!playing)
                    false
                }
            }
        }
        for (sample in samples) {
            if (sample.source is SoundSource.Event) {
                if (playing && (sample.playback.volume > 0f || sample.fadingIn)) repeat(sample.triggers) {
                    events += start(sample.copy(seconds = 0f), listeners)
                }
                continue
            }
            if (!sample.active) continue
            val voice = media[sample.key]
            if (voice == null) {
                if (playing) media[sample.key] = start(sample, listeners)
                continue
            }
            val sound = voice.sound
            sound.previewListeners = listeners
            if (ClientSounds.find(sound.id) !== sound) continue
            if (!sound.reconfigure(sample.source, sample.playback, sample.emitter()) ||
                playing && sound.started && abs(sample.seconds - sound.position) > MAX_DRIFT) {
                voice.stop()
                media[sample.key] = start(sample, listeners)
            } else {
                voice.pause(!playing)
                voice.last = sample
            }
        }
    }

    private companion object {
        const val MAX_DRIFT = 0.15
    }
}
