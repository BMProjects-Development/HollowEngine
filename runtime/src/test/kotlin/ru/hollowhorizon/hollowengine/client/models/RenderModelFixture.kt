package ru.hollowhorizon.hollowengine.client.models

import kotlinx.coroutines.flow.MutableStateFlow
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelAttachment
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

internal fun renderModel(definition: NodeDefinition, root: SceneObject? = null) =
    ModelAttachment(MutableStateFlow(Model(0, listOf(Scene(listOf(definition))), emptySet())), root = root)

internal fun renderModelNode(definition: NodeDefinition, root: SceneObject? = null): SceneObject =
    renderModel(definition, root).nodes.single()
