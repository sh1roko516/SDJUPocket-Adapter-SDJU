package com.sh1roko.sdjupocket.adapters.sdju.map

import com.sh1roko.sdjupocket.contracts.map.MapCampus
import com.sh1roko.sdjupocket.contracts.map.MapResource
import com.sh1roko.sdjupocket.data.map.Campus
import com.sh1roko.sdjupocket.data.map.CampusPlace
import com.sh1roko.sdjupocket.data.map.CampusPlaceKind
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SdjuMapSourceTest {
    private val offline = SdjuMapSource { _, _ -> error("Unexpected network request") }
    private val campus = Campus.Lingang
    private val oldPlaces = """[{"name":"书店（东门）","kind":"Books","lon":"121.881","lat":30.889}]"""
    private val point = """{"typeCode":"148","pointName":"书店（东门）","lngLatString":"121.881,30.889","extra":"ignored"}"""
    private val bookstore = CampusPlace("书店", campus.project(121.881, 30.889), CampusPlaceKind.Books)

    private fun downloadPlaces(raw: String): ByteArray = runBlocking {
        SdjuMapSource { _, _ -> raw.toByteArray() }.download(campus, MapResource.Places)
    }

    @Test fun requestsOnlyPublicOutdoorLayersForEachCampus() = runBlocking {
        val bytes = """{"status":true,"data":[]}""".toByteArray()
        for ((selected, id) in listOf(Campus.Lingang to 1, Campus.Minhang to 2)) {
            val calls = mutableListOf<Pair<String, Int>>()
            val source = SdjuMapSource { url, limit ->
                calls += url to limit
                bytes
            }
            assertSame(bytes, source.download(selected, MapResource.Base))
            assertEquals("[]", source.download(selected, MapResource.Places).decodeToString())
            assertEquals(2, calls.size)
            assertEquals(
                "https://gis.sdju.edu.cn/cmgis-server/map/v2/data/geojson/$id.geojson?include_indoor=false" to
                    MapResource.Base.byteLimit,
                calls[0],
            )
            assertEquals(MapResource.Places.byteLimit, calls[1].second)
            val url = calls[1].first.toHttpUrl()
            assertEquals(
                "https://gis.sdju.edu.cn/cmips-server/situationalIntelligence/publicPoint/queryAllByTypeCodesCampusCode",
                url.newBuilder().query(null).build().toString(),
            )
            assertEquals(setOf("campusCode", "isVector", "typeCodes"), url.queryParameterNames)
            assertEquals(listOf(id.toString()), url.queryParameterValues("campusCode"))
            assertEquals(listOf("true"), url.queryParameterValues("isVector"))
            assertEquals(
                listOf(121, 122, 125, 127, 128, 129, 137, 142, 148, 160, 221, 223, 225, 230, 172, 173, 180, 181, 186, 205, 231)
                    .map { it.toString() },
                url.queryParameterValues("typeCodes"),
            )
        }
    }

    @Test fun normalizesOnlyKnownNearbyPlacesAndReopensOldArraysOffline() {
        val raw = """{"status":true,"data":[
            $point,
            {"typeCode":125.0,"pointName":"食堂","lngLatString":"121.882,30.89"},
            {"typeCode":125.5,"pointName":"小数","lngLatString":"121.882,30.89"},
            {"typeCode":4294967421,"pointName":"溢出","lngLatString":"121.882,30.89"},
            {"typeCode":125,"pointName":null,"lngLatString":"121.882,30.89"},
            {"typeCode":125,"pointName":"异地","lngLatString":"121.395,31.006"},
            {"typeCode":125,"pointName":"无效","lngLatString":"NaN,30.89"},
            {"typeCode":999,"pointName":"未知","lngLatString":"121.882,30.89"}
        ]}"""
        val bytes = downloadPlaces(raw)
        val saved = JSONArray(bytes.decodeToString())
        assertEquals(2, saved.length())
        assertEquals(setOf("name", "lon", "lat", "kind"), saved.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("书店（东门）", saved.getJSONObject(0).getString("name"))
        val food = CampusPlace("食堂", campus.project(121.882, 30.89), CampusPlaceKind.Food)
        assertEquals(listOf(bookstore, food), offline.decodePlaces(campus, bytes))
        assertEquals(listOf(bookstore), offline.decodePlaces(campus, oldPlaces.toByteArray()))
        val other = oldPlaces.replace("121.881", "121.395").replace("30.889", "31.006").toByteArray()
        assertEquals("书店", offline.decodePlaces(Campus.Minhang, other).single().title)
        assertThrows(IOException::class.java) { offline.decodePlaces(campus, other) }
    }

    @Test fun explicitEmptyIsDistinctFromAnUnusableOrAmbiguousResponse() {
        val empty = downloadPlaces("""{"status":true,"data":[]}""")
        assertTrue(offline.decodePlaces(campus, empty).isEmpty())
        val deep = "[".repeat(50) + "]".repeat(50)
        for (raw in listOf(
            """{"status":false,"data":[$point]}""",
            """{"status":false,"status":true,"data":[$point]}""",
            """{"status":true,"data":null}""",
            """{"status":true,"data":[null,{}]}""",
            """{"status":true,"data":[$point],"other":$deep}""",
            """{"status":true,"data":[$point]}{}""",
            """{"status":true,"data":[$point]}""".replace("121.881,30.889", "121.395,31.006"),
            """{"status":true,"data":[$point]}""".replace("书店", ""),
        )) {
            assertThrows(IOException::class.java) { downloadPlaces(raw) }
        }
        for (raw in listOf(
            "{}", "[{}]", "[] {}", """[],"other":[]""", "[$deep]", oldPlaces.replace("Books", "Unknown"),
            oldPlaces.replace(""""kind":"Books"""", """"kind":"Food","kind":"Books""""),
            oldPlaces.replace(""""书店（东门）"""", "null"),
        )) {
            assertThrows(IOException::class.java) { offline.decodePlaces(campus, raw.toByteArray()) }
        }
    }

    @Test fun byteLimitsApplyEvenWhenTheHostReturnsMoreThanRequested() {
        for (resource in MapResource.entries) {
            for (bytes in listOf(byteArrayOf(), ByteArray(resource.byteLimit + 1))) {
                val source = SdjuMapSource { _, _ -> bytes }
                assertThrows(IOException::class.java) { runBlocking { source.download(campus, resource) } }
                assertThrows(IOException::class.java) {
                    when (resource) {
                        MapResource.Base -> offline.decodeMap(campus, bytes)
                        MapResource.Places -> offline.decodePlaces(campus, bytes)
                    }
                }
            }
        }
    }

    @Test fun rejectsForeignCampusesBeforeFetchingAndPreservesCancellation() {
        val foreign = object : MapCampus { override val mapId = campus.mapId }
        val cancelled = CancellationException("closed")
        val source = SdjuMapSource { _, _ -> throw cancelled }
        for (resource in MapResource.entries) {
            assertThrows(IOException::class.java) { runBlocking { offline.download(foreign, resource) } }
            assertSame(cancelled, assertThrows(CancellationException::class.java) {
                runBlocking { source.download(campus, resource) }
            })
        }
        assertThrows(IOException::class.java) { offline.decodePlaces(foreign, oldPlaces.toByteArray()) }
        assertThrows(IOException::class.java) { offline.decodeMap(foreign, byteArrayOf()) }
    }
}
