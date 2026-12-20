package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.assertEquals

internal fun TestComponentTypes.registerConstraints() {
    register(ChildOf.TYPE_ID.rl, ChildOf::class, synced = true)
    register(ModelArmature.TYPE_ID, ModelArmature::class, synced = true)
    register("hollowengine:ik_chain".rl, IkChain::class, synced = true)
}

internal class TestSceneWorld {
    private val roots = HashMap<UUID, SceneObject>()

    fun context(
        space: () -> SceneWorldSpace = { SceneWorldSpace.IDENTITY },
    ): SceneContext = object : SceneContext by SceneContext.SERVER {
        override fun worldSpace(): SceneWorldSpace = space()
        override fun resolveExternalScene(ownerId: UUID): SceneObject? =
            roots[ownerId]?.takeUnless { it.isRemoved || it.scene.isClosed }
    }

    fun register(root: SceneObject, ownerId: UUID = UUID.randomUUID()): UUID {
        roots[ownerId] = root
        return ownerId
    }

    fun unregister(ownerId: UUID) {
        roots.remove(ownerId)
    }
}

internal fun assertMatrixNear(expected: Mat4f, actual: Mat4f) {
    for (row in 0 until 4) for (col in 0 until 4) {
        assertEquals(expected[row, col], actual[row, col], 1e-3f, "Matrix entry [$row,$col]")
    }
}

internal fun testArmModel(): Model {
    val tip = NodeDefinition(2, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
    val lower = NodeDefinition(1, "lower", mutableListOf(tip), TrsTransformF().translate(0f, 1f, 0f))
    val upper = NodeDefinition(0, "upper", mutableListOf(lower), TrsTransformF())
    tip.parent = lower
    lower.parent = upper
    return buildModel(upper)
}
