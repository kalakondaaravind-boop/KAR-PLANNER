package com.kargroup.planner.data

import java.time.LocalDate

/** One activity read from a line of typed or pasted text. */
data class QuickItem(
    val text: String,
    val priority: String? = null,
    val dueDate: String? = null,
    val assignee: String? = null,
)

/**
 * Turns plain lines into activities, e.g. "Send Airtel deck to finance @Falguni by Friday !high".
 *  - "@Name" (use _ for a space: @Joydeep_Ray) sets the owner
 *  - "!high", "!vh" (very high) or "!med" sets the priority
 *  - a date phrase at the end ("by Monday", "tomorrow", "end of next week", "16 Dec") sets the due date
 * Leading bullets, numbers and "[ ]" tick-boxes are ignored, so a list can be pasted from Word or e-mail.
 */
object QuickParse {

    fun parseList(text: String, today: LocalDate): List<QuickItem> =
        text.lines().mapNotNull { parse(it, today) }

    fun parse(line: String, today: LocalDate): QuickItem? {
        val lead = Regex("^\\s*(\\[[ xX]?\\]|[•·▪●*\\-–]|\\(?\\d{1,3}[.)])\\s*")
        var s = line.trim()
        repeat(3) { s = s.replace(lead, "").trim() } // "- [ ] 1. text"
        if (s.isEmpty()) return null

        var assignee: String? = null
        Regex("(^|\\s)@([\\p{L}][\\p{L}._-]*)").find(s)?.let {
            assignee = it.groupValues[2].replace('_', ' ').trim('.', '-', ' ').uppercase()
            s = s.removeRange(it.range).trim()
        }
        var priority: String? = null
        Regex("(^|\\s)!(vh|veryhigh|urgent|high|h|med|medium|m)\\b", RegexOption.IGNORE_CASE).find(s)?.let {
            priority = when (it.groupValues[2].lowercase()) {
                "vh", "veryhigh", "urgent" -> Priority.VERY_HIGH
                "high", "h" -> Priority.HIGH
                else -> Priority.MEDIUM
            }
            s = s.removeRange(it.range).trim()
        }

        // Longest date phrase (up to 4 words) at the end of the line that means one clear date.
        var due: String? = null
        val words = s.split(Regex("\\s+")).toMutableList()
        loop@ for (n in 4 downTo 1) {
            if (words.size <= n) continue
            val phrase = words.takeLast(n).joinToString(" ")
            val d = MomDocImport.resolveTimeline(phrase, today) ?: continue
            var cut = words.size - n
            if (cut > 0 && words[cut - 1].lowercase() in setOf("by", "on", "due", "before", "till", "until")) cut--
            due = d.toString()
            while (words.size > cut) words.removeAt(words.size - 1)
            break@loop
        }
        val title = words.joinToString(" ").trim().trimEnd(',', ';', '-', '–').trim()
        if (title.isEmpty()) return null
        return QuickItem(title.uppercase(), priority, due, assignee)
    }
}
