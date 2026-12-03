package com.kargroup.planner.desktop

import com.kargroup.planner.data.ui
import com.kargroup.planner.data.Priority
import com.kargroup.planner.data.TaskEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

// ------------------------------------------------------------------ time tracking

/** One block of work. [end] is null while the timer is running. */
data class TimeEntry(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String? = null,
    val label: String,
    val start: Long,
    val end: Long? = null,
) {
    fun minutes(now: Long = System.currentTimeMillis()): Long = ((end ?: now) - start).coerceAtLeast(0) / 60_000
}

/** Time entries, saved in time-entries.json next to the data file. */
class TimeStore(private val file: File = File(AppDirs.root, "time-entries.json")) {
    private val _entries = MutableStateFlow<List<TimeEntry>>(emptyList())
    val entries: StateFlow<List<TimeEntry>> = _entries

    init {
        val a = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (a != null) _entries.value = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            TimeEntry(o.getString("id"), o.optString("taskId").ifBlank { null }, o.optString("label"), o.getLong("start"), if (o.has("end") && !o.isNull("end")) o.getLong("end") else null)
        }
    }

    private fun save() {
        val a = JSONArray(_entries.value.map { JSONObject().put("id", it.id).put("taskId", it.taskId ?: "").put("label", it.label).put("start", it.start).put("end", it.end ?: JSONObject.NULL) })
        runCatching { val tmp = File(file.parentFile, file.name + ".tmp"); tmp.writeText(a.toString(2), Charsets.UTF_8); if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) } }
    }

    val running: TimeEntry? get() = _entries.value.firstOrNull { it.end == null }

    fun start(taskId: String?, label: String) {
        stop()
        _entries.value = _entries.value + TimeEntry(taskId = taskId, label = label.ifBlank { "Work" }, start = System.currentTimeMillis())
        save()
    }

    fun stop() {
        val r = running ?: return
        _entries.value = _entries.value.map { if (it.id == r.id) it.copy(end = System.currentTimeMillis()) else it }
        save()
    }

    fun addManual(taskId: String?, label: String, start: Long, minutes: Int) {
        _entries.value = _entries.value + TimeEntry(taskId = taskId, label = label.ifBlank { "Work" }, start = start, end = start + minutes * 60_000L)
        save()
    }

    fun remove(id: String) { _entries.value = _entries.value.filter { it.id != id }; save() }
}

object TimeCalc {
    fun minutesOn(entries: List<TimeEntry>, day: LocalDate, zone: java.time.ZoneId, now: Long = System.currentTimeMillis()): Long =
        entries.filter { java.time.Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == day }.sumOf { it.minutes(now) }

    fun byLabel(entries: List<TimeEntry>, now: Long = System.currentTimeMillis()): List<Pair<String, Long>> =
        entries.groupBy { it.label }.map { (k, v) -> k to v.sumOf { it.minutes(now) } }.sortedByDescending { it.second }

    fun hm(minutes: Long) = "%d h %02d min".format(minutes / 60, minutes % 60)

    /** Amount for [minutes] of work at [ratePerHour]. */
    fun cost(minutes: Long, ratePerHour: Double): Double = minutes / 60.0 * ratePerHour

    /** Minutes logged per activity id. */
    fun byTask(entries: List<TimeEntry>, now: Long = System.currentTimeMillis()): Map<String, Long> =
        entries.filter { it.taskId != null }.groupBy { it.taskId!! }.mapValues { (_, v) -> v.sumOf { it.minutes(now) } }

    fun csv(entries: List<TimeEntry>, zone: java.time.ZoneId, ratePerHour: Double = 0.0): String {
        val f = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        return buildString {
            append(if (ratePerHour > 0) "Date,Activity,Start,End,Minutes,Amount\n" else "Date,Activity,Start,End,Minutes\n")
            entries.sortedBy { it.start }.forEach {
                val s = java.time.Instant.ofEpochMilli(it.start).atZone(zone)
                val e = it.end?.let { t -> java.time.Instant.ofEpochMilli(t).atZone(zone).format(f) } ?: ""
                append("${s.toLocalDate()},${q(it.label)},${s.format(f)},$e,${it.minutes()}" + (if (ratePerHour > 0) ",%.2f".format(cost(it.minutes(), ratePerHour)) else "") + "\n")
            }
        }
    }
}

