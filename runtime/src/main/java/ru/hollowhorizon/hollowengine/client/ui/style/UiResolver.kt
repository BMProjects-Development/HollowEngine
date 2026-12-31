package ru.hollowhorizon.hollowengine.client.ui.style

import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiAnchorPlan
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollbarThumbType
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollbarType
import ru.hollowhorizon.hollowengine.common.utils.Color

class UiModifierResolver(
    private val theme: CompiledHss? = null,
    private val stylesheet: CompiledHss? = null,
    private val transitions: UiTransitionState = UiTransitionState(),
    private val animations: UiAnimationState = UiAnimationState(),
) {
    /** Whether the last [resolve] found the whole tree as it was left. */
    var lastResolveReused = false
        private set

    /** The nodes of the last pass that want to hear from layout: a callback, or a scroll handle to fill in. */
    internal var observedNodes: List<UiNode> = emptyList()
        private set

    private val resolveStack = StyleResolveStack()
    private val stylesheetReferences = ArrayList<UiStylesheetReference>()
    private val matchedRulesScratch = ArrayList<StyleRule>()
    private var treeCache: TreeCacheEntry? = null
    private var nextScopeId = 1L
    private val rootScope = StyleScope(
        stylesheets = emptyList(),
        keyframes = buildMap {
            theme?.keyframes?.let(::putAll)
            stylesheet?.keyframes?.let(::putAll)
        },
        id = 0L,
        statefulAncestors = theme?.statefulAncestors.orEmpty() + stylesheet?.statefulAncestors.orEmpty(),
    )

    fun resolve(
        root: UiNode,
        nowMillis: Long = 0L,
        animate: Boolean = true,
        profile: UiProfileFrame? = null,
    ): List<UiNode> {
        if (profile != null) profile.stylePasses++
        val stylesheetRevision = stylesheetRevision()
        val treeKey = TreeCacheKey(
            root = root,
            subtreeLayoutRevision = root.layoutState.subtreeLayoutRevision,
            subtreeDrawRevision = root.layoutState.subtreeDrawRevision,
            subtreeInputRevision = root.layoutState.subtreeInputRevision,
            stylesheetRevision = stylesheetRevision,
            animate = animate,
        )
        val previousTreeCache = treeCache
        previousTreeCache?.takeIf { it.key == treeKey && !it.requiresRefresh }?.let {
            if (profile != null) {
                profile.styleVisitedNodes += it.nodes.size
                profile.styleCacheHits += it.nodes.size
            }
            lastResolveReused = true
            return it.nodes
        }
        lastResolveReused = false
        val stylesheetChanged = previousTreeCache != null &&
                previousTreeCache.key.stylesheetRevision != stylesheetRevision
        transitions.beginResolve()
        val nodes = ArrayList<UiNode>(treeCache?.nodes?.size ?: 64)
        val requiresRefresh = resolveNodes(root, nowMillis, animate, nodes, profile, stylesheetChanged)
        return nodes.also {
            treeCache = TreeCacheEntry(
                key = treeKey.copy(
                    subtreeLayoutRevision = root.layoutState.subtreeLayoutRevision,
                    subtreeDrawRevision = root.layoutState.subtreeDrawRevision,
                    subtreeInputRevision = root.layoutState.subtreeInputRevision,
                    stylesheetRevision = stylesheetRevision(),
                ),
                nodes = nodes,
                requiresRefresh = animate && (transitions.activeDuringResolve || requiresRefresh),
            )
        }
    }

    private fun resolveNodes(
        root: UiNode,
        nowMillis: Long,
        animate: Boolean,
        nodes: MutableList<UiNode>,
        profile: UiProfileFrame?,
        stylesheetChanged: Boolean,
    ): Boolean {
        var requiresRefresh = false
        var hasAnchors = false
        val plan = root.layoutState.anchorPlan
        val observed = ArrayList<UiNode>()
        stylesheetReferences.clear()
        val stack = resolveStack
        stack.clear()
        stack.push(root, parent = null, scope = rootScope, ancestorRevision = 0L)
        while (stack.isNotEmpty()) {
            stack.pop()
            val node = stack.currentNode
            if (profile != null) profile.styleVisitedNodes++
            val parent = stack.currentParent
            val inheritedScope = stack.currentScope
            val ancestorRevision = stack.currentAncestorRevision
            val layoutState = node.layoutState
            val state = stateFor(node)
            val flattened = flattenedModifiers(state, node, layoutState.drawRevision)
            val modifiers = flattened.modifiers
            flattened.imports.forEach { stylesheetReferences += it.reference }
            val scopedScope = scopedStyleScope(state, inheritedScope, flattened.imports)
            val resolved = resolveBaseStyle(
                state,
                node,
                parent,
                scopedScope,
                modifiers,
                ancestorRevision,
                layoutState.drawRevision,
                profile,
                stylesheetChanged,
            )
            val transitioned =
                if (animate) transitions.apply(state.motion, resolved.snapshot, nowMillis) else resolved.snapshot
            val finalStyle = if (animate) {
                animations.apply(state.motion, transitioned, scopedScope.keyframes, nowMillis)
            } else {
                transitioned
            }
            nodes += node
            if (resolved.observed) observed += node
            val anchor = finalStyle[UiProps.Anchor]
            if (anchor != null) hasAnchors = true
            if (plan != null && node.resolvedSnapshot !== finalStyle) {
                val old = node.resolvedSnapshot[UiProps.Anchor]
                if ((old == null) != (anchor == null) || old?.dependencyId != anchor?.dependencyId) plan.invalidate()
            }
            node.resolvedModifiers = resolved.modifiers.flat
            node.resolvedSnapshot = finalStyle
            // Fingerprint the transitioned + animated style, not the base: an animation on a
            // layout prop (size/padding/transform) must bump the layout revision so the frame rebuilds
            // it, while a draw-only animation (color/opacity) leaves the fingerprint and the layout untouched.
            val needsLayer = finalStyle.opacity > 0f &&
                (finalStyle.filter.requiresLayer || finalStyle.opacity < 1f && node.children.isNotEmpty())
            node.layoutState.updateResolvedLayoutFingerprint(31 * finalStyle.layoutFingerprint() + needsLayer.hashCode())
            val modifierRefresh = animations.isRunning(state.motion, finalStyle, nowMillis)
            if (!requiresRefresh && modifierRefresh) requiresRefresh = true
            if (profile != null && modifierRefresh) profile.animatedNodes++
            val descendantRevision = maxOf(
                ancestorRevision,
                selectorRevision(state, node, scopedScope, modifiers, layoutState.drawRevision),
            )
            for (index in node.children.indices.reversed()) {
                stack.push(node.children[index], finalStyle, scopedScope, descendantRevision)
            }
        }
        observedNodes = observed
        root.layoutState.anchorPlan = when {
            !hasAnchors -> null
            plan == null || plan.invalid -> UiAnchorPlan(nodes)
            else -> plan
        }
        return requiresRefresh
    }

    private fun stateFor(node: UiNode): NodeResolveState {
        val existing = node.layoutState.styleResolverState as? NodeResolveState
        if (existing != null && existing.owner === this) return existing
        return NodeResolveState(this).also { node.layoutState.styleResolverState = it }
    }

    /**
     * What the selectors of the nodes below [node] can see of it. The states count only as far as some selector asks an
     * ancestor like this one for them: otherwise the pointer entering a panel would restyle all that is inside it.
     */
    private fun selectorRevision(
        state: NodeResolveState,
        node: UiNode,
        scope: StyleScope,
        modifiers: List<Modifier>,
        drawRevision: Long,
    ): Long {
        val cached = state.selectorEntry
        if (cached?.drawRevision == drawRevision) return cached.revision
        val signature = SelectorSignature(
            node.tags.toSet(),
            node.attributes.toMap(),
            modifiers.filterIsInstance<AttributeModifier>(),
            visibleStates(node, scope),
        )
        val revision = cached?.takeIf { it.signature == signature }?.revision ?: drawRevision
        state.selectorEntry = SelectorEntry(signature, drawRevision, revision)
        return revision
    }

    private fun visibleStates(node: UiNode, scope: StyleScope): Set<UiState> {
        var asked: HashSet<UiState>? = null
        for (selector in scope.statefulAncestors) {
            if (!selector.matchesIgnoringStates(node)) continue
            (asked ?: HashSet<UiState>().also { asked = it }) += selector.states
        }
        val states = asked ?: return emptySet()
        return node.effectiveStates().filterTo(HashSet()) { it in states }
    }

    private fun flattenedModifiers(
        state: NodeResolveState,
        node: UiNode,
        drawRevision: Long,
    ): ModifierCacheEntry {
        // Modifier/tags/state/attribute collections invalidate drawRevision. layoutRevision also
        // changes for every frame of a layout animation, so using it here would defeat this cache.
        state.modifierEntry?.takeIf { it.drawRevision == drawRevision }?.let { return it }
        return ModifierCacheEntry(drawRevision, node.modifiers.flattenModifiers()).also { state.modifierEntry = it }
    }

    /** Resource revisions are sampled every frame, so that a reload of a sheet invalidates the tree immediately. */
    private fun stylesheetRevision(): Long {
        var revision = 1L
        for (reference in stylesheetReferences) revision = revision * 31L + reference.revision()
        return revision
    }

    /**
     * Splits the styling that applies to [node] into two layers:
     *  - the base layer (theme defaults, non-state stylesheet rules, node modifiers,
     *    attribute modifiers) that cascades last-wins;
     *  - the currently-active state rules (`:hover`, `:selected`, custom), kept as separate
     *    patches so the resolver can stack their effects with each other before overlaying
     *    them onto the base.
     * [flat] preserves the original order for node.resolvedModifiers (event/draw dispatch).
     */
    private fun resolveModifiers(
        node: UiNode,
        scope: StyleScope,
        nodeModifiers: List<Modifier>,
        profile: UiProfileFrame?,
    ): ResolvedModifiers {
        val baseRuleModifiers = ArrayList<Modifier>()
        theme?.let {
            val themeRules = ArrayList<RankedRule>()
            collectMatchedRules(it, 0, node, StyleOrigin.THEME_DEFAULTS, themeRules, stateSink = null, profile)
            appendInCascadeOrder(themeRules, baseRuleModifiers)
        }
        val baseRules = ArrayList<RankedRule>()
        val stateRules = ArrayList<RankedRule>()
        var sheetRank = 0
        stylesheet?.let {
            collectMatchedRules(it, sheetRank++, node, StyleOrigin.STYLESHEET, baseRules, stateRules, profile)
        }
        for (scoped in scope.stylesheets) {
            collectMatchedRules(scoped, sheetRank++, node, StyleOrigin.STYLESHEET, baseRules, stateRules, profile)
        }
        appendInCascadeOrder(baseRules, baseRuleModifiers)

        if (stateRules.size > 1) stateRules.sortWith(RankedRuleComparator)
        val orderedStateRules = stateRules.map { it.rule }

        val attributeModifiers = attributeModifiers(node)
        val baseModifiers =
            ArrayList<Modifier>(baseRuleModifiers.size + nodeModifiers.size + attributeModifiers.size)
        baseModifiers += baseRuleModifiers
        baseModifiers += nodeModifiers
        baseModifiers += attributeModifiers

        // Flat list keeps the historical dispatch order (base rules, then state rules, then
        // node/attribute modifiers).
        val flat =
            ArrayList<Modifier>(baseRuleModifiers.size + orderedStateRules.size + nodeModifiers.size + attributeModifiers.size)
        flat += baseRuleModifiers
        orderedStateRules.forEach { flat += it.patch.modifiers() }
        flat += nodeModifiers
        flat += attributeModifiers

        return ResolvedModifiers(
            flat = flat,
            baseModifiers = baseModifiers,
            stateRulePatches = orderedStateRules.map { it.patch.compiledPatch },
        )
    }

    private fun appendInCascadeOrder(rules: ArrayList<RankedRule>, sink: MutableList<Modifier>) {
        if (rules.size > 1) rules.sortWith(RankedRuleComparator)
        for (ranked in rules) sink += ranked.rule.patch.modifiers()
    }

    private fun collectMatchedRules(
        hss: CompiledHss,
        sheetRank: Int,
        node: UiNode,
        baseOrigin: StyleOrigin,
        baseSink: MutableList<RankedRule>,
        stateSink: MutableList<RankedRule>?,
        profile: UiProfileFrame?,
    ) {
        val matched = matchedRulesScratch
        matched.clear()
        val checks = if (profile == null) {
            hss.matchingInto(node, matched)
            0
        } else {
            hss.matchingIntoProfiled(node, matched)
        }
        if (profile != null) {
            profile.selectorChecks += checks
            profile.matchedRules += matched.size
        }
        if (matched.isEmpty()) return
        for (rule in matched) {
            when (rule.origin) {
                baseOrigin -> baseSink += RankedRule(rule, sheetRank)
                StyleOrigin.STATE_STYLESHEET -> stateSink?.add(RankedRule(rule, sheetRank))
                else -> Unit
            }
        }
        matched.clear()
    }

    private fun scopedStyleScope(
        state: NodeResolveState,
        inheritedScope: StyleScope,
        imports: List<StyleImportModifier>,
    ): StyleScope {
        if (imports.isEmpty()) return inheritedScope
        state.scopeEntry?.takeIf { it.matches(inheritedScope.id, imports) }?.let { return it.scope }
        val snapshots = imports.map { StyleImportSnapshot(it.reference, it.reference.revision()) }
        val key = ScopeCacheKey(inheritedScope.id, snapshots)
        val stylesheets = ArrayList<CompiledHss>(inheritedScope.stylesheets.size + imports.size)
        stylesheets += inheritedScope.stylesheets
        val keyframes = LinkedHashMap(inheritedScope.keyframes)
        val statefulAncestors = LinkedHashSet(inheritedScope.statefulAncestors)
        imports.forEach { modifier ->
            val stylesheet = modifier.reference.resolve()
            stylesheets += stylesheet
            keyframes.putAll(stylesheet.keyframes)
            statefulAncestors += stylesheet.statefulAncestors
        }
        return StyleScope(stylesheets, keyframes, nextScopeId++, statefulAncestors.toList()).also { scope ->
            state.scopeEntry = ScopeCacheEntry(key, scope)
        }
    }

    private fun resolveBaseStyle(
        state: NodeResolveState,
        node: UiNode,
        parent: UiComputedStyle?,
        scope: StyleScope,
        modifiers: List<Modifier>,
        ancestorRevision: Long,
        drawRevision: Long,
        profile: UiProfileFrame?,
        stylesheetChanged: Boolean,
    ): ResolvedNodeStyle {
        val cached = state.styleEntry
        cached?.takeIf {
            it.key.matches(
                scope.id,
                parent,
                ancestorRevision,
                drawRevision,
            )
        }?.let {
            if (profile != null) profile.styleCacheHits++
            return it.resolved
        }
        if (profile != null) {
            profile.styleRecomputedNodes++
            when {
                stylesheetChanged -> profile.styleMissStylesheet++
                cached == null -> profile.styleMissUncached++
                cached.key.scopeId != scope.id -> profile.styleMissScope++
                cached.key.drawRevision != drawRevision -> profile.styleMissNodeRevision++
                cached.key.ancestorRevision != ancestorRevision -> profile.styleMissAncestor++
                else -> profile.styleMissParent++
            }
        }
        val key = StyleCacheKey(
            scopeId = scope.id,
            parent = parent,
            ancestorRevision = ancestorRevision,
            drawRevision = drawRevision,
        )
        val resolved = resolveModifiers(node, scope, modifiers, profile)
        val mutable = engineDefaults(node)
        mutable.merge(resolved.baseModifiers.toStylePatch())
        if (resolved.stateRulePatches.isNotEmpty()) {
            // Active states stack with each other, then overlay the base (base never stacks).
            val combinedStates = UiStylePatch()
            resolved.stateRulePatches.forEach { combinedStates.combineWith(it) }
            mutable.merge(combinedStates)
        }
        return ResolvedNodeStyle(resolved, mutable.resolve(parent)).also { style ->
            state.styleEntry = StyleCacheEntry(key, style)
        }
    }

    private fun attributeModifiers(node: UiNode): List<Modifier> {
        if (node.attributes.isEmpty()) return emptyList()
        return node.attributes.mapNotNull { (name, value) -> compileStyleModifier(name, value) }
    }

    private fun engineDefaults(node: UiNode): UiStylePatch {
        val style = UiStylePatch()
        style.transitions = DefaultTransformTransitions
        when (node.type) {
            UiTextType -> {
                style.foreground = Color.WHITE
                style.size = UiSize(UiLength.Auto, UiLength.Auto)
                style.minSize = UiSize(0.px, 0.px)
            }

            UiImageType,
            UiItemType,
            UiEntityType,
                -> {
                style.size = UiSize(16.px, 16.px)
            }

            UiScrollbarType -> {
                style.background = UiPaint.Color(Color(0f, 0f, 0f, 0.42f))
                style.borderRadius = 3.5f
            }

            UiScrollbarThumbType -> {
                style.background = UiPaint.Color(Color(0.78f, 0.84f, 0.94f, 0.9f))
                style.borderRadius = 3.5f
                style.clickable = true
                style.draggable = true
                style.hoverable = true
            }
        }
        return style
    }

    companion object {
        private val DefaultTransformTransitions = listOf(
            UiTransition("translate", 200L, TransitionEasing.EASE_OUT),
            UiTransition("rotate", 200L, TransitionEasing.EASE_OUT),
            UiTransition("scale", 200L, TransitionEasing.EASE_OUT),
            UiTransition("perspective", 200L, TransitionEasing.EASE_OUT),
        )

        private val RankedRuleComparator =
            compareBy<RankedRule> { it.rule.selector.specificity }.thenBy { it.sheetRank }.thenBy { it.rule.order }
    }
}

