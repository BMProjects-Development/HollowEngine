package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.LambdaGenerator
import java.lang.invoke.MethodHandles
import java.util.UUID
import kotlin.reflect.KClass

/**
 * Declares a runtime [ComponentLifecycle] implementation bound to a data-only component on [side].
 *
 * The runtime class must expose one of the canonical constructors compiled via `LambdaMetafactory`:
 * `(owner: SceneObject, id: UUID, spec: T)` or `(owner: ComponentOwner, id: UUID, spec: T)`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Runtime(
    val implementation: KClass<out ComponentLifecycle>,
    val side: LogicalSide = LogicalSide.CLIENT,
)

/** Functional factory generated via `LambdaMetafactory` for `@Runtime` components. */
fun interface ComponentRuntimeFactory {
    fun create(owner: ComponentOwner, id: UUID, spec: Any): ComponentLifecycle?
}

internal fun interface SceneObjectRuntimeFactory {
    fun create(owner: SceneObject, id: UUID, spec: Any): ComponentLifecycle
}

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
    val runsInTemplate: Boolean get() = false
    fun attach(owner: ComponentOwner, id: UUID) = Unit
    fun activate() = Unit
    fun change(value: Any) = Unit
    fun suspend() = Unit
    fun remove() = Unit
    fun onSerialize(current: Any): Any = current
    fun onDeserialize(value: Any) = Unit
}

/**
 * Registry of [ComponentRuntimeFactory] instances generated from `@Runtime` annotations by
 * [ru.hollowhorizon.hollowengine.common.registry.HollowModProcessor] and addon loaders.
 */
object ComponentRuntimeRegistry {
    private class Entry(val side: LogicalSide, val factory: ComponentRuntimeFactory)

    private val entries = HashMap<Class<*>, Entry>()

    fun register(componentClass: Class<*>, side: LogicalSide, factory: ComponentRuntimeFactory) {
        entries[componentClass] = Entry(side, factory)
    }

    fun registerAnnotated(
        componentClass: Class<*>,
        annotation: Runtime,
        lookup: MethodHandles.Lookup = MethodHandles.lookup(),
    ) {
        val factory = LambdaGenerator.createComponentRuntimeFactory(
            lookup,
            annotation.implementation.java,
            componentClass,
        )
        register(componentClass, annotation.side, factory)
    }

    fun unregister(componentClass: Class<*>) {
        entries.remove(componentClass)
    }

    internal fun create(owner: ComponentOwner, id: UUID, value: Any): ComponentLifecycle? {
        val type = value.javaClass
        val entry = entries[type] ?: resolveFallback(type, owner.scene.context.side) ?: return null
        if (owner.scene.context.side != entry.side) return null
        return entry.factory.create(owner, id, value)
    }

    /** Lazy fallback for standalone unit tests where `HollowModProcessor` did not run. */
    private fun resolveFallback(type: Class<*>, side: LogicalSide): Entry? {
        val annotation = type.getAnnotation(Runtime::class.java) ?: return null
        if (annotation.side != side) return null
        registerAnnotated(type, annotation)
        return entries[type]
    }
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
