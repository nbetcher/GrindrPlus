package com.grindrplus.hooks

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.graphics.toColorInt
import androidx.core.view.children
import com.grindrplus.GrindrPlus
import com.grindrplus.commands.isValidCoordinate
import com.grindrplus.commands.parseCoordinates
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.loge
import com.grindrplus.core.logw
import com.grindrplus.persistence.model.TeleportLocationEntity
import com.grindrplus.ui.Utils
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy

class LocationSpoofer : Hook(
    NAME,
    "Spoof your location"
) {
    companion object {
        /** The hook's name; also its on/off key in the config (Config.isHookEnabled). */
        const val NAME = "Location spoofer"
    }

    private val location = "android.location.Location"
    // Read when the hook starts: the name table may not be installed when the hook is created.
    private val chatBottomToolbar get() = GrindrNames.name(K.CHAT_CHAT_BOTTOM_TOOLBAR)

    // Nothing thrown in these coroutines may reach Grindr's main thread uncaught.
    private val coroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, t ->
            loge("Teleport window failed: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Something went wrong with the teleport window")
        }
    )

    /**
     * Whether the Google Maps "Pick on map" picker can be built. Its classes are present on 26.0.1 but gone
     * from newer Grindr's code; when any is missing the Add-location dialog just leaves the picker out and the
     * user types coordinates instead.
     */
    private fun mapPickerAvailable(): Boolean =
        GrindrNames.has(K.LIB_GMS_MAP_VIEW) &&
            GrindrNames.has(K.LIB_GMS_ON_MAP_CLICK_LISTENER) &&
            GrindrNames.has(K.LIB_GMS_ON_MAP_READY_CALLBACK) &&
            GrindrNames.has(K.LIB_GMS_CAMERA_UPDATE_FACTORY)

    override fun init() {
        val locationClass = findClass(location)

        if (Build.VERSION.SDK_INT >= 31) {
            locationClass.hook(
                "isMock",
                HookStage.BEFORE
            ) { param ->
                param.setResult(false)
            }
        } else {
            locationClass.hook(
                "isFromMockProvider",
                HookStage.BEFORE
            ) { param ->
                param.setResult(false)
            }
        }

        locationClass.hook("getLatitude", HookStage.AFTER) { param ->
            PositionSpoof.spoofFor(param.thisObject() as Location, readsLatitude = true)
                ?.let { param.setResult(it.latitude) }
        }

        locationClass.hook("getLongitude", HookStage.AFTER) { param ->
            PositionSpoof.spoofFor(param.thisObject() as Location, readsLatitude = false)
                ?.let { param.setResult(it.longitude) }
        }

        // Android measures from the object's own numbers, not through the two getters above.
        locationClass.hook("distanceTo", HookStage.BEFORE) { param ->
            val other = param.args().getOrNull(0) as? Location ?: return@hook
            PositionSpoof.distance(param.thisObject() as Location, other)?.let { param.setResult(it) }
        }

        // Only the button needs this name; without it the position is still spoofed and /tp still works.
        if (!GrindrNames.has(K.CHAT_CHAT_BOTTOM_TOOLBAR)) {
            logw("The teleport button is left out: the chat bar wasn't found on this Grindr version")
            return
        }

        findClass(chatBottomToolbar).hookConstructor(HookStage.AFTER) { param ->
            val chatBottomToolbarLinearLayout = param.thisObject() as LinearLayout
            val exampleButton = chatBottomToolbarLinearLayout.children.first()

            var locationButtonExists = false
            if (Config.get("do_gui_safety_checks", true) as Boolean) {
                locationButtonExists = chatBottomToolbarLinearLayout.children.any { view ->
                    if (view is ImageButton) {
                        view.tag == "custom_location_button" ||
                                view.contentDescription == "Teleport"
                    } else false
                }
            }

            if (locationButtonExists) {
                logw("Location button already exists?")
                return@hookConstructor
            }

            val customLocationButton = ImageButton(chatBottomToolbarLinearLayout.context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT
                ).apply { weight = 1f }
                focusable = ImageButton.FOCUSABLE
                scaleType = ImageView.ScaleType.CENTER
                isClickable = true
                tag = "custom_location_button"
                contentDescription = "Teleport"
                setBackgroundResource(
                    Utils.getId(
                        "image_button_ripple",
                        "drawable",
                        GrindrPlus.context
                    )
                )
                setImageResource(
                    Utils.getId(
                        "ic_my_location",
                        "drawable",
                        GrindrPlus.context
                    )
                )
                setPadding(
                    exampleButton.paddingLeft,
                    exampleButton.paddingTop,
                    exampleButton.paddingRight,
                    exampleButton.paddingBottom
                )

                val grindrGray = "#9e9ea8".toColorInt()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    drawable.colorFilter =
                        BlendModeColorFilter(grindrGray, BlendMode.SRC_IN)
                } else {
                    @Suppress("DEPRECATION")
                    drawable.colorFilter =
                        PorterDuffColorFilter(grindrGray, PorterDuff.Mode.SRC_IN)
                }
            }

            customLocationButton.setOnClickListener {
                manageLocationsDialog(it.context)
            }

            chatBottomToolbarLinearLayout.addView(customLocationButton)
        }
    }

    private fun manageLocationsDialog(context: Context) {
        coroutineScope.launch {
            var locations: List<TeleportLocationEntity> = emptyList()

            val locationDialogView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 32, 32, 32)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            // ScrollView + RadioGroup
            val scrollView = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    360
                ).apply {
                    topMargin = 16
                    marginStart = 70
                    marginEnd = 70
                    bottomMargin = 16
                }
            }

            val radioGroup = RadioGroup(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                orientation = RadioGroup.VERTICAL
            }
            
            suspend fun refreshLocations(newSelectedLocatioName: String = "") {
                locations = getLocations()
                // Chosen by the place in use, not by its name: a place set with /tp may have no saved name.
                val row = TeleportRow.pick(
                    locations,
                    SpoofedCoordinates.teleport(),
                    Config.get("current_location_name", "") as String,
                    newSelectedLocatioName
                )

                withContext(Dispatchers.Main) {
                    radioGroup.clearCheck()
                    radioGroup.removeAllViews()

                    val radioButtonLayoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )

                    val teleportOffRadioButton = RadioButton(context).apply {
                        layoutParams = radioButtonLayoutParams
                        text = "teleport off"
                        id = View.generateViewId()
                    }
                    radioGroup.addView(teleportOffRadioButton)
                    var selectedLocationViewId = teleportOffRadioButton.id

                    locations.forEach { location ->
                        val radioButton = RadioButton(context).apply {
                            layoutParams = radioButtonLayoutParams
                            text = location.name
                            id = View.generateViewId()
                            tag = location
                        }
                        if (row is TeleportRow.Saved && location == row.location)
                            selectedLocationViewId = radioButton.id

                        radioGroup.addView(radioButton)
                    }

                    if (row is TeleportRow.Unsaved) {
                        val currentRadioButton = RadioButton(context).apply {
                            layoutParams = radioButtonLayoutParams
                            text = "Current: ${row.name.ifEmpty { row.place.toString() }}"
                            id = View.generateViewId()
                            tag = TeleportLocationEntity(row.name, row.place.latitude, row.place.longitude)
                        }
                        radioGroup.addView(currentRadioButton)
                        selectedLocationViewId = currentRadioButton.id
                    }

                    radioGroup.check(selectedLocationViewId)
                }
            }

            fun getSelectedLocation() : TeleportLocationEntity? {
                if (radioGroup.checkedRadioButtonId == -1)
                    return null

                val radioButton: RadioButton = radioGroup.findViewById(radioGroup.checkedRadioButtonId)
                val location = radioButton.tag as TeleportLocationEntity?

                return location
            }

            refreshLocations()

            scrollView.addView(radioGroup)
            locationDialogView.addView(scrollView)

            // Buttons
            val buttonLayoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = 16
                marginStart = 16
                marginEnd = 16
                bottomMargin = 16
            }

            val buttonAdd = Button(context).apply {
                layoutParams = buttonLayoutParams
                text = "Add"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#4CAF50"))
                setOnClickListener {
                    addSavedLocationDialog(context) { location ->
                        coroutineScope.launch {
                            withContext(Dispatchers.Main) {
                                addLocation(location)
                            }
                            refreshLocations(location.name)
                        }
                    }
                }
            }

            val buttonSet = Button(context).apply {
                layoutParams = buttonLayoutParams
                text = "Teleport"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2196F3"))
                setOnClickListener {
                    val location = getSelectedLocation()

                    if (location == null) {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "No location selected")
                        return@setOnClickListener
                    }

                    val coordinates = location.let { "${it.latitude}, ${it.longitude}" }
                    Config.put("current_location", coordinates)
                    FlushSession.refresh()
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleported to $coordinates")
                }
            }

            val buttonOpenMaps = Button(context).apply {
                layoutParams = buttonLayoutParams
                text = "View in Maps"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#9C27B0"))
                setOnClickListener {
                    val location = getSelectedLocation()

                    if (location == null) {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "No location selected")
                        return@setOnClickListener
                    }

                    val coordinates = "${location.latitude},${location.longitude}"
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("geo:$coordinates?q=$coordinates"))
                        )
                    } catch (_: ActivityNotFoundException) {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "No maps app found")
                    }
                }
            }

            val buttonDelete = Button(context).apply {
                layoutParams = buttonLayoutParams
                text = "Delete"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#FF0000"))
                setOnClickListener {
                    val location = getSelectedLocation()

                    if (location == null) {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "No location selected")
                        return@setOnClickListener
                    }

                    if (location !in locations) {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "This place isn't saved")
                        return@setOnClickListener
                    }

                    coroutineScope.launch {
                        deleteLocation(location.name)
                        refreshLocations()
                    }
                }
            }

            // Add buttons into horizontal LinearLayouts
            val rowLayoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = 70
                marginEnd = 70
            }

            val row1 = LinearLayout(context).apply {
                layoutParams = rowLayoutParams
                orientation = LinearLayout.HORIZONTAL
                addView(buttonAdd)
//                addView(buttonSet)
            }

            val row2 = LinearLayout(context).apply {
                layoutParams = rowLayoutParams
                orientation = LinearLayout.HORIZONTAL
                addView(buttonOpenMaps)
                addView(buttonDelete)
            }

            locationDialogView.addView(row1)
            locationDialogView.addView(row2)

            fun teleport() {
                val location = getSelectedLocation()

                // Older versions could save such a place. It can't be used, so what is on now stays on.
                if (location != null && !isValidCoordinate(location.latitude, location.longitude)) {
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "This place isn't valid. Delete it and add it again.")
                    return
                }

                fun store() {
                    Config.put(
                        "current_location",
                        if (location == null) "" else "${location.latitude}, ${location.longitude}"
                    )
                    Config.put("current_location_name", location?.name.orEmpty())
                }

                if (SpoofedCoordinates.forced() != null) {
                    // The choice is stored before the forced location goes, so the real position is not
                    // used for a moment in between.
                    ForcedLocation.askToTurnOff(context) {
                        store()
                        ForcedLocation.turnOff()
                    }
                    return
                }

                // The row already in use (or "teleport off" while it is off): nothing to change.
                if (location?.let { Place(it.latitude, it.longitude) } == SpoofedCoordinates.teleport()) return

                store()
                FlushSession.refresh()
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    if (location == null) "Teleporting stopped" else "Teleported to ${location.name}"
                )
            }

            // The screen may have been closed while the saved places were being read.
            if (context.isScreenGone()) return@launch

            AlertDialog.Builder(context).apply {
                setTitle("Teleport Locations")
                setView(locationDialogView)
                setPositiveButton("OK") { dialog, _ -> teleport() }
                setNegativeButton("Close", null)
                show()
            }
        }
    }

    private fun addSavedLocationDialog(context: Context, onLocationAdd: (TeleportLocationEntity) -> Unit) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 2, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val inputName = EditText(context).apply {
            hint = "Name"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 16
            }
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }

        val inputLatitude = EditText(context).apply {
            hint = "Latitude"
            inputType = InputType.TYPE_CLASS_NUMBER or
                    InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 16
            }
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }

        val inputLongitude = EditText(context).apply {
            hint = "Longitude"
            inputType = InputType.TYPE_CLASS_NUMBER or
                    InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 24
            }
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }

        val buttonLoadGps = Button(context).apply {
            text = "Load from GPS"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 16
            }
            setOnClickListener {
                val real = readRealPosition()
                if (real == null) {
                    GrindrPlus.showToast(Toast.LENGTH_SHORT, "Unable to load GPS location")
                    return@setOnClickListener
                }

                inputLatitude.setText(real.latitude.toString())
                inputLongitude.setText(real.longitude.toString())
            }
        }

        val buttonLoadSpoofed = Button(context).apply {
            text = "Load from Spoofed GPS"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 16
            }
            setOnClickListener {
                val spoofed = SpoofedCoordinates.active()

                if (spoofed == null) {
                    GrindrPlus.showToast(Toast.LENGTH_SHORT, "No spoofed location active")
                    return@setOnClickListener
                }

                inputLatitude.setText(spoofed.latitude.toString())
                inputLongitude.setText(spoofed.longitude.toString())

                val locationName = (Config.get("current_location_name", "") as String)
                    .takeIf { it.isNotEmpty() }
                if (locationName != null) {
                    inputName.setText(locationName)
                }
            }
        }

        val buttonPickOnMap = Button(context).apply {
            text = "Pick on map"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = 70
                marginEnd = 70
                bottomMargin = 16
            }
            setOnClickListener {
                // Throwable, not Exception: Xposed reflection failures are Errors.
                try {
                    val real = readRealPosition()
                    val initialLat = inputLatitude.text.toString().toDoubleOrNull() ?: real?.latitude ?: 0.0
                    val initialLng = inputLongitude.text.toString().toDoubleOrNull() ?: real?.longitude ?: 0.0
                    mapsLocationPickerDialog(context, initialLat, initialLng) { tle ->
                        inputLatitude.setText(tle.latitude.toString())
                        inputLongitude.setText(tle.longitude.toString())
                    }
                } catch (t: Throwable) {
                    loge("The map picker couldn't be opened: ${t.message}")
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "The map isn't available on this phone")
                }
            }
        }

        // add all views
        container.addView(inputName)
        container.addView(inputLatitude)
        container.addView(inputLongitude)
        container.addView(buttonLoadGps)
        container.addView(buttonLoadSpoofed)
        if (mapPickerAvailable()) {
            container.addView(buttonPickOnMap)
        }

        suspend fun saveLocation(): Boolean {
            val lat = inputLatitude.text.toString().toDoubleOrNull()
            val lon = inputLongitude.text.toString().toDoubleOrNull()

            if (lat == null || lon == null) {
                GrindrPlus.showToast(Toast.LENGTH_SHORT, "All coordinates are required!")
                return false
            }

            if (!isValidCoordinate(lat, lon)) {
                GrindrPlus.showToast(
                    Toast.LENGTH_LONG,
                    "Latitude must be between -90 and 90, longitude between -180 and 180"
                )
                return false
            }

            val name = inputName.text.toString().trim().ifEmpty { "$lat, $lon" }

            val locations = getLocations()
            val locationNames = locations.map { it.name }

            if (locationNames.contains(name)) {
                GrindrPlus.showToast(Toast.LENGTH_SHORT, "A location has already been saved with this name!")
                return false
            }

            val location = TeleportLocationEntity(name, lat, lon);
            onLocationAdd(location)

            return true
        }

        AlertDialog.Builder(context).apply {
            setTitle("Add Location")
            setView(container)
            setNegativeButton("Cancel") { dialog, _ -> dialog.dismiss() }
            setPositiveButton("Save", null)

            val dialog = show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                coroutineScope.launch {
                    if (saveLocation() && !context.isScreenGone())
                        dialog.dismiss()
                }
            }
        }
    }

    private fun mapsLocationPickerDialog(
        context: Context,
        initialLat: Double,
        initialLng: Double,
        onLocationPicked: (TeleportLocationEntity) -> Unit
    ) {
        // create google maps mapView
        val mapViewConstructor = findClass(GrindrNames.name(K.LIB_GMS_MAP_VIEW)).getConstructor(Context::class.java)
        val mapView = mapViewConstructor.newInstance(context) as View
        try {
            callMethod(mapView, "onCreate", arrayOf(Bundle::class.java), null)
            callMethod(mapView, "onResume")
            showMapPicker(context, mapView, initialLat, initialLng, onLocationPicked)
        } catch (t: Throwable) {
            closeMap(mapView)
            throw t
        }
    }

    /** Shuts a map view down, so it doesn't stay active and in memory once its dialog is gone. */
    private fun closeMap(mapView: View) {
        for (step in listOf("onPause", "onDestroy")) {
            try {
                callMethod(mapView, step)
            } catch (t: Throwable) {
                logw("Couldn't close the map ($step): ${t.message}")
            }
        }
    }

    private fun showMapPicker(
        context: Context,
        mapView: View,
        initialLat: Double,
        initialLng: Double,
        onLocationPicked: (TeleportLocationEntity) -> Unit
    ) {
        var selectedLatLng: Any? = null
        var marker: Any? = null

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 64, 24, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        mapView.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            820
        )

        container.addView(mapView)

        val latLngClass = findClass("com.google.android.gms.maps.model.LatLng")
        selectedLatLng = XposedHelpers.newInstance(latLngClass, initialLat, initialLng)

        // create marker options
        val markerOptionsClass = findClass("com.google.android.gms.maps.model.MarkerOptions")
        val markerOptions = markerOptionsClass
            .getConstructor()
            .newInstance()

        // set initial marker position
        callMethod(markerOptions, "position", selectedLatLng)

        // implement OnMapClickListener via proxy
        val onMapClickListener = Proxy.newProxyInstance(
            context.classLoader,
            arrayOf(findClass(GrindrNames.name(K.LIB_GMS_ON_MAP_CLICK_LISTENER)))
        ) { _, method, args ->

            // Runs on Grindr's main thread: nothing may be thrown out of here.
            try {
                if (method.name == "onMapClick") {
                    selectedLatLng = args?.get(0)  // Any

                    if (marker != null)
                        callMethod(marker, "setPosition", selectedLatLng)
                }
            } catch (t: Throwable) {
                loge("Map click failed: ${t.message}")
            }
            null
        }

        // implement OnMapReadyCallback via proxy
        val onMapReadyListener = Proxy.newProxyInstance(
            context.classLoader,
            arrayOf(findClass(GrindrNames.name(K.LIB_GMS_ON_MAP_READY_CALLBACK)))
        ) { _, method, args ->

            // Runs on Grindr's main thread: nothing may be thrown out of here.
            try {
                if (method.name == "onMapReady") {
                    val googleMap = args?.get(0)
                    marker = callMethod(
                        googleMap,
                        "addMarker",
                        markerOptions
                    )

                    callMethod(googleMap, "setOnMapClickListener", onMapClickListener)

                    // Zoom to the start point. Only possible once the map is ready: before that, or without
                    // Google Play services, this part of the map library isn't set up and throws.
                    val cameraUpdate = XposedHelpers.callStaticMethod(
                        findClass(GrindrNames.name(K.LIB_GMS_CAMERA_UPDATE_FACTORY)),
                        "newLatLngZoom",
                        selectedLatLng,
                        14f   // zoom level
                    )
                    callMethod(googleMap, "moveCamera", cameraUpdate)
                }
            } catch (t: Throwable) {
                loge("Setting up the map failed: ${t.message}")
            }
            null
        }

        callMethod(mapView, "getMapAsync", onMapReadyListener)


        AlertDialog.Builder(context).apply {
            setTitle("Pick Location")
            setView(container)
            setNegativeButton("Cancel", null)
            setPositiveButton("OK", null)

            val dialog = show()
            dialog.setOnDismissListener { closeMap(mapView) }
            // set listener here instead of in setPositiveButton to be able to prevent the dialog from closing
            // setPositiveButton listener always closes it
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                coroutineScope.launch {
                    if (selectedLatLng != null) {
                        val latitude = getObjectField(selectedLatLng, "latitude") as Double
                        val longitude = getObjectField(selectedLatLng, "longitude") as Double

                        val location = TeleportLocationEntity("maps-pick", latitude, longitude)
                        onLocationPicked(location)

                        dialog.dismiss()

                    } else {
                        GrindrPlus.showToast(Toast.LENGTH_SHORT, "No location selected")
                    }
                }
            }
        }

    }

    private suspend fun getLocations(): List<TeleportLocationEntity> = withContext(Dispatchers.IO) {
        return@withContext GrindrPlus.database.teleportLocationDao().getLocations()
    }

    private suspend fun addLocation(location: TeleportLocationEntity) = withContext(Dispatchers.IO) {
        GrindrPlus.database.teleportLocationDao().addLocation(location)
    }

    private suspend fun deleteLocation(name: String) = withContext(Dispatchers.IO) {
        GrindrPlus.database.teleportLocationDao().deleteLocation(name)
    }
}

