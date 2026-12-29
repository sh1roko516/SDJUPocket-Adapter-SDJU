package com.sh1roko.sdjupocket.data.map

import com.sh1roko.sdjupocket.contracts.map.MapCampus
import kotlin.math.cos

enum class Campus(val title: String, override val mapId: Int, val longitude: Double, val latitude: Double) : MapCampus {
    Lingang("临港校区", 1, 121.8811045, 30.8892744),
    Minhang("闵行校区", 2, 121.3950508, 31.0060441),
    ;

    private val longitudeScale = 111_195.0 * cos(Math.toRadians(latitude))

    fun project(longitude: Double, latitude: Double): MapPoint {
        return MapPoint(
            ((longitude - this.longitude) * longitudeScale).toFloat(),
            ((this.latitude - latitude) * 111_195.0).toFloat(),
        )
    }

    // Only map resources are culled. Device fixes must still project onto the other
    // campus so the host can compare distances when switching campuses.
    internal fun nearbyPoint(longitude: Double, latitude: Double): MapPoint? {
        if (longitude !in -180.0..180.0 || latitude !in -90.0..90.0) return null
        return project(longitude, latitude).takeIf { it.x in -8000f..8000f && it.y in -8000f..8000f }
    }
}
