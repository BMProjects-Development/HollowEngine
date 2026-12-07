package ru.hollowhorizon.hollowengine.common.registry

import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.*
import ru.hollowhorizon.hollowengine.api.utils.Polymorphic
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.config.Config
import ru.hollowhorizon.hollowengine.common.config.ConfigName
import ru.hollowhorizon.hollowengine.common.events.*
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.events.registry.RegisterReloadListenersEvent
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.registry.system.RegistryManager
import ru.hollowhorizon.hollowengine.common.scene.ComponentRuntimeRegistry
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.Runtimes
import ru.hollowhorizon.hollowengine.common.utils.Side
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBT_TAGS
import ru.hollowhorizon.hollowengine.network.CommonNetworkManager.registerPacket
import java.lang.invoke.MethodHandles
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.reflect.KClass

object HollowModProcessor {
    init {
        val handles = MethodHandles.lookup()
        Config.startObserver()

        registerClassHandler<ConfigName> { type, _ ->
            (type.kotlin.objectInstance as Config).initialize()
        }

        registerClassHandler<Polymorphic> { type, annotation ->
            NBT_TAGS.computeIfAbsent(annotation.baseClass) { ArrayList() }.add(type.kotlin)
        }

        registerClassHandler<Registerable> { type, _ ->
            ComponentDescriptorRegistry.registerAnnotated(type)
        }

        registerClassHandler<Runtime> { type, annotation ->
            if (annotation.side == LogicalSide.CLIENT && !isPhysicalClient) return@registerClassHandler
            if (!ComponentRuntimeRegistry.hasFactory(type, annotation.side)) {
                ComponentRuntimeRegistry.registerAnnotated(type, annotation, handles)
            }
        }
        registerClassHandler<Runtimes> { type, container ->
            for (annotation in container.value) {
                if (annotation.side == LogicalSide.CLIENT && !isPhysicalClient) continue
                if (!ComponentRuntimeRegistry.hasFactory(type, annotation.side)) {
                    ComponentRuntimeRegistry.registerAnnotated(type, annotation, handles)
                }
            }
        }

        registerClassHandler<HollowPacketHandler> { type, _ ->
            @Suppress("UNCHECKED_CAST")
            if (HollowPacket::class.java.isAssignableFrom(type)) registerPacket(type as Class<HollowPacket>)
            else HollowEngine.LOGGER.warn("Unsupported packet: ${type.simpleName}")
        }

        registerMethodHandler<SubscribeEvent> { method, _ ->
            val listener = if (method.isStatic()) {
                handles.createStaticEventListener(method)
            } else {
                val obj = method.declaringClass.kotlin.objectInstance ?: return@registerMethodHandler
                handles.createEventListener(method, obj)
            }

            var isClientOnly = ClientEvent::class.java.isAssignableFrom(method.parameterTypes[0])
            isClientOnly = isClientOnly || method.declaringClass.hasAnnotationNamed(ClientOnly::class)
            isClientOnly = isClientOnly || method.isAnnotationPresent(ClientOnly::class.java)

            if (!isClientOnly || isPhysicalClient) {
                @Suppress("UNCHECKED_CAST")
                EventHandler.get(method.parameterTypes[0].kotlin as KClass<Event>).register(listener)
            }
        }

        AnnotationProcessorEvent.post(AnnotationProcessorEvent(getAnnotatedClasses, getSubTypes, getAnnotatedMethods))

        registerClassHandler<Init> { type, _ ->
            type.kotlin.objectInstance ?: throw IllegalArgumentException("${type.simpleName} must be an object!")
        }
        registerClassHandler<ReloadListener> { type, listener ->
            // Must precede objectInstance: resolving INSTANCE loads client-only field types.
            if (listener.side == Side.CLIENT && !isPhysicalClient) return@registerClassHandler

            val instance = type.kotlin.objectInstance as ResourceManagerReloadListener

            when (listener.side) {
                Side.CLIENT -> {
                    RegisterReloadListenersEvent.Client.register {
                        it.register(instance)
                    }
                }

                Side.SERVER -> {
                    RegisterReloadListenersEvent.Server.register {
                        it.register(instance)
                    }
                }

                Side.BOTH -> {
                    RegisterReloadListenersEvent.Server.register {
                        it.register(instance)
                    }
                    if (isPhysicalClient) RegisterReloadListenersEvent.Client.register {
                        it.register(instance)
                    }
                }
            }
        }
        registerMethodHandler<Init> { method, _ ->
            if (method.isStatic()) {
                method.invoke(null)
            } else {
                val obj = method.declaringClass.kotlin.objectInstance
                    ?: throw IllegalArgumentException("${method.declaringClass.simpleName} must be an object!")
                method.invoke(obj)
            }
        }

        RegistryManager.bakeAll()
        RegistryManager.freezeAll()

        registerClassInitializers<HollowRegistry>()
    }

    private inline fun <reified T : Annotation> registerClassHandler(noinline task: (Class<*>, T) -> Unit) {
        getAnnotatedClasses(T::class.java).forEach { type ->
            try {
                for (annotation in type.getAnnotationsByType(T::class.java)) {
                    task(type, annotation)
                }
            } catch (e: Exception) {
                HollowEngine.LOGGER.error("Error while handling $type (${T::class.simpleName})", e)
            }
        }
    }

    private inline fun <reified T> registerClassInitializers() {
        getSubTypes(T::class.java).forEach {
            it.kotlin.objectInstance?.apply {
                HollowEngine.LOGGER.info("Registering initializer: ${it.simpleName}")
            }
        }
    }

    private inline fun <reified T : Annotation> registerMethodHandler(noinline task: (Method, T) -> Unit) {
        getAnnotatedMethods(T::class.java).forEach { method ->
            for (annotation in method.getAnnotationsByType(T::class.java)) {
                task(method, annotation)
            }
        }
    }
}

lateinit var getAnnotatedClasses: (Class<*>) -> Set<Class<*>>
lateinit var getSubTypes: (Class<*>) -> Set<Class<*>>
lateinit var getAnnotatedMethods: (Class<*>) -> Set<Method>

private fun Method.isStatic(): Boolean {
    return Modifier.isStatic(this.modifiers)
}

private fun Class<*>.hasAnnotationNamed(annotationClass: KClass<out Annotation>): Boolean {
    val expectedName = annotationClass.java.name
    return declaredAnnotations.any { it.annotationClass.java.name == expectedName }
}
