package com.sh1roko.sdjupocket.data.remote.elec

import com.sh1roko.sdjupocket.adapters.sdju.electricity.SdjuMeter
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ElecPayloadParserTest {
    private val month = YearMonth.of(2028, 3)
    private val meter = SdjuMeter("room")

    private fun response(data: String) = JSONObject("""{"retcode":"0","data":$data}""")
    private fun flow(rows: String) =
        ElecPayloadParser.flow(month, response("""{"list":[$rows]}"""), "99#009")

    @Test fun roomSupportsBothNameFieldsAndKeepsZeroDistinctFromMissing() {
        val room = ElecPayloadParser.room("199009", response(
            """{"roomName":null,"roomname":"99#009","roomId":7,"retcode":"success","restElecDegree":"0"}""",
        ))
        assertEquals("99#009", room.ssdm)
        assertEquals("7", room.roomId)
        assertEquals("", room.buiId)
        assertEquals(0.0, room.restElecDegree, 0.0)
        val missingName = ElecPayloadParser.room("199009", response("""{"restElecDegree":7.25}"""))
        assertEquals("99#009", missingName.ssdm)
        assertEquals(7.25, missingName.restElecDegree, 0.0)
        for (data in listOf(
            "{}", """{"restElecDegree":"NaN"}""", """{"restElecDegree":null}""",
            """{"restElecDegree":4,"retcode":1}""", """{"restElecDegree":4,"retcode":"failed"}""",
            """{"restElecDegree":4,"roomName":"199008"}""",
        )) {
            assertThrows(ElecException::class.java) { ElecPayloadParser.room("199009", response(data)) }
        }
    }

    @Test fun knownRoomFormatsRejectConflictsInEitherNameField() {
        assertTrue(ElecPayloadParser.matchesRoom("105009", "5#9"))
        assertTrue(ElecPayloadParser.matchesRoom("236009", "036#0009"))
        assertTrue(ElecPayloadParser.matchesRoom("236009", "示例楼"))
        assertTrue(ElecPayloadParser.matchesRoom("399009", "98#009"))
        assertFalse(ElecPayloadParser.matchesRoom("399009", "398009"))
        assertFalse(ElecPayloadParser.matchesRoom("236009", "36#008"))
        assertFalse(ElecPayloadParser.matchesRoom("105009", "6#9"))
        for (field in listOf("roomName", "roomname")) {
            val data = JSONObject().put("roomName", "105009").put("roomname", "105009")
                .put(field, "05#010").put("restElecDegree", 8)
            assertThrows(ElecException::class.java) {
                ElecPayloadParser.room("105009", JSONObject().put("data", data))
            }
        }
    }

    private fun page(number: Int, total: Int, vararg stamps: String, size: Int = 2): JSONObject {
        val rows = stamps.joinToString(",") { """{"jlsj":"2028-03-$it"}""" }
        return response("""{"pageNo":$number,"pageSize":"$size","totalCount":$total,"list":[$rows]}""")
    }

    @Test fun honorsServerPageSizeAndKeepsDistinctTimesOnTheSameDay() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val rows = ElecPayloadParser.month(month, "99#009") { number, size ->
            calls.add(number to size)
            if (number == 1) page(1, 3, "02", "01 11:00:00") else page(2, 3, "01 09:00:00")
        }
        assertEquals(listOf(1 to 31, 2 to 2), calls)
        assertEquals(listOf("2028-03-01 09:00:00", "2028-03-01 11:00:00", "2028-03-02"), rows.map { it.jlsj })
        assertEquals(2, meter.history(month, rows, trusted = false).size)
        assertTrue(ElecPayloadParser.month(month, "99#009") { _, _ -> page(1, 0) }.isEmpty())
        assertEquals(1, ElecPayloadParser.month(month, "99#009") { _, _ ->
            response("""{"list":[{"jlsj":"2028-03-02"}]}""")
        }.size)
    }

    @Test fun incompleteOrRepeatedPagesCannotAdvanceBackfill() {
        for (bad in listOf(
            page(1, 3, "01"), page(1, 3, "01", "02", size = 0),
            page(1, 2, "03", "03"), page(1, 3, "03 08:00:00", "03T08:00:00"),
            page(1, 1_000_000, "01", "02"), page(1, 100, "01", size = 1),
            response("""{"pageNo":1,"list":[]}"""),
        )) {
            assertThrows(ElecException::class.java) {
                ElecPayloadParser.month(month, "99#009") { page, _ ->
                    assertEquals(1, page)
                    bad
                }
            }
        }
        for (bad in listOf(
            page(1, 3, "01"), page(2, 3), page(2, 3, "02"), page(2, 4, "01", "02"),
            page(2, 3, "01", size = 1), response("""{"list":[]}"""),
        )) {
            assertThrows(ElecException::class.java) {
                ElecPayloadParser.month(month, "99#009") { number, _ ->
                    if (number == 1) page(1, 3, "03", "02") else bad
                }
            }
        }
    }

    @Test fun onlyComparableRoomNumbersCanRejectAFlow() {
        for (code in listOf("99#009", "99#9", "", "示例楼")) {
            assertEquals(1, flow("""{"jlsj":"2028-03-01","ssdm":"$code"}""").size)
        }
        assertThrows(ElecException::class.java) { flow("""{"jlsj":"2028-03-01","ssdm":"98#009"}""") }
    }

    @Test fun latestReadingWinsAndTheMeterDateIsNotShiftedTwice() {
        val points = flow("""
            {"jlsj":"2028-03-01 11:00:00","yestdayusage":"7.5","zdl":105,"yydl":5},
            {"jlsj":"2028-03-01T09:00:00","yestdayusage":2,"zdl":100,"yydl":10}
        """)
        val row = meter.history(month, points.reversed(), trusted = true).single()
        assertEquals("2028-03-01", row.date)
        assertEquals(LocalDate.of(2028, 2, 29), LocalDate.parse(row.date).minusDays(1))
        assertEquals(7.5, row.yesterdayUsage, 0.0)
        assertEquals(100.0, row.balance!!, 0.0)
        val current = meter.read(month.atDay(1), 99.5) { if (it == month) points else emptyList() }
        assertEquals(row.copy(balance = 99.5), current.payload.readings.single())
    }

    @Test fun unknownUsageAndMissingMeterFieldsAreNotZero() {
        val points = flow("""
            {"jlsj":"2028-03-04","yestdayusage":0},
            {"jlsj":"2028-03-01","yestdayusage":-2},
            {"jlsj":"2028-03-03","yestdayusage":null},
            {"jlsj":"2028-03-02"}
        """)
        val rows = meter.history(month, points, trusted = true)
        assertEquals(listOf(-1.0, -1.0, -1.0, 0.0), rows.map { it.yesterdayUsage })
        rows.forEach { assertNull(it.balance) }
    }

    @Test fun invalidMonthIsNeverAnEmptyOrPartialPageAndDoesNotHideTheLiveBalance() {
        assertEquals(emptyList<ElecFlowPoint>(), flow(""))
        assertThrows(ElecException::class.java) { ElecPayloadParser.flow(month, response("{}")) }
        for (stamp in listOf("2028-03-32", "2028-03-01 25:00:00", "2028-02-29", "not a date")) {
            assertThrows(ElecException::class.java) { flow("""{"jlsj":"2028-03-01"},{"jlsj":"$stamp"}""") }
        }
        val current = meter.read(month.atDay(1), 0.0) { throw ElecException("无流水") }
        assertEquals(0.0, current.payload.readings.single().balance!!, 0.0)
        assertEquals(-1.0, current.payload.readings.single().yesterdayUsage, 0.0)
        assertThrows(CancellationException::class.java) {
            meter.read(month.atDay(1), 0.0) { throw CancellationException() }
        }
    }
}
