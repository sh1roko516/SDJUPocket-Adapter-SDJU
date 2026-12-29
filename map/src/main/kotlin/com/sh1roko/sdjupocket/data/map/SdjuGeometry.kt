package com.sh1roko.sdjupocket.data.map

import com.sh1roko.sdjupocket.contracts.map.MapResource
import java.io.IOException
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

// A short, malformed tree row can otherwise expand to millions of points before culling.
private const val MAX_TREE_SYMBOLS = 32_000
private val importantBuildings = setOf("canteen", "gymnasium", "library", "administration", "part_entrance")
private val walkingPaths = setOf("steps", "path", "footway")
private val greenAreas = setOf("wood", "grassland", "scrub")

fun parseCampusMap(campus: Campus, bytes: ByteArray): CampusMap {
    val root = MapResource.Base.readObject(bytes)
    if (root.opt("type") != "FeatureCollection") throw IOException("地图数据格式不受支持")
    val features = root.optJSONArray("features") ?: throw IOException("地图数据格式不受支持")
    val shapes = ArrayList<CampusShape>()
    val labels = ArrayList<CampusLabel>()
    val trees = ArrayList<MapPoint>()
    for (index in 0 until features.length()) {
        val feature = features.optJSONObject(index) ?: continue
        val geometry = feature.optJSONObject("geometry") ?: continue
        val properties = feature.optJSONObject("properties") ?: continue
        val coordinates = geometry.optJSONArray("coordinates") ?: continue
        val type = geometry.opt("type")
        val label = (properties.opt("name") as? String).orEmpty().substringBefore('（').substringBefore('(').trim()
        when (type) {
            "Point" -> if (trees.size < MAX_TREE_SYMBOLS &&
                (!properties.isNull("tree_catagory") || !properties.isNull("tree_category"))
            ) {
                coordinates.point(campus)?.let(trees::add)
            }
            "Polygon", "MultiPolygon" -> {
                val layer = areaLayer(properties) ?: continue
                coordinates.forEachPart(single = type == "Polygon") { polygon ->
                    // An interior ring is never a replacement for a missing exterior.
                    val outline = polygon.optJSONArray(0)?.ring(campus) ?: return@forEachPart
                    val rings = buildList {
                        add(outline)
                        for (i in 1 until polygon.length()) polygon.optJSONArray(i)?.ring(campus)?.let(::add)
                    }
                    shapes += CampusShape(layer, rings)
                    if (layer == MapLayer.Building && label.isNotBlank()) {
                        val important = properties.opt("building") in importantBuildings
                        labels += CampusLabel(label, outline.labelCenter(), important)
                    }
                }
            }
            "LineString", "MultiLineString" -> {
                val treeRow = properties.opt("natural") == "tree_row"
                val highway = (properties.opt("highway") as? String).orEmpty()
                val road = highway.isNotBlank()
                if (!road && (!treeRow || trees.size >= MAX_TREE_SYMBOLS)) continue
                val lines = buildList {
                    coordinates.forEachPart(single = type == "LineString") { part ->
                        if (!road && trees.size >= MAX_TREE_SYMBOLS) return@forEachPart
                        val line = part.points(campus)
                        if (line.size >= 2) {
                            if (treeRow) trees.appendTreeRow(line)
                            if (road) add(line)
                        }
                    }
                }
                if (lines.isEmpty()) continue
                val layer = when {
                    label == "斑马线" -> MapLayer.Crossing
                    highway in walkingPaths || label == "人行虚线" -> MapLayer.Path
                    else -> MapLayer.Road
                }
                shapes += CampusShape(layer, lines)
                if (layer == MapLayer.Road && label.endsWith("路")) {
                    val longest = lines.maxBy { line ->
                        var length = 0.0
                        for (i in 1 until line.size) {
                            val a = line[i - 1]
                            val b = line[i]
                            length += hypot(b.x - a.x, b.y - a.y)
                        }
                        length
                    }
                    labels += CampusLabel(label, longest[longest.size / 2], important = false, road = true)
                }
            }
        }
    }
    if (shapes.none { it.layer == MapLayer.Building }) throw IOException("地图缺少校园建筑")
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for (shape in shapes) for (line in shape.lines) for (point in line) {
        left = minOf(left, point.x)
        top = minOf(top, point.y)
        right = maxOf(right, point.x)
        bottom = maxOf(bottom, point.y)
    }
    val bounds = CampusBounds(left, top, right, bottom)
    if (bounds.width < 50 || bounds.height < 50 || bounds.distanceTo(MapPoint(0f, 0f)) > 1000f) {
        throw IOException("地图范围不匹配")
    }
    return CampusMap(bounds, shapes, labels.sortedByDescending { it.important }.distinctBy { it.title }, trees)
}

private fun List<MapPoint>.labelCenter(): MapPoint {
    // GeoJSON repeats the first vertex at the end of a ring. Count it only once.
    val count = if (first() == last()) size - 1 else size
    var x = 0.0
    var y = 0.0
    for (i in 0 until count) {
        x += this[i].x
        y += this[i].y
    }
    return MapPoint((x / count).toFloat(), (y / count).toFloat())
}

private fun areaLayer(properties: JSONObject): MapLayer? = when {
    properties.opt("polygon_category") == "building" || !properties.isNull("building") -> MapLayer.Building
    properties.opt("natural") == "water" || properties.optString("newid") == "22" -> MapLayer.Water
    properties.opt("natural") in greenAreas -> MapLayer.Green
    properties.optString("newid") == "24" -> MapLayer.Plaza
    properties.opt("parking:type") == "berth" -> MapLayer.ParkingStall
    properties.optString("newid") == "25" -> MapLayer.Parking
    properties.optString("newid") == "88" -> MapLayer.Steps
    properties.opt("sport_category") == "inner" -> MapLayer.Field
    !properties.isNull("sport_category") -> MapLayer.Track
    properties.opt("amenity") == "school" -> MapLayer.Grounds
    else -> null
}

private inline fun JSONArray.forEachPart(single: Boolean, action: (JSONArray) -> Unit) {
    if (single) action(this) else for (i in 0 until length()) optJSONArray(i)?.let(action)
}

private fun JSONArray.ring(campus: Campus): List<MapPoint>? {
    val points = points(campus)
    if (points.size < 3) return null
    val a = points.first()
    val b = points.firstOrNull { it != a } ?: return null
    // A repeated segment can span the campus bounds but cannot define a visible polygon.
    val dx = b.x - a.x
    val dy = b.y - a.y
    for (point in points) {
        if (dx * (point.y - a.y) != dy * (point.x - a.x)) return points
    }
    return null
}

private fun JSONArray.points(campus: Campus): List<MapPoint> = buildList(length()) {
    for (i in 0 until length()) optJSONArray(i)?.point(campus)?.let { add(it) }
}

private fun JSONArray.point(campus: Campus): MapPoint? = campus.nearbyPoint(optDouble(0), optDouble(1))

/** Cartographic tree symbols sampled along the service's tree-row geometry. */
private fun MutableList<MapPoint>.appendTreeRow(row: List<MapPoint>) {
    var nextTree = 4.5f
    for (i in 1 until row.size) {
        if (size >= MAX_TREE_SYMBOLS) return
        val start = row[i - 1]
        val end = row[i]
        val dx = end.x - start.x
        val dy = end.y - start.y
        val length = hypot(dx, dy)
        while (nextTree <= length && length > 0f && size < MAX_TREE_SYMBOLS) {
            add(MapPoint(start.x + dx * nextTree / length, start.y + dy * nextTree / length))
            nextTree += 9f
        }
        nextTree -= length
    }
}
