package com.sh1roko.sdjupocket.data.remote.elec

/** elecflow/list 的一条抄表记录 */
data class ElecFlowPoint(
    /** 抄表日期 yyyy-MM-dd */
    val date: String,
    /** 抄表时间原文，如 2026-10-21 09:25:00 */
    val jlsj: String,
    /** 抄表日期的前一天用电量（度） */
    val yesterdayUsage: Double,
    /** 总读数 */
    val totalReading: Double,
    /** 已用电量读数 */
    val usedReading: Double,
) {
    // The service may use either an ISO separator or a space. Preserve jlsj for the caller.
    internal val sortTime = jlsj.replace('T', ' ')
}

/** 优先使用学校返回的楼栋#房间，否则由六位房间号的第 2 至 6 位推导。 */
fun deriveSsdm(roomNo: String, roomName: String): String {
    val name = roomName.trim()
    if (name.contains('#')) return name
    val digits = roomNo.filter { it.isDigit() }
    if (digits.length == 6) return digits.substring(1, 3) + "#" + digits.substring(3)
    return name.ifEmpty { roomNo }
}
