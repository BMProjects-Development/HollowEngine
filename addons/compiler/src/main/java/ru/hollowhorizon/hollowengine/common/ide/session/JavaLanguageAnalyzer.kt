package ru.hollowhorizon.hollowengine.common.ide.session

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.util.PsiFormatUtil
import com.intellij.psi.util.PsiFormatUtilBase.*
import com.intellij.psi.util.PsiTreeUtil
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources
import ru.hollowhorizon.hollowengine.common.ide.session.definition.LibraryNavigation
import ru.hollowhorizon.hollowengine.common.ide.session.insight.documentationFor
import ru.hollowhorizon.hollowengine.common.ide.session.structure.javaEditorStructure
import ru.hollowhorizon.hollowengine.common.ide.session.structure.javaGutterTargets
import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType

/**
 * Java PSI resolves calls using their receiver and arguments, including constructors and generics.
 * [lock] is shared with the Kotlin analyzer: both build PSI in the same project.
 */
internal class JavaLanguageAnalyzer(
    private val project: Project,
    private val projectStructure: ProjectStructureProviderImpl,
    private val navigation: LibraryNavigation,
    private val lock: Any,
) : ScriptingAnalyzer {
    override fun forProject(project: ScriptAnalysisProject): ScriptingAnalyzer =
        JavaLanguageAnalyzer(this.project, projectStructure, navigation, lock)

    private var cachedName: String? = null
    private var cachedText: String? = null
    private var cachedFile: PsiJavaFile? = null

    private fun file(name: String, text: String): PsiJavaFile {
        if (cachedName == name && cachedText == text) return requireNotNull(cachedFile)
        val file =
            PsiFileFactory.getInstance(project).createFileFromText(name, JavaFileType.INSTANCE, text) as PsiJavaFile
        cachedFile?.let(projectStructure::removeModule)
        projectStructure.setLibraryContext(file)
        cachedName = name
        cachedText = text
        cachedFile = file
        return file
    }

    override fun definition(name: String, text: String, offset: Int): DefinitionLocation? = synchronized(lock) {
        val file = file(name, text)
        val element = file.referenceAt(offset)?.resolvedTarget() ?: return@synchronized null
        if (element.containingFile == file) {
            DefinitionLocation(name, element.nameOffset())
        } else navigation.definitionFor(element)
    }

    override fun structure(name: String, text: String): EditorStructure = synchronized(lock) {
        javaEditorStructure(file(name, text))
    }

    override fun gutterTargets(name: String, text: String, offset: Int): List<GutterNavigationTarget> =
        synchronized(lock) {
            javaGutterTargets(file(name, text), offset, navigation)
        }

    override fun documentText(path: String): String? = synchronized(lock) {
        (SourceDocumentPath.parse(path) as? SourceDocumentPath.Decompiled)?.let(navigation::decompiledText)
    }

    override fun hover(name: String, text: String, offset: Int): HoverInfo? = synchronized(lock) {
        val reference = file(name, text).referenceAt(offset) ?: return@synchronized null
        val target = reference.resolvedTarget() ?: return@synchronized null
        val range = reference.referenceNameElement?.textRange ?: reference.textRange
        val presentation = target.presentation()?.takeIf(String::isNotBlank) ?: return@synchronized null
        val source = DeclarationSources(navigation).documentationFor(target)
        val docs = source?.presentation(projectStructure, navigation::definitionFor)
        HoverInfo(range.startOffset, range.endOffset, presentation, documentation = docs?.markdown,
            documentationLinks = docs?.links.orEmpty(), origin = source?.origin(navigation::definitionFor))
    }

    override fun occurrences(name: String, text: String, offset: Int): List<OccurrenceRange> = synchronized(lock) {
        val file = file(name, text)
        val leaf = file.findElementAt(offset.coerceIn(0, (text.length - 1).coerceAtLeast(0)))
        val target = file.referenceAt(offset)?.resolvedTarget() ?: (leaf?.parent as? PsiNameIdentifierOwner)
        ?: return@synchronized emptyList()
        buildList {
            if (target.containingFile == file) {
                (target as? PsiNameIdentifierOwner)?.nameIdentifier?.textRange?.let {
                    add(
                        OccurrenceRange(
                            it.startOffset,
                            it.endOffset
                        )
                    )
                }
            }
            PsiTreeUtil.collectElementsOfType(file, PsiJavaCodeReferenceElement::class.java).forEach { reference ->
                if (reference.resolvedTarget() == target) reference.referenceNameElement?.textRange?.let {
                    add(OccurrenceRange(it.startOffset, it.endOffset))
                }
            }
        }.distinct()
    }

    override fun highlight(name: String, text: String, offset: Int): List<TextLine> = synchronized(lock) {
        val file = file(name, text)
        var position = 0
        JavaScriptingAnalyzer.highlight(name, text, offset).map { line ->
            val spans = line.spans.map { (part, style) ->
                val leaf = file.findElementAt(position)
                position += part.length
                val identifier = leaf as? PsiIdentifier
                val target = (identifier?.parent as? PsiJavaCodeReferenceElement)?.resolve()
                    ?: (identifier?.parent as? PsiNameIdentifierOwner)
                part to (target?.tokenType()?.let { style.copy(color = it) } ?: style)
            }
            position++
            TextLine(spans, line.hints)
        }
    }

    override fun diagnostic(name: String, text: String): List<Diagnostic> = synchronized(lock) {
        PsiTreeUtil.collectElementsOfType(file(name, text), PsiErrorElement::class.java).map { error ->
            Diagnostic(
                Range(Position.at(text, error.textRange.startOffset), Position.at(text, error.textRange.endOffset)),
                Severity.ERROR,
                error.errorDescription
            )
        }
    }

    private fun PsiJavaFile.referenceAt(offset: Int): PsiJavaCodeReferenceElement? {
        return sequenceOf(offset, offset - 1).filter { it in 0 until textLength }.mapNotNull(::findElementAt)
            .flatMap { generateSequence(it) { element -> element.parent } }
            .filterIsInstance<PsiJavaCodeReferenceElement>().firstOrNull { reference ->
                reference.referenceNameElement?.textRange?.let { offset in it.startOffset..it.endOffset } == true
            }
    }
}

