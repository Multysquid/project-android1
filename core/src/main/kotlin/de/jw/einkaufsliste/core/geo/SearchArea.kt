package de.jw.einkaufsliste.core.geo

import de.jw.einkaufsliste.core.model.GeoPoint

/**
 * The area a check searches for shops: every point within [radiusMeters] of the line from
 * [start] to [end]. That is two circles of the radius joined along their edges, a "pill"
 * along the way the user just moved (see [Movement]). With [start] equal to [end] (only one
 * location known) it is a plain circle.
 */
data class SearchArea(val start: GeoPoint, val end: GeoPoint, val radiusMeters: Double) {
    /** Length of the line between the two circles' centers. */
    val lengthMeters: Double get() = GeoMath.distanceMeters(start, end)

    /** Middle of the line; with [enclosingRadiusMeters] the smallest circle around the area. */
    val center: GeoPoint get() = GeoMath.midpoint(start, end)

    /** Radius around [center] that contains the whole area. */
    val enclosingRadiusMeters: Double get() = lengthMeters / 2 + radiusMeters

    /** Distance from [point] to the line; 0 on it. */
    fun distanceMeters(point: GeoPoint): Double = GeoMath.distanceToSegmentMeters(point, start, end)

    /** [point] lies in the area, its edge included. */
    operator fun contains(point: GeoPoint): Boolean = distanceMeters(point) <= radiusMeters

    companion object {
        /** The circle of [radiusMeters] around [center]. */
        fun circle(center: GeoPoint, radiusMeters: Double) = SearchArea(center, center, radiusMeters)
    }
}

/**
 * How the user moved between two location fixes taken [seconds] apart: from [start] to
 * [end], the line of the search pill ([searchArea]) and an estimate of the speed.
 * [uncertaintyMeters] is how far apart the two fixes can be without any movement (their
 * accuracies added up). A shorter way is location noise and counts as standing still ([isStill]).
 */
data class Movement(
    val start: GeoPoint,
    val end: GeoPoint,
    val seconds: Double,
    val uncertaintyMeters: Double = 0.0,
) {
    val distanceMeters: Double get() = GeoMath.distanceMeters(start, end)

    /** The fixes are no further apart than their inaccuracy: no measurable movement. */
    val isStill: Boolean get() = distanceMeters <= uncertaintyMeters

    /** Average speed between the fixes; 0 when [isStill]. */
    val speedMetersPerSecond: Double get() = if (isStill) 0.0 else distanceMeters / seconds

    /** The pill of [radiusMeters] around the way moved; the circle around [end] when [isStill]. */
    fun searchArea(radiusMeters: Double): SearchArea =
        if (isStill) SearchArea.circle(end, radiusMeters) else SearchArea(start, end, radiusMeters)

    companion object {
        /** Fixes closer in time than this cannot tell a speed. */
        const val MIN_SECONDS = 5.0

        /**
         * Fixes further apart than this (the phone slept while waiting for the second one) would
         * stretch the pill over minutes of travel.
         */
        const val MAX_SECONDS = 60.0

        /** Faster than this (about 300 km/h) is a jump of the location, not a movement. */
        const val MAX_SPEED_METERS_PER_SECOND = 85.0

        /** A less accurate fix (a cell tower or coarse Wi-Fi position) cannot tell a walk from noise. */
        const val MAX_ACCURACY_METERS = 50.0

        /**
         * The movement between two fixes [seconds] apart with the given accuracies (radius in
         * meters, NaN when unknown), or null when they cannot tell one: too close or too far apart
         * in time, a fix too inaccurate or of unknown accuracy, or a jump of the location.
         */
        fun between(
            start: GeoPoint,
            end: GeoPoint,
            seconds: Double,
            startAccuracyMeters: Double,
            endAccuracyMeters: Double,
        ): Movement? {
            if (!(seconds >= MIN_SECONDS && seconds <= MAX_SECONDS)) return null
            if (!isUsable(startAccuracyMeters) || !isUsable(endAccuracyMeters)) return null
            val movement = Movement(start, end, seconds, startAccuracyMeters + endAccuracyMeters)
            return movement.takeIf { it.distanceMeters / seconds <= MAX_SPEED_METERS_PER_SECOND }
        }

        /** Accurate enough to measure a movement with; false for NaN (unknown accuracy). */
        fun isUsable(accuracyMeters: Double): Boolean = accuracyMeters >= 0.0 && accuracyMeters <= MAX_ACCURACY_METERS
    }
}
