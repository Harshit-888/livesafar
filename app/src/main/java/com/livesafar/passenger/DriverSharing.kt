package com.livesafar.passenger

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.RequiresPermission
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DriverSharing(
    private val activity: MainActivity,
    private val transit: FirebaseTransit,
    private val scope: CoroutineScope
) {
    private var sharing: Job? = null
    private var setStopped: (() -> Unit)? = null

    fun open(requestPermission: (() -> Unit) -> Unit) {
        val content = activity.layoutInflater.inflate(R.layout.dialog_driver, null)
        val email = content.findViewById<TextView>(R.id.driver_email)
        val password = content.findViewById<TextView>(R.id.driver_password)
        val status = content.findViewById<TextView>(R.id.driver_status)
        val start = content.findViewById<MaterialButton>(R.id.driver_start)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Driver mode").setView(content)
            .setNegativeButton("Close", null).show()
        setStopped = {
            if (dialog.isShowing) {
                start.text = "Sign in and share"
                status.text = "Location sharing stopped."
            }
            dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        dialog.setOnDismissListener { stop(); setStopped = null }
        start.setOnClickListener {
            if (sharing?.isActive == true) {
                stop()
                return@setOnClickListener
            }
            if (email.text.isNullOrBlank() || password.text.isNullOrEmpty()) {
                status.text = "Enter your driver email and password."
                return@setOnClickListener
            }
            requestPermission {
                if (!dialog.isShowing) return@requestPermission
                if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    status.text = "Enable precise location for driver GPS sharing."
                    return@requestPermission
                }
                val driverEmail = email.text.toString().trim()
                val secret = password.text.toString()
                password.text = ""
                sharing = scope.launch {
                    start.text = "Stop sharing"
                    status.text = "Signing in…"
                    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    try {
                        val driver = transit.signIn(driverEmail, secret)
                        runGps(driver) { status.text = it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: FirebaseTransit.NoAssignment) {
                        status.text = "This account has no assigned bus."
                    } catch (_: FirebaseTransit.HttpFailure) {
                        status.text = "Firebase rejected the request. Check your sign-in or bus assignment and try again."
                    } catch (_: Exception) {
                        status.text = "Couldn’t start sharing. Check GPS and your internet connection."
                    } finally {
                        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        start.text = "Sign in and share"
                    }
                }
            }
        }
    }

    fun stop() {
        if (sharing?.isActive == true) {
            sharing?.cancel()
            setStopped?.invoke()
        }
        sharing = null
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private suspend fun runGps(driver: FirebaseTransit.Driver, onStatus: (String) -> Unit) {
        val manager = activity.getSystemService(LocationManager::class.java)
        var lastPublished = 0L
        while (currentCoroutineContext().isActive) {
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                onStatus("Turn on GPS to share the position for bus ${driver.busId}.")
                delay(5000)
                continue
            }
            onStatus(if (lastPublished == 0L) "Waiting for GPS for bus ${driver.busId}…" else "Updating bus ${driver.busId}…")
            val location = withTimeoutOrNull(15_000) { currentLocation(manager, LocationManager.GPS_PROVIDER) }
            val point = location?.let { Point.of(it.latitude, it.longitude) }
            val now = System.currentTimeMillis()
            if (location == null || point == null || location.time <= lastPublished || location.time !in (now - 30_000)..(now + 10_000)) {
                onStatus("Waiting for a fresh GPS fix for bus ${driver.busId}.")
            } else {
                val heading = if (location.hasBearing()) location.bearing.toDouble().takeIf { it >= 0 && it < 360 } else null
                try {
                    transit.publish(driver, Fix(point, location.time, heading))
                    lastPublished = location.time
                    onStatus("GPS shared for bus ${driver.busId}. Keep this screen open.")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: FirebaseTransit.HttpFailure) {
                    if (failure.status == 401 || failure.status == 403) throw failure
                    onStatus("The bus position couldn’t be shared. Retrying…")
                } catch (_: Exception) {
                    onStatus("The bus position couldn’t be shared. Retrying…")
                }
            }
            delay(8000)
        }
    }
}

@RequiresPermission(anyOf = [Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION])
@Suppress("DEPRECATION")
suspend fun currentLocation(manager: LocationManager, provider: String): Location =
    suspendCancellableCoroutine { continuation ->
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (continuation.isActive) continuation.resume(location)
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        try {
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            continuation.invokeOnCancellation { manager.removeUpdates(listener) }
        } catch (failure: Exception) {
            continuation.resumeWithException(failure)
        }
    }
