package ru.hollowhorizon.hollowengine.client.render

import org.lwjgl.opengl.GL33.*
import kotlin.test.Test
import kotlin.test.assertEquals

class SceneTextureCopyTest {
    @Test
    fun depthBlitsPreserveFixedAndFloatingPointStorage() {
        assertEquals(GL_DEPTH_COMPONENT16, sceneDepthFormat(16, 0, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_DEPTH_COMPONENT24, sceneDepthFormat(24, 0, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_DEPTH_COMPONENT32, sceneDepthFormat(32, 0, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_DEPTH_COMPONENT32F, sceneDepthFormat(32, 0, GL_FLOAT))
    }

    @Test
    fun packedDepthRequiresTheSameStencilChannelEvenWhenCopyingDepthAlone() {
        assertEquals(GL_DEPTH24_STENCIL8, sceneDepthFormat(24, 8, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_DEPTH32F_STENCIL8, sceneDepthFormat(32, 8, GL_FLOAT))
        assertEquals(GL_NONE, sceneDepthFormat(32, 8, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_NONE, sceneDepthFormat(24, 8, GL_FLOAT))
    }

    @Test
    fun missingOrUnsupportedDepthCannotProduceAValidSnapshot() {
        assertEquals(GL_NONE, sceneDepthFormat(0, 0, GL_NONE))
        assertEquals(GL_NONE, sceneDepthFormat(16, 8, GL_UNSIGNED_NORMALIZED))
        assertEquals(GL_NONE, sceneDepthFormat(24, 0, GL_UNSIGNED_INT))
    }
}