// ------------------------------------------------------------------ automation rules

/** "When an open activity matches [condition], do [action]." [auto] rules also run by themselves every minute. */
data class Rule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val auto: Boolean = false,
    val condition: String,
    val conditionValue: String = "",
    val action: String,
    val actionValue: String = "",
)

/** What the engine may look at besides the activity itself. */
data class RuleContext(
    val tags: Map<String, Set<String>> = emptyMap(),
    val projects: List<com.kargroup.planner.data.ProjectEntity> = emptyList(),
    /** taskId → custom field name (lower case) → value */
    val fields: Map<String, Map<String, String>> = emptyMap(),
)

/** One thing a rule wants to do to one activity. [addTag] and [email] are extra effects besides the change to [after]. */
data class RuleChange(val before: TaskEntity, val after: TaskEntity, val rule: Rule, val addTag: String? = null, val email: String? = null) {
    val key: String get() = "${rule.id}:${before.id}"
}

object RuleKinds {
    val conditions = listOf(
        "OVERDUE_DAYS" to "is overdue by at least N days",
        "DUE_WITHIN_DAYS" to "is due within the next N days",
        "NO_DUE_DATE" to "has no due date",
        "NO_ASSIGNEE" to "has no owner",
        "ASSIGNEE_IS" to "is owned by (name)",
        "PRIORITY_IS" to "has priority (very_high / high / medium)",
        "TEXT_CONTAINS" to "contains the word",
        "HAS_TAG" to "has the tag",
        "IN_PROJECT" to "is in the project (name)",
        "FIELD_EQUALS" to "has custom field equal to (Field=Value)",
    )
    val actions = listOf(
        "SET_PRIORITY" to "set priority (very_high / high / medium)",
        "SET_DUE_IN_DAYS" to "set due date to N days from today",
        "SET_ASSIGNEE" to "set owner to",
        "ADD_TAG" to "add the tag",
        "MOVE_TO_PROJECT" to "move to the project (name)",
        "ADD_NOTE" to "add this note",
        "SEND_EMAIL" to "prepare an e-mail (to the owner, else to me) saying",
    )
    fun conditionLabel(k: String) = conditions.firstOrNull { it.first == k }?.second ?: k
    fun actionLabel(k: String) = actions.firstOrNull { it.first == k }?.second ?: k
    val needsConditionValue = setOf("OVERDUE_DAYS", "DUE_WITHIN_DAYS", "ASSIGNEE_IS", "PRIORITY_IS", "TEXT_CONTAINS", "HAS_TAG", "IN_PROJECT", "FIELD_EQUALS")
}

object RulesEngine {

    private fun normPriority(s: String) = s.trim().lowercase().replace(' ', '_')

    private fun matches(r: Rule, t: TaskEntity, today: LocalDate, ctx: RuleContext, tags: Set<String>): Boolean {
        val v = r.conditionValue.trim()
        val due = t.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return when (r.condition) {
            "OVERDUE_DAYS" -> due != null && java.time.temporal.ChronoUnit.DAYS.between(due, today) >= (v.toIntOrNull() ?: 1)
            "DUE_WITHIN_DAYS" -> due != null && !due.isBefore(today) && java.time.temporal.ChronoUnit.DAYS.between(today, due) <= (v.toIntOrNull() ?: 3)
            "NO_DUE_DATE" -> t.dueDate.isNullOrBlank()
            "NO_ASSIGNEE" -> t.assignee.isNullOrBlank()
            "ASSIGNEE_IS" -> v.isNotEmpty() && t.assignee?.trim().equals(v, ignoreCase = true)
            "PRIORITY_IS" -> v.isNotEmpty() && t.priority == normPriority(v)
            "TEXT_CONTAINS" -> v.isNotEmpty() && t.text.contains(v, ignoreCase = true)
            "HAS_TAG" -> v.isNotEmpty() && tags.any { it.equals(v, ignoreCase = true) }
            "IN_PROJECT" -> v.isNotEmpty() && ctx.projects.firstOrNull { it.id == t.projectId }?.name.equals(v, ignoreCase = true)
            "FIELD_EQUALS" -> v.contains('=') && ctx.fields[t.id]?.get(v.substringBefore('=').trim().lowercase()).orEmpty().equals(v.substringAfter('=').trim(), ignoreCase = true)
            else -> false
        }
    }

