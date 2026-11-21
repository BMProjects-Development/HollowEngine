package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.withResult
import java.io.ByteArrayOutputStream

internal class HollowIdePrefabDocument(bytes: ByteArray) : HollowIdeFileDocument, UndoOwner {
    private var scene = Scene(ClientSceneContext())
    var root = scene.create("prefab")
        private set
    var error: String? = null
        private set
    private var original = bytes.copyOf()

    override val history = UndoHistory()
    var revision by mutableIntStateOf(0)
        private set

    override val readOnly: Boolean get() = error != null
    override val isModified: Boolean get() = !history.isAtSaved

    init {
        load(bytes)
    }

    fun edit(edit: SceneEdit, mergeKey: String? = null): Boolean {
        if (edit == edit.inverse() || !apply(edit)) return false
        history.record(SceneEditStep(this, UndoLabel.EDIT, edit.withResult(root, syncOnly = false), ::apply), mergeKey)
        return true
    }

    private fun apply(edit: SceneEdit): Boolean {
        if (readOnly || !runCatching { edit.applyTo(root) }.getOrDefault(false)) return false
        revision++
        return true
    }

    override fun encode(): ByteArray =
        if (readOnly) original.copyOf() else ScenePrefab.capture(root).bytes()

    override fun reload(bytes: ByteArray) {
        if (bytes.contentEquals(encode())) return
        scene.close()
        scene = Scene(ClientSceneContext())
        root = scene.create("prefab")
        original = bytes.copyOf()
        history.clear()
        load(bytes)
        revision++
    }

    override fun markSaved() {
        history.breakMerge()
        history.markSaved()
        Scene.reloadAll(LogicalSide.CLIENT)
    }

    override fun close() = scene.close()

    private fun load(bytes: ByteArray) {
        error = runCatching {
            if (bytes.isNotEmpty()) ScenePrefab.read(bytes.inputStream()).applyTo(root, syncOnly = false, preserveIds = true)
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }
}

internal fun ScenePrefab.bytes(): ByteArray = ByteArrayOutputStream().use {
    write(it)
    it.toByteArray()
}
