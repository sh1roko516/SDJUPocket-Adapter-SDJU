package com.sh1roko.sdjupocket.data.remote.seat

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SdjuSeatSourceTest {
    private val day = LocalDate.of(2026, 12, 21)
    private val seat = Selection(Place("A1", "阅览室", "", "二楼"), day, false)
    private val room = Selection(Place("B2", "研讨室", "", "一楼"), day, true)
    private val period = Period("18:00", "24:00")

    private fun source(path: String, body: String, result: Any) = SdjuSeatSource { actualPath, actual ->
        assertEquals(path, actualPath)
        val expected = JSONObject(body)
        assertEquals(expected.length(), actual.length())
        for (key in expected.keys()) {
            val value = expected.get(key)
            if (value is JSONArray) assertEquals(key, value.toString(), actual.getJSONArray(key).toString())
            else assertEquals(key, value, actual.get(key))
        }
        result
    }

    @Test fun seatReadsUseOnlySchoolFiltersAndTheRequestedPeriod() = runBlocking {
        val top = source("space/pcTopFor", """{"day":"$day"}""", JSONObject("""{"date":["$day"]}"""))
        assertEquals(listOf(day), top.days(false, day))
        val areas = source(
            "space/pick", """{"premisesIds":[],"categoryIds":[],"storeyIds":[],"boutiqueIds":[],"date":"$day"}""",
            JSONObject("""{"area":[{"id":"A1","name":"阅览室","storeyName":"二楼"}]}"""),
        )
        assertEquals("A1", areas.areas(day).places.single().id)
        val map = source("Space/map", """{"id":"A1"}""", JSONObject("""{"date":{"reserveType":1,
            "list":[{"day":"$day","times":[{"status":"1","start":"18:00","end":"24:00"}]}]}}"""))
        assertEquals(listOf(period), map.periods(seat))
        val spots = source(
            "Space/seat", """{"id":"A1","day":"$day","start_time":"18:00","end_time":"24:00",
                "label_id":"","begdate":"","enddate":""}""",
            JSONObject("""{"list":[{"id":"seat-01","no":"001","status":1}]}"""),
        )
        assertEquals(listOf(Spot("seat-01", "001", true)), spots.spots(seat, period))
    }

    @Test fun roomQueriesDistinguishAllBuildingsFromASelectedSiteAndKeepPagination() = runBlocking {
        assertEquals(listOf(day), source("seminar/siftdate", "{}", JSONArray().put("$day")).days(true, day))
        val sites = source("seminar/index", """{"day":"$day"}""", JSONArray("""[{"id":7,"name":"图书馆"}]"""))
        assertEquals(listOf("7" to "图书馆"), sites.buildings(day))
        for (building in listOf(null, "7")) {
            val ids = if (building == null) "[]" else """["7"]"""
            val rooms = source(
                "seminar/list", """{"premises":$ids,"floor":[],"category":[],"boutique":[],"name":"",
                  "room":"","members":"","date":"$day","page":2}""",
                JSONObject("""{"current_page":"2","last_page":3,"data":[{"id":"B2","name":"研讨室",
                  "top_name":"图书馆","storey_name":"一楼","minPerson":2,"maxPerson":5}]}"""),
            )
            val page = rooms.rooms(day, building, 2)
            assertEquals(3, page.pages)
            assertEquals(Place("B2", "研讨室", "2–5 人", "图书馆 · 一楼"), page.places.single())
        }
        val detail = source("seminar/seminar", """{"id":"B2","day":"$day"}""",
            JSONObject("""{"detail":{},"axis":{"list":[]}}"""))
        assertEquals(listOf("学校未提供当日开放情况"), detail.roomDetails(room).notes)
    }

    @Test fun allRecordTypesUseTheCorrespondingReadEndpoint() = runBlocking {
        assertTrue(source("index/subscribe", "{}", JSONArray()).current().records.isEmpty())
        for ((tab, rooms, path) in listOf(
            Triple(SeatTab.History, false, "member/seat"),
            Triple(SeatTab.History, true, "seminar/books"),
            Triple(SeatTab.Breaches, false, "member/seatRenege"),
            Triple(SeatTab.Breaches, true, "seminar/reneges"),
        )) {
            val types = if (rooms) listOf("1", "2") else listOf("1", "3", "4")
            for ((index, type) in types.withIndex()) {
                val query = SeatQuery(tab, room = rooms, page = 2, recordKind = index)
                val records = source(path, """{"type":"$type","page":2,"limit":10}""",
                    JSONObject("""{"data":[],"last_page":"2","current_page":2}"""))
                assertEquals(2, records.records(query).pages)
                assertEquals(if (rooms) "profile/area-record" else "profile/seat-record", query.schoolRoute)
            }
        }
    }

    @Test fun invalidInputsAreRejectedBeforeInvokingTheReader() {
        val source = SdjuSeatSource { _, _ -> error("unexpected read") }
        for (query in listOf(
            SeatQuery(), SeatQuery(SeatTab.Current), SeatQuery(SeatTab.History, page = 0),
            SeatQuery(SeatTab.Breaches, room = true, recordKind = 2), SeatQuery(SeatTab.History, recordKind = -1),
        )) assertThrows(SeatError::class.java) { runBlocking { source.records(query) } }
        assertThrows(SeatError::class.java) { runBlocking { source.rooms(day, null, -1) } }
        assertThrows(SeatError::class.java) { runBlocking { source.rooms(day, "x&y", 1) } }
        assertThrows(SeatError::class.java) { runBlocking { source.areas(LocalDate.MAX) } }
        assertThrows(SeatError::class.java) { runBlocking { source.roomDetails(seat) } }
        assertThrows(SeatError::class.java) { runBlocking { source.periods(room) } }
        assertThrows(SeatError::class.java) { runBlocking { source.spots(room, period) } }
        val invalid = seat.copy(place = seat.place.copy(id = "a?b"))
        assertThrows(SeatError::class.java) { runBlocking { source.periods(invalid) } }
        for (bad in listOf(Period("23:00", "00:00"), Period("18:00", "24:01"), Period("9:00", "11:00"))) {
            assertThrows(SeatError::class.java) { runBlocking { source.spots(seat, bad) } }
        }
    }

    @Test fun businessCodeAndClosedDatesAreNotErrorEnvelopes() = runBlocking {
        val source = SdjuSeatSource { path, _ ->
            when (path) {
                "space/pick" -> JSONObject("""{"code":"A1","area":[]}""")
                "Space/map" -> JSONObject("""{"date":{"reserveType":1.0,"list":[
                    {"day":"$day"},{"day":"$day","times":null}]}}""")
                else -> JSONObject("""{"current_page":1.0,"last_page":2.0,"data":[]}""")
            }
        }
        assertTrue(source.areas(day).places.isEmpty())
        assertTrue(source.periods(seat).isEmpty())
        assertEquals(2, source.records(SeatQuery(SeatTab.History)).pages)
    }

    @Test fun invalidPayloadsAreNotEmptyPagesAndNeverExposeResponseText() {
        fun invalid(payload: Any, call: suspend SdjuSeatSource.() -> Unit) {
            val source = SdjuSeatSource { _, _ -> payload }
            val error = assertThrows(SeatError::class.java) { runBlocking { source.call() } }
            assertFalse(error.hint.contains("private"))
            assertNull(error.cause)
        }
        invalid(JSONObject.NULL) { current() }
        invalid(JSONArray("""["private"]""")) { days(true, day) }
        invalid(JSONArray("""["+10000-12-21"]""")) { days(true, day) }
        invalid(JSONObject("""{"date":"private"}""")) { days(false, day) }
        invalid(JSONArray("""[null]""")) { buildings(day) }
        invalid(JSONObject("""{"area":{}}""")) { areas(day) }
        invalid(JSONObject("""{"detail":{},"axis":{}}""")) { roomDetails(room) }
        invalid(JSONObject("""{"date":{"reserveType":1,"list":[{"day":"$day","times":"private"}]}}""")) { periods(seat) }
        invalid(JSONObject("""{"list":[false]}""")) { spots(seat, period) }
        invalid(JSONObject("""{"data":[],"current_page":1}""")) { rooms(day, null, 2) }
        for (input in listOf(
            """{"code":401,"message":"private","data":[]}""", """{"data":null}""",
            """{"data":[],"last_page":1.5}""", """{"data":[],"last_page":"4294967297"}""",
            """{"data":[],"current_page":2}""",
        )) invalid(JSONObject(input)) { records(SeatQuery(SeatTab.History)) }
    }

    @Test fun cancellationAndHostErrorsPropagateWithoutRetry() {
        for (failure in listOf(SeatError("账号已切换"), CancellationException("cancelled"))) {
            var reads = 0
            val source = SdjuSeatSource { _, _ -> reads++; throw failure }
            val thrown = assertThrows(Exception::class.java) { runBlocking { source.areas(day) } }
            assertSame(failure, thrown)
            assertEquals(1, reads)
        }
    }
}
