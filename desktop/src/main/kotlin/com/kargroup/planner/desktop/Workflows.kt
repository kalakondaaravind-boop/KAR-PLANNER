package com.kargroup.planner.desktop

import com.kargroup.planner.data.ui
import com.kargroup.planner.data.TaskEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

// ------------------------------------------------------------------ custom fields

/** A column you add to activities. [type] is TEXT, NUMBER, DATE or CHOICE (pick from [options]). */
data class FieldDef(val id: String = UUID.randomUUID().toString(), val name: String, val type: String = "TEXT", val options: List<String> = emptyList())

/** Custom field definitions and the value of each field for each activity (custom-fields.json). */
class FieldStore(private val file: File = File(AppDirs.root, "custom-fields.json")) {
    private val _defs = MutableStateFlow<List<FieldDef>>(emptyList())
    val defs: StateFlow<List<FieldDef>> = _defs
    private val _values = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap()) // taskId -> fieldId -> value
    val values: StateFlow<Map<String, Map<String, String>>> = _values

    init {
        val o = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (o != null) {
            val d = o.optJSONArray("defs") ?: JSONArray()
            _defs.value = (0 until d.length()).map {
                val x = d.getJSONObject(it)
                FieldDef(x.getString("id"), x.optString("name"), x.optString("type", "TEXT"), x.optJSONArray("options")?.let { a -> (0 until a.length()).map { i -> a.getString(i) } } ?: emptyList())
            }
            val v = o.optJSONObject("values") ?: JSONObject()
            _values.value = v.keys().asSequence().associateWith { k -> v.getJSONObject(k).let { m -> m.keys().asSequence().associateWith { f -> m.optString(f) } } }
        }
    }

    private fun save() {
        val o = JSONObject()
        o.put("defs", JSONArray(_defs.value.map { JSONObject().put("id", it.id).put("name", it.name).put("type", it.type).put("options", JSONArray(it.options)) }))
        val v = JSONObject()
        _values.value.forEach { (t, m) -> if (m.isNotEmpty()) v.put(t, JSONObject(m)) }
        o.put("values", v)
        runCatching { val tmp = File(file.parentFile, file.name + ".tmp"); tmp.writeText(o.toString(2), Charsets.UTF_8); if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) } }
    }

    fun upsert(d: FieldDef) { _defs.value = if (_defs.value.any { it.id == d.id }) _defs.value.map { if (it.id == d.id) d else it } else _defs.value + d; save() }

    fun remove(id: String) {
        _defs.value = _defs.value.filter { it.id != id }
        _values.value = _values.value.mapValues { (_, m) -> m - id }.filterValues { it.isNotEmpty() }
        save()
    }

    fun set(taskId: String, fieldId: String, value: String) {
        val cur = _values.value[taskId] ?: emptyMap()
        val next = if (value.isBlank()) cur - fieldId else cur + (fieldId to value)
        _values.value = if (next.isEmpty()) _values.value - taskId else _values.value + (taskId to next)
        save()
    }

    /** taskId → field name (lower case) → value, for the rules engine. */
    fun byName(): Map<String, Map<String, String>> {
        val names = _defs.value.associate { it.id to it.name.lowercase() }
        return _values.value.mapValues { (_, m) -> m.mapNotNull { (f, v) -> names[f]?.let { it to v } }.toMap() }
    }

    fun prune(existing: Set<String>) {
        val m = _values.value.filterKeys { it in existing }
        if (m.size != _values.value.size) { _values.value = m; save() }
    }

    /** Excel-ready table: Activity, Owner, Due, Status plus one column per custom field. */
    fun csv(tasks: List<TaskEntity>): String {
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val defs = _defs.value
        return buildString {
            append((listOf("Activity", "Owner", "Due", "Done") + defs.map { it.name }).joinToString(",") { q(it) }).append('\n')
            tasks.sortedBy { it.dueDate ?: "9999" }.forEach { t ->
                val v = _values.value[t.id] ?: emptyMap()
                append((listOf(t.text, t.assignee.orEmpty(), t.dueDate.orEmpty(), if (t.done) "Yes" else "No") + defs.map { v[it.id].orEmpty() }).joinToString(",") { q(it) }).append('\n')
            }
        }
    }
}

