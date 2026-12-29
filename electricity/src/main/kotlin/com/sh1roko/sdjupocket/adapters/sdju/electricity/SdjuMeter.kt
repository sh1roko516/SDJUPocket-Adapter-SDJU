package com.sh1roko.sdjupocket.adapters.sdju.electricity

import com.sh1roko.sdjupocket.data.model.ElecReading
import com.sh1roko.sdjupocket.data.model.ElectricityHistory
import com.sh1roko.sdjupocket.data.model.ElectricityPayload
import com.sh1roko.sdjupocket.data.remote.elec.ElecFlowPoint
import com.sh1roko.sdjupocket.data.remote.elec.buildElecReadings
import com.sh1roko.sdjupocket.data.remote.elec.meterBalance
import com.sh1roko.sdjupocket.data.remote.elec.meterBalancesTrusted
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.CancellationException

/** Maps one room's read-only meter data. Neither credentials nor client objects cross this API. */
class SdjuMeter(private val room: String) {
    class Reading(val payload: ElectricityPayload, val trusted: Boolean)

    fun read(today: LocalDate, remaining: Double, monthRows: (YearMonth) -> List<ElecFlowPoint>): Reading {
        val recent = mutableListOf<ElecFlowPoint>()
        for (offset in 0L until ElectricityHistory.recentMonths) {
            val month = YearMonth.from(today).minusMonths(offset)
            if (month < ElectricityHistory.firstMonth) break
            // A missing month must not hide a valid room balance. Cancellation still stops all reads.
            try {
                recent += rows(month, monthRows(month)).filter { it.date <= today.toString() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
        }
        val trusted = meterBalancesTrusted(recent, remaining)
        val readings = buildElecReadings(room, today, remaining, recent, trusted)
        val payload = ElectricityPayload(room, readings, remaining, today.toString())
        return Reading(payload, trusted)
    }

    fun history(month: YearMonth, points: List<ElecFlowPoint>, trusted: Boolean): List<ElecReading> =
        rows(month, points).map { point ->
            ElecReading(room, point.date, point.yesterdayUsage, if (trusted) meterBalance(point) else null)
        }

    private fun rows(month: YearMonth, points: List<ElecFlowPoint>): Collection<ElecFlowPoint> {
        val byDay = LinkedHashMap<String, ElecFlowPoint>()
        for (point in points) {
            require(YearMonth.from(LocalDate.parse(point.date)) == month) { "抄表记录月份不符" }
            val existing = byDay[point.date]
            if (existing == null || existing.sortTime <= point.sortTime) byDay[point.date] = point
        }
        return byDay.values
    }
}