/** True when the screen this context belongs to is closed or closing: a dialog can't be shown or closed on it. */
private fun Context.isScreenGone(): Boolean {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current.isFinishing || current.isDestroyed
        current = current.baseContext
    }
    return false
}

/** A position on the map. */
internal data class Place(val latitude: Double, val longitude: Double) {
    override fun toString(): String = "$latitude, $longitude"
}

/**
 * The places the spoofer uses instead of the phone's position. The forced location (from the manager's
 * `<package>.location` file) always wins over teleport. A stored text that is no valid place counts as not set.
 */
internal object SpoofedCoordinates {
    /** Reads "lat,lon"; null when it isn't two numbers in range. */
    fun parse(text: String?): Place? =
        text?.let { parseCoordinates(it) }?.let { (latitude, longitude) -> Place(latitude, longitude) }

    /** The forced location, or null when none is set. */
    fun forced(): Place? = parse(Config.get("forced_coordinates", "") as? String)

    /** The teleport place, or null when teleport is off. */
    fun teleport(): Place? = parse(Config.get("current_location", "") as? String)

    /** The place used instead of the phone's position, or null for none. */
    fun active(): Place? = forced() ?: teleport()

    /** [active] as Grindr sees it: with the location spoofer switched off nothing replaces the real position. */
    fun inUse(): Place? = active().takeIf { Config.isHookEnabled(LocationSpoofer.NAME) }
}

