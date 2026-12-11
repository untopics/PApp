package dev.daniel.minihub.apps.traditions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Own traditions, memories and the view filter. */
class TraditionsEntriesTest {
    private val today = LocalDate.of(2026, 11, 29)

    private val memory = UserEntry(
        "m1", Category.MEMORY, "Croatia", LocalDate.of(2024, 8, 10),
        description = "Ferry to Hvar", endDate = LocalDate.of(2024, 8, 17), people = listOf("p1"),
        group = FIRST_GROUP_ID,
    )
    private val wichteln = UserEntry("t1", Category.TRADITION, "Wichteln", LocalDate.of(2025, 12, 13), description = "€20 limit")

    private fun planner(overrides: Map<String, LocalDate> = emptyMap(), entries: List<UserEntry> = listOf(memory, wichteln)) =
        Planner(CATALOG, entries, emptyList(), overrides, showOptional = true)

    @Test
    fun memoryShowsEveryYearFromTheYearItHappened() {
        val keys = planner().occurrences(LocalDate.of(2023, 1, 1), LocalDate.of(2027, 12, 31))
            .filter { it.entry?.id == "m1" }.map { it.key }
        assertEquals(listOf("m1@2024", "m1@2025", "m1@2026", "m1@2027"), keys)
        val occ = planner().find("m1@2026")!!
        assertEquals(LocalDate.of(2026, 8, 10), occ.date)
        assertEquals(Kind.MEMORY, occ.kind)
        assertEquals("Croatia (2024)", occ.title())
        assertEquals("2 years ago", memory.yearsAgoLabel(2026))
    }

    @Test
    fun memoryHasNoRemindersUntilAdded() {
        assertTrue(planner().remindersFor(planner().find("m1@2026")!!).isEmpty())
        val withReminder = memory.copy(reminders = listOf(EntryReminder(56), EntryReminder(0)))
        val p = planner(entries = listOf(withReminder))
        val texts = p.remindersFor(p.find("m1@2026")!!).map { it.text }
        assertEquals(listOf("In 8 weeks: 2 years since Croatia", "On this day: 2 years since Croatia"), texts)
        // Fires every year before the anniversary.
        assertEquals(1, p.remindersOn(LocalDate.of(2027, 6, 15)).size)
    }

    @Test
    fun ownTraditionRepeatsWithDefaultRemindersAndCanBeMoved() {
        val moved = LocalDate.of(2026, 12, 19)
        val p = planner(mapOf("t1@2026" to moved))
        assertNull(p.find("t1@2024")) // starts in its first year
        assertEquals(LocalDate.of(2025, 12, 13), p.find("t1@2025")!!.date)
        val o = p.find("t1@2026")!!
        assertEquals(moved, o.date)
        assertTrue(o.overridden)
        assertEquals(LocalDate.of(2027, 12, 13), p.find("t1@2027")!!.date)
        assertEquals(Kind.CUSTOM, o.kind)
        assertEquals(DEFAULT_REMINDER_DAYS, p.remindersFor(o).map { it.daysBefore })
        assertEquals("Wichteln in 4 weeks", p.remindersFor(o).first().text)
    }

