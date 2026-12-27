package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TeamStoriesTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val team = StoryTeamId("fixture", UUID.randomUUID())

    private inner class Owner(override val available: Boolean = false, override val members: Set<UUID> = setOf(a, b)) : StoryOwner {
        override val scope = CoroutineScope(Dispatchers.Unconfined)
        override val server: MinecraftServer get() = error("no live server needed by this lifecycle test")
        override val entity: Entity? get() = null
        override val team: StoryTeamId get() = this@TeamStoriesTest.team
    }

    private fun branch(member: UUID? = null, children: Map<String, CompoundTag> = emptyMap()) = CompoundTag().apply {
        member?.let { putUUID("teamMember", it) }
        put("children", CompoundTag().also { tag -> children.forEach { (key, value) -> tag.put(key, value) } })
    }

    @Test
    fun `offline member departure stops their restored branches only then disband stops all`() {
        val runs = StoryRuns(Owner())
        val saved = CompoundTag().apply {
            put("quest", branch(children = mapOf(
                "alice" to branch(a),
                "bob" to branch(b, mapOf("nested" to branch())),
                "shared" to branch()
            )))
        }
        runs.loadSuspended(saved)
        val root = assertNotNull(runs.find("quest"))
        val alice = root.children.getValue("alice")
        val bob = root.children.getValue("bob")
        val nested = bob.children.getValue("nested")
        val shared = root.children.getValue("shared")
        assertEquals(b, nested.member, "ordinary nested branches inherit the member")
        val roundtrip = StoryRun.load(runs, "quest", null, root.saveTree())
        assertEquals(b, roundtrip.children.getValue("bob").children.getValue("nested").member)

        runs.cancelMember(b)
        assertEquals(StoryRun.Status.STOPPED, bob.state)
        assertEquals(StoryRun.Status.STOPPED, nested.state)
        assertEquals(StoryRun.Status.SLEEPING, alice.state)
        assertEquals(StoryRun.Status.SLEEPING, shared.state)
        assertEquals(StoryRun.Status.SLEEPING, root.state)
        runs.cancelMember(b)
        assertEquals(StoryRun.Status.STOPPED, bob.state)

        runs.stopTeam()
        assertTrue(runs.keys.isEmpty())
        assertTrue(listOf(root, alice, bob, nested, shared).all { it.state == StoryRun.Status.STOPPED })
        runs.stopTeam()
        assertTrue(runs.keys.isEmpty())
    }

    @Test
    fun `a restored member branch cannot wake after the owner has reconciled a kick`() {
        val runs = StoryRuns(Owner(available = true, members = setOf(a)))
        runs.loadSuspended(CompoundTag().apply { put("quest", branch(children = mapOf(
            "alice" to branch(a), "bob" to branch(b, mapOf("nested" to branch()))
        ))) })
        val root = assertNotNull(runs.find("quest"))
        val bob = root.children.getValue("bob")
        bob.start()
        assertEquals(StoryRun.Status.STOPPED, bob.state)
        assertEquals(StoryRun.Status.STOPPED, bob.children.getValue("nested").state)
        assertEquals(StoryRun.Status.SLEEPING, root.children.getValue("alice").state)
        assertTrue(runs.stop("quest"))
        assertEquals(StoryRun.Status.STOPPED, root.children.getValue("alice").state, "author stop also ends sleeping descendants")
    }

    @Test
    fun `malformed team save cannot be read as an authoritative empty book`() {
        val record = CompoundTag().apply {
            putString("provider", team.provider)
            putUUID("id", team.id)
            put("members", ListTag().apply { add(StringTag.valueOf(a.toString())); add(StringTag.valueOf(b.toString())) })
            put("runs", CompoundTag().apply { put("quest", branch()) })
        }
        fun book(vararg entries: CompoundTag) = CompoundTag().apply {
            put("teams", ListTag().apply { entries.forEach { add(it) } })
        }
        val restored = decodeTeamBook(book(record)).single()
        assertEquals(team, restored.id)
        assertEquals(setOf(a, b), restored.members)
        assertEquals(setOf("quest"), restored.runs.allKeys)
        assertEquals(emptyList(), decodeTeamBook(book()))
        assertFails { decodeTeamBook(CompoundTag()) }
        assertFails { decodeTeamBook(book(record, record.copy())) }
        assertFails { decodeTeamBook(book(record.copy().apply { remove("runs") })) }
        assertFails {
            decodeTeamBook(book(record.copy().apply {
                put("members", ListTag().apply { add(StringTag.valueOf("bad-uuid")) })
            }))
        }
    }

    @Test
    fun `team identity and member UUIDs are serializable stage values`() {
        val members = setOf(a, b)
        val snapshot = StoryTeam(team, members)
        assertEquals(snapshot, StoryValues.decode(storySerializer<StoryTeam>(), StoryValues.encode(storySerializer<StoryTeam>(), snapshot)))
        assertEquals(team, StoryValues.decode(storySerializer<StoryTeamId>(), StoryValues.encode(storySerializer<StoryTeamId>(), team)))
        assertEquals(members, StoryValues.decode(storySerializer<Set<UUID>>(), StoryValues.encode(storySerializer<Set<UUID>>(), members)))
    }

    @Test
    fun `provider availability is not membership deletion`() {
        val membership = TeamMembership(setOf(a, b))
        assertFalse(membership.available)
        assertEquals(setOf(a, b), membership.known)
        assertEquals(setOf(b), membership.confirm(setOf(a)), "offline kick is found by UUID after reload")
        assertTrue(membership.available)
        assertTrue(membership.unavailable())
        assertFalse(membership.available)
        assertEquals(setOf(a), membership.known, "last authoritative members survive missing provider")
        assertEquals(emptySet(), membership.confirm(setOf(a)), "no duplicate departure on reconnect")
        assertNotEquals(StoryTeamId("ftbteams", a), StoryTeamId("openpartiesandclaims", a))
    }

    @Test
    fun `addon provider identity survives registration reload without overwriting existing IDs`() {
        fun provider(providerId: String) = object : TeamProvider {
            override val id = providerId
            override fun byId(server: MinecraftServer, id: UUID) = TeamLookup.Unavailable
            override fun byMember(server: MinecraftServer, member: UUID) = TeamLookup.Unavailable
        }

        val id = "test:custom"
        val first = provider(id)
        val second = provider(id)
        val firstScope = CoroutineScope(Job())
        val secondScope = CoroutineScope(Job())
        try {
            // Merely referencing built-ins doesn't resolve the optional mods.
            assertSame(TeamProviders.ftbTeams, TeamProviders.find("ftbteams"))
            assertSame(TeamProviders.openParties, TeamProviders.find("openpartiesandclaims"))
            assertFailsWith<IllegalArgumentException> { TeamProviders.register(provider("ftbteams"), firstScope) }

            TeamProviders.register(first, firstScope)
            assertSame(first, TeamProviders.find(id))
            assertFailsWith<IllegalArgumentException> { TeamProviders.register(second, secondScope) }
            assertSame(first, TeamProviders.find(id))

            val saved = StoryTeamId(id, team.id)
            firstScope.coroutineContext[Job]!!.cancel()
            assertNull(TeamProviders.find(saved.provider))

            TeamProviders.register(second, secondScope)
            assertSame(second, TeamProviders.find(saved.provider))
            assertFailsWith<IllegalArgumentException> { TeamProviders.register(first, firstScope) }
            assertSame(second, TeamProviders.find(saved.provider))
        } finally {
            firstScope.coroutineContext[Job]!!.cancel()
            secondScope.coroutineContext[Job]!!.cancel()
        }
        assertNull(TeamProviders.find(id))
    }

    @Test
    fun `disabled or unreadable OPAC party loading never reports a deleted team`() {
        var managerQueries = 0
        val lookup = { managerQueries++; TeamLookup.Missing }
        assertEquals(TeamLookup.Unavailable, lookupEnabledParties(false, lookup))
        assertEquals(TeamLookup.Unavailable, lookupEnabledParties(null, lookup))
        assertEquals(0, managerQueries, "do not query a knowingly unpopulated manager")
        assertEquals(TeamLookup.Missing, lookupEnabledParties(true, lookup))
        assertEquals(1, managerQueries)
    }

    @Test
    fun `only a known membership transition or an explicit event is a join`() {
        assertFalse(joinedPersonalTeam(null, team.id.toString(), false), "legacy unknown membership is not proof of a join")
        assertTrue(joinedPersonalTeam(null, team.id.toString(), true), "FTB event proves the join")
        assertTrue(joinedPersonalTeam("", team.id.toString(), false))
        assertTrue(joinedPersonalTeam(a.toString(), team.id.toString(), false))
        assertFalse(joinedPersonalTeam(team.id.toString(), team.id.toString(), true), "snapshot after event is idempotent")
        assertFalse(joinedPersonalTeam(team.id.toString(), "", false), "leave does not undo a personal run")
    }

    @Test
    fun `joining one provider ends only its explicitly compatible personal runs`() {
        val runs = StoryRuns(Owner())
        val saved = CompoundTag().apply {
            put("normal", branch())
            put("ftb", branch().apply { putString("teamProvider", "ftbteams") })
            put("opac", branch().apply { putString("teamProvider", "openpartiesandclaims") })
        }
        runs.loadSuspended(saved)
        val ordinary = assertNotNull(runs.find("normal"))
        val ftb = assertNotNull(runs.find("ftb"))
        val opac = assertNotNull(runs.find("opac"))
        assertEquals(setOf("ftbteams", "openpartiesandclaims"), runs.personalTeamProviders)
        val restored = StoryRun.load(runs, "ftb", null, ftb.saveTree())
        assertEquals("ftbteams", restored.teamProvider)
        runs.stopForTeam("ftbteams")
        assertNull(runs.find("ftb"))
        assertEquals(StoryRun.Status.STOPPED, ftb.state)
        assertEquals(StoryRun.Status.SLEEPING, ordinary.state)
        assertEquals(StoryRun.Status.SLEEPING, opac.state)
        assertEquals(setOf("normal", "opac"), runs.keys)
    }

    @Test
    fun `active stage rollback preserves completed nested effects even with identical journal entry mark`() {
        val registration = Job()
        StoryActions.register(TeamTransferFixture::class.java, "team-test", registration)
        try {
            TeamTransferFixture.undone.clear()
            val action = assertNotNull(StoryActions.find("team-test:effect"))
            val runs = StoryRuns(Owner())
            val root = StoryRun(runs, "personal", null)
            val active = StoryFrame(root, "fixture", "active").fresh(0, emptyArray())
            val nested = StoryFrame(root, "fixture", "completed").fresh(0, emptyArray())
            assertEquals(active.entryMark, nested.entryMark)
            assertNotEquals(active.journalStage, nested.journalStage)
            root.pending += active

            fun record(number: Int, stage: UUID?, lifetime: Lifetime = Lifetime.RUN): JournalEntry =
                root.journal.record(action.id, root.path, lifetime, null,
                    action.encode(arrayOf(TeamTransferFixture, number)), CompoundTag(), null, stage)
                    .also { it.done = true }

            record(1, nested.journalStage)
            record(2, active.journalStage)
            record(3, null)
            record(4, active.journalStage)
            root.journal.prune(Long.MAX_VALUE, root.activeJournalStages())
            val snapshot = root.saveTree()
            val restored = StoryRun.load(runs, "personal", null, snapshot.apply { put("journal", root.journal.save()) })
            assertEquals(active.journalStage, restored.pending.single().journalStage)
            restored.stopForTeam()
            assertEquals(listOf(4, 2), TeamTransferFixture.undone)
            restored.stopForTeam()
            assertEquals(listOf(4, 2), TeamTransferFixture.undone, "effects are reversed exactly once")
        } finally {
            registration.cancel()
        }
    }

    @Test
    fun `legacy stage records and completed permanent effects remain on transfer even without pruning`() {
        val registration = Job()
        StoryActions.register(TeamTransferFixture::class.java, "team-test", registration)
        try {
            TeamTransferFixture.undone.clear()
            val action = assertNotNull(StoryActions.find("team-test:effect"))
            val root = StoryRun(StoryRuns(Owner()), "personal", null)
            val active = StoryFrame(root, "fixture", "active").fresh(0, emptyArray())
            root.pending += active
            fun record(number: Int, stage: UUID?, lifetime: Lifetime = Lifetime.RUN) =
                root.journal.record(action.id, root.path, lifetime, null,
                    action.encode(arrayOf(TeamTransferFixture, number)), CompoundTag(), null, stage)
                    .also { it.done = true }
            val completed = record(1, UUID.randomUUID())
            val inProgress = record(2, active.journalStage)
            val legacy = record(3, null)
            val temporary = record(4, UUID.randomUUID(), Lifetime.TEMPORARY)
            root.stopForTeam()
            assertEquals(listOf(2, 4), TeamTransferFixture.undone)
            assertTrue(completed.active)
            assertTrue(legacy.active)
            assertFalse(inProgress.active)
            assertFalse(temporary.active)
        } finally {
            registration.cancel()
        }
    }
}

object TeamTransferFixture {
    val undone = ArrayList<Int>()

    @Action("effect")
    suspend fun effect(value: Int) = action(this, value) {
        undo { undone += value }
        perform { }
    }
}
