package com.sh1roko.sdjupocket.data.remote.seat

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SeatParserTest {
    @Test fun integralNumericFlagsAreAcceptedWithoutRounding() {
        val data = JSONObject("""{"list":[
            {"id":1,"no":"A","status":1.0,"in_label":1e0},
            {"id":2,"no":"B","status":1.9},
            {"id":3,"no":"C","status":4294967297}
        ]}""")
        assertEquals(listOf("A"), SeatParser.spots(data).filter { it.available }.map { it.name })
        val current = SeatParser.current(JSONArray("""[{"type":1.0,"name":"A"},{"type":1.9,"name":"B"}]"""))
        assertEquals("A", current.records.single().title)
        assertEquals(2, SeatParser.rooms(JSONObject("""{"last_page":2.0,"data":[]}"""), listOf(day), day).pages)
    }

    private val day = LocalDate.of(2026, 12, 21)
    private val place = Place("A1", "阅览室", "", "二楼")

    @Test fun openingDaysAndAreasAreServerDriven() {
        val days = SeatParser.dates(JSONArray("""["2026-12-23","2026-12-21","2026-12-23"]"""))
        assertEquals(listOf(day, day.plusDays(2)), days)
        val data = JSONObject("""{"area":[{"id":10,"name":"西区","premisesName":"图书馆","storeyName":"二楼","free_num":0,"total_num":42}]}""")
        val row = SeatParser.areas(data, days, day).places.single()
        assertEquals("空闲 0 / 42", row.detail)
        assertEquals("图书馆 · 二楼", row.building)
        data.getJSONArray("area").getJSONObject(0).put("free_num", 43)
        assertEquals("查看时段", SeatParser.areas(data, days, day).places.single().detail)
    }

    @Test fun slotsBelongToChosenDateAndExcludeClosedOrInvalidPeriods() {
        val data = JSONObject("""{"date":{"reserveType":1,"list":[
          {"day":"2026-12-21","times":[{"status":1,"start":"08:00","end":"21:30"},
            {"status":0,"start":"09:00","end":"10:00"},{"status":1,"start":"bad","end":"10:00"}]}]}}""")
        assertEquals(listOf(Period("08:00", "21:30")), SeatParser.periods(data, day))
        assertTrue(SeatParser.periods(data, day.plusDays(1)).isEmpty())
        data.getJSONObject("date").put("reserveType", 3)
        assertTrue(SeatParser.periods(data, day).isEmpty())
    }

    @Test fun onlyOfferedSeatsMayBePreselected() {
        val rows = SeatParser.spots(JSONObject("""{"list":[
          {"id":"a","no":"001","status":1,"in_label":1},
          {"id":"b","no":"002","status":1,"in_label":0},
          {"id":"c","no":"003","status":2}]}"""))
        val selected = Selection(place, day, false)
        assertEquals("seat/appointment?id=A1&date=2026-12-21&seat_id=a", selected.route(rows.first()))
        rows.drop(1).forEach { assertEquals(selected.route(), selected.route(it)) }
        assertEquals("space/apply?id=A1&date=2026-12-21", selected.copy(room = true).route(rows.first()))
    }

    @Test fun repeatedOrConflictingSeatIdsCannotInflateTheGridOrOfferAnUnavailableSeat() {
        val rows = SeatParser.spots(JSONObject("""{"list":[
          {"id":"a","no":"001","status":1},{"id":"a","no":"001","status":1},
          {"id":"b","no":"002","status":2},{"id":"b","no":"002","status":1},
          {"id":"c","no":"003","status":1},{"id":"c","no":"004","status":1},
          {"id":"d","status":1},
          {"id":"e","no":"005","status":1},{"id":"e","no":"005","status":1,"in_label":null},
          {"id":"f","no":"006","status":1,"in_label":"bad"}]}"""))
        assertEquals(6, rows.size)
        assertEquals(listOf("a"), rows.filter(Spot::available).map(Spot::id))
    }

    @Test fun midnightIsAnEndBoundaryAndDuplicateOrReversedIntervalsAreOmitted() {
        val data = JSONObject("""{"date":{"reserveType":1,"list":[
          {"day":"2026-12-21","times":[{"status":1,"start":"09:00","end":"09:00"},
            {"status":1,"start":"10:00","end":"09:00"},{"status":1,"start":"22:00","end":"24:00"},
            {"status":1,"start":"22:00","end":"24:00"}]}]}}""")
        assertEquals(listOf(Period("22:00", "24:00")), SeatParser.periods(data, day))
    }

    @Test fun roomShowsSelectedDayAndMinuteBounds() {
        val data = JSONObject("""{"detail":{"minPerson":3,"maxPerson":7,"signInPerson":3},
          "axis":{"list":[{"date":"2026-12-21","info":{"start_time":480,"end_time":1290,
          "min_time":60,"max_time":120,"fully_booked":1}}]}}""")
        val notes = SeatParser.roomNotes(data, day).notes.joinToString()
        listOf("3–7 人", "08:00 – 21:30", "60–120 分钟", "已约满").forEach { assertTrue(notes.contains(it)) }
        assertFalse(SeatParser.roomNotes(data, day.plusDays(1)).notes.any { it.contains("已约满") })
    }

    @Test fun currentSeatsAndRoomsExcludeOtherServices() {
        val page = SeatParser.current(JSONArray("""[
          {"type":"1","areaName":"一楼","no":"001","showTime":"09:00–10:00"},
          {"type":2,"nameMerge":"研讨室","name":"研讨室","statusname":"待签到"},
          {"type":14,"name":"图书"}]"""))
        assertEquals(listOf("一楼 · 001", "研讨室"), page.records.map { it.title })
        assertEquals("09:00–10:00", page.records.first().time)
        assertEquals("待签到", page.records.last().status)
    }

    @Test fun recordsAndBreachesKeepTheirOwnTimesAndPagination() {
        val data = JSONObject("""{"last_page":3,"data":[{"nameMerge":"阅览室","beginTime":"09:00","endTime":"10:00","renegeTime":"10:30"}]}""")
        val query = SeatQuery(SeatTab.History)
        val breaches = query.copy(tab = SeatTab.Breaches)
        assertEquals("member/seat", query.recordPath)
        assertEquals("member/seatRenege", breaches.recordPath)
        assertEquals("seminar/books", query.copy(room = true).recordPath)
        assertEquals("seminar/reneges", breaches.copy(room = true).recordPath)
        assertEquals("09:00 – 10:00", SeatParser.records(data, query).records.single().time)
        assertEquals("10:30", SeatParser.records(data, breaches).records.single().time)
        assertEquals(3, SeatParser.records(data, query).pages)
    }

    @Test(expected = SeatError::class)
    fun rejectMalformedRouteParameter() {
        SeatParser.spots(JSONObject("""{"list":[{"id":"1&date=other","status":1}]}"""))
    }

    @Test fun malformedSelectionCannotSupplyFormParameters() {
        val selected = Selection(place, day, false)
        for (id in listOf("a#b", "a&seat_id=b", "../b", "a%23b", "", "null", "x".repeat(65))) {
            assertThrows(SeatError::class.java) { selected.copy(place = place.copy(id = id)).route() }
            assertThrows(SeatError::class.java) { selected.route(Spot(id, "001", true)) }
        }
        assertEquals(selected.route(), selected.route(Spot("A1", "", true)))
        assertThrows(SeatError::class.java) { selected.copy(day = LocalDate.MAX).route() }
    }

    @Test fun availabilityRequiresExplicitIntegerCodesAndScalarSeatNames() {
        val rows = SeatParser.spots(JSONObject("""{"list":[
          {"id":1,"name":"A","status":1.9},{"id":2,"name":"B","status":4294967297},
          {"id":3,"name":"C","status":"1.1"},{"id":4,"name":"D","status":1,"in_label":true},
          {"id":5,"name":{"private":"data"},"status":1},{"id":6,"no":123,"status":"1","in_label":"1"}]}"""))
        assertEquals(listOf(Spot("6", "123", true)), rows.filter(Spot::available))
        assertEquals("", rows.single { it.id == "5" }.name)
        assertThrows(SeatError::class.java) { SeatParser.spots(JSONObject("""{"list":[{"id":true}]}""")) }
    }

    @Test fun conflictingTimesAreClosedEvenWhenTheDayIsRepeated() {
        val data = JSONObject("""{"date":{"reserveType":"1","list":[
          {"day":"2026-12-21","times":[{"status":1,"start":"09:00","end":"10:00"},
            {"status":1.5,"start":"10:00","end":"11:00"},{"status":1,"start":"11:00","end":"12:00"}]},
          {"day":"2026-12-21","times":[{"status":0,"start":"09:00","end":"10:00"},
            {"status":4294967297,"start":"08:00","end":"09:00"}]},
          {"day":"2026-12-22","times":[{"status":0,"start":"11:00","end":"12:00"}]}]}}""")
        assertEquals(listOf(Period("11:00", "12:00")), SeatParser.periods(data, day))
    }

    @Test fun roomAxisRejectsEmbeddedClocksAndReversedBounds() {
        fun hours(start: Any, end: Any): String? {
            val data = JSONObject("""{"detail":{},"axis":{"list":[{"date":"2026-12-21","info":{}}]}}""")
            data.getJSONObject("axis").getJSONArray("list").getJSONObject(0).getJSONObject("info")
                .put("start_time", start).put("end_time", end)
            return SeatParser.roomNotes(data, day).notes.firstOrNull { it.startsWith("开放时段") }
        }
        assertEquals("开放时段  00:00 – 24:00", hours(0, 1440))
        assertEquals("开放时段  08:00 – 24:00", hours("08:00:00", "24:00:00"))
        assertNull(hours("08:00", "08:00"))
        assertNull(hours(720, 600))
        for (bad in listOf(-1, 1441, "24:00", "25:01:00", "08:00:99", "约 09:00")) {
            assertNull(hours(bad, "21:30"))
        }
    }

    @Test fun timestampsAreShanghaiTimeForSecondsAndMilliseconds() {
        val data = JSONObject("""{"data":[{"beginTime":1704067200,"end_time":"1704070800000",
            "renege_time":1704074400,"reason":"未签到","seat_tips_zh":"未签到"}]}""")
        val history = SeatParser.records(data, SeatQuery(SeatTab.History)).records.single()
        val breach = SeatParser.records(data, SeatQuery(SeatTab.Breaches)).records.single()
        assertEquals("2024-01-01 08:00 – 2024-01-01 09:00", history.time)
        assertEquals("2024-01-01 10:00", breach.time)
        assertEquals("未签到", breach.status)
        val current = SeatParser.current(JSONArray("""[{"type":1,"showTime":1704067200},{"type":4294967297}]"""))
        assertEquals("2024-01-01 08:00", current.records.single().time)
    }
}