/** Decides for one Android Location object whether it stands for the phone's position, and what to say instead. */
internal object PositionSpoof {
    /** Longest time between the two getter calls of one read of a position. */
    private const val SAME_READ_MS = 250L

    /** Set on a thread while the mod itself reads the values an object really holds. */
    private val readingReal = ThreadLocal<Boolean>()

    /** What the first getter of a read was answered with ([place] null: Grindr's own value). */
    private class Choice(
        val location: WeakReference<Location>,
        val readsLatitude: Boolean,
        val place: Place?,
        val at: Long
    )

    private val lastChoice = ThreadLocal<Choice>()

    /**
     * The place to answer with for [location], or null to leave Grindr's value.
     *
     * Grindr reads latitude and longitude one after the other. The second getter gets the same answer as the
     * first, so a change of settings in between can't give half of one place and half of another.
     */
    fun spoofFor(location: Location, readsLatitude: Boolean): Place? {
        if (readingReal.get() == true) return null
        val now = SystemClock.elapsedRealtime()
        val previous: Choice? = lastChoice.get()
        if (previous != null && previous.location.get() === location &&
            previous.readsLatitude != readsLatitude && now - previous.at <= SAME_READ_MS
        ) {
            lastChoice.remove()
            return previous.place
        }
        val place = if (isGrindrMade(location)) null else SpoofedCoordinates.active()
        lastChoice.set(Choice(WeakReference(location), readsLatitude, place, now))
        return place
    }