private class RankedRule(val rule: StyleRule, val sheetRank: Int)

private class NodeResolveState(val owner: UiModifierResolver) {
    var modifierEntry: ModifierCacheEntry? = null
    var scopeEntry: ScopeCacheEntry? = null
    var styleEntry: StyleCacheEntry? = null
    var selectorEntry: SelectorEntry? = null
    val motion = UiNodeMotionState()
}

private data class SelectorSignature(
    val tags: Set<String>,
    val attributes: Map<String, String>,
    val attributeModifiers: List<AttributeModifier>,
    val states: Set<UiState>,
)

private class SelectorEntry(
    val signature: SelectorSignature,
    val drawRevision: Long,
    val revision: Long,
)

private class ResolvedModifiers(
    val flat: List<Modifier>,
    val baseModifiers: List<Modifier>,
    val stateRulePatches: List<UiStylePatch>,
)

private class ResolvedNodeStyle(
    val modifiers: ResolvedModifiers,
    val snapshot: UiComputedStyle,
) {
    val observed = snapshot.scroll != null || modifiers.flat.any { it.reportsLayout() }
}

private data class StyleScope(
    val stylesheets: List<CompiledHss>,
    val keyframes: Map<String, UiKeyframes>,
    val id: Long,
    val statefulAncestors: List<HssSelector>,
)

