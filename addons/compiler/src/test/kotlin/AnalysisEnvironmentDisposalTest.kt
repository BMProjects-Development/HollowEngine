import com.intellij.openapi.Disposable
import com.intellij.openapi.application.Application
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.BinaryFileTypeDecompilers
import com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.config.CompilerConfiguration
import ru.hollowhorizon.hollowengine.common.compiler.disposeKotlinProject
import ru.hollowhorizon.hollowengine.common.compiler.registerApplicationAwtDrain
import ru.hollowhorizon.hollowengine.common.ide.session.AnalysisEnvironment
import ru.hollowhorizon.hollowengine.common.ide.session.EmptyLogger
import java.awt.EventQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AnalysisEnvironmentDisposalTest {
    @Test
    fun `disposal on the AWT thread also completes notifications before removing the application`() = withoutAwtFailures {
        val environment = AnalysisEnvironment(emptyList())
        val application = environment.kotlinCoreProjectEnvironment.environment.application
        val observed = CompletableFuture<Boolean>()
        lateinit var disposal: CompletableFuture<Void>
        try {
            EventQueue.invokeAndWait {
                BinaryFileTypeDecompilers.getInstance().notifyDecompilerSetChange()
                EventQueue.invokeLater {
                    observed.complete(ApplicationManager.getApplication() === application && !disposal.isDone)
                }
                disposal = environment.dispose()
                assertSame(disposal, environment.dispose(), "repeated disposal on AWT must await the original teardown")
            }
            disposal.await()
            assertTrue(observed.await(), "queued work must see the original application before disposal completes")
            assertNull(ApplicationManager.getApplication())
        } finally {
            environment.dispose().await()
        }
    }

    @Test
    fun `disposal waits for pending decompiler notifications before removing the application`() = withoutAwtFailures {
        val environment = AnalysisEnvironment(emptyList())
        try {
            val core = environment.kotlinCoreProjectEnvironment.environment
            assertLastOwnerDrain(core.application, core.parentDisposable, environment::dispose)
        } finally {
            environment.dispose().await()
        }
    }

    @Test
    fun `the application outlives one project and drains again after recreation`() = withoutAwtFailures {
        val first = AnalysisEnvironment(emptyList())
        val second = AnalysisEnvironment(emptyList())
        val original = second.kotlinCoreProjectEnvironment.environment
        try {
            assertSame(original, first.kotlinCoreProjectEnvironment.environment)
            first.dispose().await()
            EventQueue.invokeAndWait {
                BinaryFileTypeDecompilers.getInstance().notifyDecompilerSetChange()
                assertSame(original.application, ApplicationManager.getApplication())
            }

            assertLastOwnerDrain(original.application, original.parentDisposable, second::dispose)
        } finally {
            first.dispose().await()
            second.dispose().await()
        }

        val recreated = AnalysisEnvironment(emptyList())
        try {
            val core = recreated.kotlinCoreProjectEnvironment.environment
            assertNotSame(original.application, core.application)
            assertLastOwnerDrain(core.application, core.parentDisposable, recreated::dispose)
        } finally {
            recreated.dispose().await()
        }
    }

    @OptIn(K1Deprecation::class)
    @Test
    fun `the isolated compiler can be the last owner without an analysis project`() = withoutAwtFailures {
        val parent = Disposer.newDisposable("compiler-only disposal")
        Logger.setFactory { EmptyLogger }
        try {
            val compiler = KotlinCoreEnvironment.createForProduction(
                parent, CompilerConfiguration.create(), EnvironmentConfigFiles.JVM_CONFIG_FILES,
            )
            registerApplicationAwtDrain()
            val core = compiler.projectEnvironment.environment
            assertLastOwnerDrain(core.application, core.parentDisposable) { disposeKotlinProject(parent) }
        } finally {
            if (!Disposer.isDisposed(parent)) disposeKotlinProject(parent).await()
        }
    }

    @OptIn(K1Deprecation::class)
    @Test
    fun `standalone compiler decompiler notification needs no IDE document reload`() = withoutAwtFailures {
        val parent = Disposer.newDisposable("compiler decompiler selection")
        Logger.setFactory { EmptyLogger }
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        try {
            KotlinCoreEnvironment.createForProduction(
                parent, CompilerConfiguration.create(), EnvironmentConfigFiles.JVM_CONFIG_FILES,
            )
            EventQueue.invokeLater {
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            BinaryFileTypeDecompilers.getInstance().notifyDecompilerSetChange()
            Disposer.dispose(parent)
            assertNull(ApplicationManager.getApplication())
        } finally {
            release.countDown()
            if (!Disposer.isDisposed(parent)) Disposer.dispose(parent)
        }
    }

    /**
     * Gate AWT and the actual last-owner shutdown so the negative assertion tests teardown order,
     * not whether a pool happened to schedule a short Runnable in time.
     */
    private fun assertLastOwnerDrain(
        application: Application,
        applicationDisposable: Disposable,
        dispose: () -> CompletableFuture<Void>,
    ) {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val tearingDown = CountDownLatch(1)
        val observed = CompletableFuture<Boolean>()
        var disposal: CompletableFuture<Void>? = null
        Disposer.register(applicationDisposable, Disposable { tearingDown.countDown() })
        try {
            EventQueue.invokeLater {
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS)) { "test did not release AWT" }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            BinaryFileTypeDecompilers.getInstance().notifyDecompilerSetChange()
            EventQueue.invokeLater {
                observed.complete(ApplicationManager.getApplication() === application && disposal?.isDone == false)
            }
            val pending = CompletableFuture.supplyAsync(dispose).thenCompose { it }
            disposal = pending
            assertTrue(tearingDown.await(10, TimeUnit.SECONDS), "last application owner never entered teardown")
            assertFailsWith<TimeoutException> { pending.get(100, TimeUnit.MILLISECONDS) }
            release.countDown()
            pending.await()
            assertTrue(observed.await(), "queued work must see the original application before disposal completes")
            assertNull(ApplicationManager.getApplication())
        } finally {
            release.countDown()
            disposal?.await()
        }
    }

    private fun <T> CompletableFuture<T>.await(): T = get(30, TimeUnit.SECONDS)

    private fun withoutAwtFailures(body: () -> Unit) {
        val failures = ConcurrentLinkedQueue<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            if (thread.name.startsWith("AWT-EventQueue")) failures += failure
            else previous?.uncaughtException(thread, failure)
        }
        try {
            body()
            EventQueue.invokeAndWait {}
            assertTrue(failures.isEmpty(), failures.joinToString("\n") { it.stackTraceToString() })
        } finally {
            try {
                EventQueue.invokeAndWait {}
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(previous)
            }
        }
    }
}
