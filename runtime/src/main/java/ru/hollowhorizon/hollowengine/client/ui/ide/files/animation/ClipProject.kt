package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoStep
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import ru.hollowhorizon.hollowengine.generated.Lang

/** File ownership and history for one editable animation. The caller supplies the live editor views. */
internal class ClipProject(
    root: Path,
    sourcePath: String,
    owner: String? = null,
    private val open: (String) -> Boolean = { false },
    private val referenced: (String) -> Boolean = { false },
    private val changed: () -> Unit = {},
    private val current: () -> EditableAnimation? = { null },
) {
    private val root = root.toAbsolutePath().normalize()
    private val source = this.root.resolve(sourcePath).normalize()
    private val directory = (owner?.let { this.root.resolve(CompanionMeta.companionFolderPath(it)) }
        ?: source.parent).normalize()
    private val embedded = sourcePath == owner
    private val sourceId = animationId(pathOf(source))
    private fun pathOf(file: Path) = root.relativize(file).joinToString("/")
    private fun target(name: String): Path {
        val stem = name.trim().removeSuffix(AnimationAssets.SUFFIX)
        require(stem.matches(Regex("[a-z0-9_-][a-z0-9._-]*")) && ".." !in stem)
        val file = directory.resolve(stem + AnimationAssets.SUFFIX)
        require(source.startsWith(root) && file.startsWith(root) && file != source)
        return file
    }

    private fun available(file: Path) = !Files.exists(file, NOFOLLOW_LINKS) && !open(pathOf(file))

    fun sourceOpenElsewhere() = open(pathOf(source))

    fun available(name: String) = runCatching { available(target(name)) }.getOrDefault(false)

    fun suggest(): String {
        var index = 1
        while (index < 10_000 && !available("clip_$index")) index++
        return "clip_$index"
    }

    fun extract(
        document: EditableAnimation, selection: ClipSelection, name: String,
        refresh: (AnimationClipPlacement?) -> Unit,
    ): ExtractedAnimation {
        check(!document.readOnly && !sourceOpenElsewhere())
        val file = target(name)
        val reference = CompanionMeta.toHashReference(animationId(pathOf(file)))
        val location = requireNotNull(AnimationAssets.locationOf(reference))
        require(location != AnimationAssets.locationOf(sourceId))
        val before = document.animation
        require(before.clips.none { AnimationAssets.locationOf(it.clip) == location })
        val result = selection.extract(before, reference)
        val ownerId = if (embedded) reference.substringBefore('#', "") else CompanionMeta.toHashReference(sourceId).substringBefore('#', "")
        val extracted = if (ownerId.isNotBlank() && reference.startsWith("$ownerId#")) {
            result.copy(parent = result.parent.copy(companionOwner = ownerId), clip = result.clip.copy(companionOwner = ownerId))
        } else result
        val step = ExtractionStep(document, before, extracted, file, refresh)
        step.create()
        document.history.record(step)
        return extracted
    }

    private fun createFile(file: Path, bytes: ByteArray) {
        check(available(file))
        val ancestor = generateSequence(file.parent) { it.parent }.first { Files.exists(it) }
        check(ancestor.toRealPath().startsWith(root.toRealPath()))
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, ".clip-", ".tmp")
        try {
            Files.write(temp, bytes)
            Files.move(temp, file)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private inner class ExtractionStep(
        val document: EditableAnimation,
        val before: AnimationAsset,
        val result: ExtractedAnimation,
        val file: Path,
        val refresh: (AnimationClipPlacement?) -> Unit,
    ) : UndoStep {
        override val label = UndoLabel(Lang.Hollowengine.Gui.MontageEditor.EXTRACT_CLIP)
        private val bytes = AnimationFormat.write(result.clip)
        private val id = result.placement.clip
        private var removed = false
        private var restoredOnDisk = false

        fun create() {
            createFile(file, bytes)
            try {
                update(document, result.parent, result.clip)
            } catch (failure: Exception) {
                document.edit(recorded = false) { before }
                if (!embedded) AnimationAssets.put(sourceId, before)
                removeUnchanged()
                throw failure
            }
        }

        private fun update(doc: EditableAnimation, parent: AnimationAsset, child: AnimationAsset?) {
            if (child != null) AnimationAssets.put(id, child)
            doc.edit(recorded = false) { parent }
            if (!embedded) AnimationAssets.put(sourceId, parent)
            refresh(if (child == null) null else result.placement)
            changed()
        }

        private fun sameFile() = Files.isRegularFile(file, NOFOLLOW_LINKS) &&
            file.toRealPath().startsWith(root.toRealPath()) && Files.readAllBytes(file).contentEquals(bytes)

        private fun removeUnchanged(): Boolean {
            if (open(pathOf(file)) || !sameFile()) return false
            Files.delete(file)
            AnimationAssets.invalidate(id)
            return true
        }

        override fun undo(): Boolean {
            val doc = current() ?: document
            if (doc.readOnly || doc.animation != result.parent) return false
            val persisted = !embedded && runCatching {
                Files.isRegularFile(source, NOFOLLOW_LINKS) && source.toRealPath().startsWith(root.toRealPath()) &&
                    Files.readAllBytes(source).contentEquals(AnimationFormat.write(result.parent))
            }.getOrDefault(false)
            restoredOnDisk = persisted && !open(pathOf(source)) &&
                runCatching { writeProjectFile(source, AnimationFormat.write(before)) }.isSuccess
            update(doc, before, null)
            if (restoredOnDisk) doc.markSaved()
            removed = runCatching {
                !open(pathOf(file)) && sameFile() && !referenced(id) && !usedOnDisk(id, file) && removeUnchanged()
            }.getOrDefault(false)
            if (removed) changed()
            return true
        }

        override fun redo(): Boolean {
            val doc = current() ?: document
            if (doc.readOnly || doc.animation != before) return false
            return runCatching {
                val persist = restoredOnDisk && !open(pathOf(source)) &&
                    Files.isRegularFile(source, NOFOLLOW_LINKS) && source.toRealPath().startsWith(root.toRealPath()) &&
                    Files.readAllBytes(source).contentEquals(AnimationFormat.write(before))
                val create = removed || !Files.exists(file)
                if (create) createFile(file, bytes) else if (!sameFile()) return false
                try {
                    if (persist) writeProjectFile(source, AnimationFormat.write(result.parent))
                    update(doc, result.parent, result.clip)
                    if (persist) doc.markSaved()
                } catch (failure: Exception) {
                    if (persist) writeProjectFile(source, AnimationFormat.write(before))
                    doc.edit(recorded = false) { before }
                    if (!embedded) AnimationAssets.put(sourceId, before)
                    if (create) removeUnchanged()
                    throw failure
                }
                true
            }.getOrDefault(false)
        }
    }

    private fun usedOnDisk(id: String, file: Path): Boolean {
        val names = listOf(id, AnimationAssets.locationOf(id).toString(), pathOf(file)).map { it.removeSuffix(".anim") }
        return Files.walk(root).use { paths ->
            paths.anyMatch { path ->
                path != file && path.extension in referenceExtensions && Files.isRegularFile(path, NOFOLLOW_LINKS) &&
                    Files.newBufferedReader(path, Charsets.ISO_8859_1).use { reader ->
                        val buffer = CharArray(8192)
                        var tail = ""
                        var found = false
                        while (!found) {
                            val size = reader.read(buffer)
                            if (size < 0) break
                            val text = tail + String(buffer, 0, size)
                            found = names.any(text::contains)
                            tail = text.takeLast(names.maxOf { it.length })
                        }
                        found
                    }
            }
        }
    }

    private companion object {
        val referenceExtensions = setOf("anim", "animator", "prefab", "vfx", "cut", "kts", "json", "story")
    }
}
