package com.livesafar.passenger

import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    @Test fun destinationSuggestionsRankPrefixAndMatchAcrossCityAndStop() {
        val stops = listOf(
            Stop("north", "Central Square", "Indore", Point(22.72, 75.86)),
            Stop("south", "New Central", "Dewas", Point(22.96, 76.05)),
            Stop("market", "राजवाड़ा", "Indore", Point(22.71, 75.85))
        ).associateBy(Stop::id)
        val catalog = Catalog(stops = stops)
        assertEquals("north", catalog.suggestDestinations("cen", null).first().query)
        assertEquals(listOf("north"), catalog.suggestDestinations("ind cen", null).map(Destination::query))
        assertEquals("market", catalog.suggestDestinations("राज", null).first().query)
        assertEquals("market", catalog.suggestDestinations("", Point(22.71, 75.85)).first().query)
    }

    @Test fun nearbyBusesUseRecentReportsAndSortWithinTheRadius() {
        val now = 1_000_000L
        val location = Point(22.72, 75.86)
        val buses = listOf("middle", "old", "outside", "closest", "missing").associateWith {
            Bus(it, it, "route", "", "")
        }
        val fixes = mapOf(
            "middle" to Fix(Point(22.73, 75.86), now, null),
            "closest" to Fix(Point(22.721, 75.86), now, null),
            "old" to Fix(location, now - 120_000L, null),
            "outside" to Fix(Point(22.81, 75.86), now, null)
        )
        val nearby = Catalog(buses = buses).nearbyBuses(location, fixes, now)
        assertEquals(listOf("closest", "middle"), nearby.map { it.bus.id })
        assertTrue(nearby.first().metres < nearby.last().metres)
    }

    @Test fun selectedStopIdIsUnambiguousAndArrivalHasABoardingStop() {
        val stops = listOf(
            Stop("a", "Start", "", null),
            Stop("b", "Market", "North", null),
            Stop("c", "Market", "South", null)
        ).associateBy(Stop::id)
        val routes = listOf(
            Route("north", "North", "", listOf("a", "b"), emptyList()),
            Route("south", "South", "", listOf("a", "c"), emptyList()),
            Route("outbound", "Outbound", "", listOf("b", "a"), emptyList())
        ).associateBy(Route::id)
        val matching = Catalog(stops = stops, routes = routes).find("", "b")
        assertEquals(listOf("north"), matching.map(Route::id))
    }
}
