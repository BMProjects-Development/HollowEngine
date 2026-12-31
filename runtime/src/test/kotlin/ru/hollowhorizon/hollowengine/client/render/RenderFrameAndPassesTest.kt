package ru.hollowhorizon.hollowengine.client.render

import org.joml.Matrix4f
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_QUEUE
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelDrawQueue
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelMeshBucket
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RenderFrameAndPassesTest {
    @Test
    fun `preview and world composite volumes after translucent draws and before glow and overlays`() {
        for (preview in listOf(false, true)) {
            val log = mutableListOf<String>()
            val frame = RenderFrame(isPreview = preview)
            val view = RenderView(Matrix4f(), Matrix4f(), isPreview = preview)
            frame.submit(RenderPasses.OPAQUE) { log += "models" }
            frame.execute(view) { it == RenderPasses.OPAQUE }
            frame.submit(RenderPasses.OVERLAY) { log += "overlay" }
            frame.submit(RenderPasses.VOLUME) { log += "volume" }
            frame.submit(RenderPasses.GLOW) { log += "glow" }
            frame.submit(RenderPasses.SURFACE) {
                log += "ribbons"
                frame.submit(RenderPasses.TRANSLUCENT) { log += "translucent" }
            }
            frame.execute(view) { it.order > RenderPasses.OPAQUE.order }
            assertEquals(listOf("models", "ribbons", "translucent", "volume", "glow", "overlay"), log)
        }
    }

    @Test
    fun localShadowFacesPrepareProceduralGeometryOncePerFrame() {
        val frame = RenderFrame(worldGeometry = true)
        val bucket = ModelMeshBucket()
        val queue = ModelDrawQueue(localShadow = true)
        val view = RenderView(Matrix4f(), Matrix4f(), isShadow = true).with(MODEL_QUEUE, queue)
        var preparations = 0
        var visits = 0
        repeat(2) {
            bucket.addPreparation { preparations++ }
            bucket.submitLazyStandalone(Matrix4f(), 0) { visits++; null }
            repeat(6) { bucket.flush(RenderPasses.OPAQUE, frame, view) }
            bucket.clear()
        }
        assertEquals(2, preparations)
        assertEquals(12, visits)
    }

    @Test
    fun sceneRequestsFollowPendingBucketsAndNewlySubmittedPasses() {
        val frame = RenderFrame()
        val log = mutableListOf<String>()
        val custom = RenderPasses.after(RenderPasses.SURFACE, "addon:refract".rl, requiresSceneCopy = true)
        val bucket = frame.bucket(RenderBucketKey("refract") { RecordingBucket(setOf(custom), log) })
        frame.submit(RenderPasses.POST) { log += "post" }
        val beforePost: (RenderPass) -> Boolean = { it.order < RenderPasses.POST.order }
        assertFalse(frame.requiresSceneCopy(filter = beforePost))
        bucket.items += "water"
        assertTrue(frame.requiresSceneCopy(isPreview = true, filter = beforePost))
        frame.submit(RenderPasses.SURFACE) {
            frame.submit(custom) { log += "custom" }
            frame.submit(RenderPasses.OVERLAY) { log += "overlay" }
        }
        frame.execute(RenderView(Matrix4f(), Matrix4f()), beforePost)
        assertEquals(listOf("bucket:refract:water", "custom", "overlay"), log)
        frame.clear()
        assertFalse(frame.requiresSceneCopy())
    }

    private class RecordingBucket(
        override val passes: Set<RenderPass>,
        private val log: MutableList<String>,
    ) : RenderBucket {
        val items = ArrayList<String>()

        override val isEmpty: Boolean get() = items.isEmpty()

        override fun clear() = items.clear()

        override fun flush(pass: RenderPass, frame: RenderFrame, view: RenderView) {
            log += "bucket:${pass.id.path}:${items.joinToString(",")}"
        }
    }

    @Test
    fun `RenderPasses allows addons to insert custom passes between engine passes`() {
        val afterDecal = RenderPasses.after(RenderPasses.DECAL, "addon:mask".rl)
        val beforeSurface = RenderPasses.before(RenderPasses.SURFACE, "addon:pre_surface".rl)
        RenderPasses.register(afterDecal).use {
            RenderPasses.register(beforeSurface).use {
                assertSame(afterDecal, RenderPasses.find("addon:mask".rl))
                assertFailsWith<IllegalArgumentException> { RenderPasses.register(afterDecal) }

                val ordered = RenderPasses.all().map { it.id.toString() }
                val decalIdx = ordered.indexOf("hollowengine:decal")
                val maskIdx = ordered.indexOf("addon:mask")
                val preSurfaceIdx = ordered.indexOf("addon:pre_surface")
                val surfaceIdx = ordered.indexOf("hollowengine:surface")
                assertTrue(decalIdx < maskIdx && maskIdx < preSurfaceIdx && preSurfaceIdx < surfaceIdx)
            }
        }
        assertNull(RenderPasses.find("addon:mask".rl))
    }

    @Test
    fun `RenderFrame executes buckets and commands in pass order and respects preview filter`() {
        val log = ArrayList<String>()
        val key = RenderBucketKey("test:bucket") { RecordingBucket(setOf(RenderPasses.SURFACE), log) }
        val customBetween = RenderPasses.after(RenderPasses.DECAL, "addon:custom_between".rl)
        val extraKey = RenderViewKey<String>("test:tag")

        val frame = RenderFrame(isPreview = false)
        assertTrue(frame.isEmpty)

        frame.bucket(key).items += "meshA"
        frame.submit(RenderPasses.POST) { log += "post:${it[extraKey]}" }
        frame.submit(RenderPasses.DECAL, order = 2) { log += "decal-2" }
        frame.submit(RenderPasses.DECAL, order = 1) { log += "decal-1" }
        frame.submit(customBetween) { log += "custom:${it[extraKey]}" }
        frame.submit(RenderPasses.SURFACE) { log += "surface-cmd" }

        assertFalse(frame.isEmpty)
        assertTrue(frame.requiresSceneCopy(isPreview = false))
        assertFalse(frame.requiresSceneCopy(isPreview = true))

        val previewView = RenderView(Matrix4f(), Matrix4f(), isPreview = true).with(extraKey, "prev")
        frame.execute(previewView)
        assertEquals(
            listOf("decal-1", "decal-2", "custom:prev", "bucket:surface:meshA", "surface-cmd"),
            log,
        )

        log.clear()
        val worldView = RenderView(Matrix4f(), Matrix4f(), isPreview = false).with(extraKey, "world")
        frame.execute(worldView)
        assertEquals(
            listOf("decal-1", "decal-2", "custom:world", "bucket:surface:meshA", "surface-cmd", "post:world"),
            log,
        )

        frame.clear()
        assertTrue(frame.isEmpty)
    }

    @Test
    fun `RenderFrame forbids submitting earlier or already executed passes until clear`() {
        val log = ArrayList<String>()
        val frame = RenderFrame(isPreview = false)
        frame.submit(RenderPasses.OPAQUE) {
            log += "opaque"
            frame.submit(RenderPasses.TRANSLUCENT) { log += "translucent-from-opaque" }
            assertFailsWith<IllegalStateException> {
                frame.submit(RenderPasses.SKY) { log += "late-sky" }
            }
            assertFailsWith<IllegalStateException> {
                frame.submit(RenderPasses.OPAQUE) { log += "late-opaque" }
            }
        }

        val view = RenderView(Matrix4f(), Matrix4f())
        frame.execute(view) { it.order < RenderPasses.POST.order }
        assertEquals(listOf("opaque", "translucent-from-opaque"), log)

        assertFailsWith<IllegalStateException> {
            frame.submit(RenderPasses.OPAQUE) { log += "after-execute-opaque" }
        }
        frame.submit(RenderPasses.POST) { log += "post" }
        frame.execute(view) { it.order >= RenderPasses.POST.order }
        assertEquals(listOf("opaque", "translucent-from-opaque", "post"), log)

        frame.clear()
        frame.submit(RenderPasses.SKY) { log += "next-frame-sky" }
        frame.execute(view)
        assertEquals("next-frame-sky", log.last())
    }
}
