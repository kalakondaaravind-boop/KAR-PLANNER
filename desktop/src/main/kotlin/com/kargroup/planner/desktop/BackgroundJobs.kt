package com.kargroup.planner.desktop

import com.kargroup.planner.data.ui
import com.kargroup.planner.data.MeetingMinuteEntity
import com.kargroup.planner.data.MomDocImport
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.data.TranscriptImport
import com.kargroup.planner.util.Ist
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** What a rule change does, in a few words (for previews and the activity log). */
fun RuleChange.describe(): String = buildList {
    if (before.priority != after.priority) add("priority ${before.priority ?: "none"} → ${after.priority}")
    if (before.dueDate != after.dueDate) add("due ${before.dueDate ?: "none"} → ${after.dueDate}")
    if (before.assignee != after.assignee) add("owner ${before.assignee ?: "none"} → ${after.assignee}")
    if (before.projectId != after.projectId) add("moved to another project")
    if (before.notes != after.notes) add("note added")
    if (addTag != null) add("tag $addTag")
    if (email != null) add("e-mail prepared")
}.joinToString(", ")

/** Calendar → minutes helper shared by the buttons and the background sync. */
fun CalEvent.toMeeting(): MeetingMinuteEntity = MeetingMinuteEntity(
    title = subject, meetingDate = start.toLocalDate().toString(), meetingTime = "%02d:%02d".format(start.hour, start.minute),
    durationMinutes = java.time.Duration.between(start, end).toMinutes().toInt().coerceIn(5, 600),
    attendees = (listOf(organizer) + attendees).map { it.substringBefore('<').trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() },
    agenda = location.takeIf { it.isNotBlank() }?.let { "Location: $it" } ?: "",
)

/**
 * Everything that happens by itself while the app is open (also when minimised to the tray):
 * automatic rules and workflows, reading the Outlook calendar, adding meetings to Minutes of Meeting,
 * writing back to Outlook, picking up Teams transcripts saved in a folder, and the long-timer reminder.
 */
class BackgroundJobs(private val app: DesktopApp) {

    private val prefs get() = app.uiPrefs
    private val repo get() = app.repository

    val notices = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private val _calendar = MutableStateFlow<OutlookSnapshot?>(null)
    val calendar: StateFlow<OutlookSnapshot?> = _calendar
    private val _calendarLoading = MutableStateFlow(false)
    val calendarLoading: StateFlow<Boolean> = _calendarLoading
    private val _lastSync = MutableStateFlow(0L)
    val lastSync: StateFlow<Long> = _lastSync
    private val _writeNote = MutableStateFlow("")
    /** Short status of the last write-back to Outlook (shown on the Background page). */
    val writeNote: StateFlow<String> = _writeNote

    @Volatile private var notBefore = 0L
    @Volatile private var lastTimerAlert = 0L
    @Volatile private var flagRetryAt = 0L

    // ---------------------------------------------------------------- settings (kept in the desktop preferences)

    private fun bool(k: String, d: Boolean) = prefs.getBoolean(k, d)
    private fun setBool(k: String, v: Boolean) = prefs.edit().putBoolean(k, v).apply()
    private fun str(k: String, d: String) = prefs.getString(k, d) ?: d
    private fun setStr(k: String, v: String) = prefs.edit().putString(k, v).apply()

    var calendarAuto: Boolean get() = bool("job_cal_mom", true); set(v) = setBool("job_cal_mom", v)
    var calendarMinutes: Int get() = str("job_cal_minutes", "5").toIntOrNull()?.coerceIn(2, 240) ?: 5; set(v) = setStr("job_cal_minutes", v.toString())
    var flagTasks: Boolean get() = bool("job_flag_tasks", true); set(v) = setBool("job_flag_tasks", v)
    var clearFlags: Boolean get() = bool("job_clear_flags", true); set(v) = setBool("job_clear_flags", v)
    var dueSync: Boolean get() = bool("job_due_sync", false); set(v) = setBool("job_due_sync", v)
    var watchTranscripts: Boolean get() = bool("job_tx_watch", true); set(v) { setBool("job_tx_watch", v); if (v) setStr("job_tx_since", System.currentTimeMillis().toString()) }
    var transcriptFolder: String get() = str("job_tx_folder", File(System.getProperty("user.home"), "Downloads").absolutePath); set(v) = setStr("job_tx_folder", v)
    var timerAlertMinutes: Int get() = str("job_timer_alert", "120").toIntOrNull()?.coerceIn(10, 1440) ?: 120; set(v) = setStr("job_timer_alert", v.toString())
    var hourlyRate: Double get() = str("job_rate", "0").toDoubleOrNull() ?: 0.0; set(v) = setStr("job_rate", v.toString())
    var currency: String get() = str("job_currency", "₹"); set(v) = setStr("job_currency", v)

