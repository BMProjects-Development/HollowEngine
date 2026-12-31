package ru.hollowhorizon.hollowengine.addons.narrative.story

import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/** An explicitly selected provider's party stories, or null if no party is available. */
fun ServerPlayer.teamStories(provider: TeamProvider): StoryRuns? = StoryOwners.team(this, provider)

/**
 * A story intended to follow one provider. While the provider confirms the player has no party,
 * the player gets a personal run marked for that provider. Joining that provider's party stops
 * only these marked personal runs, not ordinary personal stories or stories for another provider.
 * Returns null if the provider is unavailable (not evidence of a solo player).
 */
fun ServerPlayer.launchTeamStory(provider: TeamProvider, key: String, block: @State suspend () -> Unit): StoryHandle<Unit>? =
    StoryOwners.launchTeamStory(this, provider, key, block)

/**
 * Starts a branch for one member of the current team. Its name is qualified by the member UUID, so
 * two players may use the same local name. Nested ordinary async branches inherit this member.
 * The branch (and its temporary effects) ends when that member leaves, even while offline.
 */
suspend fun <T> asyncFor(member: UUID, name: String, block: @State suspend () -> T): StoryHandle<T> {
    require(name.isNotBlank() && '/' !in name) { "A branch name must be non-blank and contain no '/'" }
    val run = currentRun("asyncFor")
    val lambda = block.asStage("asyncFor")
    return StoryHandle(run.branch("$member:$name", lambda, member), lambda.result)
}
