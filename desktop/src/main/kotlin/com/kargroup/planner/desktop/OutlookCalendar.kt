package com.kargroup.planner.desktop

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

data class CalEvent(
    val id: String, val subject: String, val start: LocalDateTime, val end: LocalDateTime,
    val location: String, val organizer: String, val attendees: List<String>, val allDay: Boolean,
)

data class FlaggedMail(val id: String, val subject: String, val from: String, val received: String, val preview: String, val due: String = "")

data class OutlookSnapshot(val events: List<CalEvent>, val flagged: List<FlaggedMail>, val error: String? = null, val diag: String = "")

/**
 * Reads your Outlook calendar and flagged e-mails through the classic Outlook app on this PC
 * (same method as OutlookMailer). Nothing is sent: new meeting invites open in an Outlook window
 * for you to review and send yourself.
 */
object OutlookCalendar {

    private val script = """
param([string]${'$'}Req, [string]${'$'}Out)
${'$'}ErrorActionPreference = 'Stop'
function Done(${'$'}o) { [IO.File]::WriteAllText(${'$'}Out, (${'$'}o | ConvertTo-Json -Depth 6 -Compress), (New-Object Text.UTF8Encoding(${'$'}false))); Write-Output 'DONE' }
try { ${'$'}r = Get-Content -Raw -Encoding UTF8 -LiteralPath ${'$'}Req | ConvertFrom-Json }
catch { Write-Output ('FATAL Could not read the request: ' + ${'$'}_.Exception.Message); exit 2 }
try {
  try { ${'$'}ol = [Runtime.InteropServices.Marshal]::GetActiveObject('Outlook.Application') }
  catch {
    if (${'$'}r.passive) { Write-Output 'FATAL Outlook is not running'; exit 4 }
    ${'$'}ol = New-Object -ComObject Outlook.Application
  }
} catch { Write-Output ('FATAL Outlook could not be started: ' + ${'$'}_.Exception.Message); exit 2 }
try {
  ${'$'}ns = ${'$'}ol.GetNamespace('MAPI')
  ${'$'}ci = [Globalization.CultureInfo]::InvariantCulture
  if (${'$'}r.action -eq 'create') {
    ${'$'}a = ${'$'}ol.CreateItem(1)
    ${'$'}a.Subject = [string]${'$'}r.subject
    ${'$'}a.Start = [datetime]::ParseExact([string]${'$'}r.start, 'yyyy-MM-ddTHH:mm:ss', ${'$'}ci)
    ${'$'}a.Duration = [int]${'$'}r.minutes
    if (${'$'}r.location) { ${'$'}a.Location = [string]${'$'}r.location }
    if (${'$'}r.body) { ${'$'}a.Body = [string]${'$'}r.body }
    if (${'$'}r.attendees) { ${'$'}a.MeetingStatus = 1; ${'$'}a.RequiredAttendees = [string]${'$'}r.attendees }
    ${'$'}a.Display(${'$'}false)
    Done @{ created = ${'$'}true }
    exit 0
  }
  if (${'$'}r.action -eq 'clearflags') {
    ${'$'}n = 0
    foreach (${'$'}id in @(${'$'}r.ids)) {
      try { ${'$'}m = ${'$'}ns.GetItemFromID([string]${'$'}id); ${'$'}m.FlagStatus = 1; ${'$'}m.Save(); ${'$'}n++ } catch { }
    }
    Done @{ cleared = ${'$'}n }
    exit 0
  }
  if (${'$'}r.action -eq 'syncdue') {
    ${'$'}res = @()
    foreach (${'$'}op in @(${'$'}r.ops)) {
      try {
        if (${'$'}op.op -eq 'delete') {
          if (${'$'}op.entryId) { try { ${'$'}ns.GetItemFromID([string]${'$'}op.entryId).Delete() } catch { } }
          ${'$'}res += @{ taskId = [string]${'$'}op.taskId; entryId = '' }
        } else {
          ${'$'}a = ${'$'}null
          if (${'$'}op.entryId) { try { ${'$'}a = ${'$'}ns.GetItemFromID([string]${'$'}op.entryId) } catch { ${'$'}a = ${'$'}null } }
          if (${'$'}a -eq ${'$'}null) { ${'$'}a = ${'$'}ol.CreateItem(1); ${'$'}a.ReminderSet = ${'$'}false; ${'$'}a.BusyStatus = 0; ${'$'}a.Categories = 'KAR Planner' }
          ${'$'}d = [datetime]::ParseExact([string]${'$'}op.date, 'yyyy-MM-dd', ${'$'}ci)
          ${'$'}a.AllDayEvent = ${'$'}true
          ${'$'}a.Start = ${'$'}d
          ${'$'}a.End = ${'$'}d.AddDays(1)
          ${'$'}a.Subject = [string]${'$'}op.subject
          ${'$'}a.Save()
          ${'$'}res += @{ taskId = [string]${'$'}op.taskId; entryId = [string]${'$'}a.EntryID }
        }
      } catch { }
    }
    Done @{ map = @(${'$'}res) }
    exit 0
  }
  ${'$'}from = (Get-Date).Date
  ${'$'}to = ${'$'}from.AddDays([int]${'$'}r.days)
  ${'$'}cal = ${'$'}ns.GetDefaultFolder(9).Items
  ${'$'}cal.IncludeRecurrences = ${'$'}true
  ${'$'}cal.Sort('[Start]')
  ${'$'}events = @()
  ${'$'}errCount = 0
  ${'$'}errMsg = ''
  ${'$'}used = ''
  # Outlook reads the filter dates in this PC's regional format, so try several spellings until one returns meetings.
  ${'$'}formats = @(
    @{ n = 'regional'; a = ${'$'}from.ToString('g'); b = ${'$'}to.ToString('g') },
    @{ n = 'dd/MM/yyyy'; a = ${'$'}from.ToString('dd/MM/yyyy HH:mm', ${'$'}ci); b = ${'$'}to.ToString('dd/MM/yyyy HH:mm', ${'$'}ci) },
    @{ n = 'MM/dd/yyyy'; a = ${'$'}from.ToString('MM/dd/yyyy hh:mm tt', ${'$'}ci); b = ${'$'}to.ToString('MM/dd/yyyy hh:mm tt', ${'$'}ci) }
  )
  foreach (${'$'}fm in ${'$'}formats) {
    ${'$'}events = @()
    try {
      ${'$'}f = "[Start] < '" + ${'$'}fm.b + "' AND [End] > '" + ${'$'}fm.a + "'"
      foreach (${'$'}e in ${'$'}cal.Restrict(${'$'}f)) {
        if (${'$'}events.Count -ge 300) { break }
        try {
          if (${'$'}e.Categories -like '*KAR Planner*') { continue }
          ${'$'}events += @{ id = [string]${'$'}e.EntryID; subject = [string]${'$'}e.Subject; start = ${'$'}e.Start.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci)
            end = ${'$'}e.End.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci); location = [string]${'$'}e.Location; organizer = [string]${'$'}e.Organizer
            attendees = ([string]${'$'}e.RequiredAttendees + '; ' + [string]${'$'}e.OptionalAttendees); allDay = [bool]${'$'}e.AllDayEvent }
        } catch { ${'$'}errCount++; ${'$'}errMsg = ${'$'}_.Exception.Message }
      }
    } catch { ${'$'}errCount++; ${'$'}errMsg = ${'$'}_.Exception.Message }
    if (${'$'}events.Count -gt 0) { ${'$'}used = ${'$'}fm.n; break }
  }
  if (${'$'}events.Count -eq 0) {
    # last resort: walk the sorted calendar and keep what falls in the window (no date filter involved)
    ${'$'}n = 0
    try {
      foreach (${'$'}e in ${'$'}cal) {
        ${'$'}n++; if (${'$'}n -gt 30000) { break }
        try {
          if (${'$'}e.Start -ge ${'$'}to) { break }
          if (${'$'}e.End -le ${'$'}from) { continue }
          if (${'$'}e.Categories -like '*KAR Planner*') { continue }
          ${'$'}events += @{ id = [string]${'$'}e.EntryID; subject = [string]${'$'}e.Subject; start = ${'$'}e.Start.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci)
            end = ${'$'}e.End.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci); location = [string]${'$'}e.Location; organizer = [string]${'$'}e.Organizer
            attendees = ([string]${'$'}e.RequiredAttendees + '; ' + [string]${'$'}e.OptionalAttendees); allDay = [bool]${'$'}e.AllDayEvent }
        } catch { ${'$'}errCount++; ${'$'}errMsg = ${'$'}_.Exception.Message }
        if (${'$'}events.Count -ge 300) { break }
      }
    } catch { ${'$'}errCount++; ${'$'}errMsg = ${'$'}_.Exception.Message }
    if (${'$'}events.Count -gt 0) { ${'$'}used = 'walk' }
  }
  ${'$'}diag = 'Outlook calendar "' + ${'$'}ns.GetDefaultFolder(9).Name + '": ' + ${'$'}events.Count + ' meeting(s) found' + ${'$'}(if (${'$'}used) { ' (filter: ' + ${'$'}used + ')' } else { '' }) + ${'$'}(if (${'$'}errCount -gt 0) { '; ' + ${'$'}errCount + ' item(s) skipped: ' + ${'$'}errMsg } else { '' })
  ${'$'}mail = @()
  ${'$'}mailSeen = @{}
  ${'$'}mailNote = ''
  if (${'$'}r.mail) {
    # every flagged e-mail: the Inbox of each account, plus Outlook's To-Do list (flagged mail from any folder)
    ${'$'}folders = @()
    try { foreach (${'$'}st in ${'$'}ns.Stores) { try { ${'$'}folders += ${'$'}st.GetDefaultFolder(6) } catch { } } } catch { }
    if (${'$'}folders.Count -eq 0) { try { ${'$'}folders += ${'$'}ns.GetDefaultFolder(6) } catch { } }
    foreach (${'$'}fo in ${'$'}folders) {
      try {
        foreach (${'$'}m in ${'$'}fo.Items.Restrict('[FlagStatus] = 2')) {
          if (${'$'}mail.Count -ge 100) { break }
          try {
            ${'$'}id = [string]${'$'}m.EntryID
            if (${'$'}mailSeen.ContainsKey(${'$'}id)) { continue }
            ${'$'}mailSeen[${'$'}id] = ${'$'}true
            ${'$'}b = (([regex]::Split([string]${'$'}m.Body, '\r?\n') | ForEach-Object { ${'$'}_.Trim() } | Where-Object { ${'$'}_ -ne '' } | Select-Object -First 10) -join "`n"); if (${'$'}b.Length -gt 2500) { ${'$'}b = ${'$'}b.Substring(0, 2500) }
            ${'$'}mail += @{ id = ${'$'}id; subject = [string]${'$'}m.Subject; from = [string]${'$'}m.SenderName
              received = ${'$'}m.ReceivedTime.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci); preview = ${'$'}b
              due = ${'$'}(if (${'$'}m.TaskDueDate.Year -lt 3000) { ${'$'}m.TaskDueDate.ToString('yyyy-MM-dd', ${'$'}ci) } else { '' }) }
          } catch { }
        }
      } catch { ${'$'}mailNote = ${'$'}_.Exception.Message }
    }
    try {
      ${'$'}todo = ${'$'}ns.GetDefaultFolder(28)
      foreach (${'$'}m in ${'$'}todo.Items) {
        if (${'$'}mail.Count -ge 100) { break }
        try {
          if (-not ([string]${'$'}m.MessageClass).StartsWith('IPM.Note')) { continue }
          if (${'$'}m.FlagStatus -ne 2) { continue }
          ${'$'}id = [string]${'$'}m.EntryID
          if (${'$'}mailSeen.ContainsKey(${'$'}id)) { continue }
          ${'$'}mailSeen[${'$'}id] = ${'$'}true
          ${'$'}b = (([regex]::Split([string]${'$'}m.Body, '\r?\n') | ForEach-Object { ${'$'}_.Trim() } | Where-Object { ${'$'}_ -ne '' } | Select-Object -First 10) -join "`n"); if (${'$'}b.Length -gt 2500) { ${'$'}b = ${'$'}b.Substring(0, 2500) }
          ${'$'}mail += @{ id = ${'$'}id; subject = [string]${'$'}m.Subject; from = [string]${'$'}m.SenderName
            received = ${'$'}m.ReceivedTime.ToString('yyyy-MM-ddTHH:mm:ss', ${'$'}ci); preview = ${'$'}b
            due = ${'$'}(if (${'$'}m.TaskDueDate.Year -lt 3000) { ${'$'}m.TaskDueDate.ToString('yyyy-MM-dd', ${'$'}ci) } else { '' }) }
        } catch { }
      }
    } catch { if (-not ${'$'}mailNote) { ${'$'}mailNote = 'To-Do list: ' + ${'$'}_.Exception.Message } }
    ${'$'}diag = ${'$'}diag + '; ' + ${'$'}mail.Count + ' flagged e-mail(s) found in ' + ${'$'}folders.Count + ' mailbox(es)' + ${'$'}(if (${'$'}mailNote) { ' (' + ${'$'}mailNote + ')' } else { '' })
  }
  Done @{ events = @(${'$'}events); mail = @(${'$'}mail); diag = ${'$'}diag }
} catch { Write-Output ('FATAL ' + ${'$'}_.Exception.Message); exit 3 }
""".trimIndent()

