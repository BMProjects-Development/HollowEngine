package ru.hollowhorizon.hollowengine.common.scripting.compiling

import kotlinx.coroutines.runBlocking
import ru.hollowhorizon.hollowengine.common.scripting.STARTUP_SCRIPT_EXTENSION
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptCache
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import java.io.File
import java.io.InputStream
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.reflect.InvocationTargetException
import java.security.ProtectionDomain
import java.util.*
import java.util.jar.JarFile
import java.util.jar.JarInputStream
import kotlin.reflect.KClass
import kotlin.script.experimental.api.*
import kotlin.script.experimental.impl._languageVersion
import kotlin.script.experimental.jvm.JvmScriptEvaluationConfigurationKeys
import kotlin.script.experimental.jvm.baseClassLoader
import kotlin.script.experimental.jvm.impl.KJvmCompiledScript
import kotlin.script.experimental.jvm.impl.createScriptFromClassLoader
import kotlin.script.experimental.jvm.jvm
import kotlin.script.experimental.util.PropertiesCollection
import kotlin.script.experimental.api.CompiledScript as KotlinCompiledScript

/**
 * Loads a script compiled earlier by this game, by an addon build, or by the Gradle build. The
 * classes are defined under [baseClassLoader], which is how an addon's scripts keep seeing the addon's
 * own classes without the compiler being installed.
 */
fun File.loadKotlinCompiledScriptFromJar(baseClassLoader: ClassLoader? = null): CompiledScript {
    val className = inputStream().use { input ->
        JarInputStream(input).use { jar ->
            jar.manifest.mainAttributes.getValue("Main-Class")
                ?: throw IllegalArgumentException("No Main-Class manifest attribute")
        }
    }
    val script = KJvmCompiledScriptFromJar(className, this)
    val evaluationConfiguration = ScriptEvaluationConfiguration {
        baseClassLoader?.let { ScriptEvaluationConfiguration.jvm.baseClassLoader(it) }
    }
    val stamp = ScriptCache.stampOf(this)
    val fingerprint = stamp?.let {
        ScriptFingerprint.Fingerprint(it.code ?: return@let null, it.layout ?: return@let null, it.runtime ?: return@let null)
    }
    return KotlinCompiledScriptJar(nameWithoutExtension, script, evaluationConfiguration, fingerprint)
}

