package ru.hollowhorizon.hollowengine.common

import ru.hollowhorizon.hollowengine.client.shadergraph.NativeSlangCompiler
import ru.hollowhorizon.hollowengine.client.shadergraph.SlangBackend
import com.intellij.openapi.diagnostic.Logger
import kotlinx.coroutines.*
import org.jetbrains.kotlin.scripting.definitions.ScriptDefinition
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonContext
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEntrypoint
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonsChangedEvent
import ru.hollowhorizon.hollowengine.common.addons.publish
import ru.hollowhorizon.hollowengine.common.compiler.ScriptingCompilerImpl
import ru.hollowhorizon.hollowengine.common.compiler.configuration.HollowScriptConfiguration
import ru.hollowhorizon.hollowengine.common.compiler.configuration.clientSideImplicitReceivers
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.ide.session.AnalysisEnvironment
import ru.hollowhorizon.hollowengine.common.ide.session.EmptyLogger
import ru.hollowhorizon.hollowengine.common.scripting.DefaultScriptDefinitions
import ru.hollowhorizon.hollowengine.common.scripting.ScriptClassProvider
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironment
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironmentInitializer
import ru.hollowhorizon.hollowengine.common.scripting.compiling.isSharedScript
import ru.hollowhorizon.hollowengine.common.scripting.deobf.CommonEnvironment
import ru.hollowhorizon.hollowengine.common.scripting.deobf.ScriptingAddons
import ru.hollowhorizon.hollowengine.common.scripting.deobf.ScriptingMods
import ru.hollowhorizon.hollowengine.common.scripting.deobf.mappings.Mappings
import ru.hollowhorizon.hollowengine.logI
import ru.hollowhorizon.hollowengine.logW
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.jar.JarFile
import kotlin.script.experimental.api.*
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.configurationDependencies
import kotlin.script.experimental.host.getScriptingClass
import kotlin.script.experimental.jvm.JvmDependency
import kotlin.script.experimental.jvm.JvmGetScriptingClass
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration

class ScriptingEnvironmentInitializerImpl(
    private val prepareClasspath: (File) -> Pair<Mappings, List<File>> = CommonEnvironment::setup,
    private val definitions: () -> List<ScriptClassProvider> = DefaultScriptDefinitions::providers,
    private val classpathInputs: () -> Pair<List<String>, List<File>> = { ScriptingMods.requested() to ScriptingAddons.classpath() },
) : ScriptingEnvironmentInitializer, HollowAddonEntrypoint {
    @Volatile
    private var loaded: LoadedAddon? = null

    @Volatile
    private var built: BuiltEnvironment? = null

    private var slang: NativeSlangCompiler? = null

    override suspend fun load(context: HollowAddonContext, scope: CoroutineScope) {
        loaded = LoadedAddon(context.addonFile, scope)
        setUp(context.addonFile, scope)
        context.hostServices.publish<SlangBackend>(NativeSlangCompiler().also { slang = it })
        context.hostServices.publish<ScriptingEnvironmentInitializer>(this)
    }

    override suspend fun unload(context: HollowAddonContext) {
        slang?.close()
        slang = null
        loaded = null
        built = null
        ScriptingEnvironment.clear()
    }

    @Synchronized
    override fun rebuild() {
        val addon = loaded ?: return
        // The old environment keeps the remapped jars open, and setting up writes them again.
        ScriptingEnvironment.clear()
        setUp(addon.file, addon.scope)
    }

    /**
     * Addons loaded after this one may add script types and imports. Once they are all in, the
     * environment is recreated with them. Changes to addon or mod dependencies also rebuild its classpath.
     */
    @SubscribeEvent
    @Synchronized
    fun onAddonsChanged(event: HollowAddonsChangedEvent) {
        val addon = loaded ?: return
        val current = built ?: return
        if (classpathInputs() != current.inputs) {
            logI("Rebuilding the scripting classpath after addon dependencies changed")
            rebuild()
            return
        }
        val scriptTypes = definitions()
        if (scriptTypes == current.scriptTypes) return
        logI("Reloading script definitions after addon imports or script types changed")
        ScriptingEnvironment.clear()
        start(addon, current.mappings, current.classpath, scriptTypes, current.inputs)
    }

    private fun setUp(addonFile: File, scope: CoroutineScope) {
        val inputs = classpathInputs()
        val (mappings, classpath) = prepareClasspath(addonFile)
        start(LoadedAddon(addonFile, scope), mappings, classpath, definitions(), inputs)
    }

    private fun start(
        addon: LoadedAddon,
        mappings: Mappings,
        classpath: List<File>,
        scriptTypes: List<ScriptClassProvider>,
        inputs: Pair<List<String>, List<File>>,
    ) {
        val environment = initialize(
            javaHome = File(System.getProperty("java.home")),
            classpath = classpath,
            hostClasspath = classpath + addon.file,
            scriptTypes = scriptTypes,
            mappings = mappings,
        )
        built = BuiltEnvironment(mappings, classpath, scriptTypes, inputs)
        environment.warmUpAnalysis(addon.scope)
    }

    private class LoadedAddon(val file: File, val scope: CoroutineScope)

    private class BuiltEnvironment(
        val mappings: Mappings,
        val classpath: List<File>,
        val scriptTypes: List<ScriptClassProvider>,
        val inputs: Pair<List<String>, List<File>>,
    )

    override fun initialize(
        javaHome: File,
        classpath: List<File>,
        scriptTypes: List<ScriptClassProvider>,
        mappings: Mappings,
    ) {
        initialize(javaHome, classpath, classpath, scriptTypes, mappings)
    }

    private fun initialize(
        javaHome: File,
        classpath: List<File>,
        hostClasspath: List<File>,
        scriptTypes: List<ScriptClassProvider>,
        mappings: Mappings,
    ): ScriptingEnvironmentImpl {
        useKotlinStdlibFrom(classpath)
        val environment = ScriptingEnvironmentImpl(javaHome, classpath, hostClasspath, scriptTypes, mappings)
        logI("ScriptingEnvironment loaded successfully!")
        ScriptingEnvironment.INSTANCE = environment
        return environment
    }
}