    // ---------------------------------------------------------------- small saved lists

    private fun readJson(name: String): JSONObject = runCatching { JSONObject(File(AppDirs.root, name).readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
    private fun writeJson(name: String, o: JSONObject) {
        runCatching {
            val f = File(AppDirs.root, name); val tmp = File(AppDirs.root, "$name.tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** Activities created from flagged e-mails: activity id → Outlook entry id (so the flag can be completed later). */
    fun linkMail(taskId: String, entryId: String) {
        if (entryId.isBlank()) return
        val o = readJson("mail-links.json"); o.put(taskId, entryId); writeJson("mail-links.json", o)
        val seen = readJson("mail-seen.json"); seen.put(entryId, true); writeJson("mail-seen.json", seen)
    }

    // ---------------------------------------------------------------- loop

    fun start() {
        if (prefs.getString("job_tx_since", null) == null) setStr("job_tx_since", System.currentTimeMillis().toString())
        app.scope.launch {
            delay(8_000)
            while (isActive) {
                runCatching { tick() }
                delay(60_000)
            }
        }
    }

    private suspend fun tick() {
        runRulesAndWorkflows()
        timerTick()
        if (watchTranscripts) runCatching { transcriptsTick() }
        val now = System.currentTimeMillis()
        // a completed activity clears its e-mail flag within about a minute (only talks to Outlook when something is waiting)
        if (OutlookCalendar.isSupported && clearFlags && now >= flagRetryAt) runCatching { completeFlagsOfDone() }
        if (OutlookCalendar.isSupported && now >= notBefore && now - _lastSync.value >= calendarMinutes * 60_000L) refreshCalendar(manual = false)
    }

    /** Rules marked automatic, then workflows. Called every minute and from the "Run now" buttons. */
    suspend fun runRulesAndWorkflows() {
        val snap = app.database.snapshot()
        val today = Ist.today()
        if (app.rules.appliedDay != today.toString()) { app.rules.appliedToday.clear(); app.rules.appliedDay = today.toString() }
        val ctx = RuleContext(app.tags.assigned.value, snap.projects, app.fields.byName())
        val changes = RulesEngine.preview(app.rules.rules.value, snap.tasks, today, ctx, app.rules.appliedToday, onlyAuto = true)
        if (changes.isNotEmpty()) {
            val n = applyChanges(changes, auto = true)
            if (n > 0) notices.tryEmit("Automation rules updated $n activit${if (n == 1) "y" else "ies"}")
        }
        // workflows
        val tasks = app.database.snapshot().tasks
        for (run in app.workflows.runs.value.filter { it.status == "ACTIVE" }) {
            val step = WorkflowEngine.step(run, app.workflows.defs.value.firstOrNull { it.id == run.defId }, tasks, today) ?: continue
            step.newTask?.let { repo.saveTask(it) }
            app.workflows.upsertRun(step.run)
            when {
                step.run.status == "DONE" -> notices.tryEmit("Workflow \"${run.title}\" is finished")
                step.newTask != null -> notices.tryEmit("Workflow \"${run.title}\" moved to stage ${step.run.stageIndex + 1}: ${step.run.stageNames[step.run.stageIndex]}")
            }
        }
    }

    /** Applies rule changes (also used after the preview dialog). Returns how many activities were touched. */
    suspend fun applyChanges(changes: List<RuleChange>, auto: Boolean = false): Int {
        val persons = app.database.snapshot().persons
        val lines = ArrayList<String>()
        var emails = 0
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm"))
        val touched = HashSet<String>()
        for (c in changes) {
            if (c.after != c.before) repo.saveTask(c.after)
            c.addTag?.let { tag ->
                if (app.tags.tags.value.none { it.name.equals(tag, true) }) app.tags.saveTag(Tag(tag, "#0EA5E9"))
                app.tags.add(listOf(c.before.id), tag)
            }
            c.email?.let { msg ->
                val key = "rule:${c.rule.id}:${c.before.id}"
                val es = app.emails.store
                if (!es.alreadyHandled(key) && es.queue.value.none { it.key == key }) {
                    val to = EmailComposer.emailOf(c.before.assignee, persons) ?: es.settings.value.myEmail
                    val safeMsg = msg.replace("<", "&lt;")
                    es.enqueue(listOf(EmailDraft(
                        kind = EmailKind.REMINDER, key = key, to = to, cc = "", subject = "Action: ${c.before.text.take(80)}",
                        html = "<p>$safeMsg</p><p><b>Activity:</b> ${c.before.text.replace("<", "&lt;")}" + (c.before.dueDate?.let { " &middot; due ${Ist.formatFull(it)}" } ?: "") + "</p>",
                        summary = "Rule \"${c.rule.name}\"",
                        warnings = if (to.isBlank()) listOf("No e-mail address found – add one in To") else emptyList(),
                    )))
                    emails++
                }
            }
            if (auto) app.rules.appliedToday.add(c.key)
            touched.add(c.before.id)
            lines.add("$stamp · ${c.rule.name.ifBlank { "Rule" }}: ${c.before.text.take(50)} → ${c.describe()}")
        }
        app.rules.addLog(lines)
        if (emails > 0) notices.tryEmit("$emails e-mail${if (emails == 1) " is" else "s are"} ready to review (from your rules)")
        return touched.size
    }

    // ---------------------------------------------------------------- timer reminder

    private fun timerTick() {
        val r = app.timeTracker.running
        if (r == null) { lastTimerAlert = 0; return }
        val now = System.currentTimeMillis()
        val mins = (now - r.start) / 60_000
        if (mins >= timerAlertMinutes && now - lastTimerAlert >= 60 * 60_000L) {
            lastTimerAlert = now
            notices.tryEmit("Your timer on \"${r.label.take(40)}\" has been running for ${TimeCalc.hm(mins)}. Stop it if you are done.")
        }
    }

    // ---------------------------------------------------------------- calendar

    /** Reads Outlook now. [manual] may start Outlook; the automatic run only talks to Outlook when it is already open. */
    suspend fun refreshCalendar(manual: Boolean) {
        if (!OutlookCalendar.isSupported) {
            _calendar.value = OutlookSnapshot(emptyList(), emptyList(), "Outlook works on Windows with the classic Outlook app installed.")
            _lastSync.value = System.currentTimeMillis(); return
        }
        _calendarLoading.value = true
        try {
            val snap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OutlookCalendar.fetch(30, withMail = true, passive = !manual) }
            val now = System.currentTimeMillis()
            if (snap.error != null && !manual) {
                notBefore = now + 5 * 60_000L // try again in 5 minutes; leave what is shown as it is
                if (_calendar.value == null) _calendar.value = snap
                return
            }
            _calendar.value = snap
            _lastSync.value = now
            if (snap.error == null) {
                runCatching { autoMinutes(snap) }
                runCatching { autoMailTasks(snap) }
                runCatching { completeFlagsOfDone() }
                runCatching { syncDueDates() }
            }
        } finally { _calendarLoading.value = false }
    }

    private suspend fun autoMinutes(snap: OutlookSnapshot) {
        if (!calendarAuto) return
        val seen = readJson("calendar-seen.json")
        val meetings = app.database.snapshot().meetings
        val nowLocal = LocalDateTime.now()
        var made = 0
        for (e in snap.events) {
            if (e.allDay || e.subject.startsWith("Canceled", true) || e.subject.startsWith("Cancelled", true) || e.start.isAfter(nowLocal)) continue
            val key = "${e.id}|${e.start}"
            if (seen.has(key)) continue
            seen.put(key, true)
            val date = e.start.toLocalDate().toString()
            if (meetings.none { it.title.equals(e.subject, true) && it.meetingDate == date }) { repo.saveMeeting(e.toMeeting()); made++ }
        }
        // keep the list from growing for ever
        if (seen.length() > 800) seen.keys().asSequence().toList().take(300).forEach { seen.remove(it) }
        writeJson("calendar-seen.json", seen)
        if (made > 0) notices.tryEmit("$made meeting${if (made == 1) "" else "s"} from your Outlook calendar added to Minutes of Meeting")
    }

    /** Every flagged e-mail that has no activity yet becomes one (once; deleting the activity does not bring it back). */
    private suspend fun autoMailTasks(snap: OutlookSnapshot) {
        if (!flagTasks || snap.flagged.isEmpty()) return
        val seen = readJson("mail-seen.json")
        val openTexts = app.database.snapshot().tasks.filter { !it.done }.map { it.text.lowercase() }.toSet()
        var made = 0
        for (m in snap.flagged) {
            if (seen.has(m.id)) continue
            val text = "Follow up: ${m.subject}".ui().take(200)
            seen.put(m.id, true)
            if (text.lowercase() in openTexts) continue
            val t = TaskEntity(
                text = text, dueDate = m.due.ifBlank { null },
                notes = "From ${m.from} · ${m.received.replace('T', ' ').take(16)}" + (if (m.preview.isNotBlank()) "\n\nFirst lines of the e-mail:\n${m.preview}" else ""),
                createdAt = System.currentTimeMillis() + made,
            )
            repo.saveTask(t)
            val links = readJson("mail-links.json"); links.put(t.id, m.id); writeJson("mail-links.json", links)
            made++
        }
        writeJson("mail-seen.json", seen)
        if (made > 0) notices.tryEmit("$made flagged e-mail${if (made == 1) "" else "s"} from Outlook added as activities")
    }

    private suspend fun completeFlagsOfDone() {
        if (!clearFlags) return
        val links = readJson("mail-links.json")
        if (links.length() == 0) return
        val tasks = app.database.snapshot().tasks.associateBy { it.id }
        // an activity that was deleted just ends the link; the e-mail keeps its flag
        links.keys().asSequence().toList().filter { tasks[it] == null }.forEach { links.remove(it) }
        val doneIds = links.keys().asSequence().filter { tasks[it]?.done == true }.toList()
        writeJson("mail-links.json", links)
        if (doneIds.isEmpty()) return
        val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OutlookCalendar.completeFlags(doneIds.map { links.getString(it) }) }
        if (err != null) { flagRetryAt = System.currentTimeMillis() + 3 * 60_000L; return }
        run {
            doneIds.forEach { links.remove(it) }
            writeJson("mail-links.json", links)
            _writeNote.value = "Marked ${doneIds.size} flagged e-mail${if (doneIds.size == 1) "" else "s"} as complete in Outlook"
            notices.tryEmit(_writeNote.value)
        }
    }

    private suspend fun syncDueDates() {
        if (!dueSync) return
        val state = readJson("due-sync.json")
        val today = Ist.today()
        val tasks = app.database.snapshot().tasks
        val wanted = tasks.filter { !it.done && it.dueDate != null }.mapNotNull { t ->
            val d = Ist.parse(t.dueDate) ?: return@mapNotNull null
            if (d.isBefore(today) || d.isAfter(today.plusDays(90))) null else t to d.toString()
        }
        val ops = ArrayList<OutlookCalendar.DueOp>()
        val wantedIds = HashSet<String>()
        for ((t, date) in wanted) {
            wantedIds.add(t.id)
            val subject = "Due: ${t.text.take(90)}"
            val cur = state.optJSONObject(t.id)
            if (cur == null || cur.optString("date") != date || cur.optString("subject") != subject) {
                ops.add(OutlookCalendar.DueOp("upsert", t.id, cur?.optString("entryId").orEmpty(), subject, date))
            }
        }
        state.keys().asSequence().toList().filter { it !in wantedIds }.forEach {
            ops.add(OutlookCalendar.DueOp("delete", it, state.getJSONObject(it).optString("entryId"), "", ""))
        }
        if (ops.isEmpty()) return
        val batch = ops.take(60)
        val (err, map) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OutlookCalendar.syncDue(batch) }
        if (err != null) { _writeNote.value = "Due dates not written to Outlook: $err"; return }
        for (op in batch) {
            if (op.op == "delete") state.remove(op.taskId)
            else map[op.taskId]?.takeIf { it.isNotBlank() }?.let { state.put(op.taskId, JSONObject().put("entryId", it).put("date", op.date).put("subject", op.subject)) }
        }
        writeJson("due-sync.json", state)
        _writeNote.value = "Outlook calendar updated with planner due dates (${batch.size} change${if (batch.size == 1) "" else "s"})"
    }

    /** Removes every due-date item this app added to the Outlook calendar. */
    suspend fun removeDueItems(): String {
        val state = readJson("due-sync.json")
        if (state.length() == 0) return "Nothing to remove"
        val ops = state.keys().asSequence().map { OutlookCalendar.DueOp("delete", it, state.getJSONObject(it).optString("entryId"), "", "") }.toList()
        val (err, _) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OutlookCalendar.syncDue(ops.take(200)) }
        if (err != null) return "Could not remove: $err"
        writeJson("due-sync.json", JSONObject())
        return "Removed ${ops.size} due-date item${if (ops.size == 1) "" else "s"} from Outlook"
    }

    // ---------------------------------------------------------------- Teams transcripts saved in a folder

    private suspend fun transcriptsTick() {
        val dir = File(transcriptFolder)
        if (!dir.isDirectory) return
        val since = str("job_tx_since", "0").toLongOrNull() ?: 0L
        val seen = readJson("transcripts-seen.json")
        val now = System.currentTimeMillis()
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("vtt", true) && f.lastModified() >= since && now - f.lastModified() > 8_000 }.orEmpty()
        for (f in files) {
            val key = "${f.name}|${f.length()}|${f.lastModified()}"
            if (seen.has(key)) continue
            seen.put(key, true)
            val result = runCatching { importTranscript(f) }
            val msg = result.getOrElse { "Could not read transcript ${f.name}: ${it.message}" }
            notices.tryEmit(msg)
        }
        writeJson("transcripts-seen.json", seen)
    }

