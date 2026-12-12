package com.livesafar.passenger

import java.text.Normalizer
import java.util.Locale
import kotlin.math.*

data class Destination(val label: String, val city: String = "", val stop: Stop? = null) {
    val query get() = stop?.id ?: label
}

fun Catalog.suggestDestinations(query: String, location: Point?, limit: Int = 6): List<Destination> {
    val tokens = normalized(query).split(Regex("\\s+")).filter(String::isNotEmpty)
    val stopsFound = stops.values.map { Destination(it.name, it.city, it) }
    if (tokens.isEmpty()) {
        return if (location == null) stopsFound.sortedBy { normalized(it.label) }.take(limit)
        else stopsFound.filter { it.stop?.point != null }
            .sortedBy { distanceMetres(location, checkNotNull(it.stop?.point)) }.take(limit)
    }
    val cities = stops.values.map { it.city }.filter(String::isNotBlank).distinctBy(::normalized)
        .map { Destination(it) }
    return (cities + stopsFound).mapNotNull { destination ->
        val name = normalized(destination.label)
        val city = normalized(destination.city)
        val words = "$name $city".split(Regex("\\s+"))
        if (!tokens.all { token -> words.any { it.contains(token) } }) return@mapNotNull null
        val queryText = tokens.joinToString(" ")
        val rank = when {
            name == queryText -> 0
            name.startsWith(queryText) -> 1
            tokens.all { token -> words.any { it.startsWith(token) } } -> 2
            else -> 3
        }
        rank to destination
    }.sortedWith(compareBy<Pair<Int, Destination>> { it.first }.thenBy { normalized(it.second.label) })
        .take(limit).map { it.second }
}

data class NearbyBus(val bus: Bus, val fix: Fix, val metres: Double)

fun Catalog.nearbyBuses(
    location: Point,
    fixes: Map<String, Fix>,
    now: Long,
    radiusMetres: Double = 3000.0
): List<NearbyBus> = buses.values.mapNotNull { bus ->
    val fix = fixes[bus.id]?.takeIf { it.freshness(now) == Freshness.LIVE } ?: return@mapNotNull null
    val distance = distanceMetres(location, fix.point)
    if (distance <= radiusMetres) NearbyBus(bus, fix, distance) else null
}.sortedWith(compareBy<NearbyBus> { it.metres }.thenBy { it.bus.number })

fun distanceMetres(a: Point, b: Point): Double {
    val latA = Math.toRadians(a.latitude)
    val latB = Math.toRadians(b.latitude)
    val deltaLat = latB - latA
    val deltaLng = Math.toRadians(b.longitude - a.longitude)
    val haversine = sin(deltaLat / 2).pow(2) + cos(latA) * cos(latB) * sin(deltaLng / 2).pow(2)
    return 12_742_000 * asin(sqrt(haversine.coerceIn(0.0, 1.0)))
}

private fun normalized(value: String): String =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFC)
        .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

