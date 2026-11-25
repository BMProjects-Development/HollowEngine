import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.Scene
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.v2.*
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IkTests {
    /** A leg standing straight down: hip at the origin, knee one unit below, foot two. */
    private val leg = listOf(Vec3f(0f, 0f, 0f), Vec3f(0f, -1f, 0.01f), Vec3f(0f, -2f, 0f))

    @Test
    fun `two bones reach a goal within reach and keep their lengths`() {
        val goal = Vec3f(0f, -1.2f, 0.6f)
        val solved = IkSolver.solve(leg, goal, bendToward = Vec3f(0f, -1f, 5f), bendAxis = Vec3f.X_AXIS, maxStretch = 1f).joints

        assertClose(goal, solved[2])
        assertEquals(1f, solved[0].distance(solved[1]), 1e-3f)
        assertEquals(1f, solved[1].distance(solved[2]), 1e-3f)
        assertTrue(solved[1].z > 0f, "the knee bends toward the pole")
    }

    @Test
    fun `a goal out of reach straightens the chain toward it, or stretches it as far as allowed`() {
        val goal = Vec3f(0f, -3f, 0f)

        val rigid = IkSolver.solve(leg, goal, null, Vec3f.X_AXIS, maxStretch = 1f)
        assertEquals(1f, rigid.stretch)
        assertClose(Vec3f(0f, -2f, 0f), rigid.joints[2], tolerance = 1e-2f)

        val stretched = IkSolver.solve(leg, goal, null, Vec3f.X_AXIS, maxStretch = 2f)
        assertEquals(1.5f, stretched.stretch, 1e-3f)
        assertClose(goal, stretched.joints[2], tolerance = 1e-2f)
    }

    @Test
    fun `a limb whose pivots are not in line keeps its rest bend when pulled straight`() {
        // The elbow sits off the line from shoulder to hand, as block models place their pivots.
        val arm = listOf(Vec3f(0f, 0f, 0f), Vec3f(-0.2f, -1f, 0f), Vec3f(0f, -2f, 0f))
        val restReach = arm.first().distance(arm.last())
        val solved = IkSolver.solve(arm, Vec3f(5f, 0f, 0f), null, Vec3f.Z_AXIS, maxStretch = 1f, restReach = restReach).joints

        assertEquals(restReach, solved[0].distance(solved[2]), 1e-3f)
        assertEquals(arm[0].distance(arm[1]), solved[0].distance(solved[1]), 1e-3f)
        assertEquals(arm[1].distance(arm[2]), solved[1].distance(solved[2]), 1e-3f)
    }

    @Test
    fun `a knee whose pivot sits behind the leg still bends toward a pole in front`() {
        val leg = listOf(Vec3f(0f, 0f, 0f), Vec3f(0f, -1f, -0.1f), Vec3f(0f, -2f, 0f))
        val goal = Vec3f(0f, -1.5f, 0f)
        val solved = IkSolver.solve(leg, goal, bendToward = Vec3f(0f, -1f, 5f), bendAxis = Vec3f.X_AXIS, maxStretch = 1f,
            restReach = leg[0].distance(leg[2])).joints

        assertClose(goal, solved[2], tolerance = 1e-2f)
        val thigh = (solved[1] - solved[0]).normed()
        val shin = (solved[2] - solved[1]).normed()
        assertTrue(thigh.z > 0.2f, "thigh $thigh")
        assertTrue(shin.z < thigh.z, "shin $shin")
    }

    @Test
    fun `a longer chain reaches its goal without changing its lengths`() {
        val tail = (0..4).map { Vec3f(it.toFloat(), 0f, 0f) }
        val goal = Vec3f(2f, 2f, 0f)
        val solved = IkSolver.solve(tail, goal, null, Vec3f.Z_AXIS, maxStretch = 1f).joints

        assertClose(goal, solved.last(), tolerance = 1e-2f)
        solved.zipWithNext { a, b -> assertEquals(1f, a.distance(b), 1e-3f) }
    }

    @Test
    fun `a chain on model nodes puts its end on the target and keeps the end turned as animated`() {
        val foot = definition(2, "foot", Vec3f(0f, -1f, 0f))
        val knee = definition(1, "knee", Vec3f(0f, -1f, 0.01f), foot)
        val hip = renderModelNode(definition(0, "hip", Vec3f.ZERO, knee))
        val nodes = hip.walkPoseNodes().associateBy { it.poseName }
        val footTurn = nodes.getValue("foot").modelRotation()

        val goal = Vec3f(0.3f, -1.5f, 0.4f)
        val step = hip.scene.create("step").apply { localTransform.translate(goal.x, goal.y, goal.z) }
        nodes.getValue("foot").attach(
            IkChain(id = "leg", target = step.address, weight = AnimationExpression.ONE),
            persistent = false,
        )
        applyRigConstraintsToPose(hip.walkPoseNodes(), AnimatorEvaluationContext())

        assertClose(goal, nodes.getValue("foot").modelMatrix().getTranslation(), tolerance = 1e-3f)
        assertEquals(1f, abs(footTurn.dot(nodes.getValue("foot").modelRotation())), 1e-4f)
    }

    @Test
    fun `a chain can run through model bones to a child SceneObject target`() {
        val toeDef = definition(2, "toe", Vec3f(0f, -0.5f, 0f))
        val footDef = definition(1, "foot", Vec3f(0f, -1f, 0f), toeDef)
        val leg = definition(0, "leg", Vec3f.ZERO, footDef)
        mountModelFlow(MutableStateFlow(Model(0, listOf(Scene(listOf(leg))), emptySet()))).use { model ->
            val root = model.sceneRoot
            val spot = root.create("spot").apply {
                localTransform.translate(0.5f, -0.5f, 0f)
            }
            val toe = model.findNode("toe")!!
            toe.attach(IkChain(id = "reach", bones = 2, target = spot.address), persistent = false)
            val nodes = model.nodes.flatMap { it.walkPoseNodes() }
            val names = nodes.map { it.poseName }
            assertEquals(setOf("leg", "foot", "toe"), names.toSet())

            applyRigConstraintsToPose(nodes, AnimatorEvaluationContext())
            assertClose(Vec3f(0.5f, -0.5f, 0f), toe.modelMatrix().getTranslation(), tolerance = 1e-2f)
        }
    }

    @Test
    fun `a body lowered over a grounded leg bends it and keeps the foot where it stood, but only when drawn`() {
        fun leg(): SceneObject {
            val foot = definition(2, "foot", Vec3f(0f, -1f, 0f))
            val knee = definition(1, "knee", Vec3f(0f, -1f, 0.05f), foot)
            return renderModelNode(definition(0, "hip", Vec3f.ZERO, knee)).also { hip ->
                hip.localTransform.translation.set(Vec3f(0f, -0.3f, 0f))
                hip.localTransform.markDirty()
                hip.walkPoseNodes().single { it.poseName == "foot" }.attach(
                    IkChain(id = "leg", ground = true),
                    persistent = false,
                )
            }
        }

        val drawn = leg()
        applyRigConstraintsToPose(drawn.walkPoseNodes(), AnimatorEvaluationContext(), RigGroundingState())
        val foot = drawn.walkPoseNodes().single { it.poseName == "foot" }.modelMatrix().getTranslation()
        val knee = drawn.walkPoseNodes().single { it.poseName == "knee" }.modelMatrix().getTranslation()
        assertEquals(-2f, foot.y, 1e-3f)
        assertClose(Vec3f(0f, 1f, 0f), (knee - foot).normed(), tolerance = 1e-2f)

        val forColliders = leg()
        applyRigConstraintsToPose(forColliders.walkPoseNodes(), AnimatorEvaluationContext())
        assertEquals(-2.3f, forColliders.walkPoseNodes().single { it.poseName == "foot" }.modelMatrix().getTranslation().y, 1e-3f)
    }

    @Test
    fun `a grounded leg whose knee pivot sits behind it steps up bending toward its pole`() {
        val foot = definition(2, "foot", Vec3f(0f, -1f, 0.1f))
        val knee = definition(1, "knee", Vec3f(0f, -1f, -0.1f), foot)
        val hip = renderModelNode(definition(0, "hip", Vec3f.ZERO, knee)).apply {
            localTransform.translation.set(Vec3f(0f, -0.5f, 0f))
            localTransform.markDirty()
        }
        val pole = hip.scene.create("front").apply { localTransform.translate(0f, -1f, 3f) }
        val nodes = hip.walkPoseNodes().associateBy { it.poseName }
        nodes.getValue("foot").attach(IkChain(id = "leg", ground = true, pole = pole.address), persistent = false)
        applyRigConstraintsToPose(hip.walkPoseNodes(), AnimatorEvaluationContext(), RigGroundingState())

        val placedFoot = nodes.getValue("foot").modelMatrix().getTranslation()
        val placedKnee = nodes.getValue("knee").modelMatrix().getTranslation()
        val placedHip = nodes.getValue("hip").modelMatrix().getTranslation()
        assertEquals(-2f, placedFoot.y, 1e-2f)
        assertTrue((placedKnee - placedHip).normed().z > 0.2f, "the thigh leans toward the pole: ${placedKnee - placedHip}")
    }

    private fun definition(index: Int, name: String, translation: Vec3f, vararg children: NodeDefinition) = NodeDefinition(
        index = index,
        name = name,
        children = children.toMutableList(),
        transform = TrsTransformF().setCompositionOf(translation, QuatF.IDENTITY, Vec3f.ONES),
    )

    private fun assertClose(expected: Vec3f, actual: Vec3f, tolerance: Float = 1e-3f) {
        assertTrue(expected.distance(actual) <= tolerance, "expected $expected, got $actual")
    }
}
