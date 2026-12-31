package ru.hollowhorizon.hollowengine.common.ide.session.insight

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiDocCommentOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.javadoc.PsiDocTag
import com.intellij.psi.javadoc.PsiInlineDocTag
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.kdoc.psi.impl.KDocLink
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import ru.hollowhorizon.hollowengine.common.ide.session.ProjectStructureProviderImpl
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources
import ru.hollowhorizon.hollowengine.common.ide.session.definition.LibraryDeclaration
import ru.hollowhorizon.hollowengine.common.ide.session.definition.developmentModuleName
import ru.hollowhorizon.hollowengine.common.scripting.ide.DefinitionLocation
import ru.hollowhorizon.hollowengine.common.scripting.ide.HoverOrigin
import ru.hollowhorizon.hollowengine.common.scripting.ide.SourceDocumentPath

/** A rendered Markdown fragment plus opaque destinations resolved at the documented declaration. */
internal data class DocumentationPresentation(
    val markdown: String,
    val links: Map<String, DefinitionLocation>,
)

internal class DocumentationSource(
    private val declaration: PsiElement,
    val comment: PsiElement?,
    private val attached: LibraryDeclaration? = null,
) {
    fun origin(definition: (PsiElement) -> DefinitionLocation?): HoverOrigin? {
        val file = declaration.containingFile ?: return null
        val packageName = when (file) {
            is KtFile -> file.packageFqName.asString()
            is PsiClassOwner -> file.packageName
            else -> return null
        }
        val binary = file.virtualFile?.extension == "class" || file.name.endsWith(".class")
        val target = if (binary) attached?.location else definition(declaration)
        val path = target?.path ?: file.name
        val archive = SourceDocumentPath.parse(path) as? SourceDocumentPath.ArchiveEntry
        val library = file.virtualFile?.path?.substringBefore("!/", "")?.takeIf { it.isNotEmpty() } ?: archive?.archive
        return HoverOrigin(
            packageName.takeIf { it.isNotBlank() }, path.fileName(), library?.fileName(), target,
            module = attached?.sourceRoot?.let(::developmentModuleName),
        )
    }

    private fun String.fileName() = substringAfterLast('/').substringAfterLast('\\')

    fun presentation(
        structure: ProjectStructureProviderImpl,
        definition: (PsiElement) -> DefinitionLocation?,
    ): DocumentationPresentation? {
        val comment = comment ?: return null
        val source = attached?.location ?: return comment.documentationPresentation(definition)
        val file = comment.containingFile
        return structure.withSourceContext(file) {
            comment.documentationPresentation { target ->
                if (target.containingFile == file) source.copy(offset = target.textOffset)
                else definition(target)
            }
        }
    }
}

internal fun DeclarationSources.documentationFor(element: PsiElement?): DocumentationSource? {
    if (element == null) return null
    val source = attachedDeclaration(element)
    if (source != null) return DocumentationSource(element, source.element.documentationComment(), source)
    return DocumentationSource(element, element.documentationComment())
}

private fun PsiElement.documentationComment(): PsiElement? {
    fun comment(owner: PsiElement?) = when (owner) {
        is KtDeclaration -> owner.docComment
        is PsiDocCommentOwner -> owner.docComment
        else -> null
    }
    return comment(this) ?: comment(navigationElement)
}

