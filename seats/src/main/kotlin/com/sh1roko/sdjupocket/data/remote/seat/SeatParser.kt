package com.sh1roko.sdjupocket.data.remote.seat

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal fun invalidSeatData(): Nothing = throw SeatError("学校返回的预约数据无法识别，请稍后重试")

internal fun LocalDate.schoolDate(): String {
    if (year !in 1..9999) throw SeatError("请选择有效的预约日期")
    return toString()
}

// Accept integral JSON numbers such as 1.0 without optInt's truncation or overflow.
internal fun JSONObject.seatInt(key: String): Int? = when (val raw = opt(key)) {
    is Int -> raw
    is String -> raw.trim().toIntOrNull()
    is Number -> try {
        raw.toString().toBigDecimalOrNull()?.intValueExact()
    } catch (_: ArithmeticException) {
        null
    }
    else -> null
}

object SeatParser {
    private val idPattern = Regex("[0-9a-zA-Z_-]{1,64}")
    private val clock = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
        .withZone(ZoneId.of("Asia/Shanghai"))

    // optString also stringifies nested objects and booleans. Neither is a seat name or id.
    private fun JSONObject.text(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        when (val value = opt(key)) {
            is String, is Number -> value.toString().trim().takeIf { it.isNotEmpty() && it != "null" }
            else -> null
        }
    }.orEmpty()

    private fun JSONObject.number(key: String, fallback: Int = 0) = seatInt(key) ?: fallback
    private fun JSONObject.pages(): Int {
        if (!has("last_page")) return 1
        val pages = number("last_page", -1)
        if (pages < 0) invalidSeatData()
        return pages.coerceAtLeast(1)
    }

    internal fun checkedId(value: String) = value.takeIf { it != "null" && idPattern.matches(it) }
        ?: throw SeatError("学校返回的场地编号无法识别")
    private fun JSONObject.id() = checkedId(text("id"))
    private fun JSONObject.array(key: String) = optJSONArray(key) ?: invalidSeatData()
    private fun JSONArray.row(index: Int) = optJSONObject(index) ?: invalidSeatData()
    private fun JSONArray.rows() = List(length()) { row(it) }

    fun dates(data: JSONArray) = List(data.length()) { index ->
        val raw = data.opt(index) as? String ?: invalidSeatData()
        val date = try {
            LocalDate.parse(raw)
        } catch (_: DateTimeParseException) {
            invalidSeatData()
        }
        if (date.schoolDate() != raw) invalidSeatData()
        date
    }.distinct().sorted()

    fun buildings(data: JSONArray) = data.rows().map { it.id() to it.text("name") }

    fun areas(data: JSONObject, days: List<LocalDate>, day: LocalDate): SeatPage {
        val areas = data.array("area").rows().map {
            val location = listOf(it.text("premisesName"), it.text("storeyName")).filter(String::isNotEmpty).joinToString(" · ")
            val count = it.number("free_num", -1)
            val total = it.number("total_num", -1)
            val subtitle = if (count in 0..total && total > 0) "空闲 $count / $total" else "查看时段"
            Place(it.id(), it.text("name", "nameMerge"), subtitle, location)
        }.sortedWith(compareBy({ it.building }, { it.name }))
        return SeatPage(days, day, areas)
    }

    private fun capacity(room: JSONObject): String {
        val low = room.number("minPerson")
        val high = room.number("maxPerson")
        return when {
            low > 0 && high > low -> "$low–$high 人"
            high > 0 -> "最多 $high 人"
            else -> ""
        }
    }

    fun rooms(data: JSONObject, days: List<LocalDate>, day: LocalDate): SeatPage {
        val rooms = data.array("data").rows().map {
            val location = listOf(it.text("top_name"), it.text("storey_name")).filter(String::isNotEmpty).joinToString(" · ")
            Place(it.id(), it.text("name", "nameMerge"), capacity(it), location)
        }
        return SeatPage(days, day, rooms, pages = data.pages())
    }

    internal fun validPeriod(period: Period) = clock.matches(period.start) &&
        (clock.matches(period.end) || period.end == "24:00") && period.start < period.end

