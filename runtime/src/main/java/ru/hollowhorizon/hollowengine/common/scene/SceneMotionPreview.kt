package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f

/** Isolated viewport placement. The authored tree and the live world remain untouched. */
internal class SceneMotionPreview(
    private val base: () -> SceneWorldSpace = { SceneWorldSpace.IDENTITY },
) : SceneTransformParent, SceneMovement {
    private val transform = MutableMat4f().setIdentity()
    override val matrix: Mat4f get() = transform
    override var version = 0
        private set
    private var placed = false

    fun show(motion: SceneMotion) {
        if (motion.empty) return reset()
        val origin = base()
        place(origin, motion.from(origin))
    }

    override fun move(desired: SceneWorldSpace, collision: SceneCollision): SceneWorldSpace {
        return place(base(), desired)
    }

    private fun place(origin: SceneWorldSpace, desired: SceneWorldSpace): SceneWorldSpace {
        origin.matrixFrom(desired, transform)
        placed = true
        version++
        return desired
    }

    fun reset() {
        if (!placed) return
        transform.setIdentity()
        version++
        placed = false
    }
}
