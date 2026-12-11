package dev.daniel.minihub.apps.traditions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.daniel.minihub.core.JsonStore
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/**
 * File format (traditions.json):
 * {
 *   "showOptional": true,
 *   "overrides": { "kg-nikolo@2026": "2026-12-07" },        // built-in id @ year -> date
 *   "filter": "all" | "nomemories" | "memories",              // Calendar / Upcoming filter
 *   "overrides": { ... }                                        // also own traditions: "<entry id>@2026"
 *   "entries": [ { "id": "...", "category": "anniversary"|"tradition"|"memory", "name": "Wedding", "date": "2015-06-20",
 *                  "yearKnown": true, "description": "…", "endDate": "2015-06-27" (memory), "people": ["<person id>"] (memory), ... } ],
 *   "persons": [ { "id": "...", "name": "Anna", "birthDate": "2020-05-04", "yearKnown": true, "reminders": [...],
 *                  "items": [ { "id", "kind": "gift"|"todo", "title", "description", "links": [..], "done",
 *                               "created", "eventKey", "eventName", "eventDate", "usedOn" } ] } ],
 *   "plans": { "christmas@2026": { "people": ["<person id>", ...] } },
 *   "memoryGroups": [ { "id": "default", "name": "General" }, ... ],  // every memory has "group": "<id>"
 *   "defaultMemoryGroup": "default",                            // its memories are always shown
 *   "hiddenMemoryGroups": ["<group id>", ...]                   // filter: groups not shown ([] = all)
 * }
 * Groups (v3): a file without "memoryGroups" gets one group "General" (id "default") as the default,
 * and every memory without a valid "group" lands in the default group.
 * Migration: "birthday" entries (v1) become persons with the same id, so occurrence keys
 * ("<id>@<year>") and reminder notifications stay the same; their present ideas become gift items
 * (struck-through ones go to the history). Unknown keys on entries and persons are kept.
 */
data class TraditionsSnapshot(
    val showOptional: Boolean,
    val overrides: Map<String, LocalDate>,
    val entries: List<UserEntry>,
    val persons: List<Person> = emptyList(),
    val plans: Map<String, EventPlan> = emptyMap(),
    val filter: ViewFilter = ViewFilter.ALL,
    val groups: List<MemoryGroup> = listOf(MemoryGroup(FIRST_GROUP_ID, FIRST_GROUP_NAME)),
    val defaultGroup: String = FIRST_GROUP_ID,
    /** Groups the lists don't show (never contains [defaultGroup]); empty = all. */
    val hiddenGroups: Set<String> = emptySet(),
    /** True when [TraditionsData.load] migrated the file (birthday entries, groups); the caller should save. */
    val migrated: Boolean = false,
) {
    fun planner() = Planner(CATALOG, entries, persons, overrides, showOptional)
}

object TraditionsData {
    private val KNOWN_ENTRY = setOf("id", "category", "name", "date", "yearKnown", "presents", "reminders", "description", "endDate", "people", "group")
    private val KNOWN_PERSON = setOf("id", "name", "birthDate", "yearKnown", "reminders", "items")

    fun load(store: JsonStore, today: LocalDate = LocalDate.now()): TraditionsSnapshot = parse(store.read(), today)