    val isSupported: Boolean get() = AppDirs.isWindows

    private fun run(req: JSONObject): Pair<String?, String> {
        if (!isSupported) return "Outlook works on Windows with the classic Outlook app installed." to ""
        val dir = AppDirs.tempDir
        val stamp = System.currentTimeMillis()
        val reqFile = File(dir, "cal-req-$stamp.json")
        val outFile = File(dir, "cal-out-$stamp.json")
        val ps1 = File(dir, "kar-calendar.ps1")
        return try {
            reqFile.writeText(req.toString(), Charsets.UTF_8)
            ps1.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + script.toByteArray(Charsets.UTF_8))
            val p = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", ps1.absolutePath, "-Req", reqFile.absolutePath, "-Out", outFile.absolutePath,
            ).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(120, TimeUnit.SECONDS)) { p.destroyForcibly(); return "Outlook did not respond in time. Is a dialog open in Outlook?" to "" }
            val fatal = out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("FATAL ") }
            when {
                fatal != null -> fatal.removePrefix("FATAL ") to ""
                outFile.exists() -> null to outFile.readText(Charsets.UTF_8)
                else -> (out.lines().firstOrNull { it.isNotBlank() }?.take(200) ?: "Outlook did not answer.") to ""
            }
        } catch (e: Exception) {
            (e.message ?: e.toString()) to ""
        } finally { reqFile.delete(); outFile.delete() }
    }

    /** Calendar events for the next [days] days (starting today) and optionally flagged e-mails. */
    fun fetch(days: Int, withMail: Boolean, passive: Boolean = false): OutlookSnapshot {
        val (err, json) = run(JSONObject().put("action", "read").put("days", days).put("mail", withMail).put("passive", passive))
        if (err != null) return OutlookSnapshot(emptyList(), emptyList(), err)
        return runCatching { CalendarLogic.parse(json) }.getOrElse { OutlookSnapshot(emptyList(), emptyList(), "Couldn't read Outlook's answer: ${it.message}") }
    }

    /** Marks flagged e-mails as complete in Outlook (only when Outlook is already running). Returns error text or null. */
    fun completeFlags(entryIds: List<String>): String? {
        val (err, json) = run(JSONObject().put("action", "clearflags").put("passive", true).put("ids", JSONArray(entryIds)))
        if (err != null) return err
        val cleared = runCatching { JSONObject(json).optInt("cleared", 0) }.getOrDefault(0)
        return if (cleared == 0 && entryIds.isNotEmpty()) "Outlook could not find or change those e-mails (moved or deleted?)" else null
    }

    /** One change for the due-date calendar items: op is "upsert" or "delete". */
    data class DueOp(val op: String, val taskId: String, val entryId: String, val subject: String, val date: String)

    /** Adds / moves / removes all-day "Due: …" items (category "KAR Planner") in your default Outlook calendar. */
    fun syncDue(ops: List<DueOp>): Pair<String?, Map<String, String>> {
        val arr = JSONArray(ops.map { JSONObject().put("op", it.op).put("taskId", it.taskId).put("entryId", it.entryId).put("subject", it.subject).put("date", it.date) })
        val (err, json) = run(JSONObject().put("action", "syncdue").put("passive", true).put("ops", arr))
        if (err != null) return err to emptyMap()
        return runCatching {
            val m = JSONObject(json).optJSONArray("map") ?: JSONArray()
            null to (0 until m.length()).associate { m.getJSONObject(it).getString("taskId") to m.getJSONObject(it).optString("entryId") }
        }.getOrElse { it.message to emptyMap() }
    }

    /** Opens a new meeting invite in Outlook for you to review and send. Returns an error text or null. */
    fun createInvite(subject: String, start: LocalDateTime, minutes: Int, attendees: List<String>, body: String, location: String = ""): String? =
        run(
            JSONObject().put("action", "create").put("subject", subject).put("start", start.withNano(0).toString().let { if (it.length == 16) "$it:00" else it })
                .put("minutes", minutes).put("attendees", attendees.joinToString("; ")).put("body", body).put("location", location),
        ).first
}