    /**
     * The distance in meters between a place Grindr made and the spoofed position, or null to leave Grindr's value
     * (nothing is spoofed, or the two objects are not one made place and one position of the phone).
     */
    fun distance(from: Location, to: Location): Float? {
        if (readingReal.get() == true) return null
        val fromIsMade = isMadeToMeasure(from)
        if (fromIsMade == isMadeToMeasure(to)) return null
        val phone = SpoofedCoordinates.active() ?: return null
        val made = if (fromIsMade) from else to
        val place = readReal { Place(made.latitude, made.longitude) }
        val result = FloatArray(1)
        Location.distanceBetween(phone.latitude, phone.longitude, place.latitude, place.longitude, result)
        return result[0]
    }

    /** Runs [block] with the values the objects really hold. */
    fun <T> readReal(block: () -> T): T {
        readingReal.set(true)
        try {
            return block()
        } finally {
            readingReal.remove()
        }
    }

    private fun isGrindrMade(location: Location): Boolean = isGrindrMadeProvider(
        location.provider,
        nameOrNull(K.LOCATION_EXPLORE_PROVIDER),
        nameOrNull(K.LOCATION_MAP_PROVIDER)
    )

    /**
     * Grindr also makes places with an empty provider, only to measure to them. Those count here but not for the
     * getters: what a getter answers may be sent to the server.
     */
    private fun isMadeToMeasure(location: Location): Boolean =
        location.provider.isNullOrEmpty() || isGrindrMade(location)

