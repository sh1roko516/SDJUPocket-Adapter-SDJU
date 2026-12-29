package com.sh1roko.sdjupocket.data.map

import com.sh1roko.sdjupocket.contracts.map.MapResource
import com.sh1roko.sdjupocket.core.common.boundedJsonObject
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

internal fun MapResource.checked(bytes: ByteArray): ByteArray {
    if (bytes.size !in 1..byteLimit) throw IOException("地图文件大小异常")
    return bytes
}

private fun MapResource.text(bytes: ByteArray) =
    checked(bytes).decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")

internal fun MapResource.readObject(bytes: ByteArray): JSONObject = parseObject(text(bytes))

internal fun readCachedPlaces(bytes: ByteArray): JSONArray {
    // Older zone-*-places.json files are bare arrays. Wrap only this smaller layer so
    // it gets the same depth and duplicate-key checks without copying the GeoJSON.
    val root = parseObject("""{"places":${MapResource.Places.text(bytes)}}""")
    if (root.length() != 1) throw IOException("地点数据格式不受支持")
    return root.optJSONArray("places") ?: throw IOException("地点数据格式不受支持")
}

private fun parseObject(raw: String): JSONObject = try {
    boundedJsonObject(raw, maxDepth = 32)
} catch (_: IllegalArgumentException) {
    throw IOException("地图数据格式不受支持")
}
