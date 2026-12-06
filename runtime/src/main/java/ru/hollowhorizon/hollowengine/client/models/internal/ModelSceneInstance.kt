package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.applyAnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.events.EventListener
import ru.hollowhorizon.hollowengine.common.events.eventListenerOf
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

/** A model's mutable pose and hierarchy under one scene object; the model asset remains shared. */
class ModelSceneInstance private constructor(
    val root: SceneObject,
) : AutoCloseable {
    var model: Model = Model.EMPTY
        private set
    private var imported = LinkedHashMap<Int, SceneObject>()
    private var authoredConstraintsApplied = false
    private var target: PoseTarget? = null
    private val hierarchyListener: EventListener<SceneChangedEvent> = root.scene.onChanged.register(
        eventListenerOf { event ->
            if (event.kind == SceneChangedEvent.Kind.HIERARCHY) target = null
        }
    )

    /** Imported pose nodes in hierarchy order, including loader-generated transforms. */
    val poseNodes: Collection<SceneObject> get() = imported.values
    internal val poseNodesByIndex: Map<Int, SceneObject> get() = imported

    internal fun forgetPose(index: Int, node: SceneObject) {
        if (imported[index] !== node) return
        imported.remove(index)
        target = null
    }

    /** Unified hierarchy [PoseTarget] backed by this instance's model bones and attached scene nodes. */
    fun poseTarget(): PoseTarget {
        target?.let { return it }
        return PoseTarget.forHierarchy(
            root = root,
            animations = model.animationsByName,
            molangDefaults = model.molangDefaults,
            includeRoot = false,
        ).also { target = it }
    }

    fun node(path: List<ScenePathSegment>): SceneObject? =
        root.scene.resolve(SceneAddress(checkNotNull(root.createdId), path))

    /** Reconcile imported nodes by authored path, retaining additions on nodes that still exist. */
    fun reload(replacement: Model): List<SceneAddress> {
        check(!root.isRemoved) { "Model instance has been removed" }
        if (replacement === model) return emptyList()
        val paths = replacement.nodePaths
        val definitions = replacement.scenes.getOrNull(replacement.scene)?.nodes.orEmpty()
        fun relativePathOf(node: SceneObject): List<ScenePathSegment> {
            val segments = ArrayList<ScenePathSegment>()
            var current: SceneObject? = node
            while (current != null && current !== root) {
                if (!current.isSynthetic) {
                    segments += ScenePathSegment(current.name, current.importedOccurrence ?: 1)
                }
                current = current.physicalParent
            }
            return segments.asReversed()
        }

        val existing = imported.values.filterNot { it.isSynthetic || it.isRemoved }.associateBy(::relativePathOf)
        val indices = HashSet<Int>()

        fun validate(definition: NodeDefinition, logicalPath: List<ScenePathSegment>) {
            require(indices.add(definition.index)) { "Duplicate model node index: ${definition.index}" }
            val path = if (definition.isSynthetic) logicalPath else {
                val segment = checkNotNull(paths.segment(definition))
                val nextPath = logicalPath + segment
                val holder = if (logicalPath.isEmpty()) root else existing[logicalPath]
                val expectedExisting = existing[nextPath]
                require(holder?.children?.none { it !== expectedExisting && it.createdId != null && it.name == segment.name } != false) {
                    "Imported node conflicts with created child: ${segment.name}"
                }
                nextPath
            }
            definition.children.forEach { validate(it, path) }
        }
        definitions.forEach { validate(it, emptyList()) }

        val previous = imported.values.toList()
        val remaining = existing.toMutableMap()
        val next = LinkedHashMap<Int, SceneObject>()
        val failures = SceneFailures()
        fun visit(definition: NodeDefinition, holder: SceneObject, logicalPath: List<ScenePathSegment>): Boolean {
            val path =
                if (definition.isSynthetic) logicalPath else logicalPath + checkNotNull(paths.segment(definition))
            val node = if (definition.isSynthetic) {
                holder.importSynthetic(definition.name?.takeUnless(String::isBlank) ?: "Node_${definition.index}")
            } else {
                val retained = remaining.remove(path)
                if (retained == null) {
                    val segment = checkNotNull(paths.segment(definition))
                    val logicalParent = if (holder.isSynthetic) checkNotNull(holder.parent) else holder
                    val existingNode = holder.importedChild(segment) ?: logicalParent.importedChild(segment)
                    existingNode?.takeIf { it.createdId == null && it !in next.values && it.modelSource == null }
                        ?.also {
                            if (it.physicalParent !== holder) {
                                failures.capture { it.moveWithinLogicalParent(holder) }
                            }
                        } ?: holder.importModelChild(segment)
                } else if (retained.createdId == null) {
                    retained.also { failures.capture { it.moveWithinLogicalParent(holder) } }
                } else {
                    retained
                }
            }
            if ((node.modelSource as? NodeDefinition)?.visible != definition.visible) node.isVisible = definition.visible
            node.setModelSource(definition)
            if (!node.isRestTransformOverridden() &&
                node.defaultRestTransform == null &&
                !node.localTransform.hasSamePoseAs(definition.baseTransform)
            ) {
                node.localTransform.set(definition.baseTransform)
            }
            next[definition.index] = node
            var geometry = definition.mesh != null
            definition.children.forEach { child ->
                val childGeometry = visit(child, node, path)
                if (child.isSynthetic && childGeometry) geometry = true
            }
            if (definition.isSynthetic && geometry) node.includeSyntheticGeometry()
            return geometry
        }
        definitions.forEach { visit(it, root, emptyList()) }

        val removed = remaining.values.map { it.address }
        val obsolete = remaining.values.toHashSet()
        previous.asReversed().forEach { old ->
            if ((old.isSynthetic || old in obsolete) && !old.isRemoved) {
                failures.capture(old::remove)
            }
        }
        this.model = replacement
        imported = next
        target = null
        authoredConstraintsApplied = false
        failures.throwIfAny()
        return removed
    }

    fun resetPose() {
        invalidateConstraints()
        poseTarget().resetPose()
    }

    internal fun invalidateConstraints() {
        authoredConstraintsApplied = false
    }

    /** Resolve imported model constraints after animation and before consuming the pose. */
    fun applyAuthoredConstraints() {
        if (authoredConstraintsApplied) return
        val currentTarget = poseTarget()
        root.scene.saving.muted {
            model.constraints.forEach { it.apply(currentTarget) }
        }
        authoredConstraintsApplied = true
    }

    internal fun applyRigConstraints(
        context: AnimatorEvaluationContext,
        grounding: RigGroundingState? = null,
        scaleMeshes: ((SceneObject, Vec3f) -> Unit)? = null,
    ) {
        applyAuthoredConstraints()
        root.scene.saving.muted {
            applyRigConstraintsToPose(poseNodes, context, grounding, scaleMeshes)
        }
    }

    fun applyPose(
        pose: AnimationPose,
        blendMode: LayerBlendMode,
        weight: Float,
        reference: AnimationPose? = null,
    ) {
        applyAnimationPose(pose, poseTarget(), blendMode, weight, reference)
    }

    /** Removes all imported nodes below [root] while leaving [root] and its authored children intact. */
    fun clearImported() {
        if (root.isRemoved) return
        root.hasMountedModel = false
        reload(Model.EMPTY)
    }

    /** Detaches binary model bindings while preserving non-synthetic imported nodes for source remounts. */
    internal fun detach() {
        root.scene.onChanged.unregister(hierarchyListener)
        if (root.isRemoved || root.scene.isClosed) {
            imported.clear()
            target = null
            model = Model.EMPTY
            authoredConstraintsApplied = false
            return
        }
        val nodes = imported.values.toList()
        val failures = SceneFailures()
        for (node in nodes) {
            if (node.isRemoved || node.isSynthetic) continue
            val logicalParent = node.parent
            if (node.physicalParent?.isSynthetic == true && logicalParent != null && !logicalParent.isRemoved) {
                failures.capture { node.moveWithinLogicalParent(logicalParent) }
            }
            node.clearModelSource()
        }
        for (node in nodes.asReversed()) {
            if (node.isSynthetic && !node.isRemoved) {
                failures.capture(node::remove)
            }
        }
        imported.clear()
        target = null
        model = Model.EMPTY
        authoredConstraintsApplied = false
        root.hasMountedModel = false
        failures.throwIfAny()
    }

    override fun close() {
        root.scene.onChanged.unregister(hierarchyListener)
        if (!root.isRemoved) root.hasMountedModel = false
        root.remove()
    }

    companion object {
        /** Constructs an independent instance below [parent], rolling back if the asset is invalid. */
        fun create(parent: SceneObject, name: String, model: Model, id: UUID = UUID.randomUUID()): ModelSceneInstance =
            mount(parent.create(name, id), model)

        internal fun mount(root: SceneObject, model: Model): ModelSceneInstance {
            try {
                root.hasMountedModel = true
                return ModelSceneInstance(root).also { it.reload(model) }
            } catch (exception: Exception) {
                root.hasMountedModel = false
                try {
                    root.remove()
                } catch (cleanup: Exception) {
                    if (cleanup !== exception) exception.addSuppressed(cleanup)
                }
                throw exception
            }
        }
    }
}

/** Creates an addressable model root directly below the node carrying it. */
internal fun SceneObject.createModelRoot(preferredName: String): SceneObject {
    val baseName = preferredName.ifBlank { "model" }
    var name = baseName
    var suffix = 2
    val siblings = if (isSynthetic) checkNotNull(parent).children else children
    while (siblings.any { it.name == name }) name = "$baseName (${suffix++})"
    return create(name)
}