// ------------------------------------------------------------------ workflows

data class WfStage(val name: String, val owner: String = "", val days: Int = 2)
data class WfDef(val id: String = UUID.randomUUID().toString(), val name: String, val stages: List<WfStage>)

/** One running workflow. Exactly one activity ([taskId]) stands for the stage it is in. */
data class WfRun(
    val id: String = UUID.randomUUID().toString(),
    val defId: String,
    val defName: String,
    val title: String,
    val stageNames: List<String>,
    val stageIndex: Int,
    val taskId: String?,
    val status: String, // ACTIVE, DONE, CANCELLED
    val startedAt: Long = System.currentTimeMillis(),
    val log: List<String> = emptyList(),
)

data class WfStep(val run: WfRun, val newTask: TaskEntity? = null, val deleteTaskId: String? = null)

/** Moves workflows from stage to stage as their activities are completed. */
object WorkflowEngine {

    private fun stageTask(def: WfDef, title: String, index: Int, today: LocalDate): TaskEntity {
        val st = def.stages[index]
        return TaskEntity(
            text = "${def.name}: $title – ${st.name}".ui().take(200),
            assignee = st.owner.trim().takeIf { it.isNotEmpty() }?.ui(),
            dueDate = today.plusDays(st.days.coerceAtLeast(0).toLong()).toString(),
            notes = "Workflow \"${def.name}\" · stage ${index + 1} of ${def.stages.size}",
        )
    }

    fun start(def: WfDef, title: String, today: LocalDate): WfStep {
        require(def.stages.isNotEmpty()) { "A workflow needs at least one stage" }
        val t = stageTask(def, title, 0, today)
        val run = WfRun(defId = def.id, defName = def.name, title = title, stageNames = def.stages.map { it.name }, stageIndex = 0, taskId = t.id, status = "ACTIVE", log = listOf("$today · Started – stage 1: ${def.stages[0].name}"))
        return WfStep(run, t)
    }

    /** Looks at one active run: when its activity is done, opens the next stage (or finishes the workflow). */
    fun step(run: WfRun, def: WfDef?, tasks: List<TaskEntity>, today: LocalDate): WfStep? {
        if (run.status != "ACTIVE") return null
        val t = tasks.firstOrNull { it.id == run.taskId }
        if (t == null) return WfStep(run.copy(status = "CANCELLED", log = run.log + "$today · Stopped – the stage activity was deleted"))
        if (!t.done) return null
        val doneLine = "$today · Stage ${run.stageIndex + 1} (${run.stageNames[run.stageIndex]}) completed"
        val next = run.stageIndex + 1
        if (next >= run.stageNames.size || def == null || next >= def.stages.size) {
            return WfStep(run.copy(status = "DONE", taskId = null, log = run.log + doneLine + "$today · Workflow finished"))
        }
        val nt = stageTask(def, run.title, next, today)
        return WfStep(run.copy(stageIndex = next, taskId = nt.id, log = run.log + doneLine + "$today · Moved to stage ${next + 1}: ${def.stages[next].name}"), nt)
    }

    /** Sends the run back one stage: the current activity is removed and the previous stage opens again. */
    fun sendBack(run: WfRun, def: WfDef?, today: LocalDate): WfStep? {
        if (run.status != "ACTIVE" || run.stageIndex == 0 || def == null || run.stageIndex - 1 >= def.stages.size) return null
        val prev = run.stageIndex - 1
        val nt = stageTask(def, run.title, prev, today)
        return WfStep(run.copy(stageIndex = prev, taskId = nt.id, log = run.log + "$today · Sent back to stage ${prev + 1}: ${def.stages[prev].name}"), nt, run.taskId)
    }

