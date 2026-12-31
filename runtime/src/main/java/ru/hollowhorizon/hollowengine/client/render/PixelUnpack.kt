package ru.hollowhorizon.hollowengine.client.render

import org.lwjgl.opengl.GL33

/**
 * Runs an upload from client memory with the unpack state it expects: the game and the Media addon leave a pixel
 * buffer bound and row lengths and skips set, and an upload under them reads past the buffer it is given.
 */
internal inline fun plainUnpack(upload: () -> Unit) {
    val buffer = GL33.glGetInteger(GL33.GL_PIXEL_UNPACK_BUFFER_BINDING)
    val rowLength = GL33.glGetInteger(GL33.GL_UNPACK_ROW_LENGTH)
    val skipRows = GL33.glGetInteger(GL33.GL_UNPACK_SKIP_ROWS)
    val skipPixels = GL33.glGetInteger(GL33.GL_UNPACK_SKIP_PIXELS)
    val alignment = GL33.glGetInteger(GL33.GL_UNPACK_ALIGNMENT)
    GL33.glBindBuffer(GL33.GL_PIXEL_UNPACK_BUFFER, 0)
    GL33.glPixelStorei(GL33.GL_UNPACK_ROW_LENGTH, 0)
    GL33.glPixelStorei(GL33.GL_UNPACK_SKIP_ROWS, 0)
    GL33.glPixelStorei(GL33.GL_UNPACK_SKIP_PIXELS, 0)
    GL33.glPixelStorei(GL33.GL_UNPACK_ALIGNMENT, 1)
    try {
        upload()
    } finally {
        GL33.glBindBuffer(GL33.GL_PIXEL_UNPACK_BUFFER, buffer)
        GL33.glPixelStorei(GL33.GL_UNPACK_ROW_LENGTH, rowLength)
        GL33.glPixelStorei(GL33.GL_UNPACK_SKIP_ROWS, skipRows)
        GL33.glPixelStorei(GL33.GL_UNPACK_SKIP_PIXELS, skipPixels)
        GL33.glPixelStorei(GL33.GL_UNPACK_ALIGNMENT, alignment)
    }
}
