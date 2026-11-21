package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import java.lang.reflect.Constructor
import java.util.UUID
import kotlin.reflect.KClass

/**
 * Declares a runtime [ComponentLifecycle] implementation bound to a data-only component on [side].
 *
 * The runtime class may expose a constructor taking `(SceneObject, UUID, Spec)`, `(SceneObject, Spec)`,
 * `(ComponentOwner, UUID, Spec)`, `(ComponentOwner, Spec)`, or no arguments.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Runtime(
    val implementation: KClass<out ComponentLifecycle>,
    val side: LogicalSide = LogicalSide.CLIENT,
)

/** A component that supplies a separate runtime for a particular binding. */
interface ComponentBehavior {
    fun bind(owner: ComponentOwner, id: UUID): ComponentLifecycle?
}

/**
 * Marks a component (such as a particle emitter) whose owning [SceneObject]'s child branch acts as an
 * authored template rather than live world instances.
 *
 * Template children remain editable and serializable, but stay inactive (`isActive == false`, `isTemplate == true`)
 * for standard scene systems while the owning component is active.
 */
interface TemplateChildrenOwner {
    val isolatesChildren: Boolean get() = true
}

/** Optional per-owner behavior. Callbacks run on the scene thread. */
interface ComponentLifecycle {
    fun attach(owner: ComponentOwner, id: UUID) = attach()
    fun attach() = Unit
    fun activate() = Unit
    fun change(value: Any) = Unit
    fun suspend() = Unit
    fun remove() = Unit
}

private class RuntimeBinding(
    val side: LogicalSide,
    val create: (ComponentOwner, UUID, Any) -> ComponentLifecycle?,
)

private val runtimeBindings = object : ClassValue<RuntimeBinding?>() {
    override fun computeValue(type: Class<*>): RuntimeBinding? {
        val annotation = type.getAnnotation(Runtime::class.java) ?: return null
        return RuntimeBinding(annotation.side) { owner, id, value ->
            val factory = runtimeFactories.get(type) ?: return@RuntimeBinding null
            factory(owner, id, value)
        }
    }
}

private val runtimeFactories = object : ClassValue<((ComponentOwner, UUID, Any) -> ComponentLifecycle?)?>() {
    override fun computeValue(type: Class<*>): ((ComponentOwner, UUID, Any) -> ComponentLifecycle?)? {
        val annotation = type.getAnnotation(Runtime::class.java) ?: return null
        val impl = annotation.implementation.java
        return resolveFactory(impl, type)
    }

    private fun resolveFactory(
        impl: Class<out ComponentLifecycle>,
        specType: Class<*>,
    ): (ComponentOwner, UUID, Any) -> ComponentLifecycle? {
        val constructors = impl.declaredConstructors
        fun find(vararg params: Class<*>): Constructor<*>? = constructors.firstOrNull { ctor ->
            val types = ctor.parameterTypes
            types.size == params.size && types.indices.all { types[it].isAssignableFrom(params[it]) }
        }?.apply { isAccessible = true }

        find(SceneObject::class.java, UUID::class.java, specType)?.let { ctor ->
            return { owner, id, value ->
                if (owner is SceneObject) ctor.newInstance(owner, id, value) as ComponentLifecycle else null
            }
        }
        find(SceneObject::class.java, specType)?.let { ctor ->
            return { owner, _, value ->
                if (owner is SceneObject) ctor.newInstance(owner, value) as ComponentLifecycle else null
            }
        }
        find(ComponentOwner::class.java, UUID::class.java, specType)?.let { ctor ->
            return { owner, id, value -> ctor.newInstance(owner, id, value) as ComponentLifecycle }
        }
        find(ComponentOwner::class.java, specType)?.let { ctor ->
            return { owner, _, value -> ctor.newInstance(owner, value) as ComponentLifecycle }
        }
        find()?.let { ctor ->
            return { _, _, _ -> ctor.newInstance() as ComponentLifecycle }
        }
        error("No supported @Runtime constructor found on ${impl.name} for component ${specType.name}")
    }
}

internal fun createAnnotatedRuntime(owner: ComponentOwner, id: UUID, value: Any): ComponentLifecycle? {
    val binding = runtimeBindings.get(value.javaClass) ?: return null
    if (owner.scene.context.side != binding.side) return null
    return binding.create(owner, id, value)
}

internal class SceneFailures {
    private var first: Exception? = null

    fun capture(action: () -> Unit): Boolean {
        return try {
            action()
            true
        } catch (exception: Exception) {
            val previous = first
            if (previous == null) first = exception else if (previous !== exception) previous.addSuppressed(exception)
            false
        }
    }

    fun throwIfAny() {
        first?.let { throw it }
    }
}
