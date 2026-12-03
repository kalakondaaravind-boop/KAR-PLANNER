package com.kargroup.planner.desktop

import com.kargroup.planner.data.ui
import com.kargroup.planner.data.MeetingMinuteEntity
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.util.Ist
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One person's row in the scorecard. */
data class OwnerScore(
    val name: String,
    val open: Int,
    val overdue: Int,
    val dueThisWeek: Int,
    val done30: Int,
    /** Share of the last 90 days' completed activities closed on or before the target date. */
    val onTimePct: Int?,
    val avgDaysToClose: Double?,
)

data class Bucket(val label: String, val count: Int, val danger: Boolean = false)

/** Open activities per person for each of the next four weeks. */
data class ForecastRow(val name: String, val weeks: List<Int>, val noDate: Int)

data class HealthItem(val label: String, val count: Int, val hint: String)

/** An open action item from a meeting. */
data class OpenAction(val meeting: MeetingMinuteEntity, val assignee: String, val text: String, val dueDate: String?, val ageDays: Long, val overdueDays: Long)

data class Insights(
    val owners: List<OwnerScore>,
    val overdueBuckets: List<Bucket>,
    val ageBuckets: List<Bucket>,
    val forecastWeeks: List<String>,
    val forecast: List<ForecastRow>,
    val health: List<HealthItem>,
    val openActions: List<OpenAction>,
)

/** Pure calculations behind the Insights and Decisions & actions screens. */
object InsightsCalc {
    private const val UNASSIGNED = "UNASSIGNED"

    private fun owner(t: TaskEntity) = t.assignee?.trim()?.ui()?.ifBlank { null } ?: UNASSIGNED
    private fun date(millis: Long?): LocalDate? = millis?.let { Instant.ofEpochMilli(it).atZone(Ist.ZONE).toLocalDate() }

    fun compute(tasks: List<TaskEntity>, meetings: List<MeetingMinuteEntity>, today: LocalDate = Ist.today()): Insights {
        val open = tasks.filter { !it.done }
        fun due(t: TaskEntity) = Ist.parse(t.dueDate)
        val overdue = open.filter { t -> due(t)?.isBefore(today) == true }

        // ---- scorecard
        val since30 = today.minusDays(30)
        val since90 = today.minusDays(90)
        val weekEnd = today.plusDays(7)
        val owners = tasks.groupBy { owner(it) }.map { (name, list) ->
            val o = list.filter { !it.done }
            val done90 = list.filter { it.done && (date(it.completedAt)?.let { d -> !d.isBefore(since90) } == true) }
            val withDue = done90.filter { Ist.parse(it.dueDate) != null }
            val onTime = withDue.count { t -> !date(t.completedAt)!!.isAfter(Ist.parse(t.dueDate)!!) }
            val days = done90.mapNotNull { t ->
                val c = date(t.completedAt) ?: return@mapNotNull null
                ChronoUnit.DAYS.between(date(t.createdAt) ?: return@mapNotNull null, c).coerceAtLeast(0).toDouble()
            }
            OwnerScore(
                name = name,
                open = o.size,
                overdue = o.count { t -> due(t)?.isBefore(today) == true },
                dueThisWeek = o.count { t -> due(t)?.let { !it.isBefore(today) && it.isBefore(weekEnd) } == true },
                done30 = list.count { it.done && date(it.completedAt)?.let { d -> !d.isBefore(since30) } == true },
                onTimePct = if (withDue.isEmpty()) null else onTime * 100 / withDue.size,
                avgDaysToClose = days.takeIf { it.isNotEmpty() }?.average(),
            )
        }.filter { it.open > 0 || it.done30 > 0 }
            .sortedWith(compareByDescending<OwnerScore> { it.overdue }.thenByDescending { it.open })

        // ---- ageing
        fun daysLate(t: TaskEntity) = ChronoUnit.DAYS.between(due(t)!!, today)
        val overdueBuckets = listOf(
            Bucket("1–7 days", overdue.count { daysLate(it) in 1..7 }),
            Bucket("8–30 days", overdue.count { daysLate(it) in 8..30 }, danger = true),
            Bucket("31–60 days", overdue.count { daysLate(it) in 31..60 }, danger = true),
            Bucket("60+ days", overdue.count { daysLate(it) > 60 }, danger = true),
        )
        fun age(t: TaskEntity) = ChronoUnit.DAYS.between(date(t.createdAt) ?: today, today)
        val ageBuckets = listOf(
            Bucket("0–7 days", open.count { age(it) in 0..7 }),
            Bucket("8–30 days", open.count { age(it) in 8..30 }),
            Bucket("31–90 days", open.count { age(it) in 31..90 }, danger = true),
            Bucket("90+ days", open.count { age(it) > 90 }, danger = true),
        )

        // ---- four-week forecast (weeks start on Monday; week 1 includes anything already overdue)
        val monday = today.with(DayOfWeek.MONDAY)
        val starts = (0..3).map { monday.plusWeeks(it.toLong()) }
        val labels = starts.mapIndexed { i, d -> if (i == 0) "This week" else "${d.dayOfMonth}/${d.monthValue}" }
        val forecast = open.groupBy { owner(it) }.map { (name, list) ->
            val weeks = starts.mapIndexed { i, s ->
                list.count { t ->
                    val d = due(t) ?: return@count false
                    if (i == 0) d.isBefore(s.plusWeeks(1)) else !d.isBefore(s) && d.isBefore(s.plusWeeks(1))
                }
            }
            ForecastRow(name, weeks, list.count { due(it) == null })
        }.filter { r -> r.weeks.any { it > 0 } }.sortedByDescending { it.weeks.sum() }

        // ---- data health
        val health = listOf(
            HealthItem("No owner", open.count { owner(it) == UNASSIGNED }, "Open activities with nobody assigned"),
            HealthItem("No target date", open.count { due(it) == null }, "Open activities that can never become overdue"),
            HealthItem("Overdue by 30+ days", overdue.count { daysLate(it) > 30 }, "Reschedule, delegate or close"),
            HealthItem("Open for 90+ days", open.count { age(it) > 90 }, "Probably stale"),
            HealthItem("Completed without remarks", tasks.count { it.done && it.completionRemarks.isNullOrBlank() && date(it.completedAt)?.let { d -> !d.isBefore(since30) } == true }, "Closed in the last 30 days"),
        )

        return Insights(owners, overdueBuckets, ageBuckets, labels, forecast, health, openActions(meetings, today))
    }

    fun openActions(meetings: List<MeetingMinuteEntity>, today: LocalDate = Ist.today()): List<OpenAction> =
        meetings.flatMap { m ->
            val md = Ist.parse(m.meetingDate) ?: today
            m.actionItems.filter { !it.completed }.map { a ->
                val due = Ist.parse(a.dueDate)
                OpenAction(
                    meeting = m,
                    assignee = a.assignee.trim().ifBlank { "–" },
                    text = a.description,
                    dueDate = a.dueDate,
                    ageDays = ChronoUnit.DAYS.between(md, today).coerceAtLeast(0),
                    overdueDays = if (due != null && due.isBefore(today)) ChronoUnit.DAYS.between(due, today) else 0,
                )
            }
        }.sortedWith(compareByDescending<OpenAction> { it.overdueDays }.thenByDescending { it.ageDays })
}
