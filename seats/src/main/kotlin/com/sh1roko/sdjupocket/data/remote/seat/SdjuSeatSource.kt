package com.sh1roko.sdjupocket.data.remote.seat

import com.sh1roko.sdjupocket.contracts.seats.SeatSource
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

val SeatQuery.recordKinds get() = if (room) listOf("1" to "普通空间", "2" to "大型空间")
    else listOf("1" to "普通座位", "3" to "研习座位", "4" to "考研座位")

val SeatQuery.recordPath get() = when {
    room && tab == SeatTab.Breaches -> "seminar/reneges"
    room -> "seminar/books"
    tab == SeatTab.Breaches -> "member/seatRenege"
    else -> "member/seat"
}

val SeatQuery.schoolRoute get() = when (tab) {
    SeatTab.Book -> if (room) "space" else "seat"
    SeatTab.Current -> "current"
    else -> if (room) "profile/area-record" else "profile/seat-record"
}

fun Selection.route(seat: Spot? = null): String {
    val page = if (room) "space/apply" else "seat/appointment"
    val choice = if (!room && seat != null && seat.available && seat.name.isNotBlank()) {
        "&seat_id=" + SeatParser.checkedId(seat.id)
    } else ""
    return page + "?id=" + SeatParser.checkedId(place.id) + "&date=" + day.schoolDate() + choice
}

/** The host authenticates the request and returns the successful response's data field. */
class SdjuSeatSource(private val read: suspend (String, JSONObject) -> Any) : SeatSource {
    private suspend fun readList(path: String, params: JSONObject = JSONObject()): JSONArray =
        read(path, params) as? JSONArray ?: invalidSeatData()

    private suspend fun readObject(path: String, params: JSONObject): JSONObject {
        val data = read(path, params) as? JSONObject ?: invalidSeatData()
        // An error envelope containing "data": [] must not masquerade as an empty page.
        if (data.has("data") && data.has("code") && data.seatInt("code") != 0) invalidSeatData()
        if (params.has("page") && data.has("current_page") &&
            data.seatInt("current_page") != params.getInt("page")
        ) throw SeatError("学校返回的预约页码不匹配，请刷新重试")
        return data
    }

    private fun Selection.input(forRoom: Boolean): JSONObject {
        if (room != forRoom) throw SeatError("请选择正确的预约类型")
        return JSONObject().put("id", SeatParser.checkedId(place.id))
    }

    override suspend fun current() = SeatParser.current(readList("index/subscribe"))

    override suspend fun records(query: SeatQuery): SeatPage {
        if (query.tab != SeatTab.History && query.tab != SeatTab.Breaches) throw SeatError("请选择有效的记录类型")
        if (query.page <= 0) throw SeatError("请选择有效的页码")
        val type = query.recordKinds.getOrNull(query.recordKind)?.first ?: throw SeatError("请选择有效的记录分类")
        val input = JSONObject().put("type", type).put("page", query.page).put("limit", 10)
        return SeatParser.records(readObject(query.recordPath, input), query)
    }

    override suspend fun days(room: Boolean, requested: LocalDate): List<LocalDate> {
        val dates = if (room) {
            readList("seminar/siftdate")
        } else {
            val top = readObject("space/pcTopFor", JSONObject().put("day", requested.schoolDate()))
            top.optJSONArray("date") ?: invalidSeatData()
        }
        return SeatParser.dates(dates)
    }

    override suspend fun buildings(day: LocalDate): List<Pair<String, String>> =
        SeatParser.buildings(readList("seminar/index", JSONObject().put("day", day.schoolDate())))

    override suspend fun rooms(day: LocalDate, building: String?, page: Int): SeatPage {
        if (page <= 0) throw SeatError("请选择有效的页码")
        val ids = JSONArray().apply { if (building != null) put(SeatParser.checkedId(building)) }
        val body = JSONObject().put("premises", ids).put("floor", JSONArray())
            .put("category", JSONArray()).put("boutique", JSONArray()).put("name", "")
            .put("room", "").put("members", "").put("date", day.schoolDate()).put("page", page)
        return SeatParser.rooms(readObject("seminar/list", body), listOf(day), day)
    }

    override suspend fun areas(day: LocalDate): SeatPage {
        val body = JSONObject().put("premisesIds", JSONArray()).put("categoryIds", JSONArray())
            .put("storeyIds", JSONArray()).put("boutiqueIds", JSONArray()).put("date", day.schoolDate())
        return SeatParser.areas(readObject("space/pick", body), listOf(day), day)
    }

    override suspend fun roomDetails(selection: Selection): Availability {
        val input = selection.input(forRoom = true).put("day", selection.day.schoolDate())
        return SeatParser.roomNotes(readObject("seminar/seminar", input), selection.day)
    }

    override suspend fun periods(selection: Selection): List<Period> {
        val input = selection.input(forRoom = false)
        return SeatParser.periods(readObject("Space/map", input), selection.day)
    }

    override suspend fun spots(selection: Selection, period: Period): List<Spot> {
        if (!SeatParser.validPeriod(period)) throw SeatError("请选择有效的预约时段")
        val input = selection.input(forRoom = false).put("day", selection.day.schoolDate())
            .put("start_time", period.start).put("end_time", period.end)
            .put("label_id", "").put("begdate", "").put("enddate", "")
        return SeatParser.spots(readObject("Space/seat", input))
    }
}