    private fun nameOrNull(key: String): String? = if (GrindrNames.has(key)) GrindrNames.name(key) else null
}

/**
 * True when [provider] is one Grindr gives to a place it chose itself (the Explore city, a place on the map). Every
 * other provider, unknown ones included, counts as the phone's position, so a mistake can't give the real one away.
 */
internal fun isGrindrMadeProvider(provider: String?, exploreName: String?, mapName: String?): Boolean =
    !provider.isNullOrEmpty() && (provider == exploreName || provider == mapName)

/** The phone's own last position as Grindr keeps it, or null when it isn't known. */
internal fun readRealPosition(): Place? {
    if (!GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER) ||
        !GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)
    ) return null
    return try {
        val provider = GrindrPlus.instanceManager.getInstance<Any>(GrindrPlus.grindrLocationProvider)
            ?: return null
        val location = getObjectField(
            provider, GrindrNames.name(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)
        ) as? Location ?: return null
        PositionSpoof.readReal { Place(location.latitude, location.longitude) }
            .takeIf { isValidCoordinate(it.latitude, it.longitude) }
    } catch (t: Throwable) {
        Logger.w("Couldn't read the GPS location: ${t.message}")
        null
    }
}

/** Turning the forced location off, for the Teleport window and /tp. */
internal object ForcedLocation {
    /** Explains that a forced location is on. [onTurnOff] runs when the user chooses to turn it off. */
    fun askToTurnOff(context: Context, onTurnOff: () -> Unit) {
        val forced = SpoofedCoordinates.forced() ?: return
        if (context.isScreenGone()) return
        AlertDialog.Builder(context)
            .setTitle("Forced location is on")
            .setMessage("Grindr uses the forced location ($forced). Teleport has no effect until you turn it off.")
            .setPositiveButton("OK", null)
            .setNegativeButton("Turn off") { _, _ -> onTurnOff() }
            .show()
    }

