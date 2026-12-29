package com.sh1roko.sdjupocket.data.map

import com.sh1roko.sdjupocket.adapters.sdju.map.SdjuMapSource
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusMapCoordinatesTest {
    @Test fun repeatedSegmentCannotStandInForABuilding() {
        val segment = "[[121.88,30.888],[121.882,30.89],[121.88,30.888],[121.882,30.89]]"
        val invalid = feature("""{"building":"library"}""", "Polygon", "[$segment]")
        assertThrows(IOException::class.java) {
            parseCampusMap(Campus.Lingang, collection(invalid).toByteArray())
        }
    }

    private val ring = "[[121.88,30.888],[121.882,30.888],[121.882,30.89],[121.88,30.89],[121.88,30.888]]"
    private val library = feature("""{"building":"library","name":"图书馆（主楼）"}""", "Polygon", "[$ring]")

    private fun feature(properties: String, type: String, coordinates: String) =
        """{"properties":$properties,"geometry":{"type":"$type","coordinates":$coordinates}}"""

    private fun collection(vararg features: String) =
        """{"type":"FeatureCollection","features":[${features.joinToString()}]}"""

    @Test
    fun closedBuildingRingsDoNotSkewLabelAndAllShapesContributeToBounds() {
        val bytes = """{"type":"FeatureCollection","features":[
          {"properties":{"building":"library","name":"图书馆"},"geometry":{"type":"Polygon","coordinates":[[
            [121.88,30.888],[121.882,30.888],[121.882,30.89],[121.88,30.89],[121.88,30.888]
          ]]}},
          {"properties":{"highway":"road"},"geometry":{"type":"LineString","coordinates":[
            [121.88,30.89],[121.883,30.891]
          ]}}
        ]}""".toByteArray()
        val campus = Campus.Lingang
        val map = parseCampusMap(campus, bytes)
        val center = campus.project(121.881, 30.889)
        assertEquals(center.x, map.labels.single().position.x, 0.01f)
        assertEquals(center.y, map.labels.single().position.y, 0.01f)
        val corner = campus.project(121.883, 30.891)
        assertEquals(corner.x, map.bounds.right, 0.01f)
        assertEquals(corner.y, map.bounds.top, 0.01f)
    }

    @Test
    fun projectionKeepsNorthUpAndUsesLocalMeters() {
        Campus.entries.forEach { campus ->
            assertEquals(MapPoint(0f, 0f), campus.project(campus.longitude, campus.latitude))
            val east = campus.project(campus.longitude + 0.001, campus.latitude)
            val north = campus.project(campus.longitude, campus.latitude + 0.001)
            assertTrue(east.x in 94f..97f)
            assertEquals(0f, east.y, 0.01f)
            assertEquals(0f, north.x, 0.01f)
            assertEquals(-111.195f, north.y, 0.01f)
        }
    }

    @Test
    fun switchingCampusProjectsSameFixOutsideTheOtherMap() {
        val bounds = CampusBounds(-600f, -600f, 600f, 600f)
        val lingang = Campus.Lingang
        assertEquals(0f, bounds.distanceTo(lingang.project(lingang.longitude, lingang.latitude)), 0.01f)
        val otherCampus = Campus.Minhang.project(lingang.longitude, lingang.latitude)
        assertTrue(bounds.distanceTo(otherCampus) > 45_000f)
    }

    @Test fun oldBaseFilesReopenOnlyForTheirOwnCampusWithoutFetching() {
        val source = SdjuMapSource { _, _ -> error("Unexpected network request") }
        val lingang = collection(library)
        val minhang = lingang.replace("121.882", "121.396").replace("121.88", "121.394")
            .replace("30.888", "31.005").replace("30.89", "31.007")
        for ((campus, raw) in listOf(Campus.Lingang to lingang, Campus.Minhang to minhang)) {
            val bytes = ("\uFEFF" + raw).toByteArray()
            val decoded = source.decodeMap(campus, bytes)
            assertEquals("图书馆", decoded.labels.single().title)
            assertEquals(0f, decoded.bounds.distanceTo(MapPoint(0f, 0f)), 0f)
            val other = Campus.entries.single { it != campus }
            assertThrows(IOException::class.java) { source.decodeMap(other, bytes) }
        }
    }

    @Test fun multipartShapesKeepHolesAndPreferTheImportantLabelAndLongestRoad() {
        val hole = "[[121.8801,30.8881],[121.8802,30.8881],[121.8802,30.8882],[121.8801,30.8881]]"
        val short = "[[121.88,30.888],[121.8801,30.888]]"
        val long = "[[121.88,30.889],[121.881,30.889],[121.882,30.889]]"
        val raw = collection(
            feature("""{"polygon_category":"building","name":"图书馆(副楼)"}""", "MultiPolygon", "[[$ring,$hole],[$ring]]"),
            library,
            feature("""{"highway":"road","name":"校园路"}""", "MultiLineString", "[$short,$long]"),
            feature("""{"highway":"footway"}""", "LineString", short),
            feature("""{"highway":"road","name":"斑马线"}""", "LineString", long),
            feature("""{"natural":"water","building":null}""", "Polygon", "[$ring]"),
            feature("""{"amenity":"school","sport_category":null}""", "Polygon", "[$ring]"),
        )
        val map = parseCampusMap(Campus.Lingang, raw.toByteArray())
        assertEquals(
            listOf(MapLayer.Building, MapLayer.Building, MapLayer.Building, MapLayer.Road,
                MapLayer.Path, MapLayer.Crossing, MapLayer.Water, MapLayer.Grounds),
            map.shapes.map { it.layer },
        )
        assertEquals(2, map.shapes.first().lines.size)
        assertEquals(listOf("图书馆", "校园路"), map.labels.map { it.title })
        assertTrue(map.labels.first().important)
        assertTrue(map.labels.last().road)
        assertEquals(Campus.Lingang.project(121.881, 30.889), map.labels.last().position)
    }

    @Test fun treeRowsShareASymbolLimitWithSingleTrees() {
        val old = feature("""{"tree_catagory":"tree"}""", "Point", "[121.88,30.889]")
        val current = feature("""{"tree_category":"tree"}""", "Point", "[121.881,30.889]")
        val invalid = feature("""{"tree_catagory":null}""", "Point", "[121.882,30.889]")
        val line = "[[121.81,30.889],[121.95,30.889]]"
        val rows = feature("""{"natural":"tree_row"}""", "MultiLineString", List(30) { line }.joinToString(",", "[", "]"))
        val raw = collection(library, old, current, invalid, rows, old)
        val map = parseCampusMap(Campus.Lingang, raw.toByteArray())
        assertEquals(32_000, map.trees.size)
        assertEquals(Campus.Lingang.project(121.88, 30.889), map.trees[0])
        assertEquals(Campus.Lingang.project(121.881, 30.889), map.trees[1])
        assertEquals(9f, map.trees[3].x - map.trees[2].x, 0.01f)
        assertEquals(MapLayer.Building, map.shapes.single().layer)
    }

    @Test fun malformedBaseDataIsAnIoFailureAndAnInteriorRingCannotBecomeABuilding() {
        val raw = collection(library)
        val deep = "[".repeat(50) + "]".repeat(50)
        val farAway = raw.replace("121.88", "121.91")
        for (invalid in listOf(
            "{bad", """{"type":"FeatureCollection"}""", raw + "{}", collection(), collection(deep, library),
            raw.replace(""""building":"library"""", """"building":"library","building":"library""""),
            collection(feature("""{"building":null}""", "Polygon", "[$ring]")),
            collection(feature("""{"building":"yes"}""", "Polygon", "[[],$ring]")),
            collection(feature("""{"building":"yes"}""", "Polygon", "[[[121.88,30.888],[121.882,30.89],[121.88,30.888]]]")),
            farAway,
        )) {
            assertThrows(IOException::class.java) { parseCampusMap(Campus.Lingang, invalid.toByteArray()) }
        }
        val damaged = raw.toByteArray()
        damaged[damaged.indexOfFirst { it < 0 }] = 0xff.toByte()
        assertThrows(IOException::class.java) { parseCampusMap(Campus.Lingang, damaged) }
    }
}