    /** Pure JSON → snapshot (incl. migration), kept separate from [JsonStore] for tests. */
    fun parse(root: JSONObject, today: LocalDate): TraditionsSnapshot {
        val overrides = HashMap<String, LocalDate>()
        root.optJSONObject("overrides")?.let { o ->
            o.keys().forEach { k -> runCatching { overrides[k] = LocalDate.parse(o.getString(k)) } }
        }
        val groups = ArrayList<MemoryGroup>()
        root.optJSONArray("memoryGroups")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name").trim()
                if (id.isBlank() || name.isBlank() || groups.any { it.id == id }) continue
                groups += MemoryGroup(id, name)
            }
        }
        if (groups.isEmpty()) groups += MemoryGroup(FIRST_GROUP_ID, FIRST_GROUP_NAME)
        val groupIds = groups.map { it.id }.toHashSet()
        val defaultGroup = root.optString("defaultMemoryGroup").takeIf { it in groupIds } ?: groups.first().id

        val entries = ArrayList<UserEntry>()
        root.optJSONArray("entries")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cat = Category.byId(o.optString("category")) ?: continue
                val date = parseDate(o.optString("date")) ?: continue
                val extra = JSONObject()
                o.keys().forEach { k -> if (k !in KNOWN_ENTRY) extra.put(k, o.get(k)) }
                val presents = ArrayList<Present>()
                o.optJSONArray("presents")?.let { pa ->
                    for (j in 0 until pa.length()) {
                        val p = pa.optJSONObject(j) ?: continue
                        val text = p.optString("text")
                        if (text.isBlank()) continue
                        presents += Present(p.optString("id").ifBlank { UUID.randomUUID().toString() }, text, p.optBoolean("done"))
                    }
                }
                val people = o.optJSONArray("people")?.let { pa ->
                    (0 until pa.length()).map { pa.optString(it) }.filter { it.isNotBlank() }.distinct()
                }.orEmpty()
                entries += UserEntry(
                    o.optString("id"), cat, o.optString("name"), date,
                    // A memory always has its real year.
                    yearKnown = cat == Category.MEMORY || o.optBoolean("yearKnown", true),
                    presents = presents,
                    reminders = parseReminders(o),
                    description = o.optString("description"),
                    endDate = if (cat == Category.MEMORY) parseDate(o.optString("endDate"))?.takeIf { it.isAfter(date) } else null,
                    people = if (cat == Category.MEMORY) people else emptyList(),
                    // Memories from before groups (or of a deleted group) go to the default group.
                    group = if (cat == Category.MEMORY) o.optString("group").takeIf { it in groupIds } ?: defaultGroup else "",
                    extraJson = extra.toString(),
                )
            }
        }

        val persons = ArrayList<Person>()
        root.optJSONArray("persons")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank() || persons.any { it.id == id }) continue
                val extra = JSONObject()
                o.keys().forEach { k -> if (k !in KNOWN_PERSON) extra.put(k, o.get(k)) }
                val items = ArrayList<PersonItem>()
                o.optJSONArray("items")?.let { ia ->
                    for (j in 0 until ia.length()) parseItem(ia.optJSONObject(j) ?: continue, today)?.let { items += it }
                }
                persons += Person(
                    id, o.optString("name"), parseDate(o.optString("birthDate")), o.optBoolean("yearKnown", true),
                    parseReminders(o), items, extra.toString(),
                )
            }
        }

        // ── Migration: birthday entries → persons ──
        val legacy = entries.filter { it.category == Category.BIRTHDAY }
        for (e in legacy) {
            if (persons.any { it.id == e.id }) continue // already migrated (e.g. an older app wrote the entry back)
            persons += Person(
                id = e.id,
                name = e.name,
                birthDate = e.date,
                yearKnown = e.yearKnown,
                reminders = e.reminders,
                items = e.presents.map { p ->
                    PersonItem(p.id, ItemKind.GIFT, p.text, created = today, usedOn = if (p.done) today else null)
                },
                extraJson = e.extraJson,
            )
        }
        entries.removeAll { it.category == Category.BIRTHDAY }

        val plans = HashMap<String, EventPlan>()
        root.optJSONObject("plans")?.let { o ->
            o.keys().forEach { k ->
                val ids = o.optJSONObject(k)?.optJSONArray("people") ?: return@forEach
                plans[k] = EventPlan((0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() }.distinct())
            }
        }
        return TraditionsSnapshot(
            root.optBoolean("showOptional", true), overrides, entries, persons, plans,
            filter = ViewFilter.byId(root.optString("filter")),
            groups = groups, defaultGroup = defaultGroup,
            hiddenGroups = root.optJSONArray("hiddenMemoryGroups")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it in groupIds && it != defaultGroup }.toSet()
            }.orEmpty(),
            migrated = legacy.isNotEmpty() || !root.has("memoryGroups"),
        )
    }

    private fun parseDate(s: String?): LocalDate? = s?.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun parseReminders(o: JSONObject): List<EntryReminder>? = o.optJSONArray("reminders")?.let { ra ->
        (0 until ra.length()).mapNotNull { j ->
            ra.optJSONObject(j)?.let { r -> EntryReminder(r.optInt("days").coerceIn(0, MAX_REMINDER_DAYS), r.optString("note")) }
        }
    }

    private fun parseItem(o: JSONObject, today: LocalDate): PersonItem? {
        val title = o.optString("title")
        if (title.isBlank()) return null
        val links = o.optJSONArray("links")?.let { la -> (0 until la.length()).map { la.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        return PersonItem(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            kind = ItemKind.byId(o.optString("kind")),
            title = title,
            description = o.optString("description"),
            links = links,
            done = o.optBoolean("done"),
            created = parseDate(o.optString("created")) ?: today,
            eventKey = o.optString("eventKey").ifBlank { null },
            eventName = o.optString("eventName"),
            eventDate = parseDate(o.optString("eventDate")),
            usedOn = parseDate(o.optString("usedOn")),
        )
    }

    fun save(store: JsonStore, s: TraditionsSnapshot) {
        store.write(serialize(store.read(), s)) // keep top-level keys this version doesn't know about
    }

    fun serialize(root: JSONObject, s: TraditionsSnapshot): JSONObject {
        root.put("showOptional", s.showOptional)
        root.put("filter", s.filter.id)
        root.put("overrides", JSONObject().apply { s.overrides.forEach { (k, v) -> put(k, v.toString()) } })
        root.put("entries", JSONArray().apply {
            for (e in s.entries) {
                val o = runCatching { JSONObject(e.extraJson) }.getOrDefault(JSONObject())
                o.put("id", e.id).put("category", e.category.id).put("name", e.name).put("date", e.date.toString())
                    .put("yearKnown", e.yearKnown)
                o.put("presents", JSONArray().apply {
                    for (p in e.presents) put(JSONObject().put("id", p.id).put("text", p.text).put("done", p.done))
                })
                putReminders(o, e.reminders)
                if (e.description.isBlank()) o.remove("description") else o.put("description", e.description)
                if (e.endDate == null) o.remove("endDate") else o.put("endDate", e.endDate.toString())
                if (e.people.isEmpty()) o.remove("people") else o.put("people", JSONArray(e.people))
                if (e.group.isEmpty()) o.remove("group") else o.put("group", e.group)
                put(o)
            }
        })
        root.put("persons", JSONArray().apply {
            for (p in s.persons) {
                val o = runCatching { JSONObject(p.extraJson) }.getOrDefault(JSONObject())
                o.put("id", p.id).put("name", p.name).put("yearKnown", p.yearKnown)
                if (p.birthDate == null) o.remove("birthDate") else o.put("birthDate", p.birthDate.toString())
                putReminders(o, p.reminders)
                o.put("items", JSONArray().apply {
                    for (i in p.items) {
                        val io = JSONObject().put("id", i.id).put("kind", i.kind.id).put("title", i.title)
                            .put("description", i.description).put("links", JSONArray(i.links)).put("done", i.done)
                            .put("created", i.created.toString())
                        i.eventKey?.let { io.put("eventKey", it) }
                        if (i.eventName.isNotEmpty()) io.put("eventName", i.eventName)
                        i.eventDate?.let { io.put("eventDate", it.toString()) }
                        i.usedOn?.let { io.put("usedOn", it.toString()) }
                        put(io)
                    }
                })
                put(o)
            }
        })
        root.put("plans", JSONObject().apply {
            s.plans.forEach { (k, v) -> put(k, JSONObject().put("people", JSONArray(v.people))) }
        })
        root.put("memoryGroups", JSONArray().apply {
            for (g in s.groups) put(JSONObject().put("id", g.id).put("name", g.name))
        })
        root.put("defaultMemoryGroup", s.defaultGroup)
        root.put("hiddenMemoryGroups", JSONArray(s.hiddenGroups.toList()))
        return root
    }

    private fun putReminders(o: JSONObject, rs: List<EntryReminder>?) {
        if (rs == null) o.remove("reminders")
        else o.put("reminders", JSONArray().apply {
            for (r in rs) put(JSONObject().put("days", r.daysBefore).put("note", r.note))
        })
    }
}

/** Compose-observable state on top of [TraditionsData]. */
class TraditionsRepo(private val store: JsonStore) {
    var showOptional by mutableStateOf(true)
        private set
    val overrides = mutableStateMapOf<String, LocalDate>()
    val entries = mutableStateListOf<UserEntry>()
    val persons = mutableStateListOf<Person>()
    val plans = mutableStateMapOf<String, EventPlan>()
    var filter by mutableStateOf(ViewFilter.ALL)
        private set
    val groups = mutableStateListOf<MemoryGroup>()
    var defaultGroup by mutableStateOf(FIRST_GROUP_ID)
        private set
    var hiddenGroups by mutableStateOf(emptySet<String>())
        private set

    init {
        val s = TraditionsData.load(store)
        showOptional = s.showOptional
        overrides.putAll(s.overrides)
        entries.addAll(s.entries)
        persons.addAll(s.persons)
        plans.putAll(s.plans)
        filter = s.filter
        groups.addAll(s.groups)
        defaultGroup = s.defaultGroup
        hiddenGroups = s.hiddenGroups
        if (s.migrated) save() // write the migrated file right away
    }

    fun snapshot() = TraditionsSnapshot(
        showOptional, overrides.toMap(), entries.toList(), persons.toList(), plans.toMap(), filter,
        groups.toList(), defaultGroup, hiddenGroups,
    )

    fun view() = MemoryView(filter, GroupFilter(hiddenGroups, defaultGroup))

    fun person(id: String): Person? = persons.firstOrNull { it.id == id }

    fun toggleOptional() {
        showOptional = !showOptional
        save()
    }

    fun changeFilter(f: ViewFilter) {
        if (f == filter) return
        filter = f
        save()
    }

    fun entry(id: String): UserEntry? = entries.firstOrNull { it.id == id }

    // ── Memory groups ──

    fun group(id: String): MemoryGroup? = groups.firstOrNull { it.id == id }

    /** Default group first, then the others in creation order. */
    fun sortedGroups(): List<MemoryGroup> = groups.sortedBy { if (it.id == defaultGroup) 0 else 1 }

    /** Groups the lists should show; the rest is hidden ([defaultGroup] always shows). */
    fun showOnlyGroups(visible: Set<String>) {
        val next = groups.map { it.id }.filter { it != defaultGroup && it !in visible }.toSet()
        if (next == hiddenGroups) return
        hiddenGroups = next
        save()
    }

    /** Creates a group (or returns the existing one with that name); returns its id. */
    fun addGroup(name: String): String {
        val n = name.trim()
        groups.firstOrNull { it.name.equals(n, ignoreCase = true) }?.let { return it.id }
        val id = UUID.randomUUID().toString()
        groups += MemoryGroup(id, n) // new groups start visible
        save()
        return id
    }

    fun renameGroup(id: String, name: String) {
        val i = groups.indexOfFirst { it.id == id }
        if (i < 0 || name.isBlank()) return
        groups[i] = groups[i].copy(name = name.trim())
        save()
    }

    fun makeDefaultGroup(id: String) {
        if (group(id) == null || id == defaultGroup) return
        defaultGroup = id
        hiddenGroups = hiddenGroups - id
        save()
    }

    /** Deletes a group; its memories move to the default group. The default group can't be deleted. */
    fun deleteGroup(id: String) {
        if (id == defaultGroup || groups.none { it.id == id }) return
        groups.removeAll { it.id == id }
        for (i in entries.indices) if (entries[i].group == id) entries[i] = entries[i].copy(group = defaultGroup)
        hiddenGroups = hiddenGroups - id
        save()
    }

    /** Group a new memory gets from the Memories filter: the only visible non-default group, else the default. */
    fun groupForNewMemory(): String =
        groups.map { it.id }.filter { it != defaultGroup && it !in hiddenGroups }.singleOrNull()?.takeIf { hiddenGroups.isNotEmpty() } ?: defaultGroup

    fun memoryCount(groupId: String): Int = entries.count { it.category == Category.MEMORY && it.group == groupId }

    fun setOverride(key: String, date: LocalDate?) {
        if (date == null) overrides.remove(key) else overrides[key] = date
        save()
    }

    // ── Entries (anniversaries, own traditions, memories) ──

    /** Creates or updates an entry; returns its id (a birthday creates a person). */
    fun upsertEntry(id: String?, input: EntryInput): String {
        if (input.category == Category.BIRTHDAY) return upsertPerson(null, input.name, input.date, input.yearKnown)
        val memory = input.category == Category.MEMORY
        val yearKnown = memory || input.yearKnown
        val d = if (yearKnown) input.date else input.date.withYear(NO_YEAR)
        val end = if (memory) input.endDate?.takeIf { it.isAfter(d) } else null
        val group = if (memory) input.group.takeIf { g -> groups.any { it.id == g } } ?: defaultGroup else ""
        val i = entries.indexOfFirst { it.id == id }
        val outId: String
        if (i >= 0) {
            entries[i] = entries[i].copy(
                category = input.category, name = input.name.trim(), date = d, yearKnown = yearKnown,
                description = input.description.trim(), endDate = end, group = group,
            )
            outId = entries[i].id
        } else {
            outId = UUID.randomUUID().toString()
            entries += UserEntry(outId, input.category, input.name.trim(), d, yearKnown, description = input.description.trim(), endDate = end, group = group)
        }
        save()
        return outId
    }

    /** Memories: who it was shared with. */
    fun addMemoryPerson(entryId: String, personId: String) = updateEntry(entryId) { it.copy(people = (it.people + personId).distinct()) }

    fun removeMemoryPerson(entryId: String, personId: String) = updateEntry(entryId) { it.copy(people = it.people - personId) }

    private fun updateEntry(id: String, f: (UserEntry) -> UserEntry) {
        val i = entries.indexOfFirst { it.id == id }
        if (i < 0) return
        entries[i] = f(entries[i])
        save()
    }

    fun import(rows: List<ImportRow>) {
        if (rows.isEmpty()) return
        for (r in rows) {
            if (r.category == Category.BIRTHDAY) persons += Person(UUID.randomUUID().toString(), r.name, r.date(), r.year != null)
            else entries += UserEntry(UUID.randomUUID().toString(), r.category, r.name, r.date(), r.year != null)
        }
        save()
    }

    fun deleteEntry(id: String) {
        entries.removeAll { it.id == id }
        dropSeries(id)
        save()
    }

    /** Legacy present ideas on anniversary entries (v1). */
    fun togglePresent(entryId: String, presentId: String) =
        updatePresents(entryId) { list -> list.map { if (it.id == presentId) it.copy(done = !it.done) else it } }

    fun deletePresent(entryId: String, presentId: String) =
        updatePresents(entryId) { list -> list.filterNot { it.id == presentId } }

    private fun updatePresents(entryId: String, f: (List<Present>) -> List<Present>) {
        val i = entries.indexOfFirst { it.id == entryId }
        if (i < 0) return
        entries[i] = entries[i].copy(presents = f(entries[i].presents))
        save()
    }

    // ── Persons ──

    /** Creates or updates a person; returns its id. A null [birthDate] removes the birthday. */
    fun upsertPerson(id: String?, name: String, birthDate: LocalDate?, yearKnown: Boolean): String {
        val d = birthDate?.let { if (yearKnown) it else it.withYear(NO_YEAR) }
        val i = persons.indexOfFirst { it.id == id }
        val outId: String
        if (i >= 0) {
            persons[i] = persons[i].copy(name = name.trim(), birthDate = d, yearKnown = yearKnown)
            outId = persons[i].id
            if (d == null) dropSeries(outId)
        } else {
            outId = UUID.randomUUID().toString()
            persons += Person(outId, name.trim(), d, yearKnown)
        }
        save()
        return outId
    }

    fun deletePerson(id: String) {
        persons.removeAll { it.id == id }
        for ((k, v) in plans.toMap()) if (id in v.people) plans[k] = EventPlan(v.people - id)
        for (i in entries.indices) if (id in entries[i].people) entries[i] = entries[i].copy(people = entries[i].people - id)
        dropSeries(id)
        save()
    }

    /** Drops plans of a deleted event series and moves its planned (not yet used) items back to the ideas. */
    private fun dropSeries(seriesId: String) {
        plans.keys.filter { splitKey(it)?.first == seriesId }.forEach { plans.remove(it) }
        overrides.keys.filter { splitKey(it)?.first == seriesId }.forEach { overrides.remove(it) }
        for (i in persons.indices) {
            val p = persons[i]
            if (p.items.none { it.planned && it.eventKey?.let(::splitKey)?.first == seriesId }) continue
            persons[i] = p.copy(items = p.items.map {
                if (it.planned && it.eventKey?.let(::splitKey)?.first == seriesId) it.copy(eventKey = null, eventName = "", eventDate = null) else it
            })
        }
    }

    // ── Items (gifts / todos) ──

    /** Saves a new or edited item. With [event], the item is planned for that occurrence. */
    fun saveItem(personId: String, item: PersonItem) = updateItems(personId) { list ->
        if (list.any { it.id == item.id }) list.map { if (it.id == item.id) item else it } else list + item
    }

    fun newItem(kind: ItemKind, today: LocalDate) = PersonItem(UUID.randomUUID().toString(), kind, "", created = today)

    fun deleteItem(personId: String, itemId: String) = updateItems(personId) { list -> list.filterNot { it.id == itemId } }

    fun toggleDone(personId: String, itemId: String) =
        updateItems(personId) { list -> list.map { if (it.id == itemId) it.copy(done = !it.done) else it } }

    /** Plans an item for [occ], or (null) moves it back to the person's ideas. */
    fun assign(personId: String, itemId: String, occ: Occurrence?) = updateItems(personId) { list ->
        list.map {
            if (it.id != itemId) it
            else if (occ == null) it.copy(eventKey = null, eventName = "", eventDate = null, usedOn = null)
            else it.copy(eventKey = occ.key, eventName = occ.name, eventDate = occ.date, usedOn = null)
        }
    }

    /** Marks an item used by hand (null = not used; a planned one goes back to planned). */
    fun setUsed(personId: String, itemId: String, on: LocalDate?) = updateItems(personId) { list ->
        list.map { if (it.id == itemId) it.copy(usedOn = on) else it }
    }

    private fun updateItems(personId: String, f: (List<PersonItem>) -> List<PersonItem>) {
        val i = persons.indexOfFirst { it.id == personId }
        if (i < 0) return
        persons[i] = persons[i].copy(items = f(persons[i].items))
        save()
    }

    /** Flags items of past events as used; cheap no-op when nothing is due. */
    fun settle(today: LocalDate) {
        val planner = snapshot().planner()
        val next = settleItems(persons.toList(), today, planner::find) ?: return
        for (i in next.indices) if (persons[i] != next[i]) persons[i] = next[i]
        save()
    }

    // ── Event plans (people per occurrence) ──

    fun resolvedPlan(occ: Occurrence): ResolvedPlan {
        val default = listOfNotNull(occ.person?.id)
        val r = resolvePlan(plans, occ.key, default)
        val alive = persons.map { it.id }.toHashSet()
        return r.copy(people = r.people.filter { it in alive })
    }

    /** Turns a carried-over / default list into this occurrence's own list (before editing it). */
    fun ensurePlan(occ: Occurrence) {
        if (plans.containsKey(occ.key)) return
        plans[occ.key] = EventPlan(resolvedPlan(occ).people)
        save()
    }

    fun addPersonToEvent(occ: Occurrence, personId: String) {
        val people = resolvedPlan(occ).people
        if (personId in people && plans.containsKey(occ.key)) return
        plans[occ.key] = EventPlan((people + personId).distinct())
        save()
    }

    /** Removes the person from this occurrence; their planned items go back to the ideas. */
    fun removePersonFromEvent(occ: Occurrence, personId: String) {
        plans[occ.key] = EventPlan(resolvedPlan(occ).people - personId)
        val i = persons.indexOfFirst { it.id == personId }
        if (i >= 0) {
            persons[i] = persons[i].copy(items = persons[i].items.map {
                if (it.planned && it.eventKey == occ.key) it.copy(eventKey = null, eventName = "", eventDate = null) else it
            })
        }
        save()
    }

    /** Starts an empty list for this occurrence instead of the carried-over one. */
    fun newList(occ: Occurrence) {
        plans[occ.key] = EventPlan(emptyList())
        save()
    }

    /** Adds the people of the latest earlier year to this occurrence's own list. */
    fun copyFromPrevious(occ: Occurrence) {
        val r = resolvedPlan(occ)
        val (series, _) = splitKey(occ.key) ?: return
        val prev = r.previousYear ?: return
        val prevPeople = plans["$series@$prev"]?.people.orEmpty()
        plans[occ.key] = EventPlan((r.people + prevPeople).distinct())
        save()
    }

    // ── Reminders (anniversary entries and persons share the same ids space) ──

    fun addReminder(ownerId: String, days: Int, note: String) {
        val r = EntryReminder(days.coerceIn(0, MAX_REMINDER_DAYS), note.trim())
        updateReminders(ownerId) { if (r in it) it else it + r }
    }

    fun deleteReminder(ownerId: String, r: EntryReminder) = updateReminders(ownerId) { it - r }

    fun resetReminders(ownerId: String) {
        val e = entries.indexOfFirst { it.id == ownerId }
        if (e >= 0) entries[e] = entries[e].copy(reminders = null)
        val p = persons.indexOfFirst { it.id == ownerId }
        if (p >= 0) persons[p] = persons[p].copy(reminders = null)
        save()
    }

    private fun updateReminders(ownerId: String, f: (List<EntryReminder>) -> List<EntryReminder>) {
        val e = entries.indexOfFirst { it.id == ownerId }
        if (e >= 0) entries[e] = entries[e].copy(reminders = f(entries[e].effectiveReminders()))
        val p = persons.indexOfFirst { it.id == ownerId }
        if (p >= 0) persons[p] = persons[p].copy(reminders = f(persons[p].effectiveReminders()))
        save()
    }

    private fun save() = TraditionsData.save(store, snapshot())
}