    @Test
    fun filterSplitsMemoriesFromEverythingElse() {
        val all = planner().occurrences(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))
        val memories = all.filter(ViewFilter.MEMORIES::accepts)
        assertEquals(listOf("m1@2026"), memories.map { it.key })
        val rest = all.filter(ViewFilter.NO_MEMORIES::accepts)
        assertEquals(all.size - 1, rest.size)
        assertTrue(rest.any { it.key == "t1@2026" })
        assertEquals(all.size, all.count(ViewFilter.ALL::accepts))
    }

    @Test
    fun newFieldsSurviveSaveAndLoad() {
        val s = TraditionsSnapshot(
            showOptional = true, overrides = mapOf("t1@2026" to LocalDate.of(2026, 12, 19)),
            entries = listOf(memory, wichteln), filter = ViewFilter.MEMORIES,
        )
        val json = TraditionsData.serialize(JSONObject(), s)
        val back = TraditionsData.parse(JSONObject(json.toString()), today)
        assertEquals(ViewFilter.MEMORIES, back.filter)
        assertFalse(back.migrated)
        assertEquals(listOf(memory, wichteln).map { it.copy(extraJson = "") }, back.entries.map { it.copy(extraJson = "") })
        assertEquals(LocalDate.of(2026, 12, 19), back.overrides["t1@2026"])
    }

    @Test
    fun olderFilesLoadWithDefaults() {
        val s = TraditionsData.parse(
            JSONObject("""{ "entries": [ { "id": "a1", "category": "anniversary", "name": "Wedding", "date": "2015-06-20" } ] }"""),
            today,
        )
        assertEquals(ViewFilter.ALL, s.filter)
        val e = s.entries.single()
        assertEquals("", e.description)
        assertNull(e.endDate)
        assertTrue(e.people.isEmpty())
    }

    // ── Memory groups ──

    @Test
    fun existingMemoriesGetTheDefaultGroup() {
        val s = TraditionsData.parse(
            JSONObject(
                """{ "entries": [
                    { "id": "m1", "category": "memory", "name": "Croatia", "date": "2024-08-10" },
                    { "id": "a1", "category": "anniversary", "name": "Wedding", "date": "2015-06-20" } ] }""",
            ),
            today,
        )
        assertTrue(s.migrated)
        assertEquals(listOf(MemoryGroup(FIRST_GROUP_ID, FIRST_GROUP_NAME)), s.groups)
        assertEquals(FIRST_GROUP_ID, s.defaultGroup)
        assertEquals(FIRST_GROUP_ID, s.entries.first { it.id == "m1" }.group)
        assertEquals("", s.entries.first { it.id == "a1" }.group)
        assertTrue(s.hiddenGroups.isEmpty())
    }

    @Test
    fun unknownGroupFallsBackToDefault() {
        val s = TraditionsData.parse(
            JSONObject(
                """{ "memoryGroups": [ { "id": "g1", "name": "Family" }, { "id": "g2", "name": "Work" } ],
                     "defaultMemoryGroup": "g2", "hiddenMemoryGroups": ["g2", "gone", "g1"],
                     "entries": [ { "id": "m1", "category": "memory", "name": "X", "date": "2024-08-10", "group": "gone" } ] }""",
            ),
            today,
        )
        assertFalse(s.migrated)
        assertEquals("g2", s.defaultGroup)
        assertEquals("g2", s.entries.single().group)
        // The default group can't be hidden; unknown ids are dropped.
        assertEquals(setOf("g1"), s.hiddenGroups)
    }

    @Test
    fun groupFilterHidesOnlyHiddenGroupsAndNeverTheDefault() {
        val family = memory.copy(id = "m2", name = "Dinner", group = "family")
        val work = memory.copy(id = "m3", name = "Offsite", group = "work")
        val p = planner(entries = listOf(memory, family, work, wichteln))
        val all = p.occurrences(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))
        fun shown(hidden: Set<String>, f: ViewFilter = ViewFilter.MEMORIES) =
            all.filter(MemoryView(f, GroupFilter(hidden, FIRST_GROUP_ID))::accepts).mapNotNull { it.entry?.id }.toSet()

        assertEquals(setOf("m1", "m2", "m3"), shown(emptySet()))
        assertEquals(setOf("m1", "m2"), shown(setOf("work")))
        assertEquals(setOf("m1"), shown(setOf("work", "family"))) // default group always stays
        assertEquals(setOf("m1"), shown(setOf("work", "family", FIRST_GROUP_ID)))
        // Non-memories are untouched by the group filter.
        assertEquals(setOf("m1", "t1"), shown(setOf("work", "family"), ViewFilter.ALL))
        assertEquals(setOf("t1"), shown(setOf("work"), ViewFilter.NO_MEMORIES))
    }

    @Test
    fun groupsSurviveSaveAndLoad() {
        val groups = listOf(MemoryGroup(FIRST_GROUP_ID, "Family"), MemoryGroup("w", "Work"), MemoryGroup("k", "Kindergarten"))
        val s = TraditionsSnapshot(
            showOptional = true, overrides = emptyMap(), entries = listOf(memory.copy(group = "w")),
            groups = groups, defaultGroup = "k", hiddenGroups = setOf("w"),
        )
        val back = TraditionsData.parse(JSONObject(TraditionsData.serialize(JSONObject(), s).toString()), today)
        assertEquals(groups, back.groups)
        assertEquals("k", back.defaultGroup)
        assertEquals(setOf("w"), back.hiddenGroups)
        assertEquals("w", back.entries.single().group)
    }
}