    /** "Stage name | Owner | Days" per line. */
    fun parseStages(text: String): List<WfStage> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
        val p = line.split('|').map { it.trim() }
        WfStage(p[0], p.getOrElse(1) { "" }, p.getOrNull(2)?.toIntOrNull() ?: 2)
    }.filter { it.name.isNotBlank() }

    fun stagesText(stages: List<WfStage>) = stages.joinToString("\n") { "${it.name} | ${it.owner} | ${it.days}" }

    val defaults = listOf(
        WfDef(name = "Review and approval", stages = listOf(WfStage("Prepare", "", 2), WfStage("Review", "", 1), WfStage("Approve", "", 1))),
        WfDef(name = "Client deliverable", stages = listOf(WfStage("Draft", "", 3), WfStage("Internal review", "", 1), WfStage("Client sign-off", "", 3), WfStage("Send / hand over", "", 1))),
    )
}

class WorkflowStore(private val file: File = File(AppDirs.root, "workflows.json")) {
    private val _defs = MutableStateFlow<List<WfDef>>(emptyList())
    val defs: StateFlow<List<WfDef>> = _defs
    private val _runs = MutableStateFlow<List<WfRun>>(emptyList())
    val runs: StateFlow<List<WfRun>> = _runs

    init {
        val o = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (o == null) { _defs.value = WorkflowEngine.defaults } else {
            val d = o.optJSONArray("defs") ?: JSONArray()
            _defs.value = (0 until d.length()).map {
                val x = d.getJSONObject(it)
                val st = x.optJSONArray("stages") ?: JSONArray()
                WfDef(x.getString("id"), x.optString("name"), (0 until st.length()).map { i -> st.getJSONObject(i).let { s -> WfStage(s.optString("name"), s.optString("owner"), s.optInt("days", 2)) } })
            }
            val r = o.optJSONArray("runs") ?: JSONArray()
            _runs.value = (0 until r.length()).map {
                val x = r.getJSONObject(it)
                fun list(k: String) = x.optJSONArray(k)?.let { a -> (0 until a.length()).map { i -> a.getString(i) } } ?: emptyList()
                WfRun(x.getString("id"), x.optString("defId"), x.optString("defName"), x.optString("title"), list("stageNames"), x.optInt("stageIndex"), x.optString("taskId").ifBlank { null }, x.optString("status", "ACTIVE"), x.optLong("startedAt"), list("log"))
            }
        }
    }

    private fun save() {
        val o = JSONObject()
        o.put("defs", JSONArray(_defs.value.map { d -> JSONObject().put("id", d.id).put("name", d.name).put("stages", JSONArray(d.stages.map { JSONObject().put("name", it.name).put("owner", it.owner).put("days", it.days) })) }))
        o.put("runs", JSONArray(_runs.value.map { r -> JSONObject().put("id", r.id).put("defId", r.defId).put("defName", r.defName).put("title", r.title).put("stageNames", JSONArray(r.stageNames)).put("stageIndex", r.stageIndex).put("taskId", r.taskId ?: "").put("status", r.status).put("startedAt", r.startedAt).put("log", JSONArray(r.log)) }))
        runCatching { val tmp = File(file.parentFile, file.name + ".tmp"); tmp.writeText(o.toString(2), Charsets.UTF_8); if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) } }
    }

    fun upsertDef(d: WfDef) { _defs.value = if (_defs.value.any { it.id == d.id }) _defs.value.map { if (it.id == d.id) d else it } else _defs.value + d; save() }
    fun removeDef(id: String) { _defs.value = _defs.value.filter { it.id != id }; save() }
    fun upsertRun(r: WfRun) { _runs.value = if (_runs.value.any { it.id == r.id }) _runs.value.map { if (it.id == r.id) r else it } else listOf(r) + _runs.value; save() }
    fun removeRun(id: String) { _runs.value = _runs.value.filter { it.id != id }; save() }
}
