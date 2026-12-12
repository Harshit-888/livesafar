package com.livesafar.passenger

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

class FirebaseTransit(databaseUrl: String, private val webKey: String) {
    private val base = runCatching { URI(databaseUrl.trim().trimEnd('/')) }.getOrNull()?.takeIf {
        val host = it.host.orEmpty()
        it.scheme == "https" && (host.endsWith(".firebaseio.com") || host.endsWith(".firebasedatabase.app")) &&
            it.path.isNullOrEmpty() && it.query == null && it.fragment == null && it.userInfo == null && it.port == -1
    }
    val configured get() = base != null
    val driverConfigured get() = configured && webKey.isNotBlank()

    class Driver internal constructor(
        val busId: String,
        internal var idToken: String,
        internal var refreshToken: String,
        internal var refreshAt: Long
    )

    suspend fun catalog(): Catalog = TransitParser.catalog(read("catalog"))
    suspend fun locations(): Map<String, Fix> = TransitParser.locations(read("locations"))

    suspend fun signIn(email: String, password: String): Driver {
        val payload = JsonObject().apply {
            addProperty("email", email)
            addProperty("password", password)
            addProperty("returnSecureToken", true)
        }
        val response = JsonParser.parseString(request(
            "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${encode(webKey)}",
            "POST", payload.toString()
        )).asJsonObject
        val uid = response.get("localId").asString
        val token = response.get("idToken").asString
        val assignment = JsonParser.parseString(read("drivers/${encode(uid)}", token))
        val bus = if (assignment.isJsonObject) assignment.asJsonObject.get("busId")?.asString else null
        if (bus.isNullOrBlank()) throw NoAssignment()
        return Driver(bus, token, response.get("refreshToken").asString, refreshAt(response.get("expiresIn").asLong))
    }

    suspend fun publish(driver: Driver, fix: Fix) {
        if (System.currentTimeMillis() >= driver.refreshAt) {
            val response = JsonParser.parseString(request(
                "https://securetoken.googleapis.com/v1/token?key=${encode(webKey)}", "POST",
                "grant_type=refresh_token&refresh_token=${encode(driver.refreshToken)}",
                "application/x-www-form-urlencoded"
            )).asJsonObject
            driver.idToken = response.get("id_token").asString
            driver.refreshToken = response.get("refresh_token").asString
            driver.refreshAt = refreshAt(response.get("expires_in").asLong)
        }
        val payload = JsonObject().apply {
            addProperty("latitude", fix.point.latitude)
            addProperty("longitude", fix.point.longitude)
            addProperty("capturedAt", fix.capturedAt)
            fix.heading?.let { addProperty("heading", it) }
        }
        request(databasePath("locations/${encode(driver.busId)}", driver.idToken), "PUT", payload.toString())
    }

    private suspend fun read(path: String, token: String? = null) = request(databasePath(path, token))

    private fun databasePath(path: String, token: String?): String =
        "${checkNotNull(base)}/$path.json" + (token?.let { "?auth=${encode(it)}" } ?: "")

    private suspend fun request(
        url: String, method: String = "GET", body: String? = null, contentType: String = "application/json"
    ) =
        withContext(Dispatchers.IO) {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.requestMethod = method
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", contentType)
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                if (status !in 200..299) throw HttpFailure(status)
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun refreshAt(expiresInSeconds: Long) = System.currentTimeMillis() + (expiresInSeconds - 60).coerceAtLeast(1) * 1000
    class NoAssignment : IOException()
    class HttpFailure(val status: Int) : IOException("HTTP $status")
}
