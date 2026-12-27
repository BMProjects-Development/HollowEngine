package ru.hollowhorizon.hollowengine.common.compiler

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import java.awt.EventQueue
import java.util.concurrent.CompletableFuture

private val AwtDrainRegistered = Key.create<Boolean>("hollowengine.awtDisposalDrain")

@OptIn(K1Deprecation::class)
internal fun registerApplicationAwtDrain() = KotlinCoreEnvironment.underApplicationLock {
    val environment = KotlinCoreEnvironment.applicationEnvironment ?: return@underApplicationLock
    val application = environment.application
    if (application.getUserData(AwtDrainRegistered) == true) return@underApplicationLock
    Disposer.register(environment.parentDisposable, object : Disposable {
        override fun dispose() {
            if (!EventQueue.isDispatchThread()) EventQueue.invokeAndWait {}
        }
    })
    application.putUserData(AwtDrainRegistered, true)
}

internal fun disposeKotlinProject(disposable: Disposable): CompletableFuture<Void> {
    if (EventQueue.isDispatchThread()) {
        return CompletableFuture.runAsync { Disposer.dispose(disposable) }
    }
    Disposer.dispose(disposable)
    return CompletableFuture.completedFuture(null)
}
