package com.sh1roko.sdjupocket.data.remote.elec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElecReadingsTest {

    private fun point(
        date: String,
        usage: Double,
        totalReading: Double,
        usedReading: Double,
    ) = ElecFlowPoint(date = date, jlsj = date + " 09:25:00", yesterdayUsage = usage, totalReading = totalReading, usedReading = usedReading)

    private fun balanceOf(readings: List<com.sh1roko.sdjupocket.data.model.ElecReading>, date: String) =
        readings.first { it.date == date }.balance

    @Test
    fun unknownUsageBreaksTheBalanceChainButAnExplicitZeroDoesNot() {
        val today = java.time.LocalDate.of(2026, 10, 22)
        val yesterday = point("2026-10-21", 1.0, Double.NaN, Double.NaN)
        val missing = point("2026-10-22", -1.0, 100.0, Double.NaN)
        assertNull(meterBalance(missing))
        fun result(usage: Double) = buildElecReadings(
            "room", today, 42.0, listOf(yesterday, missing.copy(yesterdayUsage = usage)),
        )
        assertNull(result(-1.0).first().balance)
        assertEquals(42.0, result(0.0).first().balance!!, 0.0)
    }

    @Test
    fun fractionalMeterReadingsKeepTheOriginalPrecision() {
        val sample = point("2026-10-21", 7.123, 200.375, 156.042)

        assertEquals(44.333, meterBalance(sample)!!, 1e-9)
        assertTrue(meterBalancesTrusted(listOf(sample), 44.333))
    }

    @Test
    fun trustedMeterReadingsGiveEachDayItsOwnBalance() {
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 22),
            remaining = 130.0,
            points = listOf(
                point("2026-10-20", 15.0, 5995.0, 5875.0),
                point("2026-10-21", 16.1, 5995.0, 5858.9),
            ),
        )

        assertEquals(listOf("2026-10-20", "2026-10-21", "2026-10-22"), readings.map { it.date })
        assertEquals(120.0, balanceOf(readings, "2026-10-20")!!, 1e-9)
        assertEquals(136.1, balanceOf(readings, "2026-10-21")!!, 1e-9)
        // 今天还没有抄表记录：用电未知，余额用接口此刻的值
        val today = readings.last()
        assertEquals(-1.0, today.yesterdayUsage, 0.0)
        assertEquals(130.0, today.balance!!, 0.0)
    }

    @Test
    fun todayStoresLiveBalanceAlongsideYesterdayUsage() {
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 21),
            remaining = 130.0,
            points = listOf(point("2026-10-21", 12.83, 5995.18, 5858.9)),
        )

        assertEquals(12.83, readings.last().yesterdayUsage, 1e-9)
        assertEquals(130.0, readings.last().balance!!, 0.0)
    }

    @Test
    fun rechargeBetweenDaysShowsUpInTheBalance() {
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 22),
            remaining = 310.0,
            points = listOf(
                point("2026-10-20", 4.0, 5900.0, 5880.0),
                // 这一天充了 300 度
                point("2026-10-21", 4.0, 6200.0, 5884.0),
            ),
        )

        assertEquals(20.0, balanceOf(readings, "2026-10-20")!!, 1e-9)
        assertEquals(316.0, balanceOf(readings, "2026-10-21")!!, 1e-9)
    }

    @Test
    fun untrustedMeterReadingsFallBackToChainingFromToday() {
        // 读数和接口剩余电量差得太远（比如这套系统的 zdl/yydl 含义不同），不能当余额用
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 21),
            remaining = 136.28,
            points = listOf(
                point("2026-10-19", 10.0, 5900.0, 5880.0),
                point("2026-10-20", 10.0, 5995.0, 5890.0),
                point("2026-10-21", 12.83, 9999.0, 1.0),
            ),
        )

        assertEquals(136.28, balanceOf(readings, "2026-10-21")!!, 1e-9)
        assertEquals(136.28 + 12.83, balanceOf(readings, "2026-10-20")!!, 1e-9)
        assertEquals(136.28 + 12.83 + 10.0, balanceOf(readings, "2026-10-19")!!, 1e-9)
        // 用电量始终用抄表记录里的值
        assertEquals(listOf(10.0, 10.0, 12.83), readings.map { it.yesterdayUsage })
    }

    @Test
    fun chainStopsAtAGap() {
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 22),
            remaining = 100.0,
            points = listOf(
                point("2026-10-19", 5.0, 1.0, 1.0),
                point("2026-10-20", 6.0, 1.0, 1.0),
                // 10-21 缺记录
            ),
        )

        assertEquals(100.0, balanceOf(readings, "2026-10-22")!!, 0.0)
        assertNull(balanceOf(readings, "2026-10-20"))
        assertNull(balanceOf(readings, "2026-10-19"))
    }

    @Test
    fun invalidMeterReadingsHaveNoBalance() {
        assertNull(meterBalance(point("2026-10-21", 1.0, 0.0, 0.0)))
        assertNull(meterBalance(point("2026-10-21", 1.0, 100.0, 120.0)))
        assertFalse(meterBalancesTrusted(emptyList(), 100.0))
        assertFalse(meterBalancesTrusted(listOf(point("2026-10-21", 1.0, 0.0, 0.0)), 100.0))
    }

    @Test
    fun readingsNeverGoBeyondToday() {
        val readings = buildElecReadings(
            roomNo = "room",
            today = java.time.LocalDate.of(2026, 10, 21),
            remaining = 100.0,
            points = listOf(point("2026-10-22", 3.0, 100.0, 0.0)),
        )

        assertEquals(listOf("2026-10-21"), readings.map { it.date })
    }
}
