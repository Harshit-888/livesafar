package com.livesafar.passenger

import org.junit.Assert.*
import org.junit.Test

class TransitTest {
    @Test fun coordinatesRejectNonFiniteAndOutOfRangeValues() {
        assertEquals(Point(-90.0, 180.0), Point.of(-90.0, 180.0))
        assertNull(Point.of(null, 0.0))
        assertNull(Point.of(Double.NaN, 1.0))
        assertNull(Point.of(1.0, Double.POSITIVE_INFINITY))
        assertNull(Point.of(91.0, 0.0))
        assertNull(Point.of(0.0, -181.0))
    }

    @Test fun freshnessUsesCaptureTimeAndRejectsFutureReports() {
        val now = 1_000_000L
        fun state(time: Long) = Fix(Point(0.0, 0.0), time, null).freshness(now)
        assertEquals(Freshness.UNAVAILABLE, state(0))
        assertEquals(Freshness.UNAVAILABLE, state(now + 30_001))
        assertEquals(Freshness.LIVE, state(now - 119_999))
        assertEquals(Freshness.STALE, state(now - 120_000))
    }

    @Test fun parserKeepsFixesByBusIdAndSkipsMalformedRecords() {
        val fixes = TransitParser.locations("""{
            "bus1":{"latitude":18.2,"longitude":77.7,"capturedAt":1000000,"heading":122},
            "bus2":{"latitude":96,"longitude":77,"capturedAt":1000000},
            "bus3":{"latitude":18,"longitude":"77","capturedAt":1000000},
            "bus4":{"latitude":18,"longitude":77,"capturedAt":1000000,"heading":360},
            "bus5":{"latitude":18,"longitude":77}
        }""")
        assertEquals(setOf("bus1", "bus4"), fixes.keys)
        assertEquals(Fix(Point(18.2, 77.7), 1_000_000, 122.0), fixes["bus1"])
        assertNull(fixes["bus4"]?.heading)
        assertTrue(TransitParser.locations("null").isEmpty())
    }

    @Test fun searchRespectsStopOrderAndRetainsRouteAssociation() {
        val catalog = TransitParser.catalog("""{
            "stops":{"a":{"name":"Alpha","city":"North"},"b":{"name":"Beta","city":"South"}},
            "routes":{"forward":{"name":"Forward","stopIds":["a","b"]},
                "reverse":{"name":"Reverse","stopIds":["b","a"],"geometry":[{"latitude":0,"longitude":0},null]}},
            "buses":{"b1":{"number":"1","routeId":"forward"}}
        }""")
        assertEquals(listOf("forward"), catalog.find("north", "Beta").map { it.id })
        assertEquals(listOf("reverse"), catalog.find("Beta", "a").map { it.id })
        assertTrue(catalog.find("Unknown", "Beta").isEmpty())
        assertTrue(catalog.routes.getValue("reverse").geometry.isEmpty())
        assertEquals("forward", catalog.buses.getValue("b1").routeId)
    }

    @Test fun firebaseConfigAcceptsDatabaseHostsOnly() {
        assertTrue(FirebaseTransit("https://live.firebaseio.com/", "").configured)
        assertTrue(FirebaseTransit("https://live.asia-southeast1.firebasedatabase.app", "key").driverConfigured)
        assertFalse(FirebaseTransit("https://firebaseio.com.example.com", "key").configured)
        assertFalse(FirebaseTransit("https://live.firebaseio.com/path", "key").configured)
        assertFalse(FirebaseTransit("https://user@live.firebaseio.com", "key").configured)
    }
}
