package ru.hollowhorizon.hollowengine.client.scene

import kotlinx.coroutines.flow.MutableStateFlow
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.common.animation.fadingOut
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.client.render.SkeletonLayout
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.Test
import kotlin.test.assertEquals

class NestedAnimatorTest {
    private fun model(x: Float): MutableStateFlow<Model> {
        val bone = NodeDefinition(0, "joint", mutableListOf(), TrsTransformF())
        val translation = object : Interpolator<Vec3f> {
            override val duration = 1f
            override fun compute(time: Float, context: BedrockContext) = Vec3f(x, 0f, 0f)
        }
        val clip = AnimationClip(name = "move", nodes = mapOf(0 to AnimationData(translation, null, null, null)))
        return MutableStateFlow(Model(0, listOf(ModelScene(listOf(bone))), emptySet(), animations = listOf(clip)))
    }

    @Test
    fun serverExpiresLayersOnDisabledBranchesAndForgetsRemovedAnimators() {
        TestComponentTypes().use { types ->
            types.register(AnimatorComponent::class)
            Scene(SceneContext.SERVER).use { scene ->
                val node = scene.create("actor").create("prop")
                val animator = node.addComponent<AnimatorComponent>()
                val idle = ClipAnimationLayerSpec(id = "idle", animation = "idle")
                val wave = ClipAnimationLayerSpec(id = "wave", animation = "wave").fadingOut(10L, 0.5f)
                animator.layers = listOf(idle, wave)
                node.enabled = false
                ServerSceneAnimator.expireLayers(scene, 19L)
                assertEquals(listOf(idle, wave), animator.layers)
                ServerSceneAnimator.expireLayers(scene, 20L)
                assertEquals(listOf(idle), animator.layers)
                animator.layers = listOf(wave)
                node.detach(animator.componentId)
                ServerSceneAnimator.expireLayers(scene, 21L)
            }
        }
    }

    @Test
    fun rootAnimatorDrivesViewContentWithoutMovingTheWorldSkeleton() {
        TestComponentTypes().use { types ->
            types.register(AnimatorComponent::class)
            types.register(UiSurface::class)
            types.register(UiSceneView::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("actor")
                val screen = root.create("screen")
                screen.addComponent<UiSurface>()
                val view = screen.create("view")
                view.localTransform.translate(200f, 90f, 0f)
                val camera = view.addComponent<UiSceneView>() as ClientUiSceneView
                val actor = view.create("character")
                mountModelFlow(model(5f), root = actor).use { mount ->
                    val joint = checkNotNull(mount.findNode("joint"))
                    val clip = ClipAnimationLayerSpec(id = "move", animation = "move", playMode = AnimationPlayMode.Loop)
                    root.attach(AnimatorComponent(target = root.targetAddressOf(actor), layers = listOf(clip)))
                    camera.prepare(camera, 1, 0, 0f)
                    assertEquals(5f, joint.worldTransform.m03, 1e-4f)
                    assertEquals(listOf(joint), SkeletonLayout.of(view).map { it.node })
                    assertEquals(emptyList(), SkeletonLayout.of(root))
                }
            }
        }
    }

    @Test
    fun parentAndChildAnimateIdenticallyNamedBonesInEitherRegistrationOrder() {
        TestComponentTypes().use { types ->
            types.register(AnimatorComponent::class)
            for (childFirst in listOf(false, true)) Scene(ClientSceneContext()).use { scene ->
                val actor = scene.create("actor")
                mountModelFlow(model(3f), root = actor).use { parent ->
                    val hand = checkNotNull(parent.findNode("joint"))
                    val prop = hand.create("prop")
                    mountModelFlow(model(5f), root = prop).use { child ->
                        val part = checkNotNull(child.findNode("joint"))
                        val nodes = if (childFirst) listOf(prop, actor) else listOf(actor, prop)
                        val ids = nodes.associateWith { node ->
                            val clip = ClipAnimationLayerSpec(id = "move", animation = "move", playMode = AnimationPlayMode.Loop)
                            node.attach(AnimatorComponent(layers = listOf(clip)))
                        }
                        fun evaluate(parentX: Float, childX: Float) {
                            ScenePoseEngine.evaluateAll(listOf(scene))
                            assertEquals(parentX, hand.localTransform.translation.x, 1e-4f)
                            assertEquals(childX, part.localTransform.translation.x, 1e-4f)
                            assertEquals(parentX + childX, part.worldTransform.m03, 1e-4f)
                        }
                        evaluate(3f, 5f)
                        prop.setComponentEnabled(ids.getValue(prop), false)
                        evaluate(3f, 0f)
                        prop.setComponentEnabled(ids.getValue(prop), true)
                        actor.detach(ids.getValue(actor))
                        evaluate(0f, 5f)
                    }
                }
            }
        }
    }
}
