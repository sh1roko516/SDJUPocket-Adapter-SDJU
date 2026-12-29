package com.sh1roko.sdjupocket.adapters.sdju.schedule

import com.sh1roko.sdjupocket.data.model.SchoolCalendar
import com.sh1roko.sdjupocket.core.common.boundedJsonObject
import com.sh1roko.sdjupocket.data.model.AcademicTerm
import com.sh1roko.sdjupocket.data.model.ScheduleIndex
import com.sh1roko.sdjupocket.data.model.SchedulePayload
import com.sh1roko.sdjupocket.data.model.SchoolScheduleDocument
import com.sh1roko.sdjupocket.data.model.SchoolScheduleError
import com.sh1roko.sdjupocket.data.model.SchoolScheduleFormat
import com.sh1roko.sdjupocket.data.model.SchoolScheduleSource
import com.sh1roko.sdjupocket.data.model.Semester
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONArray
import org.json.JSONObject

/** The authenticated host request accepts only a month. It never exposes tokens or an HTTP client. */
class SdjuScheduleSource(private val readMonth: suspend (YearMonth) -> String) : SchoolScheduleSource {
    override suspend fun fetch(term: AcademicTerm): SchoolScheduleDocument {
        if (!SdjuScheduleFormat.calendar.supports(term)) throw SchoolScheduleError("本校没有该学期")
        // getSchedules returns a seven-month window straddling semester boundaries.
        val month = if (term.number == 1) YearMonth.of(term.startYear, 11) else YearMonth.of(term.startYear + 1, 5)
        val raw = readMonth(month)
        // Three bytes per UTF-16 unit is an upper bound. Avoid an extra encoding for small
        // responses. SchoolScheduleDocument still validates the payload before publication.
        if (raw.length > SchedulePayload.MAX_BYTES / 3 && !SchedulePayload.fits(raw)) {
            throw SchoolScheduleError("课表数据超过 1 MiB，已保留原课表")
        }
        return SchoolScheduleDocument(term, raw, SdjuScheduleFormat.decode(term, raw))
    }
}

/** The same school layout is used by the network response, SQLite, legacy preferences and backups. */
object SdjuScheduleFormat : SchoolScheduleFormat {
    val calendar = SchoolCalendar.Legacy

    override fun decode(term: AcademicTerm, payload: String): ScheduleIndex = parse(readObject(payload), term)