internal class KotlinCompiledScriptJar(
    override val name: String,
    private val script: KJvmCompiledScriptFromJar,
    private val evaluationConfiguration: ScriptEvaluationConfiguration,
    override val fingerprint: ScriptFingerprint.Fingerprint?,
) : CompiledScript {
    private val scriptClass = lazy {
        runBlocking {
            script.getClass(evaluationConfiguration).valueOr { failure ->
                throw ScriptEvaluationException(name, failure.reports.map { it.convert() })
            }
        }
    }

    override val type: KClass<*>
        get() = scriptClass.value

    override val implicitReceiverCount: Int
        get() {
            scriptClass.value
            return script.compilationConfiguration.hostImplicitReceiverCount()
        }

    override val isClientSide: Boolean
        get() = script.metadata(evaluationConfiguration)
            .compilationConfiguration[ScriptCompilationConfiguration.isClientSideScript] == true

    override fun <T> execute(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<T> =
        @Suppress("UNCHECKED_CAST")
        evaluate(body).map { result -> result.instance as T }

    override fun evaluate(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<ScriptResult> {
        val result = try {
            val evaluator = HollowEngineScriptEvaluator(if (scriptClass.isInitialized()) type else null)
            runBlocking { evaluator(script, evaluationConfiguration.with(body)) }
        } catch (e: LinkageError) {
            return Result.failure(e)
        }

        if (result !is ResultWithDiagnostics.Success) {
            return Result.failure(ScriptEvaluationException(name, result.reports.map { it.convert() }))
        }
        val value = result.value.returnValue
        if (value is ResultValue.Error) return Result.failure(value.error)
        return ScriptResult.of(value)?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("Script '$name' was not evaluated"))
    }
}

internal val JvmScriptEvaluationConfigurationKeys.actualClassLoader by PropertiesCollection.key<ClassLoader?>(
    isTransient = true
)

/** Whether this compiled script opted into instance sharing with `@file:SharedScript`. */
val ScriptCompilationConfigurationKeys.isSharedScript by PropertiesCollection.key<Boolean>()

/** Frozen at compilation, so editing the sources cannot relabel already compiled bytecode. */
val ScriptCompilationConfigurationKeys.sharedScriptId by PropertiesCollection.key<String>()
val ScriptCompilationConfigurationKeys.sharedScriptFingerprint by PropertiesCollection.key<String>()

/** Whether this compiled script declared `@file:ClientSide`. */
val ScriptCompilationConfigurationKeys.isClientSideScript by PropertiesCollection.key<Boolean>()

/** Optional fallback [ScriptContext] for root scripts evaluated without a registered [sourceLocationId]. */
internal val ScriptEvaluationConfigurationKeys.defaultScriptContext by PropertiesCollection.key<ScriptContext?>(
    isTransient = true,
)

/**
 * Counts implicit receivers that the caller must supply, excluding the engine-managed [ScriptContext]
 * receiver that [HollowEngineScriptEvaluator] injects automatically.
 */
fun ScriptCompilationConfiguration.hostImplicitReceiverCount(): Int {
    val receivers = this[ScriptCompilationConfiguration.implicitReceivers].orEmpty()
    val contextCount = if (receivers.firstOrNull()?.typeName == ScriptContext::class.qualifiedName) 1 else 0
    return receivers.size - contextCount
}

open class HollowEngineScriptEvaluator(private val rootClass: KClass<*>? = null) : ScriptEvaluator {
    companion object {
        private val constructorCache = object : ClassValue<MethodHandle>() {
            override fun computeValue(type: Class<*>): MethodHandle =
                MethodHandles.publicLookup().unreflectConstructor(type.constructors.single())
        }
    }

    override suspend operator fun invoke(
        compiledScript: KotlinCompiledScript,
        scriptEvaluationConfiguration: ScriptEvaluationConfiguration,
    ): ResultWithDiagnostics<EvaluationResult> = evaluate(compiledScript, scriptEvaluationConfiguration, imported = false)

    private suspend fun evaluate(
        compiledScript: KotlinCompiledScript,
        scriptEvaluationConfiguration: ScriptEvaluationConfiguration,
        imported: Boolean,
    ): ResultWithDiagnostics<EvaluationResult> = try {
        val resolved = if (!imported && rootClass != null) rootClass.asSuccess()
            else compiledScript.getClass(scriptEvaluationConfiguration)
        resolved.onSuccess evaluation@{ scriptClass ->
            val sharedConfiguration = scriptEvaluationConfiguration.getOrPrepareShared(scriptClass.java.classLoader)
            val configurationForOtherScripts by lazy {
                sharedConfiguration.with {
                    reset(ScriptEvaluationConfiguration.previousSnippets)
                    reset(ScriptEvaluationConfiguration.constructorArgs)
                    reset(ScriptEvaluationConfiguration.implicitReceivers)
                    reset(ScriptEvaluationConfiguration.defaultScriptContext)
                }
            }
            val canShareInstance =
                compiledScript.compilationConfiguration[ScriptCompilationConfiguration.isSharedScript] == true

            if (canShareInstance) {
                SharedScriptClasses.instanceOf(scriptClass)?.asSuccess()?.let { return@evaluation it }
            }

            compiledScript.otherScripts.mapSuccess {
                evaluate(it, configurationForOtherScripts, imported = true)
            }.onSuccess { importedScriptsEvalResults ->
                importedScriptsEvalResults.firstOrNull { it.returnValue is ResultValue.Error }?.let {
                    return@onSuccess it.asSuccess()
                }

                val refinedEvalConfiguration = sharedConfiguration.with {
                    compilationConfiguration(compiledScript.compilationConfiguration)
                }.refineBeforeEvaluation(compiledScript).valueOr {
                    return@evaluate ResultWithDiagnostics.Failure(it.reports)
                }

                val resultValue = try {
                    if (imported) checkCreatableByImporter(compiledScript, scriptClass, canShareInstance)
                    val scriptContext = resolveScriptContext(
                        compiledScript,
                        if (imported) null else refinedEvalConfiguration[ScriptEvaluationConfiguration.defaultScriptContext],
                    )
                    val instance = scriptClass.evalWithConfigAndOtherScriptsResults(
                        refinedEvalConfiguration, importedScriptsEvalResults, scriptContext
                    )

                    compiledScript.resultField?.let { (resultFieldName, resultType) ->
                        scriptClass.java.declaredFields.find { it.name == resultFieldName }?.let {
                            it.isAccessible = true
                            ResultValue.Value(
                                resultFieldName, it.get(instance), resultType.typeName, scriptClass, instance
                            )
                        } ?: ResultValue.Unit(scriptClass, instance)
                    } ?: ResultValue.Unit(scriptClass, instance)

                } catch (e: InvocationTargetException) {
                    ResultValue.Error(e.targetException ?: e, e, scriptClass)
                } catch (e: Throwable) {
                    // Ловим исключения от MethodHandle
                    ResultValue.Error(e, e, scriptClass)
                }

                EvaluationResult(resultValue, refinedEvalConfiguration).let { result ->
                    if (canShareInstance && resultValue !is ResultValue.Error) {
                        SharedScriptClasses.rememberInstance(scriptClass, result)
                    }
                    ResultWithDiagnostics.Success(result)
                }
            }
        }
    } catch (e: LinkageError) {
        throw e
    } catch (e: Throwable) {
        ResultWithDiagnostics.Failure(
            e.asDiagnostics(path = compiledScript.sourceLocationId)
        )
    }

    /**
     * An importer passes no constructor arguments to its imports, so a script whose base class needs them
     * can only be imported as a shared script, once whoever runs it has created the instance.
     */
    private fun checkCreatableByImporter(compiledScript: KotlinCompiledScript, scriptClass: KClass<*>, shared: Boolean) {
        val base = scriptClass.java.superclass ?: return
        if (base.constructors.isEmpty() || base.constructors.any { it.parameterCount == 0 }) return
        val name = compiledScript.sourceLocationId?.substringAfterLast('/')?.substringAfterLast('\\')
            ?: scriptClass.java.name
        val reason = when {
            !shared -> "its base class ${base.simpleName} takes constructor arguments that only the engine passes"
            name.endsWith(STARTUP_SCRIPT_EXTENSION) ->
                "it runs once while the game starts, and this version of it has not run. If it failed, or was added or changed after the game started, restart the game"
            else -> "it has to run on its own before anything imports it, and it has not"
        }
        throw IllegalStateException("Cannot import '$name': $reason")
    }

    private fun resolveScriptContext(
        compiledScript: KotlinCompiledScript,
        fallback: ScriptContext?,
    ): ScriptContext {
        val location = compiledScript.sourceLocationId
        if (location != null) {
            ScriptRegistry.idOfLocation(location)?.let { return ScriptContext.forScript(it) }
            val normalized = location.replace('\\', '/').trim()
            val separator = normalized.indexOf(ScriptId.SEPARATOR)
            if (separator > 0 && !normalized.startsWith("file:") && !(separator == 1 && normalized[0].isLetter())) {
                val parsed = runCatching {
                    ScriptId(normalized.substring(0, separator), normalized.substring(separator + 1).removePrefix("/"))
                }.getOrNull()
                if (parsed != null) return ScriptContext.forScript(parsed)
            }
        }
        return fallback ?: ScriptContext.default()
    }

    private fun KClass<*>.evalWithConfigAndOtherScriptsResults(
        refinedEvalConfiguration: ScriptEvaluationConfiguration,
        importedScriptsEvalResults: List<EvaluationResult>,
        scriptContext: ScriptContext,
    ): Any {
        val isCompiledWithK2 = refinedEvalConfiguration[ScriptEvaluationConfiguration.compilationConfiguration]?.get(
                ScriptCompilationConfiguration._languageVersion
            )?.let { it.substringBefore('.').toIntOrNull()?.let { ver -> ver >= 2 } } == true

        val providedProps = refinedEvalConfiguration[ScriptEvaluationConfiguration.providedProperties]
        val expectedReceivers = refinedEvalConfiguration[ScriptEvaluationConfiguration.compilationConfiguration]?.get(
            ScriptCompilationConfiguration.implicitReceivers
        ).orEmpty()
        val expectedImplicitReceiverCount = expectedReceivers.size
        val needsScriptContext =
            expectedReceivers.firstOrNull()?.typeName == ScriptContext::class.qualifiedName
        val rawImplicitReceivers = refinedEvalConfiguration[ScriptEvaluationConfiguration.implicitReceivers].orEmpty()
        val implicitReceivers = if (needsScriptContext) {
            if (rawImplicitReceivers.firstOrNull() is ScriptContext) rawImplicitReceivers
            else listOf(scriptContext) + rawImplicitReceivers
        } else {
            rawImplicitReceivers
        }
        val ctorArgs = refinedEvalConfiguration[ScriptEvaluationConfiguration.constructorArgs]
        val prevSnippets = refinedEvalConfiguration[ScriptEvaluationConfiguration.previousSnippets]

        var estimatedSize = importedScriptsEvalResults.size
        if (prevSnippets != null) estimatedSize++
        if (ctorArgs != null) estimatedSize += ctorArgs.size
        estimatedSize += minOf(implicitReceivers.size, expectedImplicitReceiverCount)
        if (providedProps != null) estimatedSize += providedProps.size * (if (isCompiledWithK2) 2 else 1)

        val args = ArrayList<Any?>(estimatedSize)

        prevSnippets?.let { args.add(it.toTypedArray()) }
        ctorArgs?.let { args.addAll(it) }

        if (isCompiledWithK2) {
            providedProps?.forEach { args.add(it.value) }
        }

        importedScriptsEvalResults.forEach {
            args.add(it.returnValue.scriptInstance)
        }

        args.addAll(implicitReceivers.take(expectedImplicitReceiverCount))

        if (!isCompiledWithK2) {
            providedProps?.forEach { args.add(it.value) }
        }

        @Suppress("UNCHECKED_CAST") val wrapper: ScriptExecutionWrapper<Any>? =
            refinedEvalConfiguration[ScriptEvaluationConfiguration.scriptExecutionWrapper] as ScriptExecutionWrapper<Any>?

        val saveClassLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = this.java.classLoader
        return try {
            val constructorHandle = constructorCache.get(this.java)

            wrapper?.invoke { constructorHandle.invokeWithArguments(args) } ?: constructorHandle.invokeWithArguments(
                args
            )
        } finally {
            Thread.currentThread().contextClassLoader = saveClassLoader
        }
    }
}

private fun ScriptEvaluationConfiguration.getOrPrepareShared(classLoader: ClassLoader): ScriptEvaluationConfiguration =
    if (this[ScriptEvaluationConfiguration.jvm.actualClassLoader] != null) this
    else with {
        ScriptEvaluationConfiguration.jvm.actualClassLoader(classLoader)
    }

internal class KJvmCompiledScriptFromJar(
    private val scriptClassName: String,
    private val file: File,
) : KotlinCompiledScript {
    private var loadedScript: KJvmCompiledScript? = null

    private fun getScriptOrFail(): KJvmCompiledScript =
        loadedScript ?: throw IllegalStateException("Compiled script is not loaded yet")

    /** The fingerprint of the sources this jar was built from, as stamped into it. */
    val fingerprint: String? by lazy { ScriptCache.hashOf(file) }

    override suspend fun getClass(scriptEvaluationConfiguration: ScriptEvaluationConfiguration?): ResultWithDiagnostics<KClass<*>> =
        metadata(scriptEvaluationConfiguration).getClass(scriptEvaluationConfiguration)

    /**
     * The serialized description of the script, read without defining the script class.
     */
    fun metadata(scriptEvaluationConfiguration: ScriptEvaluationConfiguration?): KJvmCompiledScript {
        loadedScript?.let { return it }

        val actualEvaluationConfiguration = scriptEvaluationConfiguration ?: ScriptEvaluationConfiguration()
        val baseClassLoader = actualEvaluationConfiguration[ScriptEvaluationConfiguration.jvm.baseClassLoader]
            ?: Thread.currentThread().contextClassLoader
        val entries = readJarEntries()
        val classLoader = MemoryClassLoader(entries, baseClassLoader)
        val script = createScriptFromClassLoader(scriptClassName, classLoader)
        classLoader.shareClassesOf(
            SharedScriptClasses.loadersFor(
                listOf(script),
                entries,
                baseClassLoader,
                ScriptCache.sharedScriptsOf(file),
            ),
        )
        loadedScript = script
        return script
    }

    override val compilationConfiguration: ScriptCompilationConfiguration
        get() = getScriptOrFail().compilationConfiguration

    override val sourceLocationId: String?
        get() = loadedScript?.sourceLocationId

    override val otherScripts: List<KotlinCompiledScript>
        get() = getScriptOrFail().otherScripts

    override val resultField
        get() = getScriptOrFail().resultField

    private fun readJarEntries(): Map<String, ByteArray> = JarFile(file).use { jar ->
        jar.entries().asSequence().associate { it.name to jar.getInputStream(it).readBytes() }
    }
}

class MemoryClassLoader(
    private val resources: Map<String, ByteArray>,
    parent: ClassLoader?,
) : ClassLoader(parent) {
    /** Classes of shared scripts, which this loader must link against instead of defining its own. */
    private var shared: Map<String, ClassLoader> = emptyMap()

    fun shareClassesOf(loaders: Map<String, ClassLoader>) {
        shared = loaders
    }

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        val owner = sharedOwnerOf(name) ?: return super.loadClass(name, resolve)
        return owner.loadClass(name).also { if (resolve) resolveClass(it) }
    }

    /** Nested and synthetic classes belong to the script that declared them: `Quests$Payload` to `Quests`. */
    private fun sharedOwnerOf(name: String): ClassLoader? {
        if (shared.isEmpty()) return null
        shared[name]?.let { return it }
        val outer = name.substringBefore('$')
        return if (outer == name) null else shared[outer]
    }

    override fun findClass(name: String): Class<*> {
        val resource = name.replace('.', '/') + ".class"

        return resources[resource]?.let { bytes ->
            val protectionDomain = ProtectionDomain(null, null)
            defineClass(name, bytes, 0, bytes.size, protectionDomain)
        } ?: throw ClassNotFoundException(name)
    }

    override fun getResourceAsStream(name: String): InputStream? = resources[name]?.inputStream()
}

/** Kotlin scripting counts lines and columns from 1; [Position] counts them from 0, like the analyzer. */
fun ScriptDiagnostic.convert(): Diagnostic {
    return Diagnostic(location?.let {
        Range(
            Position(it.start.line - 1, it.start.col - 1),
            Position((it.end?.line ?: it.start.line) - 1, (it.end?.col ?: it.start.col) - 1)
        )
    } ?: Range(Position(-1, -1), Position(-1, -1)), when (severity) {
        ScriptDiagnostic.Severity.DEBUG -> Severity.DEBUG
        ScriptDiagnostic.Severity.INFO -> Severity.INFO
        ScriptDiagnostic.Severity.WARNING -> Severity.WARNING
        ScriptDiagnostic.Severity.ERROR -> Severity.ERROR
        ScriptDiagnostic.Severity.FATAL -> Severity.FATAL
    }, exception?.message?.takeUnless { it.isBlank() || message.contains(it) }?.let { "$message: $it" } ?: message)
}
