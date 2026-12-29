package com.sh1roko.sdjupocket.adapters.sdju.map

import com.sh1roko.sdjupocket.contracts.map.CampusMapSource
import com.sh1roko.sdjupocket.contracts.map.MapCampus
import com.sh1roko.sdjupocket.contracts.map.MapResource
import com.sh1roko.sdjupocket.data.map.Campus
import com.sh1roko.sdjupocket.data.map.CampusMap
import com.sh1roko.sdjupocket.data.map.CampusPlace
import com.sh1roko.sdjupocket.data.map.CampusPlaceKind
import com.sh1roko.sdjupocket.data.map.checked
import com.sh1roko.sdjupocket.data.map.parseCampusMap
import com.sh1roko.sdjupocket.data.map.readCachedPlaces
import com.sh1roko.sdjupocket.data.map.readObject
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject

private const val POI_URL =
    "https://gis.sdju.edu.cn/cmips-server/situationalIntelligence/publicPoint/queryAllByTypeCodesCampusCode"

/** Only the two public GIS endpoints are used here. Neither requires a campus session. */
class SdjuMapSource(
    private val fetch: suspend (url: String, maxBytes: Int) -> ByteArray,
) : CampusMapSource {
    private fun MapCampus.sdju() = this as? Campus ?: throw IOException("校区与地图来源不匹配")

    override suspend fun download(campus: MapCampus, resource: MapResource): ByteArray = when (resource) {
        MapResource.Base -> {
            val id = campus.sdju().mapId
            val url = "https://gis.sdju.edu.cn/cmgis-server/map/v2/data/geojson/$id.geojson?include_indoor=false"
            // The host decodes once before writing. Do not parse the full mesh on download.
            resource.checked(fetch(url, resource.byteLimit))
        }
        MapResource.Places -> downloadPlaces(campus.sdju())
    }

    override fun decodeMap(campus: MapCampus, bytes: ByteArray): CampusMap =
        parseCampusMap(campus.sdju(), bytes)

    override fun decodePlaces(campus: MapCampus, bytes: ByteArray): List<CampusPlace> {
        val selected = campus.sdju()
        val data = readCachedPlaces(bytes)
        val places = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val kind = kindsByName[item.opt("kind") as? String] ?: return@mapNotNull null
            val title = (item.opt("name") as? String)?.placeTitle() ?: return@mapNotNull null
            val position = selected.nearbyPoint(item.optDouble("lon"), item.optDouble("lat")) ?: return@mapNotNull null
            CampusPlace(title, position, kind)
        }
        if (data.length() > 0 && places.isEmpty()) throw IOException("地点数据与校区不匹配")
        return places
    }

    private suspend fun downloadPlaces(campus: Campus): ByteArray {
        val url = POI_URL.toHttpUrl().newBuilder()
            .addQueryParameter("campusCode", campus.mapId.toString())
            .addQueryParameter("isVector", "true")
            .apply { placeTypes.keys.forEach { addQueryParameter("typeCodes", it.toString()) } }
            .build()
        val bytes = fetch(url.toString(), MapResource.Places.byteLimit)
        return normalizePlaces(campus, bytes)
    }

    private fun normalizePlaces(campus: Campus, bytes: ByteArray): ByteArray {
        val root = MapResource.Places.readObject(bytes)
        if (!root.optBoolean("status")) throw IOException("地点数据加载失败")
        val data = root.optJSONArray("data") ?: throw IOException("地点数据格式不受支持")
        val normalized = JSONArray()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val kind = placeTypes[item.typeCode()] ?: continue
            val title = (item.opt("pointName") as? String)?.trim() ?: continue
            if (title.placeTitle() == null) continue
            val coordinate = (item.opt("lngLatString") as? String)?.split(',', limit = 2) ?: continue
            val lon = coordinate.getOrNull(0)?.toDoubleOrNull() ?: continue
            val lat = coordinate.getOrNull(1)?.toDoubleOrNull() ?: continue
            if (campus.nearbyPoint(lon, lat) == null) continue
            normalized.put(JSONObject().put("name", title).put("lon", lon).put("lat", lat).put("kind", kind.name))
        }
        if (data.length() > 0 && normalized.length() == 0) throw IOException("地点数据格式不受支持")
        // Preserve the normalized zone-*-places.json used by earlier installations.
        return MapResource.Places.checked(normalized.toString().toByteArray(Charsets.UTF_8))
    }
}

private fun String.placeTitle(): String? = substringBefore('（').trim().takeIf { it.isNotBlank() && it != "null" }

// Both numeric and string codes occur in school data. optInt silently truncates
// fractions and wraps large integers into unrelated supported categories.
private fun JSONObject.typeCode(): Int? {
    val value = opt("typeCode")
    if (value is Int) return value
    if (value !is Number && value !is String) return null
    val text = value.toString().trim()
    if (text.length > 32) return null
    return try {
        text.toBigDecimalOrNull()?.intValueExact()
    } catch (_: ArithmeticException) {
        null
    }
}

private val kindsByName = CampusPlaceKind.entries.associateBy { it.name }

private val placeTypes = mapOf(
    121 to CampusPlaceKind.Market, 122 to CampusPlaceKind.Market,
    125 to CampusPlaceKind.Food, 127 to CampusPlaceKind.Food, 128 to CampusPlaceKind.Food, 129 to CampusPlaceKind.Food,
    137 to CampusPlaceKind.Parking, 142 to CampusPlaceKind.Parking, 148 to CampusPlaceKind.Books,
    160 to CampusPlaceKind.Sport, 221 to CampusPlaceKind.Sport, 223 to CampusPlaceKind.Sport,
    225 to CampusPlaceKind.Sport, 230 to CampusPlaceKind.Sport,
    172 to CampusPlaceKind.Service, 173 to CampusPlaceKind.Service, 180 to CampusPlaceKind.Service,
    181 to CampusPlaceKind.Service, 186 to CampusPlaceKind.Parcel,
    205 to CampusPlaceKind.Landmark, 231 to CampusPlaceKind.Landmark,
)
