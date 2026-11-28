package ru.hollowhorizon.hollowengine.common.utils

import ru.hollowhorizon.hollowengine.common.scene.*
import java.lang.invoke.LambdaMetafactory
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.util.*
import kotlin.coroutines.Continuation

object LambdaGenerator {

    fun createSuspendRunnable(lookup: MethodHandles.Lookup, method: Method, target: Any): suspend () -> Unit {
        val methodHandle = lookup.unreflect(method)

        val samMethodType = MethodType.methodType(Any::class.java, Any::class.java)

        val factoryType = MethodType.methodType(Function1::class.java, target::class.java)

        val instantiatedMethodType = MethodType.methodType(Any::class.java, Continuation::class.java)

        val callSite = LambdaMetafactory.metafactory(
            lookup,
            "invoke",
            factoryType,
            samMethodType,
            methodHandle,
            instantiatedMethodType,
        )

        val function = callSite.target.invoke(target)
        return JavaHacks.forceCast(function)
    }

    /**
     * Generates a direct [ComponentRuntimeFactory] via [LambdaMetafactory] targeting either the
     * `(SceneObject, UUID, Spec)` or `(ComponentOwner, UUID, Spec)` constructor of [implementation].
     */
    fun createComponentRuntimeFactory(
        lookup: MethodHandles.Lookup,
        implementation: Class<out ComponentLifecycle>,
        specType: Class<*>,
    ): ComponentRuntimeFactory {
        val privateLookup = MethodHandles.privateLookupIn(implementation, lookup)
        val sceneObjectConstructor =
            findRuntimeConstructor(privateLookup, implementation, SceneObject::class.java, specType)
        if (sceneObjectConstructor != null) {
            val factory = bindRuntimeConstructor(
                privateLookup,
                SceneObjectRuntimeFactory::class.java,
                SceneObject::class.java,
                sceneObjectConstructor.type().parameterType(2),
                sceneObjectConstructor,
            )
            return ComponentRuntimeFactory { owner, id, spec ->
                if (owner is SceneObject) factory.create(owner, id, spec) else null
            }
        }
        val ownerConstructor =
            findRuntimeConstructor(privateLookup, implementation, ComponentOwner::class.java, specType)
                ?: throw IllegalStateException(
                    "${implementation.name} must expose constructor (${SceneObject::class.simpleName}, UUID, ${specType.simpleName}) " + "or (${ComponentOwner::class.simpleName}, UUID, ${specType.simpleName})",
                )
        return bindRuntimeConstructor(
            privateLookup,
            ComponentRuntimeFactory::class.java,
            ComponentOwner::class.java,
            ownerConstructor.type().parameterType(2),
            ownerConstructor,
        )
    }

    private fun findRuntimeConstructor(
        lookup: MethodHandles.Lookup,
        implementation: Class<out ComponentLifecycle>,
        ownerType: Class<*>,
        specType: Class<*>,
    ): MethodHandle? {
        var current: Class<*>? = specType
        while (current != null && current != Any::class.java) {
            val match = runCatching {
                lookup.findConstructor(implementation, MethodType.methodType(Void.TYPE, ownerType, UUID::class.java, current))
            }.getOrElse { failure ->
                if (failure is NoSuchMethodException) null else throw failure
            }
            if (match != null) return match
            current = current.superclass
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <F> bindRuntimeConstructor(
        lookup: MethodHandles.Lookup,
        factoryInterface: Class<F>,
        ownerType: Class<*>,
        specType: Class<*>,
        constructor: MethodHandle,
    ): F {
        val samMethodType = MethodType.methodType(
            ComponentLifecycle::class.java,
            ownerType,
            UUID::class.java,
            Any::class.java,
        )
        val instantiatedMethodType = MethodType.methodType(
            ComponentLifecycle::class.java,
            ownerType,
            UUID::class.java,
            specType,
        )
        val callSite = LambdaMetafactory.metafactory(
            lookup,
            "create",
            MethodType.methodType(factoryInterface),
            samMethodType,
            constructor,
            instantiatedMethodType,
        )
        return callSite.target.invoke() as F
    }
}