private fun PsiJavaCodeReferenceElement.resolvedTarget(): PsiElement? {
    val creation = generateSequence(parent) { it.parent }.filterIsInstance<PsiNewExpression>().firstOrNull()
    if (creation?.classReference == this) creation.resolveConstructor()?.let { return it }
    return resolve()
}

private fun PsiElement.nameOffset(): Int =
    (this as? PsiNameIdentifierOwner)?.nameIdentifier?.textRange?.startOffset ?: textRange.startOffset

private fun PsiElement.tokenType(): TokenType? = when (this) {
    is PsiClass -> when {
        isAnnotationType -> TokenType.ANNOTATION; isEnum -> TokenType.ENUM; isInterface -> TokenType.INTERFACE; else -> TokenType.CLASS
    }

    is PsiMethod -> if (isConstructor) TokenType.CLASS else TokenType.METHOD
    is PsiField -> TokenType.FIELD
    is PsiParameter -> TokenType.PARAMETER
    is PsiVariable -> TokenType.VARIABLE
    else -> null
}

private fun PsiElement.presentation(): String? = when (this) {
    is PsiMethod -> PsiFormatUtil.formatMethod(
        this, PsiSubstitutor.EMPTY,
        SHOW_TYPE or SHOW_NAME or SHOW_CONTAINING_CLASS or SHOW_FQ_NAME or SHOW_PARAMETERS,
        SHOW_TYPE or SHOW_NAME, parameterList.parametersCount,
    )
    is PsiClass -> PsiFormatUtil.formatClass(this, SHOW_NAME or SHOW_FQ_NAME)
    is PsiVariable -> PsiFormatUtil.formatVariable(this, SHOW_TYPE or SHOW_NAME, PsiSubstitutor.EMPTY)
    is PsiPackage -> qualifiedName
    is PsiNamedElement -> name
    else -> text
}
