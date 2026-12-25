package app.barnwx

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** The stretch of time the graphs show: [long] seconds from [start], or up to the latest reading when that is null. */
data class Zoom(val long: Long = DAY, val start: Long? = null) {
    fun from(last: Long) = start ?: (last - long + 1)

    /** Another length: around the time picked on a graph if there is one, otherwise from the same start. It does not run past the [last] reading unless the start was chosen so. */
    fun length(n: Long, picked: Long?, last: Long): Zoom {
        if (picked == null) return Zoom(n, start)
        val even = if (n <= 4 * HOUR) 1800L else HOUR; val s = Math.floorDiv(picked - n / 2 + even / 2, even) * even
        return Zoom(n, s.takeIf { it + n <= last })
    }
    fun earlier(last: Long) = Zoom(long, from(last) - long)
    fun later(last: Long) = Zoom(long, (from(last) + long).takeIf { it + long <= last })

    companion object {
        const val HOUR = 3600L
        const val DAY = 86400L
        /** Longer than this the graphs are drawn from hourly values (Db.hourly). */
        const val EVERY = 14 * DAY
        val lengths = listOf(2, 4, 8, 12, 24, 72, 168).map { it * HOUR }
        fun name(n: Long) = if (n <= DAY) "${n / HOUR} h" else "${n / DAY} days"
        /** Any length in words, to go after "past". */
        fun words(n: Long) = when { n >= 2 * DAY -> "${(n / DAY.toDouble()).roundToInt()} days"; n % HOUR == 0L || n > 12 * HOUR -> (n / HOUR.toDouble()).roundToInt().let { if (it == 1) "hour" else "$it hours" }; else -> "${n / 60} minutes" }
    }
}

private val weekday = DateTimeFormatter.ofPattern("EEE"); private val weekdayDate = DateTimeFormatter.ofPattern("EEE d"); private val dayMonth = DateTimeFormatter.ofPattern("d MMM")
private val fullDay = DateTimeFormatter.ofPattern("d MMM yyyy"); private val month = DateTimeFormatter.ofPattern("MMM"); private val monthYear = DateTimeFormatter.ofPattern("MMM yy")

/** A time among readings that span [span] seconds: with its day when they cover more than one. */
fun stamp(t: Long, span: Long): String = (if (span <= 26 * 3600) "" else Instant.ofEpochSecond(t).atZone(zone).format(if (span <= 6 * 86400) weekday else if (span <= 300 * 86400L) dayMonth else fullDay) + ", ") + clockTime(t)

/** Clean local times to mark between [from] and [to], few enough for a phone, and their names. */
fun axis(from: Long, to: Long): List<Pair<Long, String>> {
    val span = (to - from).toDouble(); val days = span / 86400; val first = Instant.ofEpochSecond(from).atZone(zone).toLocalDate()
    fun pick(day: LocalDate, next: (LocalDate) -> LocalDate, f: DateTimeFormatter) = generateSequence(day, next).map { it.atStartOfDay(zone).toEpochSecond() to it.format(f) }.takeWhile { it.first <= to }.filter { it.first >= from }.toList()
    val minutes = listOf(5L, 15, 30, 60, 120, 180, 360, 720).firstOrNull { span / (it * 60) <= 4.2 }
    if (minutes != null) return generateSequence(first.atStartOfDay()) { it.plusMinutes(minutes) }.map { it to it.atZone(zone).toEpochSecond() }.takeWhile { it.second <= to }.filter { it.second >= from }
        .map { (z, t) -> t to if (span > 26 * 3600 && z.hour == 0) z.format(weekdayDate) else if (minutes < 60) clockTime(t) else hourName(t) }.distinctBy { it.first }.toList()
    val every = when { days <= 7.2 -> 1L; days <= 10 -> 2L; days <= 35 -> 7L; days <= 70 -> 14L; else -> 0L }
    if (every > 0) return pick(LocalDate.ofEpochDay(ceil(first.toEpochDay() / every.toDouble()).toLong() * every), { it.plusDays(every) }, if (every > 1) dayMonth else if (days <= 4.2) weekdayDate else weekday)
    val months = when { days <= 155 -> 1; days <= 380 -> 2; days <= 900 -> 6; else -> 12 * ceil(days / 366 / 5).toInt() }
    if (months < 12) return pick(first.withDayOfMonth(1).withMonth((first.monthValue - 1) / months * months + 1), { it.plusMonths(months.toLong()) }, if (months < 6) month else monthYear)
    return pick(first.withDayOfYear(1), { it.plusMonths(months.toLong()) }, DateTimeFormatter.ofPattern("yyyy"))
}