private data class StyleImportSnapshot(
    val reference: UiStylesheetReference,
    val revision: Long,
)

private data class ScopeCacheKey(
    val inheritedScopeId: Long,
    val imports: List<StyleImportSnapshot>,
)

private data class ScopeCacheEntry(
    val key: ScopeCacheKey,
    val scope: StyleScope,
) {
    fun matches(inheritedScopeId: Long, imports: List<StyleImportModifier>): Boolean {
        if (key.inheritedScopeId != inheritedScopeId || key.imports.size != imports.size) return false
        for (index in imports.indices) {
            val snapshot = key.imports[index]
            val reference = imports[index].reference
            if (snapshot.reference != reference || snapshot.revision != reference.revision()) return false
        }
        return true
    }
}

private class StyleCacheKey(
    val scopeId: Long,
    val parent: UiComputedStyle?,
    val ancestorRevision: Long,
    val drawRevision: Long,
) {
    fun matches(
        scopeId: Long,
        parent: UiComputedStyle?,
        ancestorRevision: Long,
        drawRevision: Long,
    ): Boolean {
        if (this.scopeId != scopeId ||
            this.ancestorRevision != ancestorRevision ||
            this.drawRevision != drawRevision
        ) {
            return false
        }
        val cachedParent = this.parent
        if (cachedParent === parent) return true
        if (cachedParent == null || parent == null) return false
        return cachedParent.inheritedValuesEqual(parent)
    }
}

