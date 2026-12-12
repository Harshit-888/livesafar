package com.livesafar.passenger

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.AttributeSet
import androidx.core.graphics.Insets
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.material.color.MaterialColors

class TransitMap(context: Context, attrs: AttributeSet) : MapView(context, attrs) {
    data class Pin(val id: String, val label: String, val point: Point, val kind: Kind, val heading: Double? = null)
    enum class Kind { BUS, STALE_BUS, STOP, PASSENGER }

    private var googleMap: GoogleMap? = null
    private val markers = mutableMapOf<Pair<Kind, String>, Marker>()
    private val icons = mutableMapOf<Kind, BitmapDescriptor>()
    private var pins = emptyList<Pin>()
    private var geometry = emptyList<Point>()
    private var routeLine: Polyline? = null
    private var focus: Point? = null
    private var pendingCamera: CameraPosition? = null
    private var cameraPositioned = false
    private var overlayInsets = Insets.NONE
    val configured get() = BuildConfig.GOOGLE_MAPS_CONFIGURED
    val ready get() = googleMap != null
    var onPin: (Pin) -> Unit = {}

    fun initialize(state: Bundle?, onReady: () -> Unit) {
        if (!configured) return
        cameraPositioned = state?.getBoolean("cameraPositioned") == true
        onCreate(state)
        getMapAsync { map ->
            googleMap = map
            val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            map.setMapColorScheme(if (dark) MapColorScheme.DARK else MapColorScheme.LIGHT)
            applyOverlayInsets(map)
            map.uiSettings.isMapToolbarEnabled = false
            map.setOnMarkerClickListener { marker ->
                val pin = marker.tag as? Pin
                if (pin != null) onPin(pin)
                pin != null
            }
            map.setOnCameraMoveStartedListener { reason ->
                if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) cameraPositioned = true
            }
            updateMarkers(map)
            updateRouteLine(map)
            val camera = pendingCamera
            if (camera != null) {
                map.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
                pendingCamera = null
            } else if (!cameraPositioned) {
                recenter()
            }
            onReady()
        }
    }

    fun saveMapState(state: Bundle) {
        if (!configured) return
        onSaveInstanceState(state)
        state.putBoolean("cameraPositioned", cameraPositioned && ready)
    }

    fun setOverlayInsets(insets: Insets) {
        if (overlayInsets == insets) return
        overlayInsets = insets
        googleMap?.let(::applyOverlayInsets)
    }

    private fun applyOverlayInsets(map: GoogleMap) =
        map.setPadding(overlayInsets.left, overlayInsets.top, overlayInsets.right, overlayInsets.bottom)

    fun show(markers: List<Pin>, routeGeometry: List<Point>) {
        val pinsChanged = pins != markers
        val geometryChanged = geometry != routeGeometry
        pins = markers
        geometry = routeGeometry
        val map = googleMap ?: return
        if (pinsChanged) updateMarkers(map)
        if (geometryChanged) updateRouteLine(map)
        if (!cameraPositioned) recenter()
    }

    fun focus(point: Point) {
        focus = point
        moveTo(point)
    }

    fun resetFocus() {
        focus = null
        cameraPositioned = false
        pendingCamera = null
        recenter()
    }

    fun recenter() {
        val point = focus ?: pins.firstOrNull { it.kind == Kind.PASSENGER }?.point
            ?: geometry.firstOrNull() ?: pins.firstOrNull()?.point ?: return
        moveTo(point)
    }

    fun zoomBy(delta: Int) {
        val map = googleMap ?: return
        cameraPositioned = true
        map.animateCamera(CameraUpdateFactory.zoomBy(delta.toFloat()))
    }

    private fun moveTo(point: Point) {
        val map = googleMap
        val zoom = if (cameraPositioned) map?.cameraPosition?.zoom ?: 13f else 13f
        val camera = CameraPosition.fromLatLngZoom(point.latLng(), zoom)
        cameraPositioned = true
        if (map == null) pendingCamera = camera
        else map.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
    }

    private fun updateMarkers(map: GoogleMap) {
        val current = pins.associateBy { pin ->
            (if (pin.kind == Kind.STALE_BUS) Kind.BUS else pin.kind) to pin.id
        }
        val obsolete = markers.keys - current.keys
        for (key in obsolete) markers.remove(key)?.remove()
        for ((key, pin) in current) {
            val marker = markers[key]
            if (marker == null) {
                val options = MarkerOptions().position(pin.point.latLng()).title(pin.label)
                    .icon(icon(pin.kind)).zIndex(zIndex(pin.kind))
                    .rotation(pin.heading?.toFloat() ?: 0f).flat(pin.heading != null)
                map.addMarker(options)?.let {
                    it.tag = pin
                    markers[key] = it
                }
            } else {
                val previous = marker.tag as Pin
                if (previous.point != pin.point) marker.position = pin.point.latLng()
                if (previous.label != pin.label) marker.title = pin.label
                if (previous.kind != pin.kind) {
                    marker.setIcon(icon(pin.kind))
                    marker.zIndex = zIndex(pin.kind)
                }
                if (previous.heading != pin.heading) {
                    marker.rotation = pin.heading?.toFloat() ?: 0f
                    marker.isFlat = pin.heading != null
                }
                marker.tag = pin
            }
        }
    }

    private fun updateRouteLine(map: GoogleMap) {
        if (geometry.size < 2) {
            routeLine?.remove()
            routeLine = null
            return
        }
        val points = geometry.map { it.latLng() }
        val existing = routeLine
        if (existing == null) {
            routeLine = map.addPolyline(
                PolylineOptions().addAll(points)
                    .color(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
                    .width(4 * resources.displayMetrics.density)
            )
        } else {
            existing.points = points
        }
    }

    private fun icon(kind: Kind) = icons.getOrPut(kind) {
        BitmapDescriptorFactory.defaultMarker(
            when (kind) {
                Kind.BUS -> BitmapDescriptorFactory.HUE_GREEN
                Kind.STALE_BUS -> BitmapDescriptorFactory.HUE_ORANGE
                Kind.STOP -> BitmapDescriptorFactory.HUE_CYAN
                Kind.PASSENGER -> BitmapDescriptorFactory.HUE_BLUE
            }
        )
    }

    private fun zIndex(kind: Kind) = if (kind == Kind.STOP) 0f else 1f
    private fun Point.latLng() = LatLng(latitude, longitude)
}
