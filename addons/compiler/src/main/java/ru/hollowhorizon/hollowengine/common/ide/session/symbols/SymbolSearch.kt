package ru.hollowhorizon.hollowengine.common.ide.session.symbols

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtFile
import ru.hollowhorizon.hollowengine.common.ide.session.KotlinDeclarationRendering
import ru.hollowhorizon.hollowengine.common.ide.session.ScriptingAnalyzerImpl
import ru.hollowhorizon.hollowengine.common.ide.session.completion.getKotlinDeclarationsFromIndex
import ru.hollowhorizon.hollowengine.common.ide.session.definition.DeclarationSources
import ru.hollowhorizon.hollowengine.common.ide.session.definition.definitionForSymbol
import ru.hollowhorizon.hollowengine.common.ide.session.index.JavaClassNameIndex
import ru.hollowhorizon.hollowengine.common.scripting.ide.DefinitionLocation
import ru.hollowhorizon.hollowengine.common.scripting.ide.SymbolKind
import ru.hollowhorizon.hollowengine.common.scripting.ide.SymbolMatch

/**
 * Classes from the class-file index and Kotlin top-level declarations from the declaration index, both
 * seen from [file], ranked by how closely their simple name matches the query.
 */
internal fun ScriptingAnalyzerImpl.searchSymbols(file: KtFile, query: String, limit: Int): List<SymbolMatch> {
    val pattern = SymbolQuery.parse(query) ?: return emptyList()
    return analyze(file) {
        val found = LinkedHashMap<String, RankedMatch>()
        fun offer(rank: Int, match: SymbolMatch, callable: KaCallableSymbol? = null) {
            val key = match.qualifiedName + match.signature
            val existing = found[key]
            if (existing == null || rank < existing.rank) found[key] = RankedMatch(rank, match, callable)
        }

        getKotlinDeclarationsFromIndex(file) { name -> pattern.rank(name) != null }.forEach { symbol ->
            val match = symbolMatch(symbol) ?: return@forEach
            if (!pattern.qualifies(match.qualifiedName)) return@forEach
            val rank = pattern.rank(match.qualifiedName.substringAfterLast('.')) ?: return@forEach
            offer(rank, match, symbol as? KaCallableSymbol)
        }

        JavaClassNameIndex.getInstance(project).classes({ name -> pattern.rank(name) != null }).forEach { javaClass ->
            if (javaClass.name.asString().first().isDigit() || !pattern.qualifies(javaClass.fqName)) return@forEach
            val rank = pattern.rank(javaClass.name) ?: return@forEach
            val kind = if (javaClass.isAnnotation) SymbolKind.ANNOTATION else SymbolKind.CLASS
            offer(rank, SymbolMatch(kind, javaClass.fqName))
        }

        // Source archives are only needed for the default values of results we actually return.
        found.values.sortedWith(
            compareBy<RankedMatch> { it.rank }
                .thenBy { originOrder(it.match.qualifiedName) }
                .thenBy { it.match.kind }
                .thenBy { it.match.qualifiedName.length }
                .thenBy { it.match.qualifiedName },
        ).take(limit).map { (_, match, callable) ->
            if (callable is KaFunctionSymbol && callable.valueParameters.any { it.hasDefaultValue }) {
                match.copy(signature = callable.render(KotlinDeclarationRendering.search(DeclarationSources(navigation))))
            } else match
        }
    }
}

/**
 * The declaration [qualifiedName] names: a class (nested ones spelled with dots), a member of one, or a
 * top-level function or property. Overloads resolve to the first one declared.
 */
internal fun ScriptingAnalyzerImpl.symbolSource(file: KtFile, qualifiedName: String): DefinitionLocation? {
    val fqName = runCatching { FqName(qualifiedName.trim()) }.getOrNull() ?: return null
    if (fqName.isRoot) return null
    val symbol = analyze(file) {
        findClassNamed(fqName)
            ?: findMember(fqName)
            ?: findTopLevelCallables(fqName.parent(), fqName.shortName()).firstOrNull()
    } ?: return null
    return definitionForSymbol(symbol)
}

private data class RankedMatch(val rank: Int, val match: SymbolMatch, val callable: KaCallableSymbol?)

/** Among equally close names, the game's and the engine's come first and the JDK's internals last. */
private fun originOrder(qualifiedName: String): Int = when {
    PREFERRED_PACKAGES.any(qualifiedName::startsWith) -> 0
    INTERNAL_PACKAGES.any(qualifiedName::startsWith) -> 2
    else -> 1
}

private val PREFERRED_PACKAGES = listOf("net.minecraft.", "com.mojang.", "ru.hollowhorizon.")
private val INTERNAL_PACKAGES = listOf("sun.", "com.sun.", "jdk.", "org.w3c.", "org.xml.", "javax.swing.", "java.awt.")

/** A query split into the simple name to match and the part of the qualifier it was written with. */
private class SymbolQuery(private val name: String, private val qualifier: String) {
    /** Lower is closer; null when [simpleName] does not match at all. */
    fun rank(simpleName: Name): Int? = rank(simpleName.asString())

    fun rank(simpleName: String): Int? = when {
        simpleName == name -> 0
        simpleName.equals(name, ignoreCase = true) -> 1
        simpleName.startsWith(name, ignoreCase = true) -> 2
        simpleName.contains(name, ignoreCase = true) -> 3
        else -> null
    }

    fun qualifies(qualifiedName: String): Boolean =
        qualifier.isEmpty() || qualifiedName.substringBeforeLast('.', "").contains(qualifier, ignoreCase = true)

    companion object {
        fun parse(query: String): SymbolQuery? {
            val trimmed = query.trim().trim('.')
            val name = trimmed.substringAfterLast('.')
            if (name.isEmpty()) return null
            return SymbolQuery(name, trimmed.substringBeforeLast('.', ""))
        }
    }
}

/** Null for what a script cannot reach: anything not public, and local or anonymous declarations. */
context(session: KaSession)
private fun symbolMatch(symbol: KaDeclarationSymbol): SymbolMatch? = with(session) {
    if (symbol.visibility != KaSymbolVisibility.PUBLIC) return null
    when (symbol) {
        is KaClassLikeSymbol -> SymbolMatch(SymbolKind.CLASS, symbol.classId?.asFqNameString() ?: return null)
        is KaCallableSymbol -> SymbolMatch(
            kind = if (symbol is KaFunctionSymbol) SymbolKind.FUNCTION else SymbolKind.PROPERTY,
            qualifiedName = symbol.callableId?.asSingleFqName()?.asString() ?: return null,
            signature = symbol.render(KotlinDeclarationRendering.search),
        )
        else -> null
    }
}

/** Tries every split of [fqName] into package and class, the longest package first. */
context(session: KaSession)
private fun findClassNamed(fqName: FqName): KaClassSymbol? = with(session) {
    val segments = fqName.pathSegments()
    for (packageSize in segments.size - 1 downTo 0) {
        val packageFqName = FqName.fromSegments(segments.take(packageSize).map(Name::asString))
        val relativeName = FqName.fromSegments(segments.drop(packageSize).map(Name::asString))
        findClass(ClassId(packageFqName, relativeName, isLocal = false))?.let { return it }
    }
    null
}

context(session: KaSession)
private fun findMember(fqName: FqName): KaDeclarationSymbol? = with(session) {
    val owner = findClassNamed(fqName.parent()) ?: return null
    val scope = owner.combinedDeclaredMemberScope
    scope.callables(fqName.shortName()).firstOrNull() ?: scope.classifiers(fqName.shortName()).firstOrNull()
}
