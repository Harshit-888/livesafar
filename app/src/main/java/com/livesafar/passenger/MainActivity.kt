package com.livesafar.passenger

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
    private val transit = FirebaseTransit(BuildConfig.FIREBASE_DATABASE_URL, BuildConfig.FIREBASE_WEB_API_KEY)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences("passenger", MODE_PRIVATE) }
    private val gson = Gson()
    private lateinit var navigation: BottomNavigationView
    private lateinit var map: TransitMap
    private var systemBars = Insets.NONE
    private var keyboardBottom = 0
    private var catalog = Catalog()
    private var fixes = emptyMap<String, Fix>()
    private var loadedCatalog = false
    private var catalogError = false
    private var locationError = false
    private var feedJob: Job? = null
    private var passenger: Point? = null
    private var selectedRoute: String? = null
    private var journey: Pair<String, String>? = null
    private var tabsReady = false
    private var pendingPermission: (() -> Unit)? = null
    private val driver by lazy { DriverSharing(this, transit, scope) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pendingPermission
        pendingPermission = null
        if (hasLocation()) action?.invoke()
        else message("Location permission was denied. You can still search by stop or city.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        super.onCreate(savedInstanceState)
        DynamicColors.applyToActivityIfAvailable(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        setContentView(R.layout.activity_main)
        navigation = view(R.id.navigation)
        map = view(R.id.map)
        setupScreenInsets()
        selectedRoute = savedInstanceState?.getString("route")
        journey = savedInstanceState?.getStringArray("journey")?.let { it[0] to it[1] }
        savedInstanceState?.getDoubleArray("passenger")?.let { passenger = Point.of(it[0], it[1]) }
        navigation.setOnItemSelectedListener {
            val tabs = listOf(R.id.nav_home, R.id.nav_map, R.id.nav_routes, R.id.nav_saved, R.id.nav_profile)
            view<ViewFlipper>(R.id.screens).displayedChild = tabs.indexOf(it.itemId)
            updateScreenChrome(it.itemId == R.id.nav_map)
            if (tabsReady) render()
            true
        }
        action(R.id.open_map) { navigate(R.id.nav_map) }
        action(R.id.map_search) {
            navigate(R.id.nav_home)
            val origin = field(R.id.origin)
            origin.requestFocus()
            origin.post { WindowCompat.getInsetsController(window, origin).show(WindowInsetsCompat.Type.ime()) }
        }
        action(R.id.nearby_origin) {
            val candidates = catalog.stops.values.filter { it.point != null }
            if (candidates.isEmpty()) message("Stop coordinates are unavailable. Enter a stop or city manually.")
            else withLocation {
                locatePassenger { point ->
                    candidates.minByOrNull { distance(point, checkNotNull(it.point)) }?.let {
                        field(R.id.origin).setText(it.name, false)
                        message("Boarding stop set to ${it.name}.")
                    }
                }
            }
        }
        action(R.id.swap) {
            val from = field(R.id.origin).text.toString()
            field(R.id.origin).setText(field(R.id.destination).text, false)
            field(R.id.destination).setText(from, false)
        }
        action(R.id.search) {
            val from = field(R.id.origin).text.toString().trim()
            val to = field(R.id.destination).text.toString().trim()
            if (from.isEmpty() || to.isEmpty()) {
                message("Enter both a boarding stop or city and a destination.")
            } else {
                search(from, to)
            }
        }
        field(R.id.route_filter).doAfterTextChanged { if (tabsReady) renderRoutes() }
        action(R.id.clear_journey) { journey = null; renderRoutes() }
        action(R.id.map_center) { map.recenter() }
        action(R.id.map_location) { withLocation { locatePassenger { map.focus(it); renderMap() } } }
        action(R.id.map_buses, ::showMapList)
        action(R.id.zoom_in) { map.zoomBy(1) }
        action(R.id.zoom_out) { map.zoomBy(-1) }
        map.onPin = {
            when (it.kind) {
                TransitMap.Kind.STOP -> showStop(it.id)
                TransitMap.Kind.PASSENGER -> message("Your current location")
                else -> showBus(it.id)
            }
        }
        map.initialize(savedInstanceState?.getBundle("googleMap"), ::renderMap)
        action(R.id.theme, ::chooseTheme)
        action(R.id.location_settings) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        action(R.id.privacy) {
            MaterialAlertDialogBuilder(this).setTitle("App data").setMessage(
                "Saved items and recent searches stay on this device. Passenger location is used to center Google Maps and find nearby stops. When a driver starts sharing, the bus position and capture time are published to the passenger feed."
            ).setPositiveButton("Close", null).show()
        }
        action(R.id.driver) {
            if (transit.driverConfigured) driver.open(::withLocation)
            else message("Driver sign-in is unavailable until Firebase is configured.")
        }
        tabsReady = true
        val tab = savedInstanceState?.getInt("tab") ?: R.id.nav_map
        navigate(tab)
        updateScreenChrome(tab == R.id.nav_map)
        render()
    }

    private fun setupScreenInsets() {
        val root = view<View>(R.id.root)
        fun refresh() = updateScreenChrome(navigation.selectedItemId == R.id.nav_map)
        ViewCompat.setOnApplyWindowInsetsListener(navigation) { _, insets -> insets }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            keyboardBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            refresh()
            insets
        }
        for (panel in listOf(root, navigation, view<View>(R.id.map_top), view<View>(R.id.map_bottom))) {
            panel.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                if (r - l != oldR - oldL || b - t != oldB - oldT) refresh()
            }
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun updateScreenChrome(mapTab: Boolean) {
        val bottomInset = maxOf(systemBars.bottom, keyboardBottom)
        val navBottom = bottomInset + dp(8)
        setPanelMargins(navigation, systemBars.left + dp(12), 0, systemBars.right + dp(12), navBottom)
        val navClearance = navBottom + navigation.height + dp(12)
        view<View>(R.id.app_header).visibility = if (mapTab) View.GONE else View.VISIBLE
        val content = view<View>(R.id.screen_content)
        val screens = view<View>(R.id.screens)
        if (!mapTab) {
            content.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            screens.setPadding(0, 0, 0, navClearance)
            return
        }
        content.setPadding(0, 0, 0, 0)
        screens.setPadding(0, 0, 0, 0)
        val top = view<View>(R.id.map_top)
        val dock = view<View>(R.id.map_bottom)
        val tools = view<LinearLayout>(R.id.map_tools)
        val topInset = systemBars.top + dp(10)
        val left = systemBars.left + dp(16)
        val right = systemBars.right + dp(16)
        setPanelMargins(top, left, topInset, right, 0)
        setPanelMargins(dock, left, 0, right, navClearance)
        val dockClearance = navClearance + dock.height + dp(10)
        val shortScreen = view<View>(R.id.root).height in 1 until dp(560)
        tools.orientation = if (shortScreen) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        setPanelMargins(tools, left, 0, right, dockClearance)
        map.setOverlayInsets(Insets.of(left, topInset + top.height + dp(8), right, dockClearance))
    }

    private fun setPanelMargins(view: View, left: Int, top: Int, right: Int, bottom: Int) {
        val params = view.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin == left && params.topMargin == top &&
            params.rightMargin == right && params.bottomMargin == bottom
        ) return
        val rtl = view.layoutDirection == View.LAYOUT_DIRECTION_RTL
        params.marginStart = if (rtl) right else left
        params.marginEnd = if (rtl) left else right
        params.setMargins(left, top, right, bottom)
        view.layoutParams = params
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", navigation.selectedItemId)
        outState.putString("route", selectedRoute)
        journey?.let { outState.putStringArray("journey", arrayOf(it.first, it.second)) }
        outState.putBundle("googleMap", Bundle().also(map::saveMapState))
        passenger?.let { outState.putDoubleArray("passenger", doubleArrayOf(it.latitude, it.longitude)) }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (map.configured) map.onStart()
        if (!transit.configured) return
        feedJob = scope.launch {
            var nextCatalog = 0L
            while (isActive) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextCatalog) {
                    try {
                        val latest = transit.catalog()
                        if (!loadedCatalog || latest != catalog) {
                            catalog = latest
                            updateSuggestions()
                        }
                        loadedCatalog = true
                        catalogError = false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        catalogError = true
                    }
                    nextCatalog = now + if (catalogError) 20_000 else 60_000
                    render()
                }
                try {
                    fixes = transit.locations()
                    locationError = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    locationError = true
                }
                renderMap()
                delay(if (locationError) 20_000 else 8_000)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (map.configured) map.onResume()
    }

    override fun onPause() {
        if (map.configured) map.onPause()
        super.onPause()
    }

    override fun onStop() {
        if (map.configured) map.onStop()
        feedJob?.cancel()
        driver.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if (map.configured) map.onDestroy()
        scope.cancel()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (map.configured) map.onLowMemory()
    }

    private fun render() {
        renderHome()
        renderRoutes()
        renderMap()
        renderSaved()
    }

    private fun renderHome() {
        text(R.id.home_status, catalogStatus())
        val announcements = layout(R.id.announcements)
        announcements.removeAllViews()
        if (catalog.announcements.isNotEmpty()) {
            label(announcements, "Service announcements", true)
            catalog.announcements.forEach { label(announcements, it) }
        }
        val saved = layout(R.id.home_saved)
        saved.removeAllViews()
        if (savedKeys().isNotEmpty()) row(saved, "Saved items", null) { navigate(R.id.nav_saved) }
        val recents = layout(R.id.recent_searches)
        recents.removeAllViews()
        val searches = recent()
        if (searches.isNotEmpty()) label(recents, "Recent searches", true)
        searches.forEach { (from, to) ->
            row(recents, "$from → $to", null) { search(from, to) }
        }
    }

    private fun renderRoutes() {
        val list = layout(R.id.route_list)
        list.removeAllViews()
        val filter = field(R.id.route_filter).text.toString().trim()
        val currentJourney = journey
        val routes = (currentJourney?.let { catalog.find(it.first, it.second) } ?: catalog.find("", ""))
            .filter { route ->
                filter.isEmpty() || route.name.contains(filter, true) || route.id.contains(filter, true) ||
                    route.stopIds.mapNotNull(catalog.stops::get).any {
                        it.name.contains(filter, true) || it.city.contains(filter, true)
                    }
            }
        view<View>(R.id.clear_journey).visibility = if (currentJourney != null) View.VISIBLE else View.GONE
        text(R.id.route_status, catalogStatus().ifBlank {
            if (routes.isEmpty()) "No matching routes."
            else currentJourney?.let { "${it.first} → ${it.second} · ${routes.size} routes" }.orEmpty()
        })
        routes.forEach { row(list, it.name, it.operator) { showRoute(it.id) } }
        if (currentJourney == null && filter.isNotEmpty()) {
            val stops = catalog.stops.values.filter { it.name.contains(filter, true) || it.city.contains(filter, true) }
            if (stops.isNotEmpty()) label(list, "Stops", true)
            stops.sortedBy { it.name }.forEach { row(list, it.name, it.city) { showStop(it.id) } }
        }
    }

    private fun renderMap() {
        val now = System.currentTimeMillis()
        val route = selectedRoute?.let(catalog.routes::get)
        val buses = catalog.buses.values.filter { route == null || it.routeId == route.id }
        val pins = buses.mapNotNull { bus ->
            val fix = fixes[bus.id] ?: return@mapNotNull null
            val status = fix.freshness(now)
            if (status == Freshness.UNAVAILABLE) null else TransitMap.Pin(bus.id, bus.number, fix.point,
                if (status == Freshness.LIVE) TransitMap.Kind.BUS else TransitMap.Kind.STALE_BUS, fix.heading)
        }.toMutableList()
        val stops = route?.stopIds?.mapNotNull(catalog.stops::get) ?: catalog.stops.values
        stops.forEach { stop -> stop.point?.let { pins.add(TransitMap.Pin(stop.id, stop.name, it, TransitMap.Kind.STOP)) } }
        passenger?.let { pins.add(TransitMap.Pin("", "My location", it, TransitMap.Kind.PASSENGER)) }
        map.show(pins, route?.geometry.orEmpty())
        val status = when {
            !transit.configured -> "Live tracking is unavailable until Firebase is connected."
            !loadedCatalog -> catalogStatus()
            locationError -> "Couldn’t refresh positions. Showing the last reports available."
            pins.none { it.kind == TransitMap.Kind.BUS } -> "No buses have reported a recent position."
            else -> "${pins.count { it.kind == TransitMap.Kind.BUS }} buses with recent reports"
        }
        val mapStatus = when {
            !map.configured -> "Google Maps needs an API key."
            !map.ready -> "Opening Google Maps…"
            else -> null
        }
        text(R.id.map_title, route?.name ?: getString(R.string.map_live_transit))
        text(R.id.map_status, listOfNotNull(status, mapStatus).joinToString(" · "))
        view<View>(R.id.map_center).isEnabled = map.ready
        view<View>(R.id.zoom_in).isEnabled = map.ready
        view<View>(R.id.zoom_out).isEnabled = map.ready
    }

    private fun renderSaved() {
        val list = layout(R.id.saved_list)
        list.removeAllViews()
        val keys = savedKeys().sorted()
        if (keys.isEmpty()) label(list, "Your saved routes, stops and buses will appear here.")
        for (key in keys) {
            val id = key.substringAfter('/')
            when (key.substringBefore('/')) {
                "route" -> row(list, catalog.routes[id]?.name ?: id, "Route") { showRoute(id) }
                "stop" -> row(list, catalog.stops[id]?.name ?: id, "Stop") { showStop(id) }
                "bus" -> row(list, catalog.buses[id]?.number ?: id, "Bus") { showBus(id) }
            }
        }
    }

    private fun showRoute(id: String) {
        val route = catalog.routes[id] ?: return missing("route", id)
        details(route.name, "route", id, "Show on map", {
            selectedRoute = id
            renderMap()
            map.resetFocus()
            navigate(R.id.nav_map)
        }) { list ->
            if (route.operator.isNotBlank()) label(list, route.operator)
            label(list, "Stops", true)
            val stops = route.stopIds.mapNotNull(catalog.stops::get)
            if (stops.isEmpty()) label(list, "Stop information is unavailable.")
            stops.forEachIndexed { index, stop ->
                row(list, "${index + 1}. ${stop.name}", stop.city) { showStop(stop.id) }
            }
            label(list, "Buses on this route", true)
            val buses = catalog.buses.values.filter { it.routeId == id }
            if (buses.isEmpty()) label(list, "No buses are listed for this route.")
            buses.forEach { row(list, it.number, positionLabel(it.id)) { showBus(it.id) } }
        }
    }

    private fun showStop(id: String) {
        val stop = catalog.stops[id] ?: return missing("stop", id)
        val point = stop.point
        details(stop.name, "stop", id, point?.let { "Directions" }, {
            if (point != null) externalMap(point, stop.name)
        }) { list ->
            if (stop.city.isNotBlank()) label(list, stop.city)
            if (point != null) row(list, "Show on live map", null) {
                selectedRoute = null
                map.focus(point)
                navigate(R.id.nav_map)
            }
            label(list, "Routes serving this stop", true)
            val routes = catalog.routes.values.filter { id in it.stopIds }
            if (routes.isEmpty()) label(list, "No routes are listed for this stop.")
            routes.forEach { row(list, it.name, it.operator) { showRoute(it.id) } }
        }
    }

    private fun showBus(id: String) {
        val bus = catalog.buses[id] ?: return missing("bus", id)
        val route = catalog.routes[bus.routeId]
        val fix = fixes[id]?.takeIf { it.freshness(System.currentTimeMillis()) != Freshness.UNAVAILABLE }
        details(bus.number, "bus", id, fix?.let { "Show on map" }, {
            selectedRoute = bus.routeId.takeIf { it in catalog.routes }
            fix?.let { map.focus(it.point) }
            navigate(R.id.nav_map)
        }) { list ->
            listOf(bus.operator.ifBlank { route?.operator.orEmpty() }, bus.status, positionLabel(id))
                .filter { it.isNotBlank() }.forEach { label(list, it) }
            if (id != bus.number) label(list, "Bus ID $id")
            fix?.let {
                label(list, DateFormat.getDateTimeInstance().format(Date(it.capturedAt)))
                label(list, "%.5f, %.5f".format(it.point.latitude, it.point.longitude))
            }
            route?.let {
                row(list, it.name, "View route and stops") { showRoute(it.id) }
                it.stopIds.lastOrNull()?.let(catalog.stops::get)?.let { stop -> label(list, "Destination ${stop.name}") }
            }
        }
    }

    private fun showMapList() {
        details("Buses and stops") { list ->
            val route = selectedRoute?.let(catalog.routes::get)
            if (route != null) row(list, "Show all routes", null) {
                selectedRoute = null
                renderMap()
                map.resetFocus()
            }
            val buses = catalog.buses.values.filter { route == null || it.routeId == route.id }
            buses.sortedBy { it.number }.forEach { row(list, it.number, positionLabel(it.id)) { showBus(it.id) } }
            val stops = route?.stopIds?.mapNotNull(catalog.stops::get) ?: catalog.stops.values.toList()
            val location = passenger
            if (stops.isNotEmpty()) label(list, if (location == null) "Stops" else "Closest stops with coordinates", true)
            val ordered = if (location == null) stops.sortedBy { it.name } else {
                stops.filter { it.point != null }.sortedBy { distance(location, checkNotNull(it.point)) }
            }
            ordered.take(50).forEach { stop ->
                val subtitle = if (location == null || stop.point == null) stop.city
                    else "%.1f km away".format(distance(location, stop.point) / 1000)
                row(list, stop.name, subtitle) { showStop(stop.id) }
            }
            if (buses.isEmpty() && ordered.isEmpty()) label(list, catalogStatus().ifBlank { "No buses or stops are listed." })
        }
    }

    private fun details(
        title: String, type: String? = null, id: String? = null, actionName: String? = null,
        action: () -> Unit = {}, content: (LinearLayout) -> Unit
    ) {
        val body = layoutInflater.inflate(R.layout.dialog_detail, null)
        val builder = MaterialAlertDialogBuilder(this).setTitle(title).setView(body).setNegativeButton("Close", null)
        if (type != null && id != null) {
            val key = "$type/$id"
            builder.setNeutralButton(if (key in savedKeys()) "Remove saved" else "Save") { _, _ -> toggle(key) }
        }
        if (actionName != null) builder.setPositiveButton(actionName) { _, _ -> action() }
        currentDetail?.dismiss()
        content(body.findViewById(R.id.detail_content))
        currentDetail = builder.show()
    }
    private var currentDetail: androidx.appcompat.app.AlertDialog? = null

    private fun missing(type: String, id: String) = details(id, type, id) {
        label(it, "This $type is currently unavailable.")
    }

    private fun positionLabel(id: String) = when (fixes[id]?.freshness(System.currentTimeMillis())) {
        Freshness.LIVE -> "Recent position"
        Freshness.STALE -> "Stale position"
        else -> "Position unavailable"
    }

    private fun search(from: String, to: String) {
        journey = from to to
        field(R.id.origin).setText(from, false)
        field(R.id.destination).setText(to, false)
        field(R.id.route_filter).setText("", false)
        val entry = from to to
        prefs.edit().putString("recent", gson.toJson((listOf(entry) + recent().filter { it != entry })
            .take(5).map { listOf(it.first, it.second) })).apply()
        navigate(R.id.nav_routes)
    }

    private fun recent(): List<Pair<String, String>> =
        runCatching {
            gson.fromJson(prefs.getString("recent", "[]"), Array<Array<String>>::class.java)
                .filter { it.size == 2 }.map { it[0] to it[1] }
        }.getOrDefault(emptyList())

    private fun savedKeys() = prefs.getStringSet("saved", emptySet()).orEmpty()
    private fun toggle(key: String) {
        val saved = savedKeys().toMutableSet()
        if (!saved.add(key)) saved.remove(key)
        prefs.edit().putStringSet("saved", saved).apply()
        renderHome()
        renderSaved()
    }

    private fun catalogStatus() = when {
        !transit.configured -> "The transit feed is unavailable until Firebase is configured."
        catalogError && loadedCatalog -> "Couldn’t refresh the transit feed. Showing the last data received."
        catalogError -> "Couldn’t reach the transit feed. The app will retry automatically."
        !loadedCatalog -> "Loading transit data…"
        else -> ""
    }

    private fun updateSuggestions() {
        val suggestions = catalog.stops.values.flatMap { listOf(it.name, it.city) }
            .filter { it.isNotBlank() }.distinct().sorted()
        listOf(R.id.origin, R.id.destination, R.id.route_filter).forEach {
            field(it).setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, suggestions))
        }
    }

    private fun withLocation(action: () -> Unit) {
        if (hasLocation()) action()
        else {
            pendingPermission = action
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun hasLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission")
    private fun locatePassenger(onLocation: (Point) -> Unit) {
        if (!hasLocation()) return
        val manager = getSystemService(LocationManager::class.java)
        val provider = manager.getProviders(true).firstOrNull {
            it == LocationManager.NETWORK_PROVIDER ||
                (it == LocationManager.GPS_PROVIDER &&
                    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        }
        if (provider == null) {
            message("Turn on location services and try again.")
            return
        }
        scope.launch {
            val result = try {
                withTimeoutOrNull(12_000) { currentLocation(manager, provider) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val point = result?.let { Point.of(it.latitude, it.longitude) }
            if (point == null) message("Couldn’t get your location. Search by stop or city.")
            else {
                passenger = point
                onLocation(point)
            }
        }
    }

    private fun externalMap(point: Point, name: String) {
        val coords = "${point.latitude},${point.longitude}"
        val uri = Uri.parse("geo:$coords?q=$coords(${Uri.encode(name)})")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            message("Install a maps app to open directions.")
        }
    }

    private fun chooseTheme() {
        val modes = intArrayOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
        MaterialAlertDialogBuilder(this).setTitle("Appearance")
            .setSingleChoiceItems(arrayOf("Follow system", "Light", "Dark"), modes.indexOf(delegate.localNightMode)) { dialog, index ->
                prefs.edit().putInt("theme", modes[index]).apply()
                dialog.dismiss()
                delegate.localNightMode = modes[index]
            }.setNegativeButton("Cancel", null).show()
    }

    private fun navigate(id: Int) {
        navigation.selectedItemId = id
    }

    private fun row(parent: LinearLayout, title: String, subtitle: String?, action: () -> Unit) {
        val item = layoutInflater.inflate(R.layout.list_item, parent, false)
        item.findViewById<TextView>(R.id.row_title).text = title
        item.findViewById<TextView>(R.id.row_subtitle).apply {
            text = subtitle
            visibility = if (subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        item.setOnClickListener { action() }
        parent.addView(item)
    }

    private fun label(parent: LinearLayout, value: String, heading: Boolean = false) {
        val label = TextView(this)
        label.setTextAppearance(if (heading) R.style.SafarSection else R.style.SafarBody)
        label.text = value
        label.setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
        ViewCompat.setAccessibilityHeading(label, heading)
        parent.addView(label, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun distance(a: Point, b: Point) = FloatArray(1).also {
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, it)
    }[0]

    private fun message(value: String) = Snackbar.make(view(R.id.root), value, Snackbar.LENGTH_LONG)
        .setAnchorView(navigation).show()
    private fun text(id: Int, value: String) { view<TextView>(id).text = value }
    private fun action(id: Int, block: () -> Unit) { view<View>(id).setOnClickListener { block() } }
    private fun field(id: Int) = view<AutoCompleteTextView>(id)
    private fun layout(id: Int) = view<LinearLayout>(id)
    private fun <T : View> view(id: Int): T = findViewById(id)
}
