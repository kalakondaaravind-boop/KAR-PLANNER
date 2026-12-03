package com.kargroup.planner.data

import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes Minutes of Meeting as a Word (.docx) file in the "Discussion Points / Key Decisions /
 * Action Tracker" layout, so the file can be mailed, printed, or imported again by [MomDocImport].
 * Pure JVM (no Office libraries), so it runs on the tablet and on Windows.
 */
object MomDocExport {

    private val NAVY = "1E3A6E"
    private val BAND = "EEF3FA"
    private val DONE_FILL = "E3F4E7"
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    fun write(m: MeetingMinuteEntity, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            fun put(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(xml.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            put("[Content_Types].xml", CONTENT_TYPES)
            put("_rels/.rels", ROOT_RELS)
            put("word/_rels/document.xml.rels", DOC_RELS)
            put("word/styles.xml", STYLES)
            put("word/numbering.xml", NUMBERING)
            put("word/document.xml", document(m))
            put(
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><dc:title>${esc(m.title)}</dc:title><dc:creator>KAR Planner</dc:creator></cp:coreProperties>""",
            )
        }
    }

    /** A file-name-safe version of the meeting title. */
    fun fileName(m: MeetingMinuteEntity): String =
        (m.title.ifBlank { "Minutes of Meeting" }.replace(Regex("[\\\\/:*?\"<>|]+"), " ").replace(Regex("\\s+"), " ").trim().take(80)) + ".docx"

    // ------------------------------------------------------------------ document body

    private fun document(m: MeetingMinuteEntity): String {
        val b = StringBuilder()
        b.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")

        b.append(para("Title", "MINUTES OF MEETING"))

        // Particulars table (two columns). Re-importing reads Meeting / Date / Time / Attendees back.
        val date = runCatching { LocalDate.parse(m.meetingDate).format(dateFmt) }.getOrDefault(m.meetingDate)
        val rows = buildList {
            add("Meeting" to m.title)
            add("Date" to date)
            add("Time" to formatTime(m.meetingTime) + " IST · ${m.durationMinutes} min")
            if (m.attendees.isNotEmpty()) add("Attendees" to m.attendees.joinToString(", "))
        }
        b.append(table(listOf(22, 78), null, rows.map { listOf(it.first, it.second) }, boldFirstCol = true))
        b.append(para("Normal", ""))

        // Discussion
        b.append(para("Heading1", "Discussion Points"))
        val notes = m.discussionNotes.trim()
        if (notes.isNotEmpty()) {
            var n = 0
            notes.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
                val topic = Regex("^(\\d+)[.)]\\s+(.*)$").find(line)
                if (topic != null && !line.startsWith("•")) {
                    n++
                    b.append(para("Heading2", "$n. ${topic.groupValues[2]}"))
                } else {
                    b.append(bullet(line.trimStart('•', '-', '*', ' ')))
                }
            }
        } else if (m.agenda.isNotBlank()) {
            m.agenda.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.append(bullet(it.replace(Regex("^\\d+[.)]\\s*"), ""))) }
        } else b.append(para("Normal", "–"))

        // Decisions
        b.append(para("Heading1", "Key Decisions"))
        if (m.keyDecisions.isEmpty()) b.append(para("Normal", "–")) else m.keyDecisions.forEach { b.append(bullet(it)) }

        // Action tracker
        b.append(para("Heading1", "Action Tracker"))
        if (m.actionItems.isEmpty()) {
            b.append(para("Normal", "–"))
        } else {
            val body = m.actionItems.map { a ->
                val note = Regex("\\s*\\(Timeline: (.+)\\)\\s*$").find(a.description)
                val action = if (note != null) a.description.removeRange(note.range).trim() else a.description
                val timeline = when {
                    a.dueDate != null -> runCatching { LocalDate.parse(a.dueDate).format(dateFmt) }.getOrDefault(a.dueDate)
                    note != null -> note.groupValues[1]
                    else -> "–"
                }
                listOf(a.assignee.ifBlank { "–" }, action, timeline + if (a.completed) " ✓ Done" else "")
            }
            b.append(table(listOf(22, 56, 22), listOf("Owner", "Action", "Timeline"), body, doneRows = m.actionItems.map { it.completed }))
        }
        b.append(para("Normal", ""))
        b.append(para("Footer", "Prepared with KAR Planner · ${LocalDate.now().format(dateFmt)}"))

        b.append("""<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="567" w:footer="567" w:gutter="0"/></w:sectPr></w:body></w:document>""")
        return b.toString()
    }

    private fun formatTime(hhmm: String): String = runCatching {
        java.time.LocalTime.parse(hhmm).format(DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH))
    }.getOrDefault(hhmm)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun run(text: String, bold: Boolean = false, color: String? = null): String {
        val props = (if (bold) "<w:b/>" else "") + (if (color != null) "<w:color w:val=\"$color\"/>" else "")
        return "<w:r>" + (if (props.isNotEmpty()) "<w:rPr>$props</w:rPr>" else "") + "<w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r>"
    }

    private fun para(style: String, text: String) =
        "<w:p><w:pPr><w:pStyle w:val=\"$style\"/></w:pPr>${if (text.isEmpty()) "" else run(text)}</w:p>"

    private fun bullet(text: String) =
        "<w:p><w:pPr><w:pStyle w:val=\"ListParagraph\"/><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"1\"/></w:numPr></w:pPr>${run(text)}</w:p>"

    /** A bordered table; widths in percent. The header row (if any) is navy with white text. */
    private fun table(
        widths: List<Int>,
        header: List<String>?,
        rows: List<List<String>>,
        boldFirstCol: Boolean = false,
        doneRows: List<Boolean> = emptyList(),
    ): String {
        val total = 9638
        val grid = widths.map { total * it / 100 }
        val b = StringBuilder()
        b.append("<w:tbl><w:tblPr><w:tblW w:w=\"$total\" w:type=\"dxa\"/><w:tblBorders>")
        listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach {
            b.append("<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"B8C4D6\"/>")
        }
        b.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:top w:w=\"50\" w:type=\"dxa\"/><w:left w:w=\"100\" w:type=\"dxa\"/><w:bottom w:w=\"50\" w:type=\"dxa\"/><w:right w:w=\"100\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr>")
        b.append("<w:tblGrid>").append(grid.joinToString("") { "<w:gridCol w:w=\"$it\"/>" }).append("</w:tblGrid>")
        fun cell(i: Int, text: String, fill: String?, bold: Boolean, color: String?) =
            "<w:tc><w:tcPr><w:tcW w:w=\"${grid[i]}\" w:type=\"dxa\"/>" +
                (if (fill != null) "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"$fill\"/>" else "") +
                "</w:tcPr>" + text.lines().ifEmpty { listOf("") }.joinToString("") {
                    "<w:p><w:pPr><w:pStyle w:val=\"TableText\"/></w:pPr>${run(it, bold, color)}</w:p>"
                } + "</w:tc>"
        if (header != null) {
            b.append("<w:tr><w:trPr><w:tblHeader/></w:trPr>")
            header.forEachIndexed { i, h -> b.append(cell(i, h, NAVY, true, "FFFFFF")) }
            b.append("</w:tr>")
        }
        rows.forEachIndexed { r, row ->
            val fill = when {
                doneRows.getOrNull(r) == true -> DONE_FILL
                header != null && r % 2 == 1 -> BAND
                header == null -> if (r % 2 == 0) BAND else null
                else -> null
            }
            b.append("<w:tr><w:trPr><w:cantSplit/></w:trPr>")
            row.forEachIndexed { i, t -> b.append(cell(i, t, fill, boldFirstCol && i == 0, if (boldFirstCol && i == 0) NAVY else null)) }
            b.append("</w:tr>")
        }
        b.append("</w:tbl>")
        return b.toString()
    }

    // ------------------------------------------------------------------ package parts

    private const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>"""

    private const val ROOT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>"""

    private const val DOC_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/></Relationships>"""

    private const val NUMBERING = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:abstractNum w:abstractNumId="0"><w:multiLevelType w:val="hybridMultilevel"/><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="bullet"/><w:lvlText w:val="•"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="567" w:hanging="283"/></w:pPr></w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>"""

    private const val STYLES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri" w:eastAsia="Calibri"/><w:sz w:val="20"/><w:szCs w:val="20"/><w:lang w:val="en-IN"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="80" w:line="259" w:lineRule="auto"/><w:jc w:val="both"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="12" w:space="4" w:color="C9A227"/></w:pBdr><w:spacing w:after="160"/><w:jc w:val="left"/></w:pPr><w:rPr><w:b/><w:color w:val="1E3A6E"/><w:spacing w:val="20"/><w:sz w:val="32"/><w:szCs w:val="32"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:pBdr><w:bottom w:val="single" w:sz="6" w:space="2" w:color="1E3A6E"/></w:pBdr><w:spacing w:before="240" w:after="100"/><w:jc w:val="left"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:color w:val="1E3A6E"/><w:sz w:val="26"/><w:szCs w:val="26"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="160" w:after="60"/><w:jc w:val="left"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:color w:val="2B5BA8"/><w:sz w:val="22"/><w:szCs w:val="22"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="ListParagraph"><w:name w:val="List Paragraph"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="60"/><w:ind w:left="720"/></w:pPr></w:style><w:style w:type="paragraph" w:styleId="TableText"><w:name w:val="Table Text"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="0"/><w:jc w:val="left"/></w:pPr></w:style><w:style w:type="paragraph" w:styleId="Footer"><w:name w:val="footer"/><w:basedOn w:val="Normal"/><w:pPr><w:jc w:val="left"/></w:pPr><w:rPr><w:i/><w:color w:val="6B7A90"/><w:sz w:val="16"/><w:szCs w:val="16"/></w:rPr></w:style></w:styles>"""
}
