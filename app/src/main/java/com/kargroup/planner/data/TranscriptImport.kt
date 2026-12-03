package com.kargroup.planner.data

import java.time.LocalDate

/**
 * Turns a meeting transcript (Teams / Zoom .vtt, or plain text such as "Name: what was said")
 * into a draft of Minutes of Meeting. It is rule-based: it finds who spoke, groups the talk into
 * five-minute parts, and picks out sentences that sound like decisions or actions. The result is a
 * first draft that the user reviews in the MoM editor, not a finished record.
 */
object TranscriptImport {

    data class Cue(val startSec: Int, val speaker: String, val text: String)

    // ------------------------------------------------------------------ reading cues

    fun parseCues(raw: String): List<Cue> {
        val cues = ArrayList<Cue>()
        var t = 0
        var lastTimeLine = -10
        val lines = raw.removePrefix("﻿").lines()
        val voice = Regex("^<v\\s+([^>]+)>(.*?)(</v>)?$")
        val stamp = Regex("^(\\d{1,2}):(\\d{2}):(\\d{2})(?:[.,]\\d+)?\\s*-->")
        val shortStamp = Regex("^(\\d{1,2}):(\\d{2})(?:[.,]\\d+)?\\s*-->")
        val colon = Regex("^([\\p{L}][\\p{L} .'’-]{1,40}):\\s+(.+)$")
        val spaced = Regex("^(?:\\[)?(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?:\\])?\\s+([\\p{L}][\\p{L} .'’-]{1,40})$")
        var pendingSpeaker: String? = null
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty()) { pendingSpeaker = null; continue }
            if (line.equals("WEBVTT", true) || line.startsWith("NOTE") || line.startsWith("STYLE")) continue
            val ms = stamp.find(line)
            if (ms != null) { t = ms.groupValues[1].toInt() * 3600 + ms.groupValues[2].toInt() * 60 + ms.groupValues[3].toInt(); lastTimeLine = idx; continue }
            val mss = shortStamp.find(line)
            if (mss != null) { t = mss.groupValues[1].toInt() * 60 + mss.groupValues[2].toInt(); lastTimeLine = idx; continue }
            if (Regex("^[0-9a-fA-F-]{8,}(/\\d+-\\d+)?$").matches(line) || Regex("^\\d+$").matches(line)) continue // cue ids
            val mv = voice.find(line)
            if (mv != null) { add(cues, t, mv.groupValues[1].trim(), mv.groupValues[2].trim()); continue }
            val msp = spaced.find(line)
            if (msp != null) {
                t = if (msp.groupValues[3].isNotEmpty()) msp.groupValues[1].toInt() * 3600 + msp.groupValues[2].toInt() * 60 + msp.groupValues[3].toInt()
                else msp.groupValues[1].toInt() * 60 + msp.groupValues[2].toInt()
                pendingSpeaker = msp.groupValues[4].trim(); continue
            }
            val ps = pendingSpeaker
            if (ps != null) { add(cues, t, ps, line); continue }
            val mc = colon.find(line)
            if (mc != null) { add(cues, t, mc.groupValues[1].trim(), mc.groupValues[2].trim()); continue }
            // continuation of the previous speaker's sentence
            if (cues.isNotEmpty() && idx - lastTimeLine <= 3) {
                val last = cues.removeAt(cues.lastIndex)
                cues.add(last.copy(text = last.text + " " + line))
            }
        }
        return cues.map { it.copy(text = clean(it.text)) }.filter { it.text.isNotBlank() }
    }

    private fun add(cues: MutableList<Cue>, t: Int, speaker: String, text: String) {
        val s = clean(speaker)
        val body = text.replace(Regex("</?v[^>]*>"), "")
        if (cues.isNotEmpty() && cues.last().speaker == s && t - cues.last().startSec < 60) {
            val last = cues.removeAt(cues.lastIndex)
            cues.add(last.copy(text = last.text + " " + body))
        } else cues.add(Cue(t, s, body))
    }

    private fun clean(s: String) = s.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()

    // ------------------------------------------------------------------ building the draft

    private val decisionWords = Regex("\\b(we (have )?decided|decided to|agreed|we agree|approved|finali[sz]ed|confirmed that|let'?s go with|going ahead with|go ahead with)\\b", RegexOption.IGNORE_CASE)
    private val actionWords = Regex("\\b(will|shall|i'll|we'll|need to|needs to|has to|have to|action item|please|follow up|follow-up|to be shared|can you)\\b", RegexOption.IGNORE_CASE)
    private val fillerStart = Regex("^(yes|yeah|okay|ok|right|sure|thanks|thank you|hi|hello|good morning|um|so)\\b[ ,.!]*$", RegexOption.IGNORE_CASE)

    fun toParsed(raw: String, fileName: String, fileDate: LocalDate): ParsedMom {
        val cues = parseCues(raw)
        require(cues.isNotEmpty()) { "No spoken text was found. Use a .vtt transcript or lines like \"Name: text\"." }

        // five-minute parts
        val parts = cues.groupBy { it.startSec / 300 }.toSortedMap()
        val agenda = ArrayList<String>()
        val discussion = StringBuilder()
        var n = 0
        for ((block, list) in parts) {
            n++
            val from = block * 5
            val title = "Part $n (${"%d".format(from)}–${from + 5} min)"
            agenda.add(title)
            if (discussion.isNotEmpty()) discussion.append("\n\n")
            discussion.append("$n. $title")
            list.filter { it.text.split(' ').size >= 6 }.take(14).forEach {
                discussion.append("\n• ${it.speaker}: ${it.text.take(320)}")
            }
        }

        val sentences = cues.flatMap { c -> splitSentences(c.text).map { c to it } }
        val decisions = sentences.filter { (_, s) -> decisionWords.containsMatchIn(s) && s.length >= 20 }
            .map { (_, s) -> s.trim().trimEnd('.') }.distinct().take(15)

        val actions = ArrayList<ParsedAction>()
        for ((cue, s) in sentences) {
            if (s.length < 25 || s.endsWith("?") || fillerStart.matches(s) || !actionWords.containsMatchIn(s)) continue
            if (decisionWords.containsMatchIn(s)) continue
            val owner = ownerOf(s, cue.speaker)
            val (text, timeline) = splitTimeline(s, fileDate)
            if (actions.none { it.action.equals(text, true) }) actions.add(ParsedAction(owner, text, timeline))
            if (actions.size >= 25) break
        }

        return ParsedMom(
            heading = fileName.substringBeforeLast('.').replace('_', ' ').trim(),
            explicitTitle = null,
            date = fileDate.toString(),
            time = null,
            attendees = cues.map { it.speaker }.distinct().take(30),
            agenda = agenda.mapIndexed { i, a -> "${i + 1}. $a" }.joinToString("\n"),
            discussion = discussion.toString(),
            decisions = decisions,
            actions = actions,
        )
    }

    private fun splitSentences(text: String): List<String> =
        text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun ownerOf(sentence: String, speaker: String): String {
        if (Regex("^(i|i'll|i will)\\b", RegexOption.IGNORE_CASE).containsMatchIn(sentence)) return speaker
        Regex("^([A-Z][a-z]+(?: [A-Z][a-z]+)?)[, ]+(?:will|to|please|can you|shall)\\b").find(sentence)?.let { return it.groupValues[1] }
        Regex("\\b([A-Z][a-z]+)[, ]+(?:please|can you)\\b").find(sentence)?.let { return it.groupValues[1] }
        return ""
    }

    private fun splitTimeline(sentence: String, today: LocalDate): Pair<String, String> {
        val words = sentence.trimEnd('.', '!').split(Regex("\\s+")).toMutableList()
        for (n in 4 downTo 1) {
            if (words.size <= n + 2) continue
            val phrase = words.takeLast(n).joinToString(" ")
            if (MomDocImport.resolveTimeline(phrase, today) != null) {
                var cut = words.size - n
                if (cut > 0 && words[cut - 1].lowercase() in setOf("by", "on", "before", "until", "till")) cut--
                return words.take(cut).joinToString(" ").trimEnd(',', ' ') to phrase
            }
        }
        return words.joinToString(" ") to ""
    }
}