private data class StyleCacheEntry(
    val key: StyleCacheKey,
    val resolved: ResolvedNodeStyle,
)

private class ModifierCacheEntry(
    val drawRevision: Long,
    val modifiers: List<Modifier>,
) {
    val imports: List<StyleImportModifier> = modifiers.filterIsInstance<StyleImportModifier>()
}

private class StyleResolveStack(initialCapacity: Int = 64) {
    private var nodes = arrayOfNulls<UiNode>(initialCapacity)
    private var parents = arrayOfNulls<UiComputedStyle>(initialCapacity)
    private var scopes = arrayOfNulls<StyleScope>(initialCapacity)
    private var ancestorRevisions = LongArray(initialCapacity)
    private var size = 0

    lateinit var currentNode: UiNode
        private set
    var currentParent: UiComputedStyle? = null
        private set
    lateinit var currentScope: StyleScope
        private set
    var currentAncestorRevision: Long = 0L
        private set

    fun isNotEmpty(): Boolean = size > 0

    fun clear() {
        for (index in 0 until size) {
            nodes[index] = null
            parents[index] = null
            scopes[index] = null
        }
        size = 0
    }

    fun push(node: UiNode, parent: UiComputedStyle?, scope: StyleScope, ancestorRevision: Long) {
        ensureCapacity(size + 1)
        nodes[size] = node
        parents[size] = parent
        scopes[size] = scope
        ancestorRevisions[size] = ancestorRevision
        size++
    }

    fun pop() {
        val index = --size
        currentNode = nodes[index]!!
        currentParent = parents[index]
        currentScope = scopes[index]!!
        currentAncestorRevision = ancestorRevisions[index]
        nodes[index] = null
        parents[index] = null
        scopes[index] = null
    }

    private fun ensureCapacity(required: Int) {
        if (required <= nodes.size) return
        val next = maxOf(required, nodes.size * 2)
        nodes = nodes.copyOf(next)
        parents = parents.copyOf(next)
        scopes = scopes.copyOf(next)
        ancestorRevisions = ancestorRevisions.copyOf(next)
    }
}

private data class TreeCacheKey(
    val root: UiNode,
    val subtreeLayoutRevision: Long,
    val subtreeDrawRevision: Long,
    val subtreeInputRevision: Long,
    val stylesheetRevision: Long,
    val animate: Boolean,
)

private data class TreeCacheEntry(
    val key: TreeCacheKey,
    val nodes: List<UiNode>,
    val requiresRefresh: Boolean,
)