/** Points the compiler at the Kotlin stdlib on [classpath], which it otherwise looks for next to itself. */
internal fun useKotlinStdlibFrom(classpath: List<File>) {
    val kotlinStdlib = classpath.firstOrNull { it.name.startsWith("kotlin-stdlib-jdk8") }
        ?: classpath.firstOrNull(::containsKotlinStdlib)
    if (kotlinStdlib != null) {
        System.setProperty("kotlin.java.stdlib.jar", kotlinStdlib.absolutePath)
    }
}

private fun containsKotlinStdlib(file: File): Boolean {
    if (!file.isFile || file.extension != "jar") return false
    return runCatching {
        JarFile(file).use { jar -> jar.getEntry("kotlin/jvm/internal/Intrinsics.class") != null }
    }.getOrDefault(false)
}

class ScriptingEnvironmentImpl(
    override val javaHome: File,
    override val classpath: List<File>,
    private val hostClasspath: List<File> = classpath,
    scriptTypes: List<ScriptClassProvider>,
    override val mappings: Mappings,
    /** Whether compiled classes may be dumped when the config asks for it; see [ScriptingCompilerImpl]. */
    val debugOutput: Boolean = true,
) : ScriptingEnvironment {
    init {
        Logger.setFactory { EmptyLogger }
    }

    var scriptHostConfig = ScriptingHostConfiguration(defaultJvmScriptingHostConfiguration) {
        getScriptingClass(JvmGetScriptingClass())
        configurationDependencies(JvmDependency(hostClasspath))
    }
    val scriptDefinitions = scriptTypes.sortedByDescending { it.extension.length }.map { provider ->
        ScriptDefinition.FromConfigurations(
            scriptHostConfig, HollowScriptConfiguration(classpath) {
                baseClass.replaceOnlyDefault(KotlinType(provider.baseClass))
                fileExtension.replaceOnlyDefault(provider.extension)
                defaultImports(provider.defaultImports)
                implicitReceivers(provider.implicitReceivers.map { KotlinType(it) })
                provider.clientSideReceivers?.let { receivers ->
                    clientSideImplicitReceivers(receivers.map { KotlinType(it) })
                }
                if (provider.shared) isSharedScript(true)
            }, ScriptEvaluationConfiguration()
        )
    }
    private val analysisEnvironment = CompletableFuture<AnalysisEnvironment>()
    private val analysisInitializationStarted = AtomicBoolean()
    private val closed = AtomicBoolean()

    override val analyzer
        get() = analysisEnvironment().analyzer
    override val javaAnalyzer
        get() = analysisEnvironment().javaAnalyzer
    override val compiler = ScriptingCompilerImpl(this)

    internal fun warmUpAnalysis(scope: CoroutineScope): Job = scope.launch(
        Dispatchers.Default + CoroutineName("HollowEngine-AnalysisWarmup"),
    ) {
        try {
            analysisEnvironment().warmUpClassIndex()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Throwable) {
            if (!closed.get()) logW("Failed to warm up the scripting analysis environment: $exception")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        compiler.close()
        if (analysisInitializationStarted.compareAndSet(false, true)) {
            analysisEnvironment.completeExceptionally(IllegalStateException("Scripting environment is already closed"))
        } else {
            analysisEnvironment.thenAccept(::disposeAnalysisEnvironment)
        }
    }

    private fun analysisEnvironment(): AnalysisEnvironment {
        check(!closed.get()) { "Scripting environment is already closed" }
        if (analysisInitializationStarted.compareAndSet(false, true)) {
            initializeAnalysisEnvironment()
        }
        return try {
            analysisEnvironment.join()
        } catch (exception: CompletionException) {
            throw exception.cause ?: exception
        }
    }

    private fun initializeAnalysisEnvironment() {
        if (closed.get()) {
            analysisEnvironment.completeExceptionally(IllegalStateException("Scripting environment is already closed"))
            return
        }

        val thread = Thread.currentThread()
        val previousClassLoader = thread.contextClassLoader
        thread.contextClassLoader = ScriptingEnvironmentImpl::class.java.classLoader
        try {
            val environment = AnalysisEnvironment(
                classpath.map { it.toPath() },
                scriptDefinitions,
                javaHome.toPath(),
            )
            if (closed.get()) {
                disposeAnalysisEnvironment(environment)
                analysisEnvironment.completeExceptionally(IllegalStateException("Scripting environment is already closed"))
            } else {
                analysisEnvironment.complete(environment)
            }
        } catch (exception: Throwable) {
            analysisEnvironment.completeExceptionally(exception)
        } finally {
            thread.contextClassLoader = previousClassLoader
        }
    }

    private fun disposeAnalysisEnvironment(environment: AnalysisEnvironment) {
        environment.analyzer.fileCache.forEach { file ->
            environment.analyzer.cleanupFile(file.value.file)
        }
        environment.analyzer.fileCache.clear()
        environment.dispose()
    }
}
