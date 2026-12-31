package ru.hollowhorizon.hollowengine.addons.media.capture

import com.sun.jna.*
import com.sun.jna.Function
import java.lang.ref.Reference
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary.StdCallCallback
import kotlinx.coroutines.*
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** WASAPI process loopback. Never falls back to a microphone or the default output mix. */
internal object ProcessAudio {
    const val RATE = 44100
    private const val BLOCK = 4
    private const val LOOPBACK = 0x20000
    private const val AUTO_CONVERT_PCM = Int.MIN_VALUE
    private const val SILENT = 2
    private const val TIMESTAMP_ERROR = 4
    private const val AUDIO_CLIENT = "1CB9AD4C-DBFA-4C32-B178-C2F568A703B2"
    private const val CAPTURE_CLIENT = "C8ADBD64-E71E-48A0-A4DE-185C395CD317"

    suspend fun record(file: Path, capture: suspend (Long) -> Unit) {
        check(Platform.isWindows() && Native.POINTER_SIZE == 8) { "Game audio requires 64-bit Windows with process loopback" }
        val executor = Executors.newSingleThreadExecutor { Thread(it, "HollowEngine game audio") }
        executor.asCoroutineDispatcher().use { thread ->
            coroutineScope {
                val ready = CompletableDeferred<Long>()
                val job = launch(thread) {
                    checkResult(Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED).toInt(), "CoInitializeEx")
                    try {
                        activate().use { client ->
                            val format = Memory(18).apply {
                                clear()
                                setShort(0, 1)
                                setShort(2, 2)
                                setInt(4, RATE)
                                setInt(8, RATE * BLOCK)
                                setShort(12, BLOCK.toShort())
                                setShort(14, 16)
                            }
                            client.call(3, "Initialize", 0, LOOPBACK or AUTO_CONVERT_PCM, 1_000_000L, 0L, format, null)
                            val service = PointerByReference()
                            client.call(14, "GetService", iid(CAPTURE_CLIENT), service)
                            Interface(service.value).use { audio ->
                                Files.newOutputStream(file).buffered().use { stream ->
                                    client.call(10, "Start")
                                    try {
                                        val start = System.nanoTime()
                                        ready.complete(start)
                                        val sink = PcmSink(stream, start)
                                        while (isActive) {
                                            sink.drain(audio)
                                            delay(5)
                                        }
                                    } finally {
                                        client.call(11, "Stop")
                                    }
                                }
                            }
                        }
                    } finally {
                        Ole32.INSTANCE.CoUninitialize()
                    }
                }
                try {
                    capture(ready.await())
                } finally {
                    job.cancelAndJoin()
                }
            }
        }
    }

    private class PcmSink(val output: OutputStream, val start: Long) {
        private val data = PointerByReference()
        private val frames = IntByReference()
        private val flags = IntByReference()
        private val timestamp = LongByReference()
        private val silence = ByteArray(4096)
        private var samples = 0L

        fun drain(audio: Interface) {
            while (true) {
                audio.call(5, "GetNextPacketSize", frames)
                if (frames.value == 0) return
                audio.call(3, "GetBuffer", data, frames, flags, null, timestamp)
                val count = frames.value
                try {
                    val elapsed = System.nanoTime() - start
                    val packet = timestamp.value * 100 - start
                    val end = if (flags.value and TIMESTAMP_ERROR == 0 && packet in 0..elapsed)
                        packet * RATE / 1e9 + count else elapsed * RATE / 1e9
                    val gap = end.roundToLong() - count - samples
                    if (gap > RATE / 50) silence(gap)
                    if (flags.value and SILENT != 0) silence(count.toLong()) else {
                        output.write(data.value.getByteArray(0, count * BLOCK))
                        samples += count
                    }
                } finally {
                    audio.call(4, "ReleaseBuffer", count)
                }
            }
        }

        private fun silence(count: Long) {
            var bytes = count * BLOCK
            while (bytes > 0) {
                val length = minOf(bytes, silence.size.toLong()).toInt()
                output.write(silence, 0, length)
                bytes -= length
            }
            samples += count
        }
    }

    private class Interface(pointer: Pointer) : Unknown(pointer), AutoCloseable {
        fun call(slot: Int, name: String, vararg args: Any?) =
            checkResult(_invokeNativeInt(slot, arrayOf(pointer, *args)), name)
        override fun close() { Release() }
    }

    private fun iid(value: String) = GUID.fromString("{$value}").apply { write() }

    private fun checkResult(result: Int, operation: String) {
        check(result >= 0) { "WASAPI $operation failed (0x${result.toUInt().toString(16)})" }
    }

    private fun activate(): Interface {
        val activate = Function.getFunction("Mmdevapi", "ActivateAudioInterfaceAsync", Function.ALT_CONVENTION)
        val params = Memory(12).apply {
            setInt(0, 1)
            setInt(4, ProcessHandle.current().pid().toInt())
            setInt(8, 0)
        }
        val variant = Memory(24).apply {
            clear()
            setShort(0, 65) // VT_BLOB
            setInt(8, params.size().toInt())
            setPointer(16, params)
        }
        val operation = PointerByReference()
        val handler = Completion()
        try {
            checkResult(activate.invokeInt(arrayOf(WString("VAD\\Process_Loopback"), iid(AUDIO_CLIENT), variant,
                handler.address, operation)), "ActivateAudioInterfaceAsync")
            Interface(operation.value).use { request ->
                check(handler.ready.await(5, TimeUnit.SECONDS)) { "Audio activation timed out" }
                val status = IntByReference()
                val result = PointerByReference()
                request.call(3, "GetActivateResult", status, result)
                checkResult(status.value, "Activate audio client")
                return Interface(result.value)
            }
        } finally {
            handler.release()
            Reference.reachabilityFence(params)
        }
    }

    private fun interface Query : StdCallCallback {
        fun invoke(self: Pointer, iid: Pointer, result: Pointer): Int
    }
    private fun interface Ref : StdCallCallback { fun invoke(self: Pointer): Int }
    private fun interface Complete : StdCallCallback { fun invoke(self: Pointer, operation: Pointer): Int }

    /** COM owns references across the activation worker and capture thread, including after a timeout. */
    private class Completion {
        val ready = CountDownLatch(1)
        private val refs = AtomicInteger(1)
        private val supported = listOf(
            "00000000-0000-0000-C000-000000000046", // IUnknown
            "94EA2B94-E9CC-49E0-C0FF-EE64CA8F5B90", // IAgileObject
            "41D949AB-9862-444A-80F6-C261334DA5EB", // IActivateAudioInterfaceCompletionHandler
        ).map { iid(it).pointer.getByteArray(0, 16) }
        private val callbacks = listOf<Callback>(
            Query { self, id, result ->
                if (supported.any { it.contentEquals(id.getByteArray(0, 16)) }) {
                    refs.incrementAndGet()
                    result.setPointer(0, self)
                    0
                } else {
                    result.setPointer(0, null)
                    0x80004002.toInt()
                }
            },
            Ref { refs.incrementAndGet() },
            Ref { release() },
            Complete { _, _ -> ready.countDown(); 0 },
        )
        private val table = Memory(8L * callbacks.size).apply {
            callbacks.forEachIndexed { index, callback -> setPointer(index * 8L, CallbackReference.getFunctionPointer(callback)) }
        }
        val address = Memory(8).apply { setPointer(0, table) }

        init { synchronized(live) { live += this } }

        fun release(): Int = refs.decrementAndGet().also {
            if (it == 0) synchronized(live) { live.remove(this) }
        }

        companion object {
            private val live = mutableSetOf<Completion>()
        }
    }
}