    override fun acceptsBackup(term: AcademicTerm?, payload: String): Boolean {
        val json = try {
            readObject(payload)
        } catch (_: SchoolScheduleError) {
            return false
        }
        // Opaque legacy keys have no target semester. Preserve the old archive's week checks.
        if (term == null) {
            for (key in json.keys()) {
                val items = json.optJSONArray(key) ?: continue
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    require(item.integer("weekIndex", 0) in 0..60)
                }
            }
            return true
        }
        return try {
            parse(json, term)
            true
        } catch (_: SchoolScheduleError) {
            false
        }
    }

    override fun compactLegacy(term: AcademicTerm, payload: String): String? {
        // This only runs for legacy rows over the backup size limit. The seven-month response
        // may include unrelated semesters and server metadata. Keep each displayed field.
        val before = decode(term, payload)
        val json = JSONObject()
        val days = (1..before.totalWeeks).flatMap { before.semester.datesOf(it) }.map { it.toString() }
        val lastMonday = before.semester.mondayOf(before.totalWeeks).toString()
        for (date in days) {
            val classes = before.entriesOn(date)
            if (classes.isEmpty() && date != lastMonday) continue
            val items = JSONArray()
            if (date == lastMonday) {
                items.put(JSONObject().put("weekIndex", before.totalWeeks).put("type", 0))
            }
            for (course in classes) {
                items.put(JSONObject().put("weekIndex", course.weekIndex).put("type", 1)
                    .put("context", course.name).put("place", course.place)
                    .put("startTime", course.startTime).put("endTime", course.endTime))
            }
            json.put(date, items)
        }
        val raw = json.toString()
        if (!SchedulePayload.fits(raw)) return null
        val after = decode(term, raw)
        return raw.takeIf {
            before.semester == after.semester && before.size == after.size &&
                days.all { before.entriesOn(it) == after.entriesOn(it) }
        }
    }

    // Old rows may predate the byte limit. Validate structure independently of the new-write policy.
    private fun readObject(payload: String): JSONObject = try {
        boundedJsonObject(payload, maxDepth = 32)
    } catch (_: IllegalArgumentException) {
        throw SchoolScheduleError("教务课表格式无效")
    }

    private class Calendar {
        val weeks = mutableSetOf<Int>()
        val lessons = mutableListOf<Lesson>()
        var hasCourse = false
    }

    private class Lesson(
        val date: String, val week: Int, val name: String, val place: String, val start: String, val end: String,
    )

    private fun JSONObject.integer(key: String, missing: Int): Int? {
        if (isNull(key)) return missing
        val raw = opt(key)
        if (raw is Int) return raw
        val text = raw.toString().trim()
        text.toIntOrNull()?.let { return it }
        // Some cached school responses use 1.0 or "1.0". Never truncate fractions or wrap longs.
        if (text.length > 32) return null
        return try {
            text.toBigDecimalOrNull()?.intValueExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun parse(root: JSONObject, term: AcademicTerm): ScheduleIndex {
        if (root.has("error") || root.has("msg")) throw SchoolScheduleError("课表接口异常")
        val calendars = mutableMapOf<LocalDate, Calendar>()
        val firstYear = term.startYear + (term.number - 1)
        for (key in root.keys()) {
            // SDJU dates have four-digit years. Extended ISO years near LocalDate.MIN
            // can underflow when walking back to the first Monday.
            if (key.length != 10) continue
            val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
            // Even a 60-week term cannot reach beyond the next calendar year.
            if (date.year !in firstYear..(firstYear + 1)) continue
            val items = root.optJSONArray(key) ?: continue
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val week = item.integer("weekIndex", 0)?.takeIf { it in 0..60 }
                    ?: throw SchoolScheduleError("教务课表周次无效")
                if (week == 0 || !item.optBoolean("teachingWeek", true)) continue
                val monday = Semester.startOf(date, week)
                if (!SdjuScheduleFormat.calendar.containsStart(term, monday)) continue
                val calendar = calendars.getOrPut(monday) { Calendar() }
                calendar.weeks.add(week)
                val type = item.integer("type", -1) ?: throw SchoolScheduleError("教务课表课程类型无效")
                if (type == 0) continue
                val name = (item.opt("context") as? String)?.takeIf { it.isNotBlank() && it != "null" }
                if (type == 1 || name != null) calendar.hasCourse = true
                if (name == null) continue
                val start = minute(item.optString("startTime")) ?: continue
                val end = minute(item.optString("endTime"))?.takeIf { it >= start } ?: start
                val place = item.optString("place").let { if (it == "null") "" else it }
                calendar.lessons.add(Lesson(key, week, name, place, start, end))
            }
        }
        // A calendar row and a real lesson can both claim to start week one. Never depend on
        // JSONObject key order: Android and JVM may iterate these keys in different orders.
        val ordered = calendars.entries.sortedWith(
            compareByDescending<Map.Entry<LocalDate, Calendar>> { it.value.weeks.size }
                .thenByDescending { it.value.lessons.size },
        )
        val (monday, calendar) = ordered.firstOrNull()
            ?: throw SchoolScheduleError("教务系统尚未返回该学期的教学日历")
        val other = ordered.getOrNull(1)?.value
        if (other != null && other.weeks.size == calendar.weeks.size && other.lessons.size == calendar.lessons.size) {
            throw SchoolScheduleError("教务系统返回的学期起始周冲突")
        }
        if (calendar.lessons.isEmpty() && calendars.values.any { it.hasCourse }) {
            throw SchoolScheduleError("教务系统返回的课程信息无法识别")
        }
        val result = ScheduleIndex.Builder(Semester(monday, calendar.weeks.max()), SdjuScheduleFormat.calendar)
        for (lesson in calendar.lessons) with(lesson) {
            result.add(date, week, name, place, start, end)
        }
        return result.build()
    }

    // 8:10 and 08:10:00 must match the same slot. Never feed invalid times to the
    // overview, widget or reminder clocks, even when opening an old cached response.
    private fun minute(value: String): String? {
        val time = value.trim()
        val colon = time.indexOf(':')
        if (colon !in 1..2 || time.length < colon + 3) return null
        if (time.length > colon + 3) {
            val end = colon + 6
            if (time.length < end || time[colon + 3] != ':' ||
                time[colon + 4] !in '0'..'5' || time[colon + 5] !in '0'..'9') return null
            if (time.length > end && (time[end] != '.' || time.length - end !in 2..10 ||
                    time.substring(end + 1).any { it !in '0'..'9' })) return null
        }
        val hour = time.substring(0, colon)
        if (hour.any { it !in '0'..'9' } || hour.toInt() > 23 ||
            time[colon + 1] !in '0'..'5' || time[colon + 2] !in '0'..'9') return null
        return time.take(colon + 3).padStart(5, '0')
    }
}