/** Pure logic: reading Outlook's answer and finding free time. */
object CalendarLogic {

    fun parse(json: String): OutlookSnapshot {
        val o = JSONObject(json)
        val ev = o.optJSONArray("events") ?: JSONArray()
        val events = (0 until ev.length()).mapNotNull { i ->
            val e = ev.getJSONObject(i)
            runCatching {
                CalEvent(
                    id = e.optString("id"), subject = e.optString("subject").ifBlank { "(no subject)" },
                    start = LocalDateTime.parse(e.getString("start")), end = LocalDateTime.parse(e.getString("end")),
                    location = e.optString("location"), organizer = e.optString("organizer"),
                    attendees = e.optString("attendees").split(';').map { it.trim() }.filter { it.isNotEmpty() },
                    allDay = e.optBoolean("allDay"),
                )
            }.getOrNull()
        }.sortedBy { it.start }
        val ml = o.optJSONArray("mail") ?: JSONArray()
        val mail = (0 until ml.length()).map { i ->
            val m = ml.getJSONObject(i)
            FlaggedMail(m.optString("id"), m.optString("subject").ifBlank { "(no subject)" }, m.optString("from"), m.optString("received"), m.optString("preview").replace("\r", "").lines().map { it.replace(Regex("[ \\t]+"), " ").trim() }.filter { it.isNotEmpty() }.take(10).joinToString("\n"), m.optString("due"))
        }
        return OutlookSnapshot(events, mail, null, o.optString("diag"))
    }

