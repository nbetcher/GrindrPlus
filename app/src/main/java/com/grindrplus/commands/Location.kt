package com.grindrplus.commands

import android.app.AlertDialog
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.GrindrPlus.packageName
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.Utils.coordsToGeoHash
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.persistence.model.TeleportLocationEntity
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** True for a finite latitude in -90..90 and longitude in -180..180. */
internal fun isValidCoordinate(lat: Double, lon: Double): Boolean =
    lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

/** Parses "lat,lon" into a valid coordinate pair, or null. */
internal fun parseCoordinates(text: String): Pair<Double, Double>? {
    val parts = text.split(",").map { it.trim() }
    if (parts.size != 2) return null
    val lat = parts[0].toDoubleOrNull() ?: return null
    val lon = parts[1].toDoubleOrNull() ?: return null
    return if (isValidCoordinate(lat, lon)) lat to lon else null
}

class Location(recipient: String, sender: String) : CommandModule("Location", recipient, sender) {
    // Nothing thrown in these coroutines may reach Grindr's main thread uncaught.
    private val coroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, t ->
            Logger.e("Location command failed: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Location command failed")
        }
    )

    @Command(name = "teleport", aliases = ["tp"], help = "Teleport to a location")
    fun teleport(args: List<String>) {
        /**
         * If the user is currently used forced coordinates, don't allow teleportation.
         */
        if (Config.get("forced_coordinates", "") as String != "") {
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                AlertDialog.Builder(activity)
                    .setTitle("Teleportation disabled")
                    .setMessage(
                        "GrindrPlus is currently using forced coordinates. " +
                                "Please disable it to use teleportation."
                    )
                    .setPositiveButton("OK", null)
                    .setNegativeButton("Disable") { _, _ ->
                        Config.put("forced_coordinates", "")
                        GrindrPlus.managerLink.deleteForcedLocation(packageName)
                        GrindrPlus.showToast(
                            Toast.LENGTH_LONG,
                            "Forced coordinates disabled"
                        )
                    }
                    .show()
            }

            return;
        }

        /**
         * This command is also used to toggle the teleportation feature. If the user hasn't
         * provided any arguments, just toggle teleport.
         */
        if (args.isEmpty()) {
            val status = (Config.get("current_location", "") as String).isEmpty()
            if (!status) {
                Config.put("current_location", "")
                return GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleportation disabled")
            }

            return GrindrPlus.showToast(Toast.LENGTH_LONG, "Please provide a location")
        }

        /**
         * If the user has provided arguments, try to teleport to the location. We currently support
         * different formats for the location:
         * - "lat, lon" (e.g. "37.7749, -122.4194") for latitude and longitude.
         * - "lat" "lon" (e.g. "37.7749" "-122.4194") for latitude and longitude.
         * - "lat lon" (e.g. "37.7749 -122.4194") for latitude and longitude.
         * - "city, country" (e.g. "San Francisco, United States") for city and country.
         */
        when {
            args.size == 1 && args[0] == "off" -> {
                Config.put("current_location", "")
                Config.put("current_location_name", "")
                return GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleportation disabled")
            }
            args.size == 1 && args[0].contains(",") -> {
                val (lat, lon) = parseCoordinates(args[0])
                    ?: return GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
                if (teleportToCoordinates(lat, lon)) Config.put("current_location_name", "")
            }
            args.size == 2 && args.all { arg -> arg.toDoubleOrNull() != null } -> {
                val (lat, lon) = parseCoordinates("${args[0]},${args[1]}")
                    ?: return GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
                if (teleportToCoordinates(lat, lon)) Config.put("current_location_name", "")
            }
            else -> {
                /**
                 * If we reached this point, the user has provided a name of a city. In this case,
                 * it could be either a saved location or an actual city.
                 */
                coroutineScope.launch {
                    try {
                        val locationName = args.joinToString(" ")
                        val location = getLocation(locationName)
                            /**
                             * No valid saved location was found, try to get the actual location
                             * using Android's native Geocoder.
                             */
                            ?: getLocationFromGeocoder(locationName)
                        if (location != null) {
                            if (teleportToCoordinates(location.first, location.second)) {
                                Config.put("current_location_name", locationName)
                            }
                        } else {
                            GrindrPlus.showToast(Toast.LENGTH_LONG, "Location not found")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Logger.e("Teleport failed: ${t.message}")
                        GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleport failed")
                    }
                }
                return
            }
        }
    }

    @Command(name = "save", aliases = ["sv"], help = "Save the current location")
    fun save(args: List<String>) {
        if (args.isEmpty()) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Please provide a name for the location")
            return
        }

        val name = args[0]

        coroutineScope.launch {
            try {
                val location =
                    when {
                        args.size == 1 -> {
                            val currentAppliedLocation = Config.get("current_location", "") as String
                            if (currentAppliedLocation.isEmpty() && !isGpsAvailable()) {
                                GrindrPlus.showToast(Toast.LENGTH_LONG, NOT_AVAILABLE)
                                return@launch
                            }
                            currentAppliedLocation.ifEmpty { getGpsLocation() }
                        }
                        args.size == 2 && args[1].contains(",") -> args[1]
                        args.size == 3 &&
                                args[1].toDoubleOrNull() != null &&
                                args[2].toDoubleOrNull() != null -> "${args[1]},${args[2]}"
                        args.size > 1 ->
                            getLocationFromGeocoder(args.drop(1).joinToString(" "))?.let {
                                "${it.first},${it.second}"
                            }
                        else -> ""
                    }

                if (!location.isNullOrEmpty()) {
                    val coordinates = parseCoordinates(location)
                    if (coordinates != null) {
                        try {
                            val (lat, lon) = coordinates

                            val existingLocation = getLocation(name)

                            if (existingLocation != null) {
                                updateLocation(name, lat, lon)
                                GrindrPlus.showToast(Toast.LENGTH_LONG, "Successfully updated $name")
                            } else {
                                addLocation(name, lat, lon)
                                GrindrPlus.showToast(Toast.LENGTH_LONG, "Successfully saved $name")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't save $name: ${e.message}")
                        }
                    } else {
                        GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
                    }
                } else {
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "No location provided")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e("Saving location failed: ${t.message}")
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Saving location failed")
            }
        }
    }

    @Command(name = "delete", aliases = ["del"], help = "Delete a saved location")
    fun delete(args: List<String>) {
        if (args.isEmpty()) {
            return GrindrPlus.showToast(Toast.LENGTH_LONG, "Please provide a location to delete")
        }

        val name = args.joinToString(" ")

        coroutineScope.launch {
            try {
                // Looked up by name directly: an invalid saved entry can still be deleted.
                if (!locationExists(name)) {
                    GrindrPlus.showToast(Toast.LENGTH_LONG, "Location not found")
                    return@launch
                }

                deleteLocation(name)
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Location deleted")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e("Deleting location failed: ${t.message}")
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Deleting location failed")
            }
        }
    }

    private suspend fun getLocation(name: String): Pair<Double, Double>? =
        withContext(Dispatchers.IO) {
            val locationDao = GrindrPlus.database.teleportLocationDao()
            val entity = locationDao.getLocation(name)
            // An invalid saved location is treated as not saved.
            return@withContext entity
                ?.takeIf { isValidCoordinate(it.latitude, it.longitude) }
                ?.let { Pair(it.latitude, it.longitude) }
        }

    private suspend fun locationExists(name: String): Boolean =
        withContext(Dispatchers.IO) {
            GrindrPlus.database.teleportLocationDao().getLocation(name) != null
        }

    private suspend fun addLocation(name: String, latitude: Double, longitude: Double) =
        withContext(Dispatchers.IO) {
            val locationDao = GrindrPlus.database.teleportLocationDao()
            val entity =
                TeleportLocationEntity(
                    name = name,
                    latitude = latitude,
                    longitude = longitude
                )
            locationDao.upsertLocation(entity)
        }

    private suspend fun updateLocation(name: String, latitude: Double, longitude: Double) =
        withContext(Dispatchers.IO) {
            val locationDao = GrindrPlus.database.teleportLocationDao()
            val entity =
                TeleportLocationEntity(
                    name = name,
                    latitude = latitude,
                    longitude = longitude
                )
            locationDao.upsertLocation(entity)
        }

    private suspend fun deleteLocation(name: String) =
        withContext(Dispatchers.IO) {
            val locationDao = GrindrPlus.database.teleportLocationDao()
            locationDao.deleteLocation(name)
        }
    
    private suspend fun getLocationFromGeocoder(location: String): Pair<Double, Double>? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(GrindrPlus.context)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocationName(location, 1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (addresses.isEmpty()) cont.resumeWith(Result.success(null))
                                else cont.resumeWith(
                                    Result.success(
                                        Pair(addresses[0].latitude, addresses[0].longitude)
                                    )
                                )
                            }
                            override fun onError(errorMessage: String?) {
                                cont.resumeWith(Result.success(null))
                            }
                        })
                }
            } else {
                @Suppress("DEPRECATION")
                withContext(Dispatchers.IO) {
                    val addresses = geocoder.getFromLocationName(location, 1)
                    if (addresses.isNullOrEmpty()) null
                    else Pair(addresses[0].latitude, addresses[0].longitude)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message =
                "An error occurred while geocoding: ${e.message ?: "Unknown error"}"
            withContext(Dispatchers.Main) { GrindrPlus.showToast(Toast.LENGTH_LONG, message) }
            Logger.apply {
                e(message)
                writeRaw(e.stackTraceToString())
            }
            null
        }
    }

    /** True when this Grindr version has the names needed to read the GPS location. */
    private fun isGpsAvailable(): Boolean =
        GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER) &&
            GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)

    private fun getGpsLocation(): String? {
        if (!isGpsAvailable()) {
            Logger.w("The GPS location isn't available on this Grindr version")
            return null
        }
        try {
            val grindrLocationProviderInstance =
                GrindrPlus.instanceManager.getInstance<Any>(GrindrPlus.grindrLocationProvider)

            val location = getObjectField(
                grindrLocationProviderInstance,
                GrindrNames.name(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)
            )
            val latitude = callMethod(location, "getLatitude") as Double
            val longitude = callMethod(location, "getLongitude") as Double

            return "$latitude,$longitude"
        } catch (e: Throwable) {
            Logger.e("Error getting GPS location: ${e.message}")
            return null
        }
    }

    /** Returns false (and changes nothing) when the coordinates are invalid. */
    private fun teleportToCoordinates(lat: Double, lon: Double, silent: Boolean = false): Boolean {
        if (!isValidCoordinate(lat, lon)) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
            return false
        }
        // Worked out before saving, so a value that can't be used is never stored.
        val geohash = try {
            coordsToGeoHash(lat, lon)
        } catch (t: Throwable) {
            Logger.e("Couldn't compute geohash for $lat,$lon: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
            return false
        }
        Config.put("current_location", "$lat,$lon")

        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.updateLocation(geohash)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "Location updated successfully" else "Failed to update location"
            )
        }

        if (!silent)
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleported to $lat, $lon")
        return true
    }

    private companion object {
        const val NOT_AVAILABLE = "This isn't available on this Grindr version"
        const val INVALID_COORDINATES =
            "Invalid coordinates: latitude must be -90 to 90 and longitude -180 to 180"
    }
}
