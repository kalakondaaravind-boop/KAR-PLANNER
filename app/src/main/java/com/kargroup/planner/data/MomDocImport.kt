package com.kargroup.planner.data

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** One row of the "Action Tracker" table in an imported Word document. */
data class ParsedAction(val owner: String, val action: String, val timeline: String, val done: Boolean = false)

/** What was read from a "Discussion Points" Word document. */
data class ParsedMom(
    /** Text of the first main heading (e.g. "Discussion Points"), or null. */
    val heading: String?,
    /** Explicit "Meeting: ..." line, if the document has one. */
    val explicitTitle: String?,
    /** yyyy-MM-dd from an explicit "Date:" line, else the document's created date, else null. */
    val date: String?,
    /** HH:mm from an explicit "Time:" line, else null. */
    val time: String?,
    val attendees: List<String>,
    /** Section titles, numbered ("1. Monthly Focus"), one per line. */
    val agenda: String,
    /** Every section with its bullets. */
    val discussion: String,
    val decisions: List<String>,
    val actions: List<ParsedAction>,
)

/**
 * Reads a Word (.docx) file in the "Discussion Points / Key Decisions / Action Tracker" format and
 * turns it into Minutes of Meeting. Importing the same document again updates the same MoM
 * instead of creating a duplicate. Pure JVM code, so it runs on the tablet and on Windows.
 *
 * Document layout understood:
 *  - Heading 1 "Discussion Points" followed by Heading 2 topics ("1. Monthly Focus") with bullets
 *  - Heading 1 "Key Decisions" followed by bullets
 *  - Heading 1 "Action Tracker" followed by a table (Owner | Action | Timeline)
 *  - optional lines at the top: "Meeting: ...", "Date: 27 Nov 2026", "Time: 10:30", "Attendees: A, B"
 *    (an "Attendees" heading with bullets also works)
 */
object MomDocImport {

    private enum class Section { PREAMBLE, DISCUSSION, AGENDA, DECISIONS, ACTIONS, ATTENDEES }

    // ------------------------------------------------------------------ reading the .docx

