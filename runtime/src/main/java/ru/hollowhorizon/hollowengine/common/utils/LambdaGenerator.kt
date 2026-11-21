package ru.hollowhorizon.hollowengine.common.utils

import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.ComponentRuntimeFactory
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.lang.invoke.LambdaMetafactory
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.util.UUID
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
     * Generates a direct [ComponentRuntimeFactory] via [LambdaMetafactory] targeting the canonical
     * `(SceneObject, UUID, Spec)` constructor of [implementation].
     */
    fun createComponentRuntimeFactory(
        lookup: MethodHandles.Lookup,
        implementation: Class<out ComponentLifecycle>,
        specType: Class<*>,
    ): ComponentRuntimeFactory {
        val privateLookup = MethodHandles.privateLookupIn(implementation, lookup)
        val constructor = privateLookup.findConstructor(
            implementation,
            MethodType.methodType(Void.TYPE, SceneObject::class.java, UUID::class.java, specType),
        )
        val samMethodType = MethodType.methodType(
            ComponentLifecycle::class.java,
            SceneObject::class.java,
            UUID::class.java,
            Any::class.java,
        )
        val instantiatedMethodType = MethodType.methodType(
            ComponentLifecycle::class.java,
            SceneObject::class.java,
            UUID::class.java,
            specType,
        )
        val callSite = LambdaMetafactory.metafactory(
            privateLookup,
            "create",
            MethodType.methodType(ComponentRuntimeFactory::class.java),
            samMethodType,
            constructor,
            instantiatedMethodType,
        )
        return callSite.target.invokeExact() as ComponentRuntimeFactory
    }
}