    /** Gaps of at least [minMinutes] between [workStart] and [workEnd] on [day], ignoring all-day events. */
    fun freeSlots(events: List<CalEvent>, day: LocalDate, workStart: LocalTime = LocalTime.of(9, 0), workEnd: LocalTime = LocalTime.of(18, 0), minMinutes: Int = 30): List<Pair<LocalTime, LocalTime>> {
        val busy = events.filter { !it.allDay && it.start.toLocalDate() <= day && it.end.toLocalDate() >= day }
            .map { (if (it.start.toLocalDate() < day) LocalTime.MIN else it.start.toLocalTime()) to (if (it.end.toLocalDate() > day) LocalTime.MAX else it.end.toLocalTime()) }
            .sortedBy { it.first }
        val slots = ArrayList<Pair<LocalTime, LocalTime>>()
        var cursor = workStart
        for ((s, e) in busy) {
            if (s > cursor && java.time.Duration.between(cursor, minOf(s, workEnd)).toMinutes() >= minMinutes && cursor < workEnd) slots.add(cursor to minOf(s, workEnd))
            if (e > cursor) cursor = e
        }
        if (cursor < workEnd && java.time.Duration.between(cursor, workEnd).toMinutes() >= minMinutes) slots.add(cursor to workEnd)
        return slots
    }
}
