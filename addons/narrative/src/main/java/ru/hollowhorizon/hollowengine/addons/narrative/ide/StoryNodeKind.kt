package ru.hollowhorizon.hollowengine.addons.narrative.ide

import ru.hollowhorizon.hollowengine.addons.narrative.generated.Assets.HollowengineNarrative.Textures.Gui.Icons.Story as StoryIcons
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang.Hollowengine.Gui.Ide.Story.Kind as StoryKindLang
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNode
import ru.hollowhorizon.hollowengine.addons.narrative.graph.resolved
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryActionFunctions
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color

/**
 * What a node of a story is called and how it is painted: [tag] is its style, [color] that of its title bar and of its
 * icon in the menus, unless its category gives it one.
 */
internal enum class StoryNodeKind(val tag: String, val icon: String, titleKey: String, color: Int) {
    PHRASE("phrase", StoryIcons.PHRASE_ID, StoryKindLang.PHRASE, 0x3B8950),
    WAIT("wait", StoryIcons.WAIT_ID, StoryKindLang.WAIT, 0x3E86C4),
    CHOICE("choice", StoryIcons.CHOICE_ID, StoryKindLang.CHOICE, 0xBF8246),
    CONDITION("condition", StoryIcons.CONDITION_ID, StoryKindLang.CONDITION, 0x7A5FB5),
    START("start", StoryIcons.LABEL_ID, StoryKindLang.START, 0xCF5E54),
    FUNCTION("block", StoryIcons.BLOCK_ID, StoryKindLang.FUNCTION, 0x2B8A9E),
    PARAMETERS("start", StoryIcons.LABEL_ID, StoryKindLang.PARAMETERS, 0x2B8A9E),
    RETURN("start", StoryIcons.LABEL_ID, StoryKindLang.RETURN, 0x2B8A9E),
    SIGNAL("command", StoryIcons.COMMAND_ID, StoryKindLang.SIGNAL, 0x2B8A9E),
    INVOKE("command", StoryIcons.COMMAND_ID, StoryKindLang.INVOKE, 0x2B8A9E),
    SET("command", StoryIcons.COMMAND_ID, StoryKindLang.SET, 0x4C5566),
    CODE("block", StoryIcons.BLOCK_ID, StoryKindLang.CODE, 0x5F59B1),
    VALUE("pure", StoryIcons.BLOCK_ID, StoryKindLang.EXPRESSION, 0x2F7D80),
    LOOP("block", StoryIcons.BLOCK_ID, StoryKindLang.LOOP, 0x5F59B1),
    BLOCK("block", StoryIcons.BLOCK_ID, StoryKindLang.BLOCK, 0x5F59B1),
    COMMAND("command", StoryIcons.COMMAND_ID, StoryKindLang.COMMAND, 0x4C5566);

    val color = Color.fromArgb(0xFF shl 24 or color)
    val title: String by lazy { titleKey.lang }

    companion object {
        private const val WAIT_ACTION = "hollowengine-narrative:wait"

        fun of(node: StoryNode): StoryNodeKind = when (node) {
            is StoryNode.Start -> START
            is StoryNode.Function -> FUNCTION
            is StoryNode.Parameters -> PARAMETERS
            is StoryNode.Return -> RETURN
            is StoryNode.Signal -> SIGNAL
            is StoryNode.Invoke -> INVOKE
            is StoryNode.Say -> PHRASE
            is StoryNode.Choose -> CHOICE
            is StoryNode.Branch -> CONDITION
            is StoryNode.Assign -> SET
            is StoryNode.Code -> CODE
            is StoryNode.Expression, is StoryNode.Pure, is StoryNode.Reroute -> VALUE
            is StoryNode.Loop -> LOOP
            is StoryNode.Call -> when {
                StoryActionFunctions.resolved(node).block -> BLOCK
                node.action == WAIT_ACTION -> WAIT
                else -> COMMAND
            }
        }
    }
}