private fun PsiElement.documentationPresentation(
    definition: (PsiElement) -> DefinitionLocation?,
): DocumentationPresentation? {
    val comment = this
    val source = comment.text
    val base = comment.textRange.startOffset
    val links = linkedMapOf<String, DefinitionLocation>()
    val edits = ArrayList<Triple<Int, Int, String>>()

    fun target(element: PsiElement): DefinitionLocation? = try {
        val targets = element.references.flatMap { reference ->
            if (reference is PsiPolyVariantReference) reference.multiResolve(false)
                .filter { it.isValidResult }.mapNotNull { it.element }
            else listOfNotNull(reference.resolve())
        }.distinct()
        targets.singleOrNull()?.let(definition)
    } catch (cancelled: ProcessCanceledException) {
        throw cancelled
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        null
    }

    fun markdownLink(label: String, destination: DefinitionLocation): String {
        var index = links.size
        var token = "he-doc:$index"
        while (token in links || token in source) token = "he-doc:${++index}"
        links[token] = destination
        return "[${escapeLabel(label)}]($token)"
    }

    val kotlinLinks = PsiTreeUtil.collectElementsOfType(comment, KDocLink::class.java).sortedBy { it.textOffset }
    for ((index, link) in kotlinLinks.withIndex()) {
        val start = link.textRange.startOffset - base
        val end = link.textRange.endOffset - base
        val following = source.getOrNull(end)
        if (following == '(' || following == '[' || following == ':') continue
        if (source.lineSequence().any { line ->
                line.trimStart().removePrefix("*").trimStart().startsWith("[${link.getLinkText()}]:", ignoreCase = true)
            }) continue
        val name = PsiTreeUtil.findChildOfType(link, KDocName::class.java) ?: continue
        val destination = target(name) ?: continue
        val previous = kotlinLinks.getOrNull(index - 1)?.takeIf {
            it.textRange.endOffset - base == start && it.text.startsWith('[') && it.text.endsWith(']')
        }
        val labelStart = if (previous != null) previous.textRange.startOffset - base
            else if (source.getOrNull(start - 1) == ']') {
                source.lastIndexOf('[', start - 2).takeIf { candidate ->
                    candidate >= 0 && source.substring(candidate + 1, start - 1).none { it == '[' || it == ']' || it == '\n' } &&
                        source.getOrNull(candidate - 1) != '\\'
                }
            } else null
        val label = labelStart?.let { source.substring(it + 1, start - 1) } ?: link.getLinkText()
        edits += Triple(labelStart ?: start, end, markdownLink(label, destination))
    }

    for (tag in PsiTreeUtil.collectElementsOfType(comment, PsiInlineDocTag::class.java)) {
        val start = tag.textRange.startOffset - base
        val end = tag.textRange.endOffset - base
        val body = tag.text.removePrefix("{@${tag.name}").removeSuffix("}").trim()
        val replacement = when (tag.name) {
            "code" -> codeSpan(body)
            "literal" -> escapeLabel(body)
            "link", "linkplain" -> {
                val value = tag.valueElement
                val reference = value?.text.orEmpty()
                val label = body.removePrefix(reference).trim().ifEmpty { reference.ifEmpty { body } }
                val destination = value?.let(::target)
                if (destination != null) markdownLink(label, destination)
                else if (tag.name == "link") codeSpan(label) else escapeLabel(label)
            }
            else -> null
        }
        if (replacement != null) edits += Triple(start, end, replacement)
    }
    for (tag in PsiTreeUtil.collectElementsOfType(comment, PsiDocTag::class.java)) {
        if (tag is PsiInlineDocTag || tag.name !in setOf("see", "throws", "exception")) continue
        val value = tag.valueElement ?: continue
        val destination = target(value) ?: continue
        edits += Triple(value.textRange.startOffset - base, value.textRange.endOffset - base,
            markdownLink(value.text, destination))
    }
    val rendered = StringBuilder(source)
    for ((start, end, text) in edits.sortedByDescending { it.first }) {
        rendered.replace(start, end, text)
    }
    return normalizeDocumentationComment(rendered.toString())?.let {
        DocumentationPresentation(formatDocumentationTags(it), links)
    }
}

private fun escapeLabel(text: String): String = buildString {
    for (character in text) {
        if (character in "\\[]*_`~<>&") append('\\')
        append(character)
    }
}

private fun codeSpan(text: String): String {
    val maxTicks = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
    val fence = "`".repeat(maxTicks + 1)
    return "$fence $text $fence"
}