    /**
     * What would change if all enabled rules ran now. Each activity is changed at most once per rule.
     * [skipKeys] (rule id : activity id) are left alone; automatic runs use it so two rules can't fight each other all day.
     */
    fun preview(rules: List<Rule>, tasks: List<TaskEntity>, today: LocalDate, ctx: RuleContext = RuleContext(), skipKeys: Set<String> = emptySet(), onlyAuto: Boolean = false): List<RuleChange> {
        val out = ArrayList<RuleChange>()
        for (t in tasks.filter { !it.done }) {
            var cur = t
            val tags = (ctx.tags[t.id] ?: emptySet()).toMutableSet()
            for (r in rules.filter { it.enabled && (!onlyAuto || it.auto) }) {
                if ("${r.id}:${t.id}" in skipKeys) continue
                if (!matches(r, cur, today, ctx, tags)) continue
                val v = r.actionValue.trim()
                var next = cur
                var addTag: String? = null
                var email: String? = null
                when (r.action) {
                    "SET_PRIORITY" -> normPriority(v).takeIf { it in Priority.ALL }?.let { next = cur.copy(priority = it) }
                    "SET_DUE_IN_DAYS" -> v.toIntOrNull()?.let { next = cur.copy(dueDate = today.plusDays(it.toLong()).toString()) }
                    "SET_ASSIGNEE" -> if (v.isNotEmpty()) next = cur.copy(assignee = v.ui())
                    "ADD_TAG" -> if (v.isNotEmpty() && tags.none { it.equals(v, true) }) { addTag = v.ui(); tags.add(addTag) }
                    "MOVE_TO_PROJECT" -> ctx.projects.firstOrNull { it.name.equals(v, true) }?.let { next = cur.copy(projectId = it.id) }
                    "ADD_NOTE" -> {
                        if (v.isNotEmpty() && !cur.notes.orEmpty().contains(v)) {
                            next = cur.copy(notes = (cur.notes?.takeIf { it.isNotBlank() }?.plus("\n") ?: "") + v)
                        }
                    }
                    "SEND_EMAIL" -> if (v.isNotEmpty()) email = v
                }
                if (next != cur || addTag != null || email != null) { out.add(RuleChange(cur, next, r, addTag, email)); cur = next }
            }
        }
        return out
    }
}

class RuleStore(private val file: File = File(AppDirs.root, "rules.json"), private val logFile: File = File(AppDirs.root, "rules-log.json")) {
    private val _rules = MutableStateFlow<List<Rule>>(emptyList())
    val rules: StateFlow<List<Rule>> = _rules

    /** Latest first: what the rules did and when. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    /** Rule id : activity id pairs already handled by an automatic run today (not saved). */
    val appliedToday = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile var appliedDay: String = ""

    init {
        val a = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (a != null) _rules.value = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Rule(o.getString("id"), o.optString("name"), o.optBoolean("enabled", true), o.optBoolean("auto", false), o.optString("condition"), o.optString("conditionValue"), o.optString("action"), o.optString("actionValue"))
        }
        val l = runCatching { JSONArray(logFile.readText(Charsets.UTF_8)) }.getOrNull()
        if (l != null) _log.value = (0 until l.length()).map { l.getString(it) }
    }

    private fun write(f: File, text: String) {
        runCatching { val tmp = File(f.parentFile, f.name + ".tmp"); tmp.writeText(text, Charsets.UTF_8); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) } }
    }

    private fun save() {
        write(file, JSONArray(_rules.value.map { JSONObject().put("id", it.id).put("name", it.name).put("enabled", it.enabled).put("auto", it.auto).put("condition", it.condition).put("conditionValue", it.conditionValue).put("action", it.action).put("actionValue", it.actionValue) }).toString(2))
    }

    fun upsert(r: Rule) { _rules.value = if (_rules.value.any { it.id == r.id }) _rules.value.map { if (it.id == r.id) r else it } else _rules.value + r; save() }
    fun remove(id: String) { _rules.value = _rules.value.filter { it.id != id }; save() }

    fun addLog(lines: List<String>) {
        if (lines.isEmpty()) return
        _log.value = (lines.reversed() + _log.value).take(60)
        write(logFile, JSONArray(_log.value).toString(2))
    }
}
