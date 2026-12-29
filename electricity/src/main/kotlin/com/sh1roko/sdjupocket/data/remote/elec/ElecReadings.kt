package com.sh1roko.sdjupocket.data.remote.elec

import com.sh1roko.sdjupocket.data.model.ElecReading
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max

/** 抄表读数与接口剩余电量之间允许的差值下限（度）；差值随最近一天的用量放宽 */
private const val BALANCE_TOLERANCE_KWH = 10.0

/**
 * 抄表记录当时的剩余电量。接口返回的 restElecDegree 等于「总电量 zdl − 已用电量 yydl」。
 * 每条记录都能给出当天的剩余电量，包含充值后的变化。
 * 读数缺失或不合理时返回 null。
 */
fun meterBalance(point: ElecFlowPoint): Double? {
    val total = point.totalReading
    val used = point.usedReading
    return if (total.isFinite() && used.isFinite() && total > 0.0 && used >= 0.0 && total >= used) total - used else null
}

/**
 * 最近一条记录算出的剩余电量要和接口此刻返回的对得上（差值不超过几天的用量），才信任抄表读数；
 * 对不上时按「读数含义不同」处理，不把它当余额用。
 */
fun meterBalancesTrusted(points: Collection<ElecFlowPoint>, remaining: Double): Boolean {
    val latest = points.maxByOrNull { it.date } ?: return false
    val balance = meterBalance(latest) ?: return false
    return abs(balance - remaining) <= max(BALANCE_TOLERANCE_KWH, latest.yesterdayUsage * 3.0)
}

/**
 * 把最近几个月的抄表记录变成每日读数（按日期升序，最后一条是今天）。
 *
 * 信任抄表读数时每天带自己的剩余电量；否则只把接口此刻的剩余电量写到今天，
 * 再沿着连续有记录的日子往前累加推算，断一天就推不出来。
 */
fun buildElecReadings(
    roomNo: String,
    today: LocalDate,
    remaining: Double,
    points: Collection<ElecFlowPoint>,
    trustMeter: Boolean = meterBalancesTrusted(points, remaining),
): List<ElecReading> {
    val todayKey = today.toString()
    val all = points.filter { it.date <= todayKey }.sortedBy { it.date }
    val usageByMeterDate = all.filter { it.yesterdayUsage.isFinite() && it.yesterdayUsage >= 0 }
        .associate { it.date to it.yesterdayUsage }
    // Infer the contiguous untrusted suffix once, instead of walking down from today for every day.
    val chained = HashMap<String, Double>()
    if (!trustMeter) {
        var day = today
        var balance = remaining
        while (true) {
            balance += usageByMeterDate[day.toString()] ?: break
            day = day.minusDays(1)
            val previous = day.toString()
            if (previous !in usageByMeterDate || !balance.isFinite()) break
            chained[previous] = balance
        }
    }
    val readings = ArrayList<ElecReading>(all.size + 1)
    for (point in all) {
        if (point.date == todayKey) continue
        readings += ElecReading(
            roomId = roomNo,
            date = point.date,
            yesterdayUsage = point.yesterdayUsage,
            balance = if (trustMeter) meterBalance(point) else chained[point.date],
        )
    }
    readings += ElecReading(roomNo, todayKey, usageByMeterDate[todayKey] ?: -1.0, remaining)
    return readings
}