    fun periods(map: JSONObject, day: LocalDate): List<Period> {
        val config = map.optJSONObject("date") ?: invalidSeatData()
        val type = config.seatInt("reserveType") ?: invalidSeatData()
        if (type != 1) return emptyList()
        // Keep school order for the default choice. A conflicting duplicate closes the interval.
        val periods = linkedMapOf<Period, Boolean>()
        for (entry in config.array("list").rows()) {
            if (entry.text("day") != day.toString() || entry.isNull("times")) continue
            for (slot in entry.array("times").rows()) {
                val period = Period(slot.text("start"), slot.text("end"))
                if (!validPeriod(period)) continue
                periods[period] = periods[period] != false && slot.seatInt("status") == 1
            }
        }
        return periods.filterValues { it }.keys.toList()
    }

    fun spots(data: JSONObject): List<Spot> {
        val rows = data.array("list")
        val seats = HashMap<String, Spot>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.row(i)
            val id = row.id()
            val name = row.text("name", "no")
            val previous = seats[id]
            // The same id is also the grid key and the booking target. Never offer conflicting rows.
            val available = name.isNotBlank() && row.seatInt("status") == 1 &&
                (!row.has("in_label") || row.seatInt("in_label") == 1) &&
                (previous == null || (previous.available && previous.name == name))
            seats[id] = Spot(id, name, available)
        }
        return seats.values.sortedWith(compareBy(Spot::name, Spot::id))
    }

    // Room axis values are minutes from midnight. Some deployments also return HH:mm strings.
    private fun axisTime(raw: String): String? {
        val time = if (raw.length == 8) raw.removeSuffix(":00") else raw
        if (time == "24:00" || clock.matches(time)) return time
        val minutes = raw.toIntOrNull() ?: return null
        if (minutes !in 0..1440) return null
        return (minutes / 60).toString().padStart(2, '0') + ":" + (minutes % 60).toString().padStart(2, '0')
    }

    fun roomNotes(data: JSONObject, day: LocalDate): Availability {
        val detail = data.optJSONObject("detail") ?: invalidSeatData()
        val axis = data.optJSONObject("axis") ?: invalidSeatData()
        val info = axis.array("list").rows()
            .firstOrNull { it.text("date") == day.toString() }?.optJSONObject("info")
        return Availability(notes = buildList {
            capacity(detail).takeIf(String::isNotBlank)?.let { add("预约人数  $it") }
            val people = detail.number("signInPerson")
            if (people > 0) add("签到人数  $people 人")
            if (info == null) add("学校未提供当日开放情况") else {
                val start = axisTime(info.text("start_time"))
                val end = axisTime(info.text("end_time"))
                if (start != null && end != null && start < end) add("开放时段  $start – $end")
                if (info.number("fully_booked") == 1) add("所选日期已约满")
                val minutes = info.number("min_time")
                val max = info.number("max_time")
                if (max > minutes && minutes > 0) add("预约时长  $minutes–$max 分钟")
                else if (minutes > 0) add("最短预约  $minutes 分钟")
            }
        })
    }

    private fun format(raw: String): String {
        val stamp = raw.toLongOrNull()
        return when (raw.length) {
            10, 13 -> if (stamp != null) formatter.format(Instant.ofEpochMilli(if (raw.length == 10) stamp * 1000 else stamp)) else raw
            else -> raw
        }
    }

    private fun entry(row: JSONObject, violation: Boolean): Entry {
        val location = row.text("nameMerge", "name_merge", "area_name", "areaName", "location")
        val name = row.text("name", "spacename", "space_name", "seat_name", "seatName", "no")
        val title = if (location.endsWith(name)) location else listOf(location, name).filter(String::isNotBlank).joinToString(" · ")
        val start = format(row.text("beginTime", "begin_time", "start_time", "startTime"))
        val end = format(row.text("endTime", "end_time", "finish_time", "finishTime"))
        val span = format(row.text("show_time", "showTime", "time")).ifBlank {
            listOf(start, end).filter(String::isNotBlank).joinToString(" – ")
        }
        val time = if (violation) format(row.text("renegeTime", "renege_time")).ifBlank { span } else span
        val status = listOf(
            row.text("status_name", "statusName", "statusname", "renege_name", "reason"),
            row.text("seat_tips_zh", "seminar_tips_zh"),
        ).filter(String::isNotBlank).distinct().joinToString("\n")
        return Entry(title.ifBlank { if (violation) "违约记录" else "预约记录" }, time, status)
    }

    fun current(data: JSONArray) = SeatPage(records = data.rows().filter { it.number("type") in 1..4 }.map { entry(it, false) })

    fun records(data: JSONObject, query: SeatQuery) = SeatPage(
        records = data.array("data").rows().map { entry(it, query.tab == SeatTab.Breaches) },
        pages = data.pages(),
    )
}
