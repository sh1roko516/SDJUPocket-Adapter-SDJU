package com.sh1roko.sdjupocket.data.remote.elec

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeParseException
import org.json.JSONObject

/** The host checks the outer request status and never passes credentials to the parser. */
object ElecPayloadParser {
    fun room(roomNo: String, root: JSONObject): ElecRoomInfo {
        val data = data(root)
        val remaining = data.optDouble("restElecDegree", Double.NaN)
        if (!remaining.isFinite()) throw ElecException("接口未返回剩余电量（房间可能未绑定电控系统）")
        val lower = data.text("roomname")
        val name = data.text("roomName").ifBlank { lower }
        // roomId is an internal ID. Both name fields, when present, must match the requested room.
        if (!matchesRoom(roomNo, name) || !matchesRoom(roomNo, lower)) {
            throw ElecException("用电查询返回的房间不匹配")
        }
        return ElecRoomInfo(
            roomNo = lower.ifBlank { name }.ifBlank { roomNo },
            roomName = name,
            restElecDegree = remaining,
            roomId = data.text("roomId"),
            buiId = data.text("buiId"),
            ssdm = deriveSsdm(roomNo, name),
        )
    }

    /** Reject only explicit conflicts. Other campuses and display aliases have no known mapping. */
    fun matchesRoom(roomNo: String, value: String): Boolean {
        val requested = roomNo.trim()
        val returned = value.trim()
        if (!roomCode.matches(requested)) return true
        if (roomCode.matches(returned)) return requested == returned
        if (!requested.startsWith('1') && !requested.startsWith("236")) return true
        val actual = roomKey(returned) ?: return true
        return actual == roomKey(deriveSsdm(requested, ""))
    }

    private const val REQUEST_SIZE = 31
    private const val MAX_PAGES = 64
    private const val MAX_READINGS = 31 * 24

    /** Reject a partial statement before history backfill can advance past this month. */
    fun month(month: YearMonth, ssdm: String, readPage: (Int, Int) -> JSONObject): List<ElecFlowPoint> {
        val first = readPage(1, REQUEST_SIZE)
        val header = data(first)
        if (!header.has("pageNo") && !header.has("pageSize") && !header.has("totalCount")) {
            return flow(month, first, ssdm)
        }
        val pageSize = header.pageNumber("pageSize")
        val total = header.pageNumber("totalCount")
        if (pageSize <= 0 || total !in 0..MAX_READINGS) invalidPage()
        val pages = if (total == 0) 1 else 1 + (total - 1) / pageSize
        if (pages > MAX_PAGES) invalidPage()

        val result = ArrayList<ElecFlowPoint>(total)
        val priorTimes = hashSetOf<String>()
        for (number in 1..pages) {
            // The server may cap the requested page size. Use its actual stride from page two.
            val response = if (number == 1) first else readPage(number, pageSize)
            val meta = data(response)
            if (meta.pageNumber("pageNo") != number || meta.pageNumber("pageSize") != pageSize ||
                meta.pageNumber("totalCount") != total ||
                meta.optJSONArray("list")?.length() != minOf(pageSize, total - result.size)
            ) invalidPage()
            val points = flow(month, response, ssdm)
            // A shifted or repeated page must not stand in for missing records. Dates alone are not unique.
            if (points.any { it.sortTime in priorTimes }) invalidPage()
            points.mapTo(priorTimes) { it.sortTime }
            result.addAll(points)
        }
        return result.sortedBy { it.sortTime }
    }

    private fun JSONObject.pageNumber(key: String): Int = text(key).toIntOrNull() ?: invalidPage()

    private fun invalidPage(): Nothing = throw ElecException("用电流水分页不完整，请稍后刷新")

    /** Decode and validate one page. */
    fun flow(month: YearMonth, root: JSONObject, ssdm: String? = null): List<ElecFlowPoint> {
        val list = data(root).optJSONArray("list") ?: throw ElecException("用电流水缺少记录列表")
        if (list.length() > MAX_READINGS) invalidPage()
        val expected = ssdm?.let(::roomKey)
        val result = ArrayList<ElecFlowPoint>(list.length())
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: throw ElecException("用电流水记录无效")
            val actual = roomKey(item.text("ssdm"))
            if (expected != null && actual != null && expected != actual) {
                throw ElecException("用电流水返回的房间不匹配")
            }
            val stamp = item.text("jlsj")
            val day = try {
                if (stamp.length == 10) LocalDate.parse(stamp)
                else LocalDateTime.parse(stamp.replace(' ', 'T')).toLocalDate()
            } catch (_: DateTimeParseException) {
                throw ElecException("用电流水日期无效")
            }
            if (YearMonth.from(day) != month) throw ElecException("用电流水日期与查询月份不符")
            // Keep the meter date intact. The display layer assigns usage to the preceding day.
            result += ElecFlowPoint(
                date = day.toString(),
                jlsj = stamp,
                yesterdayUsage = item.optDouble("yestdayusage").takeIf { it.isFinite() && it >= 0 } ?: -1.0,
                totalReading = item.optDouble("zdl"),
                usedReading = item.optDouble("yydl"),
            )
        }
        return result.sortedBy { it.sortTime }
    }

    private fun data(root: JSONObject): JSONObject {
        val data = root.optJSONObject("data") ?: throw ElecException("接口未返回用电数据")
        if (!data.isNull("retcode")) {
            val success = when (val status = data.opt("retcode")) {
                is Number -> status.toDouble() == 0.0
                is String -> status.trim() == "0" || status.trim().equals("success", ignoreCase = true)
                else -> false
            }
            if (!success) throw ElecException("用电查询失败（服务端拒绝请求）")
        }
        return data
    }

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()

    private val roomCode = Regex("[0-9]{6}")
    private val buildingRoom = Regex("([0-9]+)#([0-9]+)")

    // School aliases are not comparable. Ignore zero padding in numeric building and room values.
    private fun roomKey(value: String): Pair<String, String>? = buildingRoom.matchEntire(value.trim())?.let {
        it.groupValues[1].trimStart('0') to it.groupValues[2].trimStart('0')
    }
}