    /** Turns a transcript file into minutes; uses the Outlook meeting that ended just before the file was saved, when there is one. */
    suspend fun importTranscript(f: File): String {
        val modified = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(f.lastModified()), ZoneId.systemDefault())
        var parsed = TranscriptImport.toParsed(f.readText(Charsets.UTF_8), f.name, modified.toLocalDate())
        val ev = _calendar.value?.events?.filter { !it.allDay && !it.end.isAfter(modified.plusMinutes(10)) && it.end.isAfter(modified.minusHours(6)) }?.maxByOrNull { it.end }
        if (ev != null) {
            parsed = parsed.copy(
                explicitTitle = ev.subject, date = ev.start.toLocalDate().toString(), time = "%02d:%02d".format(ev.start.hour, ev.start.minute),
                attendees = ((listOf(ev.organizer) + ev.attendees).map { it.substringBefore('<').trim() } + parsed.attendees).filter { it.isNotBlank() }.distinctBy { it.lowercase() },
            )
        }
        val meeting = MomDocImport.toMeeting(parsed, app.database.snapshot().meetings, Ist.today())
        repo.saveMeeting(meeting)
        return "Transcript ${f.name} added to Minutes of Meeting" + (if (ev != null) " (matched to \"${ev.subject}\")" else "") + " – please review it"
    }

    // ---------------------------------------------------------------- workflows

    suspend fun startWorkflow(def: WfDef, title: String) {
        val step = WorkflowEngine.start(def, title, Ist.today())
        step.newTask?.let { repo.saveTask(it) }
        app.workflows.upsertRun(step.run)
    }

    suspend fun sendBack(run: WfRun) {
        val step = WorkflowEngine.sendBack(run, app.workflows.defs.value.firstOrNull { it.id == run.defId }, Ist.today()) ?: return
        step.deleteTaskId?.let { repo.deleteTask(it) }
        step.newTask?.let { repo.saveTask(it) }
        app.workflows.upsertRun(step.run)
    }
}
