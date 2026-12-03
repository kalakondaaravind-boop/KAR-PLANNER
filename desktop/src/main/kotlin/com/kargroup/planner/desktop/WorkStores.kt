package com.kargroup.planner.desktop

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

    fun csv(entries: List<TimeEntry>, zone: java.time.ZoneId): String {
        val f = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        return buildString {
            append("Date,Activity,Start,End,Minutes\n")
            entries.sortedBy { it.start }.forEach {
                val s = java.time.Instant.ofEpochMilli(it.start).atZone(zone)
                val e = it.end?.let { t -> java.time.Instant.ofEpochMilli(t).atZone(zone).format(f) } ?: ""
                append("${s.toLocalDate()},${q(it.label)},${s.format(f)},$e,${it.minutes()}\n")
            }
        }
    }
}

// ------------------------------------------------------------------ automation rules

/** "When an open activity matches [condition], do [action]." */
data class Rule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val condition: String,        // OVERDUE_DAYS, NO_DUE_DATE, TEXT_CONTAINS, NO_ASSIGNEE
    val conditionValue: String = "",
    val action: String,           // SET_PRIORITY, SET_DUE_IN_DAYS, SET_ASSIGNEE
    val actionValue: String = "",
)

data class RuleChange(val before: TaskEntity, val after: TaskEntity, val rule: Rule)

object RuleKinds {
    val conditions = listOf(
        "OVERDUE_DAYS" to "is overdue by at least N days",
        "NO_DUE_DATE" to "has no due date",
        "TEXT_CONTAINS" to "contains the word",
        "NO_ASSIGNEE" to "has no owner",
    )
    val actions = listOf(
        "SET_PRIORITY" to "set priority (very_high / high / medium)",
        "SET_DUE_IN_DAYS" to "set due date to N days from today",
        "SET_ASSIGNEE" to "set owner to",
    )
    fun conditionLabel(k: String) = conditions.firstOrNull { it.first == k }?.second ?: k
    fun actionLabel(k: String) = actions.firstOrNull { it.first == k }?.second ?: k
}

object RulesEngine {

    private fun matches(r: Rule, t: TaskEntity, today: LocalDate): Boolean = when (r.condition) {
        "OVERDUE_DAYS" -> {
            val n = r.conditionValue.trim().toIntOrNull() ?: 1
            val due = t.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            due != null && java.time.temporal.ChronoUnit.DAYS.between(due, today) >= n
        }
        "NO_DUE_DATE" -> t.dueDate.isNullOrBlank()
        "TEXT_CONTAINS" -> r.conditionValue.isNotBlank() && t.text.contains(r.conditionValue.trim(), ignoreCase = true)
        "NO_ASSIGNEE" -> t.assignee.isNullOrBlank()
        else -> false
    }

    private fun apply(r: Rule, t: TaskEntity, today: LocalDate): TaskEntity = when (r.action) {
        "SET_PRIORITY" -> r.actionValue.trim().lowercase().replace(' ', '_').takeIf { it in Priority.ALL }?.let { t.copy(priority = it) } ?: t
        "SET_DUE_IN_DAYS" -> r.actionValue.trim().toIntOrNull()?.let { t.copy(dueDate = today.plusDays(it.toLong()).toString()) } ?: t
        "SET_ASSIGNEE" -> r.actionValue.trim().takeIf { it.isNotEmpty() }?.let { t.copy(assignee = it.uppercase()) } ?: t
        else -> t
    }

    /** What would change if all enabled rules ran now; each activity is changed at most once per rule. */
    fun preview(rules: List<Rule>, tasks: List<TaskEntity>, today: LocalDate): List<RuleChange> {
        val out = ArrayList<RuleChange>()
        for (t in tasks.filter { !it.done }) {
            var cur = t
            for (r in rules.filter { it.enabled }) {
                if (!matches(r, cur, today)) continue
                val next = apply(r, cur, today)
                if (next != cur) { out.add(RuleChange(cur, next, r)); cur = next }
            }
        }
        return out
    }
}

class RuleStore(private val file: File = File(AppDirs.root, "rules.json")) {
    private val _rules = MutableStateFlow<List<Rule>>(emptyList())
    val rules: StateFlow<List<Rule>> = _rules

    init {
        val a = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (a != null) _rules.value = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Rule(o.getString("id"), o.optString("name"), o.optBoolean("enabled", true), o.optString("condition"), o.optString("conditionValue"), o.optString("action"), o.optString("actionValue"))
        }
    }

    private fun save() {
        val a = JSONArray(_rules.value.map { JSONObject().put("id", it.id).put("name", it.name).put("enabled", it.enabled).put("condition", it.condition).put("conditionValue", it.conditionValue).put("action", it.action).put("actionValue", it.actionValue) })
        runCatching { val tmp = File(file.parentFile, file.name + ".tmp"); tmp.writeText(a.toString(2), Charsets.UTF_8); if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) } }
    }

    fun upsert(r: Rule) { _rules.value = if (_rules.value.any { it.id == r.id }) _rules.value.map { if (it.id == r.id) r else it } else _rules.value + r; save() }
    fun remove(id: String) { _rules.value = _rules.value.filter { it.id != id }; save() }
}
