package com.livesafar.passenger

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class Point(val latitude: Double, val longitude: Double) {
    companion object {
        fun of(latitude: Double?, longitude: Double?): Point? =
            if (latitude != null && longitude != null &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0
            ) Point(latitude, longitude) else null
    }
}

data class Stop(val id: String, val name: String, val city: String, val point: Point?)
data class Route(
    val id: String, val name: String, val operator: String, val stopIds: List<String>,
    val geometry: List<Point>
)
data class Bus(val id: String, val number: String, val routeId: String, val operator: String, val status: String)
data class Fix(val point: Point, val capturedAt: Long, val heading: Double?) {
    fun freshness(now: Long): Freshness = when {
        capturedAt <= 0 || capturedAt > now + 30_000 -> Freshness.UNAVAILABLE
        now - capturedAt >= 120_000 -> Freshness.STALE
        else -> Freshness.LIVE
    }
}
enum class Freshness { LIVE, STALE, UNAVAILABLE }

data class Catalog(
    val stops: Map<String, Stop> = emptyMap(),
    val routes: Map<String, Route> = emptyMap(),
    val buses: Map<String, Bus> = emptyMap(),
    val announcements: List<String> = emptyList()
) {
    fun find(origin: String, destination: String): List<Route> {
        val from = origin.trim()
        val to = destination.trim()
        return routes.values.filter { route ->
            val ordered = route.stopIds.mapNotNull(stops::get)
            val fromIndex = if (from.isEmpty()) -1 else ordered.indexOfFirst { it.matches(from) }
            (from.isEmpty() || fromIndex >= 0) &&
                (to.isEmpty() || ordered.drop(fromIndex + 1).any { it.matches(to) })
        }.sortedBy { it.name }
    }

    private fun Stop.matches(query: String) =
        id.equals(query, ignoreCase = true) || name.contains(query, ignoreCase = true) ||
            city.contains(query, ignoreCase = true)
}

object TransitParser {
    fun catalog(raw: String): Catalog {
        val catalog = JsonParser.parseString(raw).record() ?: return Catalog()
        return Catalog(
            catalog.records("stops") { id, stop ->
                stop.string("name").takeIf(String::isNotBlank)?.let {
                    Stop(id, it, stop.string("city"), stop.point())
                }
            },
            catalog.records("routes") { id, route ->
                val name = route.string("name").ifBlank { id }
                val points = route.array("geometry").map { it.record()?.point() }
                Route(id, name, route.string("operator"), route.array("stopIds").mapNotNull { it.string() },
                    if (points.any { it == null }) emptyList() else points.filterNotNull())
            },
            catalog.records("buses") { id, bus ->
                Bus(id, bus.string("number").ifBlank { id }, bus.string("routeId"),
                    bus.string("operator"), bus.string("status"))
            },
            catalog.records("announcements") { _, item ->
                item.string("message").takeIf(String::isNotBlank)
            }.values.toList()
        )
    }

    fun locations(raw: String): Map<String, Fix> =
        JsonParser.parseString(raw).record()?.entries { _, location ->
            val point = location.point() ?: return@entries null
            val time = location.get("capturedAt").number()?.toLong() ?: return@entries null
            Fix(point, time, location.get("heading").number()?.takeIf { it >= 0 && it < 360 })
        }.orEmpty()

    private fun JsonElement?.record() = this as? JsonObject
    private fun JsonElement?.string() =
        if (this?.isJsonPrimitive == true && asJsonPrimitive.isString) asString else null
    private fun JsonElement?.number() =
        if (this?.isJsonPrimitive == true && asJsonPrimitive.isNumber) asDouble else null
    private fun JsonObject.string(key: String) = get(key).string().orEmpty()
    private fun JsonObject.array(key: String): List<JsonElement> =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()
    private fun JsonObject.point() = Point.of(get("latitude").number(), get("longitude").number())
    private fun <T> JsonObject.records(key: String, parse: (String, JsonObject) -> T?) =
        get(key).record()?.entries(parse).orEmpty()
    private fun <T> JsonObject.entries(parse: (String, JsonObject) -> T?): Map<String, T> =
        entrySet().mapNotNull { (id, value) ->
            value.record()?.let { parse(id, it) }?.let { id to it }
        }.toMap()
}
