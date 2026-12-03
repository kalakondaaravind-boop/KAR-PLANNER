package com.kargroup.planner.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.kargroup.planner.data.MeetingActionItem
import com.kargroup.planner.data.MeetingMinuteEntity
import com.kargroup.planner.data.MomDocExport
import com.kargroup.planner.data.MomDocImport
import com.kargroup.planner.data.QuickParse
import com.kargroup.planner.data.PersonEntity
import com.kargroup.planner.data.Priority
import com.kargroup.planner.data.ProjectEntity
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.data.TaskStatus
import com.kargroup.planner.ui.KarPlannerApp
import com.kargroup.planner.ui.MainViewModel
import com.kargroup.planner.ui.Screen
import com.kargroup.planner.ui.theme.KarTheme
import com.kargroup.planner.util.Ist
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import javax.swing.SwingUtilities

/**
 * Build check run on CI (not part of the installed app's normal use): fills a fresh data folder
 * with sample data, prepares every kind of e-mail, saves them as HTML and renders screenshots
 * of the main screens. Usage: smoke <output folder>
 */
object Smoke {
@JvmStatic
fun main(args: Array<String>) {
    com.kargroup.planner.data.UiCase.allCaps = false
    val out = File(args.firstOrNull() ?: "smoke-out").apply { mkdirs() }
    val app = DesktopApp()
    val repo = app.repository
    val today = Ist.today()
    val d = { n: Long -> today.plusDays(n).toString() }

    runBlocking {
        listOf(
            PersonEntity(name = "PRIYA SHARMA", role = "SENIOR CONSULTANT", email = "priya.sharma@example.com"),
            PersonEntity(name = "RAHUL MEHTA", role = "PROCUREMENT LEAD", email = "rahul.mehta@example.com"),
            PersonEntity(name = "VIKRAM IYER", role = "FINANCE MANAGER", email = "vikram.iyer@example.com"),
            PersonEntity(name = "ANITA RAO", role = "ANALYST"),
        ).forEach { repo.savePerson(it, null) }
        val aurora = ProjectEntity(name = "PROJECT AURORA", color = "#0EA5E9")
        repo.saveProject(aurora)
        listOf(
            TaskEntity(text = "SUBMIT Q3 COMPLIANCE REPORT TO AUDIT COMMITTEE", assignee = "PRIYA SHARMA", priority = Priority.VERY_HIGH, dueDate = d(-3), dueTime = "11:00", estimatedMinutes = 60, status = TaskStatus.INITIATED, statusNote = "DRAFT SHARED WITH CFO; AWAITING SIGN-OFF", notes = "ATTACH SIGNED RECONCILIATION AND VARIANCE MEMO"),
            TaskEntity(text = "SHARE REVISED BUDGET WITH FINANCE", assignee = "PRIYA SHARMA", priority = Priority.HIGH, dueDate = d(0), estimatedMinutes = 20),
            TaskEntity(text = "VENDOR CONTRACT REDLINES", assignee = "RAHUL MEHTA", priority = Priority.HIGH, dueDate = d(0), dueTime = "17:00", estimatedMinutes = 30, projectId = aurora.id, statusNote = "LEGAL COMMENTS RECEIVED"),
            TaskEntity(text = "APPROVE TRAVEL REIMBURSEMENT", priority = Priority.MEDIUM, dueDate = d(0), estimatedMinutes = 5),
            TaskEntity(text = "UPDATE TEAM CAPACITY TRACKER", assignee = "VIKRAM IYER", dueDate = d(1), estimatedMinutes = 45),
            TaskEntity(text = "DRAFT Q4 HIRING PLAN", assignee = "ANITA RAO", priority = Priority.MEDIUM, dueDate = d(1), estimatedMinutes = 90),
        ).forEach { repo.saveTask(it) }
        repo.saveMeeting(
            MeetingMinuteEntity(
                title = "PROJECT AURORA STEERING COMMITTEE",
                meetingDate = d(0), meetingTime = "10:00", durationMinutes = 60, projectId = aurora.id,
                attendees = listOf("PRIYA SHARMA", "RAHUL MEHTA", "VIKRAM IYER", "ANITA RAO"),
                agenda = "1. PROGRAMME STATUS\n2. BUDGET RE-FORECAST\n3. VENDOR ONBOARDING",
                discussionNotes = "PROGRAMME IS AMBER ON SCHEDULE; REPORTING MODULE MOVED TO PHASE 2.",
                keyDecisions = listOf("REPORTING MODULE MOVED TO PHASE 2", "BUDGET RE-FORECAST TO BE SHARED BY FRIDAY"),
                actionItems = listOf(
                    MeetingActionItem(description = "CIRCULATE REVISED PROJECT PLAN", assignee = "PRIYA SHARMA", dueDate = d(2)),
                    MeetingActionItem(description = "CLOSE VENDOR ONBOARDING CHECKLIST", assignee = "RAHUL MEHTA", dueDate = d(1)),
                    MeetingActionItem(description = "SHARE BUDGET RE-FORECAST", assignee = "VIKRAM IYER", dueDate = d(4)),
                ),
            )
        )
    }
    app.emails.store.updateSettings {
        it.copy(myName = "KALAKONDA ARAVIND", myEmail = "aravind@example.com", signature = "DIRECTOR · KAR GROUP", reminderDaysAhead = 1)
    }
    val meeting = app.database.snapshot().meetings.first()
    app.emails.prepareMom(meeting)
    app.emails.prepareDigest()
    app.emails.prepareReminders()
    app.emails.prepareWeekly()
    val queue = app.emails.store.queue.value
    println("SMOKE: prepared ${queue.size} e-mails, missing e-mail for ${app.emails.missingPeople}")
    queue.forEachIndexed { i, e ->
        File(out, "email-${i + 1}-${e.kind}.html").writeText(e.html, Charsets.UTF_8)
        println("SMOKE: ${e.kind} to=${e.to} cc=${e.cc} subject=${e.subject} warnings=${e.warnings}")
    }
    check(queue.any { it.kind == EmailKind.MOM }) { "MoM e-mail missing" }
    check(queue.any { it.kind == EmailKind.DIGEST }) { "Digest e-mail missing" }
    check(queue.any { it.kind == EmailKind.REMINDER }) { "Reminder e-mails missing" }
    app.database.saveNow()
    check(AppDirs.dataFile.length() > 100) { "Data file not written" }

    // Screenshots of the main screens (rendered off-screen).
    com.kargroup.planner.ui.theme.KarPalette.depth = 0.35f
    run {
        val all = app.database.snapshot().tasks
        all.firstOrNull { it.text.startsWith("SUBMIT Q3") }?.let { app.tags.add(listOf(it.id), "AUDIT") }
        all.firstOrNull { it.text.startsWith("VENDOR CONTRACT") }?.let { app.tags.add(listOf(it.id), "CLIENT") }
        all.firstOrNull { it.text.startsWith("SHARE REVISED") }?.let { app.tags.add(listOf(it.id), "FINANCE") }
    }
    // Special project sample (Gantt planner)
    val plan = SpecialProject(name = "MINIMUM WAGES REVISION", lead = "PRIYA SHARMA", health = ProjectHealth.AT_RISK,
        objective = "Implement the revised minimum wages notification across all units by the statutory date.",
        start = d(-20), targetEnd = d(40), color = "#7C3AED")
    app.plans.saveProject(plan)
    app.plans.saveProject(SpecialProject(name = "PLANT ERP ROLLOUT", lead = "RAHUL MEHTA", start = d(-5), targetEnd = d(70), color = "#0EA5E9"))
    run {
        val s = app.settings.current
        fun t(title: String, parent: PlanTask?, o: Double, st: Long, days: Int, pct: Int, res: String, pr: String = PlanPriority.NORMAL,
              ms: Boolean = false, pred: List<PlanTask> = emptyList()): PlanTask {
            val a = PlanCalc.nextWorking(today.plusDays(st), s)
            return PlanTask(projectId = plan.id, parentId = parent?.id, order = o, title = title, start = a.toString(),
                finish = (if (ms) a else PlanCalc.finishFor(a, days, s)).toString(), percent = pct, resource = res, priority = pr, milestone = ms,
                predecessors = pred.map { Dependency(it.id) }, workHours = if (ms) null else days * 4.0)
        }
        val p1 = t("ASSESSMENT", null, 1.0, -20, 10, 0, "")
        val a1 = t("COLLECT NOTIFICATION & RATES", p1, 1.0, -20, 4, 100, "ANITA RAO")
        val a2 = t("GAP ANALYSIS BY UNIT", p1, 2.0, -14, 6, 100, "PRIYA SHARMA", PlanPriority.HIGH, pred = listOf(a1))
        val p2 = t("IMPLEMENTATION", null, 2.0, -6, 20, 0, "")
        val b1 = t("PAYROLL MASTER UPDATE", p2, 1.0, -6, 5, 60, "VIKRAM IYER", PlanPriority.CRITICAL, pred = listOf(a2))
        val b2 = t("ARREARS CALCULATION", p2, 2.0, -3, 4, 20, "VIKRAM IYER", PlanPriority.HIGH)
        val b3 = t("CONTRACTOR COMPLIANCE CHECK", p2, 3.0, 2, 8, 0, "RAHUL MEHTA")
        val b4 = t("REVISED WAGES EFFECTIVE", p2, 4.0, 14, 1, 0, "PRIYA SHARMA", PlanPriority.CRITICAL, ms = true, pred = listOf(b1, b2))
        val p3 = t("CLOSURE", null, 3.0, 16, 10, 0, "")
        val c1 = t("STATUTORY RETURNS & REGISTERS", p3, 1.0, 16, 6, 0, "ANITA RAO", pred = listOf(b4))
        val c2 = t("SIGN-OFF", p3, 2.0, 26, 1, 0, "PRIYA SHARMA", ms = true, pred = listOf(c1))
        val all = listOf(p1, a1, a2, p2, b1, b2, b3, b4, p3, c1, c2)
        app.plans.saveTasks(PlanCalc.baseline(all).map { if (it.id == b2.id) it.copy(start = PlanCalc.nextWorking(today.minusDays(1), s).toString(), finish = PlanCalc.finishFor(today.minusDays(1), 6, s).toString()) else if (it.id == a2.id) it.copy(percent = 80) else it })
    }
    // Commercials tracker sample
    run {
        val st = app.commercials
        st.saveColumn(CommercialColumn(id = "remarks", name = "Remarks", type = ColType.TEXT, width = 200))
        fun r(c: String, p: String, l: String, f: String, rt: String, pr: String, cs: String, g: String, s: String, rm: String = "") =
            st.addRow(mapOf("client" to c, "process" to p, "location" to l, "fte" to f, "rate" to rt, "prob" to pr, "consultant" to cs,
                "golive" to g, "status" to s, "remarks" to rm).filterValues { it.isNotBlank() })
        r("CHOLAMANDALAM", "FTE", "MUMBAI-A8", "10", "35000", "10", "No", "TBD", "On Hold", "AWAITING BUDGET APPROVAL")
        r("BAJAJ FINSERV", "COLLECTIONS", "PUNE", "25", "32000", "90", "No", d(12), "Won", "LOI RECEIVED")
        r("TATA AIG", "CLAIMS PROCESSING", "MUMBAI-A8", "15", "38000", "60", "Yes", d(30), "Commercials shared")
        r("HDFC ERGO", "FTE", "NAVI MUMBAI", "8", "36000", "30", "No", "TBD", "Received", "RFP RECEIVED")
        r("ICICI LOMBARD", "BACK OFFICE", "THANE", "12", "34000", "0", "Yes", d(-20), "Lost", "PRICE")
        r("SBI CARDS", "CUSTOMER SUPPORT", "MUMBAI-A8", "40", "30000", "75", "No", d(45), "Commercials shared")
    }
    // Bulk upload check (Excel file with a title row, formula, % and date cells, an extra column)
    run {
        val f = File("smoke-data/upload-sample.xlsx")
        if (f.exists()) {
            val t = CommercialImport.read(f)
            val cols = app.commercials.columns.value
            val byId = cols.associateBy { it.id }
            val m = CommercialImport.autoMatch(t.headers, cols)
            val newCols = HashMap<Int, CommercialColumn>()
            m.forEachIndexed { i, id -> if (id == null) newCols[i] = CommercialColumn(name = t.headers[i]) }
            val target = m.mapIndexed { i, id -> if (id != null && byId[id]?.type == ColType.FORMULA) null else id?.let { byId[it] } ?: newCols[i] }
            val data = t.rows.map { r -> buildMap { target.forEachIndexed { i, c -> if (c != null) CommercialImport.convert(c, r[i]).takeIf { it.isNotBlank() }?.let { put(c.id, it) } } } }
            val res = app.commercials.importRows(newCols.values.toList(), data, false, listOf("client", "process", "location"))
            val report = "headers=${t.headers}\nrows=${t.rows}\nmatch=$m\ndata=$data\nresult(added,updated)=$res\n"
            File(out, "upload-result.txt").writeText(report)
            println("SMOKE: upload $res")
        }
    }
    // Word import check: a Discussion Points document becomes a MoM (and re-importing updates it)
    run {
        val f = File("smoke-data/discussion-points-sample.docx")
        if (f.exists()) {
            val parsed = f.inputStream().use { MomDocImport.parse(it) }
            val today = Ist.today()
            val mom = MomDocImport.toMeeting(parsed, emptyList(), today)
            val again = MomDocImport.toMeeting(parsed, listOf(mom), today)
            check(parsed.agenda.lines().size == 5) { "MoM import: expected 5 sections, got ${parsed.agenda.lines().size}" }
            check(parsed.decisions.size == 7) { "MoM import: expected 7 decisions, got ${parsed.decisions.size}" }
            check(mom.actionItems.size == 13) { "MoM import: expected 13 action items, got ${mom.actionItems.size}" }
            check(again.id == mom.id && again.actionItems.size == 13) { "MoM import: re-import must update, not duplicate" }
            // uploading a Word MoM into an existing (calendar) meeting keeps its id, title, date and time
            val cal = com.kargroup.planner.data.MeetingMinuteEntity(title = "Weekly review", meetingDate = "2026-12-03", meetingTime = "14:00", attendees = listOf("Asha"))
            val filled = MomDocImport.toMeeting(parsed.copy(explicitTitle = cal.title, date = cal.meetingDate, time = null), listOf(cal), today)
            check(filled.id == cal.id && filled.meetingTime == "14:00" && filled.title == "Weekly review" && filled.actionItems.size == 13 && "Asha" in filled.attendees) { "Upload into existing meeting failed: $filled" }
            File(out, "mom-import-result.txt").writeText(
                "title=${mom.title}\ndate=${mom.meetingDate}\nagenda=\n${mom.agenda}\n\n${mom.discussionNotes}\n\ndecisions=${mom.keyDecisions}\n" +
                    mom.actionItems.joinToString("\n") { "${it.assignee} | ${it.dueDate} | ${it.description}" },
            )
            println("SMOKE: MoM import ${mom.actionItems.size} actions")
            // Export to Word and read it back: nothing may be lost, and re-importing must not duplicate
            val exported = File(out, "mom-export.docx")
            exported.outputStream().use { MomDocExport.write(mom, it) }
            val back = exported.inputStream().use { MomDocImport.parse(it) }
            val reimport = MomDocImport.toMeeting(back, listOf(mom), today)
            check(back.actions.size == 13 && back.decisions.size == 7) { "MoM export: content lost on round trip" }
            check(reimport.id == mom.id && reimport.actionItems.size == 13) { "MoM export: re-import must update, not duplicate" }
            println("SMOKE: MoM export ${exported.length()} bytes")
        }
    }
    // Quick-add parser and Insights calculations on the sample data
    run {
        val q = QuickParse.parse("Send Airtel deck @Falguni by Friday !high", Ist.today())
        check(q != null && q.assignee.equals("falguni", true) && q.priority == "high" && q.dueDate != null) { "QuickParse failed: $q" }
        val ins = app.database.snapshot().let { InsightsCalc.compute(it.tasks, it.meetings) }
        check(ins.forecastWeeks.size == 4 && ins.ageBuckets.size == 4) { "Insights: unexpected shape" }
        // Outlook answer parsing and free-time logic (Outlook itself is not available on the build machine)
        val snap = CalendarLogic.parse("""{"events":[{"id":"a","subject":"Weekly review","start":"2026-12-04T10:00:00","end":"2026-12-04T11:00:00","location":"Teams","organizer":"A","attendees":"Falguni Thanvi; Vikrant","allDay":false},{"id":"b","subject":"Offsite","start":"2026-12-04T00:00:00","end":"2026-12-05T00:00:00","location":"","organizer":"","attendees":"","allDay":true},{"id":"c","subject":"Client call","start":"2026-12-04T14:00:00","end":"2026-12-04T15:30:00","location":"","organizer":"","attendees":"","allDay":false}],"mail":[{"id":"m","subject":"Pending sign-off","from":"Joydeep","received":"2026-12-03T09:00:00","preview":"please  confirm\nthe LOI","due":"2026-12-08"}]}""")
        check(snap.events.size == 3 && snap.flagged.size == 1 && snap.flagged[0].preview == "please confirm\nthe LOI" && snap.flagged[0].due == "2026-12-08") { "Calendar parse failed: $snap" }
        val free = CalendarLogic.freeSlots(snap.events, java.time.LocalDate.of(2026, 12, 4))
        check(free.map { it.first.toString() + "-" + it.second } == listOf("09:00-10:00", "11:00-14:00", "15:30-18:00")) { "Free slots wrong: $free" }
        val ruleTask = com.kargroup.planner.data.TaskEntity(text = "SEND LOI", dueDate = "2026-11-25", priority = "medium")
        val changes = RulesEngine.preview(listOf(Rule(name = "Escalate", condition = "OVERDUE_DAYS", conditionValue = "3", action = "SET_PRIORITY", actionValue = "very_high")), listOf(ruleTask), java.time.LocalDate.of(2026, 12, 3))
        check(changes.size == 1 && changes[0].after.priority == "very_high") { "Rules engine failed: $changes" }
        check(RulesEngine.preview(listOf(Rule(name = "x", condition = "OVERDUE_DAYS", conditionValue = "30", action = "SET_PRIORITY", actionValue = "high")), listOf(ruleTask), java.time.LocalDate.of(2026, 12, 3)).isEmpty()) { "Rule matched too early" }
        check(TimeCalc.hm(125) == "2 h 05 min" && TimeCalc.csv(listOf(TimeEntry(label = "A, B", start = 0, end = 120_000)), java.time.ZoneId.of("UTC")).contains("\"A, B\"")) { "Time calc failed" }
        // workflows: stage 1 -> 2 -> done, and send back
        val wfDef = WfDef(name = "Review", stages = WorkflowEngine.parseStages("Prepare | Asha | 2\nReview | Ravi | 1"))
        check(wfDef.stages.size == 2 && wfDef.stages[1].owner == "Ravi" && wfDef.stages[1].days == 1) { "Stage parsing failed" }
        val today0 = java.time.LocalDate.of(2026, 12, 3)
        val st0 = WorkflowEngine.start(wfDef, "Airtel invoice", today0)
        check(st0.newTask!!.assignee.equals("asha", true) && st0.newTask!!.dueDate == "2026-12-05") { "Workflow start wrong: ${st0.newTask}" }
        check(WorkflowEngine.step(st0.run, wfDef, listOf(st0.newTask!!), today0) == null) { "Workflow moved before the activity was done" }
        val st1 = WorkflowEngine.step(st0.run, wfDef, listOf(st0.newTask!!.copy(done = true)), today0)!!
        check(st1.run.stageIndex == 1 && st1.newTask!!.assignee.equals("ravi", true) && st1.run.status == "ACTIVE") { "Workflow did not advance: $st1" }
        val back = WorkflowEngine.sendBack(st1.run, wfDef, today0)!!
        check(back.run.stageIndex == 0 && back.deleteTaskId == st1.newTask!!.id) { "Send back failed" }
        val st2 = WorkflowEngine.step(st1.run, wfDef, listOf(st1.newTask!!.copy(done = true)), today0)!!
        check(st2.run.status == "DONE" && st2.newTask == null) { "Workflow did not finish" }
        check(WorkflowEngine.step(st1.run, wfDef, emptyList(), today0)!!.run.status == "CANCELLED") { "Deleted stage activity not detected" }
        // more rule options
        val proj = com.kargroup.planner.data.ProjectEntity(name = "AIRTEL")
        val rt = com.kargroup.planner.data.TaskEntity(text = "SEND INVOICE", dueDate = "2026-12-05", priority = "high", assignee = "ASHA")
        val rctx = RuleContext(tags = mapOf(rt.id to setOf("CLIENT")), projects = listOf(proj), fields = mapOf(rt.id to mapOf("client" to "airtel")))
        val multi = RulesEngine.preview(
            listOf(
                Rule(name = "tag", condition = "DUE_WITHIN_DAYS", conditionValue = "3", action = "ADD_TAG", actionValue = "urgent"),
                Rule(name = "move", condition = "HAS_TAG", conditionValue = "client", action = "MOVE_TO_PROJECT", actionValue = "Airtel"),
                Rule(name = "mail", condition = "FIELD_EQUALS", conditionValue = "Client=Airtel", action = "SEND_EMAIL", actionValue = "Please check"),
                Rule(name = "pri", condition = "PRIORITY_IS", conditionValue = "high", action = "ADD_NOTE", actionValue = "Escalated"),
            ),
            listOf(rt), today0, rctx,
        )
        check(multi.size == 4 && multi[0].addTag.equals("urgent", true) && multi[1].after.projectId == proj.id && multi[2].email == "Please check" && multi[3].after.notes == "Escalated") { "Rule options failed: $multi" }
        check(RulesEngine.preview(listOf(Rule(name = "tag", condition = "DUE_WITHIN_DAYS", conditionValue = "3", action = "ADD_TAG", actionValue = "client")), listOf(rt), today0, rctx).isEmpty()) { "Tag added twice" }
        val skipRule = Rule(name = "m", condition = "PRIORITY_IS", conditionValue = "high", action = "ADD_NOTE", actionValue = "x")
        check(RulesEngine.preview(listOf(skipRule), listOf(rt), today0, rctx).size == 1 && RulesEngine.preview(listOf(skipRule), listOf(rt), today0, rctx, skipKeys = setOf("${skipRule.id}:${rt.id}")).isEmpty()) { "skipKeys check failed" }
        val fsCsv = FieldStore(java.io.File(AppDirs.tempDir, "smoke-fields.json")).also {
            val d = FieldDef(name = "Client"); it.upsert(d); it.set(rt.id, d.id, "Airtel, North")
        }.csv(listOf(rt))
        check(fsCsv.lines()[0] == "\"Activity\",\"Owner\",\"Due\",\"Done\",\"Client\"" && fsCsv.contains("\"Airtel, North\"")) { "Custom field CSV wrong: $fsCsv" }
        check(TimeCalc.csv(listOf(TimeEntry(label = "A", start = 0, end = 3_600_000)), java.time.ZoneId.of("UTC"), 500.0).contains(",60,500.00")) { "Time amount wrong" }
        println("SMOKE: insights owners=${ins.owners.size} forecastRows=${ins.forecast.size} openActions=${ins.openActions.size}")
    }
    var vm: MainViewModel? = null
    SwingUtilities.invokeAndWait { vm = MainViewModel(app).also { it.reminderPopupShown = true } }
    Thread.sleep(1500)
    val w = 1440
    val h = 900
    listOf(
        "screen-1-scheduler" to Screen.Schedule,
        "screen-2-outlook-emails" to Screen.Emails,
        "screen-3-settings" to Screen.Settings,
        "screen-4-by-person" to Screen.Person("PRIYA SHARMA"),
        "screen-5-meetings" to Screen.Meetings,
        "screen-6-dashboard" to Screen.Dashboard,
        "screen-6a-insights" to Screen.Insights,
        "screen-6b-decisions" to Screen.Decisions,
        "screen-6c-calendar" to Screen.Calendar,
        "screen-6d-timesheet" to Screen.Timesheet,
        "screen-6e-automation" to Screen.Automation,
        "screen-6f-automation-fields" to Screen.Automation,
        "screen-7-board" to Screen.Board,
        "screen-8-table" to Screen.Table,
        "screen-9-templates" to Screen.Templates,
        "screen-10-dashboard-dark" to Screen.Dashboard,
        "screen-11-board-dark" to Screen.Board,
        "screen-12-special-portfolio" to Screen.Tracker,
        "screen-13-special-gantt" to Screen.Tracker,
        "screen-14-special-overview" to Screen.Tracker,
        "screen-15-special-sheet" to Screen.Tracker,
        "screen-16-special-workload" to Screen.Tracker,
        "screen-17-special-gantt-dark" to Screen.Tracker,
        "screen-18-commercials" to Screen.Commercials,
        "screen-19-commercials-dark" to Screen.Commercials,
    ).forEach { (name, screen) ->
        val pid = app.plans.projects.value.firstOrNull { it.name.startsWith("MINIMUM") }?.id
        com.kargroup.planner.ui.PlanScreenState.projectId = if (name.contains("portfolio")) null else pid
        com.kargroup.planner.ui.PlanScreenState.tab = when {
            name.contains("overview") -> "OVERVIEW"; name.contains("sheet") -> "SHEET"; name.contains("workload") -> "WORKLOAD"; else -> "GANTT"
        }
        com.kargroup.planner.ui.theme.KarPalette.dark = name.endsWith("-dark")
        SwingUtilities.invokeAndWait { vm!!.navigate(screen) }
        Thread.sleep(500)
        val bytes = ImageComposeScene(w, h, Density(DESKTOP_UI_SCALE, DESKTOP_FONT_SCALE)) {
            CompositionLocalProvider(LocalConfiguration provides Configuration((w / DESKTOP_UI_SCALE).toInt(), (h / DESKTOP_UI_SCALE).toInt())) {
                KarTheme { KarPlannerApp(vm = vm!!, app = app) }
            }
        }.use { scene ->
            var t = 0L
            repeat(12) { scene.render(t); t += 100_000_000L; Thread.sleep(80) }
            scene.render(t).encodeToData(EncodedImageFormat.PNG)?.bytes
        }
        if (bytes != null) File(out, "$name.png").writeBytes(bytes)
        println("SMOKE: rendered $name")
    }
    println("SMOKE: OK")
    System.exit(0)
}
}