    fun parse(input: InputStream): ParsedMom {
        var documentXml: ByteArray? = null
        var coreXml: ByteArray? = null
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when (e.name) {
                    "word/document.xml" -> documentXml = zip.readBytes()
                    "docProps/core.xml" -> coreXml = zip.readBytes()
                }
            }
        }
        val doc = documentXml ?: error("This is not a Word (.docx) file")
        val created = coreXml?.let { createdDate(it) }
        return parseBody(readXml(doc), created)
    }

    private fun readXml(bytes: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = false
        f.isExpandEntityReferences = false
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        return f.newDocumentBuilder().parse(bytes.inputStream()).documentElement
    }

    private fun createdDate(core: ByteArray): String? = runCatching {
        val root = readXml(core)
        for (tag in listOf("dcterms:created", "dcterms:modified")) {
            val n = root.getElementsByTagName(tag)
            if (n.length > 0) {
                val t = n.item(0).textContent.trim()
                // Word stores UTC; the planner works in IST.
                val instant = java.time.Instant.parse(t)
                return@runCatching instant.atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate().toString()
            }
        }
        null
    }.getOrNull()

    private fun children(e: Element, tag: String): List<Element> {
        val out = ArrayList<Element>()
        var c = e.firstChild
        while (c != null) {
            if (c.nodeType == Node.ELEMENT_NODE && c.nodeName == tag) out.add(c as Element)
            c = c.nextSibling
        }
        return out
    }

    /** Visible text of a paragraph (all runs), with tabs and line breaks turned into spaces. */
    private fun paragraphText(p: Element): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            var c = n.firstChild
            while (c != null) {
                if (c.nodeType == Node.ELEMENT_NODE) {
                    when (c.nodeName) {
                        "w:t" -> sb.append(c.textContent)
                        "w:tab", "w:br" -> sb.append(' ')
                        "w:del" -> {} // deleted tracked-change text is not part of the document
                        else -> walk(c)
                    }
                }
                c = c.nextSibling
            }
        }
        walk(p)
        return clean(sb.toString())
    }

    private fun clean(s: String) = s.replace(' ', ' ').replace(Regex("\\s+"), " ").trim()

    private fun styleOf(p: Element): String {
        val ppr = children(p, "w:pPr").firstOrNull() ?: return ""
        return children(ppr, "w:pStyle").firstOrNull()?.getAttribute("w:val").orEmpty().replace(" ", "").lowercase()
    }

    private fun headingLevel(style: String): Int = when {
        style == "title" -> 1
        style.startsWith("heading") -> style.removePrefix("heading").toIntOrNull() ?: 0
        else -> 0
    }

    private fun tableRows(tbl: Element): List<List<String>> = children(tbl, "w:tr").map { tr ->
        children(tr, "w:tc").map { tc ->
            children(tc, "w:p").map { paragraphText(it) }.filter { it.isNotEmpty() }.joinToString("\n")
        }
    }

    // ------------------------------------------------------------------ interpreting it

    private fun parseBody(root: Element, createdDate: String?): ParsedMom {
        val body = children(root, "w:body").firstOrNull() ?: error("The Word file has no content")

        var heading: String? = null
        var title: String? = null
        var date: String? = null
        var time: String? = null
        val attendees = ArrayList<String>()
        val agendaTitles = ArrayList<String>()
        val agendaExtra = ArrayList<String>()
        val topics = ArrayList<Pair<String, MutableList<String>>>()
        val decisions = ArrayList<String>()
        val actions = ArrayList<ParsedAction>()

        var section = Section.PREAMBLE
        var current: MutableList<String>? = null

        fun startTopic(name: String) {
            agendaTitles.add(name)
            current = ArrayList<String>().also { topics.add(name to it) }
        }

        var c = body.firstChild
        while (c != null) {
            val node = c
            c = c.nextSibling
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val el = node as Element

            if (el.nodeName == "w:tbl") {
                val rows = tableRows(el)
                val found = readActionTable(rows, section == Section.ACTIONS)
                if (found != null) {
                    actions.addAll(found)
                } else {
                    // A "Particulars" table: Meeting / Date / Time / Attendees in two columns.
                    rows.forEach { r ->
                        val key = r.getOrNull(0).orEmpty().lowercase().trim().trimEnd(':').trim()
                        val v = r.getOrNull(1).orEmpty().lines().map { clean(it) }.filter { it.isNotEmpty() }.joinToString(", ")
                        if (v.isNotEmpty()) when (key) {
                            "meeting", "title", "subject", "meeting title" -> title = v
                            "date", "meeting date" -> date = parseDate(v, null)?.toString() ?: date
                            "time", "meeting time" -> time = parseTime(v) ?: time
                            "attendees", "participants" -> attendees.addAll(splitNames(v))
                        }
                    }
                }
                continue
            }
            if (el.nodeName != "w:p") continue

            val text = paragraphText(el)
            if (text.isEmpty()) continue
            val level = headingLevel(styleOf(el))

            if (level == 1) {
                if (heading == null) heading = text
                section = classifyHeading(text)
                if (section == Section.DISCUSSION) current = null
                continue
            }
            if (level >= 2) {
                if (section == Section.DISCUSSION || section == Section.PREAMBLE) {
                    section = Section.DISCUSSION
                    startTopic(stripNumbering(text))
                } else {
                    // a sub-heading inside Decisions / Actions / Attendees: treat as an ordinary line
                    when (section) {
                        Section.DECISIONS -> decisions.add(stripBullet(text))
                        else -> {}
                    }
                }
                continue
            }

            val line = stripBullet(text)
            // "Date: ...", "Time: ...", "Meeting: ...", "Attendees: ..." in the lines before the first topic
            if (section == Section.PREAMBLE || (section == Section.DISCUSSION && topics.isEmpty())) {
                val kv = Regex("^(meeting|title|date|time|attendees|participants)\\s*[:\\-–]\\s*(.+)$", RegexOption.IGNORE_CASE).find(line)
                if (kv != null) {
                    val key = kv.groupValues[1].lowercase()
                    val value = kv.groupValues[2].trim()
                    when (key) {
                        "meeting", "title" -> title = value
                        "date" -> date = parseDate(value, null)?.toString() ?: date
                        "time" -> time = parseTime(value) ?: time
                        else -> attendees.addAll(splitNames(value))
                    }
                    continue
                }
            }
            when (section) {
                Section.DISCUSSION, Section.PREAMBLE -> {
                    if (current == null) startTopic("General")
                    current!!.add(line)
                }
                Section.AGENDA -> agendaExtra.add(stripNumbering(line))
                Section.DECISIONS -> decisions.add(line)
                Section.ATTENDEES -> attendees.addAll(splitNames(line))
                Section.ACTIONS -> {}
            }
        }

        require(topics.isNotEmpty() || decisions.isNotEmpty() || actions.isNotEmpty()) {
            "No discussion points, key decisions or action tracker were found in this document"
        }

        val agendaAll = (if (agendaTitles.isNotEmpty()) agendaTitles else agendaExtra)
        val agenda = agendaAll.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")
        val discussion = topics.mapIndexed { i, (name, bullets) ->
            buildString {
                append("${i + 1}. $name")
                bullets.forEach { append("\n• ").append(it) }
            }
        }.joinToString("\n\n")

        return ParsedMom(
            heading = heading,
            explicitTitle = title,
            date = date ?: createdDate,
            time = time,
            attendees = attendees.distinct(),
            agenda = agenda,
            discussion = discussion,
            decisions = decisions,
            actions = actions,
        )
    }

    private fun classifyHeading(text: String): Section {
        val t = text.lowercase()
        return when {
            "decision" in t -> Section.DECISIONS
            "action" in t || "next step" in t -> Section.ACTIONS
            "attendee" in t || "participant" in t -> Section.ATTENDEES
            "agenda" in t -> Section.AGENDA
            else -> Section.DISCUSSION
        }
    }

    private fun readActionTable(rows: List<List<String>>, inActionSection: Boolean): List<ParsedAction>? {
        if (rows.isEmpty()) return null
        val header = rows.first().map { it.lowercase() }
        fun col(vararg keys: String) = header.indexOfFirst { h -> keys.any { it in h } }
        val owner = col("owner", "responsib", "assignee", "assigned", "who")
        val action = col("action", "task", "description", "item")
        val timeline = col("timeline", "due", "deadline", "by when", "target", "date")
        val looksLikeActions = owner >= 0 && action >= 0
        if (!looksLikeActions && !inActionSection) return null
        // Without a recognisable header, fall back to Owner | Action | Timeline order.
        val hasHeader = looksLikeActions
        val oi = if (hasHeader) owner else 0
        val ai = if (hasHeader) action else 1
        val ti = if (hasHeader) timeline else 2
        return rows.drop(if (hasHeader) 1 else 0).mapNotNull { r ->
            val a = joinLines(r.getOrNull(ai).orEmpty())
            val rawTimeline = joinLines(r.getOrNull(ti).orEmpty())
            val done = Regex("\\s*✓\\s*done\\s*$", RegexOption.IGNORE_CASE).containsMatchIn(rawTimeline)
            if (a.isBlank()) null
            else ParsedAction(
                owner = clean(r.getOrNull(oi).orEmpty()).let { if (it in DASHES) "" else it },
                action = a,
                timeline = rawTimeline.replace(Regex("\\s*✓\\s*done\\s*$", RegexOption.IGNORE_CASE), "").trim().let { if (it in DASHES) "" else it },
                done = done,
            )
        }
    }

    /** A table cell with several paragraphs becomes one line: "a;" + "b" -> "a; b". */
    private fun joinLines(cell: String) = cell.lines().map { clean(it).trimEnd(';', ' ') }.filter { it.isNotEmpty() }.joinToString("; ")

    private val DASHES = setOf("-", "–", "—", "n/a", "na", "tbd", "")

    private fun stripBullet(s: String) = s.trimStart('•', '·', '▪', '●', '-', '–', '*', ' ').trim()

    private fun stripNumbering(s: String) = s.replace(Regex("^\\s*\\(?\\d+[.)]\\s*"), "").trim()

    private fun splitNames(s: String) = s.split(',', ';', '\n').map { clean(it) }.filter { it.isNotEmpty() }

    // ------------------------------------------------------------------ turning it into a MoM

    /**
     * Builds the MoM to save. If a meeting with the same title and date already exists it is
     * updated: document content replaces agenda, discussion and decisions; action items that are
     * already there keep their id and "completed" state; items that are not in the document are kept.
     */
    fun toMeeting(parsed: ParsedMom, existingMeetings: List<MeetingMinuteEntity>, today: LocalDate): MeetingMinuteEntity {
        val date = parsed.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        val title = parsed.explicitTitle?.takeIf { it.isNotBlank() }
            ?: "${parsed.heading?.takeIf { it.isNotBlank() } ?: "Discussion Points"} – ${DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(date)}"
        val old = existingMeetings.firstOrNull { it.meetingDate == date.toString() && sameTitle(it.title, title) }

        val incoming = parsed.actions.map { a ->
            val due = resolveTimeline(a.timeline, date)
            val note = if (a.timeline.isNotBlank() && due == null) " (Timeline: ${a.timeline})" else ""
            MeetingActionItem(description = a.action + note, assignee = a.owner, dueDate = due?.toString(), completed = a.done)
        }
        val merged = ArrayList<MeetingActionItem>()
        val oldItems = old?.actionItems.orEmpty()
        val used = HashSet<String>()
        incoming.forEach { item ->
            val match = oldItems.firstOrNull { it.id !in used && norm(it.description) == norm(item.description) && norm(it.assignee) == norm(item.assignee) }
            if (match != null) {
                used.add(match.id)
                merged.add(item.copy(id = match.id, completed = match.completed || item.completed, dueDate = item.dueDate ?: match.dueDate))
            } else merged.add(item)
        }
        merged.addAll(oldItems.filter { it.id !in used })

        return (old ?: MeetingMinuteEntity(title = title, meetingDate = date.toString(), meetingTime = parsed.time ?: "10:00", durationMinutes = 60)).copy(
            title = old?.title ?: title,
            meetingTime = parsed.time ?: old?.meetingTime ?: "10:00",
            attendees = ((old?.attendees.orEmpty()) + parsed.attendees).distinct(),
            agenda = parsed.agenda.ifBlank { old?.agenda.orEmpty() },
            discussionNotes = parsed.discussion.ifBlank { old?.discussionNotes.orEmpty() },
            keyDecisions = parsed.decisions.ifEmpty { old?.keyDecisions.orEmpty() },
            actionItems = merged,
        )
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    private fun sameTitle(a: String, b: String) = norm(a) == norm(b)

    // ------------------------------------------------------------------ dates ("By Monday", "End of next week" ...)

    private val monthNames = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val dayNames = mapOf(
        "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY,
    )

    private fun parseTime(s: String): String? {
        Regex("(\\d{1,2})[:.](\\d{2})\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(s)?.let {
            return to24(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
        }
        Regex("(\\d{1,2})\\s*(am|pm)", RegexOption.IGNORE_CASE).find(s)?.let {
            return to24(it.groupValues[1].toInt(), 0, it.groupValues[2])
        }
        return null
    }

    private fun to24(h: Int, min: Int, ampm: String): String? {
        var hh = h
        val ap = ampm.lowercase()
        if (ap == "pm" && hh < 12) hh += 12
        if (ap == "am" && hh == 12) hh = 0
        return if (hh in 0..23 && min in 0..59) "%02d:%02d".format(hh, min) else null
    }

    /**
     * Turns a timeline cell into a due date, relative to the meeting date. Only text that means one
     * clear date is converted ("By Monday", "End of next week", "16 Nov"); anything vague such as
     * "Weekly", "Ongoing", "Next MBR" or "2 months / Mar 31" returns null and stays as text.
     */
    fun resolveTimeline(raw: String, meeting: LocalDate): LocalDate? {
        val t = raw.lowercase().trim().trimEnd('.')
            .replace(Regex("^(by|on|before|latest|till|until|due)\\s+"), "")
            .replace(Regex("^(the)\\s+"), "").trim()
        if (t.isEmpty()) return null
        when (t) {
            "today", "eod", "end of day" -> return meeting
            "tomorrow", "tmrw" -> return meeting.plusDays(1)
        }
        Regex("^(end of|eo)\\s+(the\\s+)?(this|next)?\\s*week$").find(t)?.let {
            val friday = meeting.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusDays(4)
            val f = if (it.groupValues[3] == "next") friday.plusWeeks(1) else friday
            return if (f < meeting) f.plusWeeks(1) else f
        }
        Regex("^(end of|eo)\\s+(the\\s+)?(this|next)?\\s*month$").find(t)?.let {
            val ym = YearMonth.from(meeting).let { ym -> if (it.groupValues[3] == "next") ym.plusMonths(1) else ym }
            return ym.atEndOfMonth()
        }
        Regex("^in\\s+(\\d+)\\s+(day|days|week|weeks)$").find(t)?.let {
            val n = it.groupValues[1].toLong()
            return if (it.groupValues[2].startsWith("week")) meeting.plusWeeks(n) else meeting.plusDays(n)
        }
        Regex("^(this|next)?\\s*(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)$").find(t)?.let {
            val dow = dayNames.getValue(it.groupValues[2].take(3))
            return if (it.groupValues[1] == "next") {
                meeting.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(dow))
            } else meeting.with(TemporalAdjusters.next(dow))
        }
        return parseDate(t, meeting)
    }

    /** Explicit dates: 2026-11-30, 30/11/2026, 16 Nov, 16 November 2026, Nov 16, March 31. Day-first for numbers (India). */
    fun parseDate(raw: String, reference: LocalDate?): LocalDate? {
        val t = raw.lowercase().trim().trimEnd('.').replace(Regex("(?<=\\d)(st|nd|rd|th)\\b"), "").replace(",", " ").replace(Regex("\\s+"), " ")
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(t)?.let {
            return runCatching { LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }.getOrNull()
        }
        Regex("^(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{2,4})$").find(t)?.let {
            val y = it.groupValues[3].toInt().let { v -> if (v < 100) 2000 + v else v }
            return runCatching { LocalDate.of(y, it.groupValues[2].toInt(), it.groupValues[1].toInt()) }.getOrNull()
        }
        fun month(s: String) = monthNames.indexOf(s.take(3)).takeIf { it >= 0 }?.plus(1)
        val dm = Regex("^(\\d{1,2})\\s+([a-z]{3,9})(?:\\s+(\\d{4}))?$").find(t)
        val md = Regex("^([a-z]{3,9})\\s+(\\d{1,2})(?:\\s+(\\d{4}))?$").find(t)
        val (d, mo, y) = when {
            dm != null -> Triple(dm.groupValues[1].toInt(), month(dm.groupValues[2]), dm.groupValues[3])
            md != null -> Triple(md.groupValues[2].toInt(), month(md.groupValues[1]), md.groupValues[3])
            else -> return null
        }
        if (mo == null) return null
        if (y.isNotEmpty()) return runCatching { LocalDate.of(y.toInt(), mo, d) }.getOrNull()
        val base = reference ?: LocalDate.now()
        val thisYear = runCatching { LocalDate.of(base.year, mo, d) }.getOrNull() ?: return null
        return if (reference != null && thisYear < reference) thisYear.plusYears(1) else thisYear
    }
}