    /** Turns it off without a word. Store what comes instead first, or the real position is used for a moment. */
    fun clear() {
        Config.put("forced_coordinates", "")
        GrindrPlus.managerLink.deleteForcedLocation(GrindrPlus.packageName)
    }

    /** Turns it off, says what is used now, and lets Grindr tell its server. */
    fun turnOff() {
        clear()
        GrindrPlus.showToast(Toast.LENGTH_LONG, offMessage())
        FlushSession.refresh()
    }

    /** What to tell the user once the forced location is off. */
    fun offMessage(): String =
        offMessage(SpoofedCoordinates.inUse(), Config.get("current_location_name", "") as? String)

    fun offMessage(active: Place?, name: String?): String =
        if (active == null) "Forced location is off. Grindr uses your real location."
        else "Forced location is off. Teleport is on: ${name.orEmpty().ifEmpty { active.toString() }}."
}

/** The row the Teleport window shows as chosen. */
internal sealed interface TeleportRow {
    object Off : TeleportRow
    data class Saved(val location: TeleportLocationEntity) : TeleportRow

    /** Teleport is on for a place that isn't saved; [name] is what was typed for it, or empty. */
    data class Unsaved(val place: Place, val name: String) : TeleportRow

    companion object {
        /** [active] is the teleport place in use, [name] the name stored with it, [justAdded] a place saved just now. */
        fun pick(
            saved: List<TeleportLocationEntity>,
            active: Place?,
            name: String,
            justAdded: String = ""
        ): TeleportRow {
            if (justAdded.isNotEmpty()) saved.firstOrNull { it.name == justAdded }?.let { return Saved(it) }
            if (active == null) return Off
            val same = saved.filter { it.latitude == active.latitude && it.longitude == active.longitude }
            val match = same.firstOrNull { it.name == name } ?: same.firstOrNull()
            return if (match != null) Saved(match) else Unsaved(active, name)
        }
    }
}
