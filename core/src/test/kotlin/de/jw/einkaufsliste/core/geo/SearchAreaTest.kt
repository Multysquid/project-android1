package de.jw.einkaufsliste.core.geo

import de.jw.einkaufsliste.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAreaTest {
    private val start = GeoPoint(48.137, 11.575)

    /** Meters per degree of latitude for GeoMath's earth radius. */
    private val metersPerDegreeLat = 111_195.08

    private fun at(northMeters: Double, eastMeters: Double): GeoPoint = GeoPoint(
        lat = start.lat + northMeters / metersPerDegreeLat,
        lon = start.lon + eastMeters / (metersPerDegreeLat * Math.cos(Math.toRadians(start.lat))),
    )

    // --- Distance to the line --------------------------------------------------------------------

    @Test
    fun distanceToTheLineIsMeasuredSidewaysBetweenTheEnds() {
        val end = at(0.0, 400.0)
        assertEquals(120.0, GeoMath.distanceToSegmentMeters(at(120.0, 200.0), start, end), 0.5)
        assertEquals(120.0, GeoMath.distanceToSegmentMeters(at(-120.0, 10.0), start, end), 0.5)
        assertEquals(0.0, GeoMath.distanceToSegmentMeters(at(0.0, 250.0), start, end), 0.5)
    }

    @Test
    fun beyondTheEndsTheDistanceIsToTheNearestEnd() {
        val end = at(0.0, 400.0)
        val behind = at(30.0, -100.0)
        val ahead = at(-40.0, 500.0)
        assertEquals(GeoMath.distanceMeters(behind, start), GeoMath.distanceToSegmentMeters(behind, start, end), 1e-9)
        assertEquals(GeoMath.distanceMeters(ahead, end), GeoMath.distanceToSegmentMeters(ahead, start, end), 1e-9)
    }

    @Test
    fun aLineOfLengthZeroIsAPoint() {
        val point = at(300.0, -200.0)
        assertEquals(GeoMath.distanceMeters(point, start), GeoMath.distanceToSegmentMeters(point, start, start), 0.0)
    }

    @Test
    fun midpointIsHalfway() {
        val end = at(600.0, 800.0)
        val middle = GeoMath.midpoint(start, end)
        assertEquals(500.0, GeoMath.distanceMeters(start, middle), 0.5)
        assertEquals(500.0, GeoMath.distanceMeters(middle, end), 0.5)
    }

    // --- Pill ------------------------------------------------------------------------------------

    @Test
    fun thePillIsTwoCirclesJoinedAtTheirEdges() {
        val area = SearchArea(start, at(0.0, 400.0), 100.0)
        // Inside: around both ends, along the way, on the edge.
        assertTrue(at(0.0, -95.0) in area)
        assertTrue(at(0.0, 495.0) in area)
        assertTrue(at(95.0, 200.0) in area)
        assertTrue(at(-99.0, 1.0) in area)
        // Outside: too far sideways, past the round ends, in the corners of the enclosing box.
        assertFalse(at(105.0, 200.0) in area)
        assertFalse(at(0.0, -105.0) in area)
        assertFalse(at(0.0, 505.0) in area)
        assertFalse(at(90.0, -90.0) in area)
        assertFalse(at(-90.0, 490.0) in area)
    }

    @Test
    fun theEnclosingCircleContainsThePill() {
        val area = SearchArea(start, at(300.0, 400.0), 100.0)
        assertEquals(500.0, area.lengthMeters, 0.5)
        assertEquals(350.0, area.enclosingRadiusMeters, 0.5)
        for (point in listOf(at(-70.0, -70.0), at(370.0, 470.0), at(150.0, 200.0), at(180.0, 180.0))) {
            assertTrue("$point", point in area)
            assertTrue("$point", GeoMath.distanceMeters(area.center, point) <= area.enclosingRadiusMeters)
        }
    }

    @Test
    fun aCircleIsAPillWithoutMovement() {
        val circle = SearchArea.circle(start, 250.0)
        assertEquals(start, circle.start)
        assertEquals(start, circle.end)
        assertEquals(0.0, circle.lengthMeters, 0.0)
        assertEquals(250.0, circle.enclosingRadiusMeters, 0.0)
        assertTrue(at(249.0, 0.0) in circle)
        assertFalse(at(251.0, 0.0) in circle)
    }

    // --- Movement --------------------------------------------------------------------------------

    /** Two GPS fixes outdoors: a few meters accuracy each. */
    private fun gps(end: GeoPoint, seconds: Double): Movement? = Movement.between(start, end, seconds, 5.0, 5.0)

    @Test
    fun movementGivesTheWayAndTheSpeed() {
        val movement = gps(at(0.0, 42.0), 30.0)!!
        assertEquals(42.0, movement.distanceMeters, 0.1)
        assertFalse(movement.isStill)
        assertEquals(1.4, movement.speedMetersPerSecond, 0.01)
        assertEquals("5 km/h", GeoMath.formatSpeed(movement.speedMetersPerSecond))
        assertEquals(SearchArea(start, movement.end, 300.0), movement.searchArea(300.0))
    }

    @Test
    fun standingStillIsAMovementOfZero() {
        val movement = gps(start, 30.0)!!
        assertTrue(movement.isStill)
        assertEquals(0.0, movement.speedMetersPerSecond, 0.0)
        assertEquals("0 km/h", GeoMath.formatSpeed(movement.speedMetersPerSecond))
        assertEquals(SearchArea.circle(start, 300.0), movement.searchArea(300.0))
    }

    @Test
    fun locationNoiseIsStandingStillWithACircleAroundTheNewerFix() {
        // Indoors: two Wi-Fi fixes of 25 m accuracy, 35 m apart, while the user sits at the desk.
        val noisy = Movement.between(start, at(35.0, 0.0), 30.0, 25.0, 25.0)!!
        assertTrue(noisy.isStill)
        assertEquals(0.0, noisy.speedMetersPerSecond, 0.0)
        assertEquals(SearchArea.circle(at(35.0, 0.0), 1000.0), noisy.searchArea(1000.0))
        // The same way with GPS accuracy is a slow walk.
        val walk = gps(at(35.0, 0.0), 30.0)!!
        assertFalse(walk.isStill)
        assertEquals("4 km/h", GeoMath.formatSpeed(walk.speedMetersPerSecond))
    }

    @Test
    fun inaccurateFixesAreNoMovement() {
        // A cached cell fix 500 m off, then GPS: no pill toward a place the user never was.
        assertNull(Movement.between(start, at(500.0, 0.0), 30.0, 800.0, 5.0))
        assertNull(Movement.between(start, at(500.0, 0.0), 30.0, 5.0, 51.0))
        // Unknown accuracy.
        assertNull(Movement.between(start, at(40.0, 0.0), 30.0, Double.NaN, 5.0))
        assertNull(Movement.between(start, at(40.0, 0.0), 30.0, 5.0, Double.NaN))
        assertNull(Movement.between(start, at(40.0, 0.0), 30.0, -1.0, 5.0))
        // The limit itself is fine.
        assertEquals(100.0, Movement.between(start, at(400.0, 0.0), 30.0, 50.0, 50.0)!!.uncertaintyMeters, 0.0)
    }

    @Test
    fun fixesTooCloseOrTooFarApartInTimeOrJumpsAreNoMovement() {
        assertNull(gps(at(0.0, 10.0), 4.9))
        assertNull(gps(at(0.0, 10.0), 0.0))
        assertNull(gps(at(0.0, 10.0), -30.0))
        assertNull(gps(at(0.0, 10.0), Double.NaN))
        // The phone slept while waiting for the second fix: ten minutes of driving are no 30 s pill.
        assertNull(gps(at(0.0, 7800.0), 600.0))
        assertNull(gps(at(0.0, 100.0), 60.1))
        assertEquals(60.0, gps(at(0.0, 100.0), 60.0)!!.seconds, 0.0)
        // 3 km in 30 s is 360 km/h: a jump of the location.
        assertNull(gps(at(0.0, 3000.0), 30.0))
        // A car on the motorway (130 km/h) is fine.
        assertEquals(36.1, gps(at(0.0, 1083.0), 30.0)!!.speedMetersPerSecond, 0.1)
    }
}
