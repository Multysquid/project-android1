package de.jw.einkaufsliste.core.geo

import de.jw.einkaufsliste.core.model.GeoPoint
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance in meters (haversine). */
    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /**
     * Distance in meters from [point] to the line from [a] to [b]: to the nearest point of the
     * line, which may be one of its ends. The nearest point is found in a flat projection, fine
     * for lines of a few kilometers; the distance to it is the great-circle one, so for a line
     * of length 0 this is exactly [distanceMeters] to [a].
     */
    fun distanceToSegmentMeters(point: GeoPoint, a: GeoPoint, b: GeoPoint): Double =
        distanceMeters(point, interpolate(a, b, segmentFraction(point, a, b)))

    /** The point halfway between [a] and [b] (flat interpolation, for short distances). */
    fun midpoint(a: GeoPoint, b: GeoPoint): GeoPoint = interpolate(a, b, 0.5)

    /** Where the point of the line from [a] to [b] nearest to [point] lies: 0 at [a], 1 at [b]. */
    private fun segmentFraction(point: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        // Longitude degrees shrink with the latitude; meters per degree cancel out of the fraction.
        val xScale = cos(Math.toRadians((a.lat + b.lat) / 2))
        val dx = (b.lon - a.lon) * xScale
        val dy = b.lat - a.lat
        val lengthSquared = dx * dx + dy * dy
        if (!(lengthSquared > 0.0)) return 0.0
        val px = (point.lon - a.lon) * xScale
        val py = point.lat - a.lat
        return ((px * dx + py * dy) / lengthSquared).coerceIn(0.0, 1.0)
    }

    private fun interpolate(a: GeoPoint, b: GeoPoint, fraction: Double): GeoPoint =
        if (fraction <= 0.0) a else if (fraction >= 1.0) b else GeoPoint(
            lat = a.lat + (b.lat - a.lat) * fraction,
            lon = a.lon + (b.lon - a.lon) * fraction,
        )

    /** A lat/lon box that contains the circle around [center]; for cheap pre-filtering in SQL. */
    fun boundingBox(center: GeoPoint, radiusMeters: Double): BoundingBox {
        val dLat = Math.toDegrees(radiusMeters / EARTH_RADIUS_M)
        val cosLat = cos(Math.toRadians(center.lat)).coerceAtLeast(1e-6)
        val dLon = Math.toDegrees(radiusMeters / (EARTH_RADIUS_M * cosLat))
        return BoundingBox(
            minLat = center.lat - dLat,
            maxLat = center.lat + dLat,
            minLon = center.lon - dLon,
            maxLon = center.lon + dLon,
        )
    }

    /** "4 km/h": a speed in meters per second as whole kilometers per hour. */
    fun formatSpeed(metersPerSecond: Double): String = "${Math.round(metersPerSecond * 3.6)} km/h"

    /** "350 m", "1,2 km" or "2 km". */
    fun formatDistance(meters: Double): String {
        if (meters < 1000) return "${(meters / 10).toInt() * 10} m"
        val km = String.format(java.util.Locale.GERMAN, "%.1f", meters / 1000)
        return "${km.removeSuffix(",0")} km"
    }
}

data class BoundingBox(val minLat: Double, val maxLat: Double, val minLon: Double, val maxLon: Double)
