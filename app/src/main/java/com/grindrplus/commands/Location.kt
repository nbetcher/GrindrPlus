package com.grindrplus.commands

import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.Utils.coordsToGeoHash
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.hooks.FlushSession
import com.grindrplus.hooks.ForcedLocation
import com.grindrplus.hooks.LocationSpoofer
import com.grindrplus.hooks.SpoofedCoordinates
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

/** What the words after a command mean as coordinates. */
internal sealed interface CoordinateInput {
    data class Valid(val lat: Double, val lon: Double) : CoordinateInput
    object OutOfRange : CoordinateInput
    /** Not two numbers: a place name or an address. */
    object NotCoordinates : CoordinateInput
}

/** Reads "lat,lon", "lat, lon" and "lat lon". The words were split at spaces, so they are joined again first. */
internal fun readCoordinates(words: List<String>): CoordinateInput {
    val text = words.joinToString(" ").trim()
    val parts = if ("," in text) text.split(",").map { it.trim() } else text.split(Regex("\\s+"))
    if (parts.size != 2) return CoordinateInput.NotCoordinates
    val lat = parts[0].toDoubleOrNull() ?: return CoordinateInput.NotCoordinates
    val lon = parts[1].toDoubleOrNull() ?: return CoordinateInput.NotCoordinates
    return if (isValidCoordinate(lat, lon)) CoordinateInput.Valid(lat, lon) else CoordinateInput.OutOfRange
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
        val turnsOff = args.isEmpty() || (args.size == 1 && args[0] == "off")

        /**
         * A forced location wins over teleport, so offer to turn it off first. Not while the location
         * spoofer is off: then Grindr gets the real position, and saying otherwise would be wrong.
         */
        if (SpoofedCoordinates.forced() != null && Config.isHookEnabled(LocationSpoofer.NAME)) {
            GrindrPlus.runOnMainThreadWithCurrentActivity { activity ->
                ForcedLocation.askToTurnOff(activity) {
                    if (turnsOff) ForcedLocation.turnOff() else teleportTo(args, clearForced = true)
                }
            }

            return
        }

        /**
         * This command is also used to toggle the teleportation feature. If the user hasn't
         * provided any arguments, just toggle teleport.
         */
        if (args.isEmpty()) {
            val status = (Config.get("current_location", "") as String).isEmpty()
            if (!status) return teleportOff()

            return GrindrPlus.showToast(Toast.LENGTH_LONG, "Please provide a location")
        }

        if (turnsOff) return teleportOff()
        teleportTo(args, clearForced = false)
    }

    /**
     * Teleports to what [args] name. With [clearForced] the forced location goes too, but only once the new
     * place is stored: it stays on when the place isn't found, so the real position is never used in between.
     */
    private fun teleportTo(args: List<String>, clearForced: Boolean) {
        /**
         * If the user has provided arguments, try to teleport to the location. We currently support
         * different formats for the location:
         * - "lat, lon" (e.g. "37.7749, -122.4194") for latitude and longitude.
         * - "lat" "lon" (e.g. "37.7749" "-122.4194") for latitude and longitude.
         * - "lat lon" (e.g. "37.7749 -122.4194") for latitude and longitude.
         * - "city, country" (e.g. "San Francisco, United States") for city and country.
         */
        when (val input = readCoordinates(args)) {
            is CoordinateInput.Valid ->
                if (teleportToCoordinates(input.lat, input.lon, clearForced)) Config.put("current_location_name", "")
            CoordinateInput.OutOfRange -> GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
            CoordinateInput.NotCoordinates -> {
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
                            if (teleportToCoordinates(location.first, location.second, clearForced)) {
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
            }
        }
    }

    /** Stops teleporting and lets Grindr tell its server right away, as the Teleport window does. */
    private fun teleportOff() {
        Config.put("current_location", "")
        Config.put("current_location_name", "")
        GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleportation disabled")
        FlushSession.refresh()
    }

    @Command(name = "save", aliases = ["sv"], help = "Save a place: save <name> [address or coordinates]. " +
            "Without a place it saves where you are now. The name is one word")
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
                            // Where Grindr takes you to be: a forced location comes before teleport here too.
                            val spoofed = SpoofedCoordinates.inUse()
                            if (spoofed == null && !isGpsAvailable()) {
                                GrindrPlus.showToast(Toast.LENGTH_LONG, NOT_AVAILABLE)
                                return@launch
                            }
                            spoofed?.toString() ?: getGpsLocation()
                        }
                        else -> when (val input = readCoordinates(args.drop(1))) {
                            is CoordinateInput.Valid -> "${input.lat},${input.lon}"
                            CoordinateInput.OutOfRange -> {
                                GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
                                return@launch
                            }
                            CoordinateInput.NotCoordinates ->
                                getLocationFromGeocoder(args.drop(1).joinToString(" "))?.let {
                                    "${it.first},${it.second}"
                                }
                        }
                    }

                if (!location.isNullOrEmpty()) {
                    val coordinates = parseCoordinates(location)
                    if (coordinates != null) {
                        try {
                            val (lat, lon) = coordinates

                            val existingLocation = getLocation(name)

                            if (existingLocation != null) {
                                updateLocation(name, lat, lon)
                                GrindrPlus.showToast(Toast.LENGTH_LONG, "Updated \"$name\": $lat, $lon")
                            } else {
                                addLocation(name, lat, lon)
                                GrindrPlus.showToast(Toast.LENGTH_LONG, "Saved \"$name\": $lat, $lon")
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
    private fun teleportToCoordinates(lat: Double, lon: Double, clearForced: Boolean): Boolean {
        if (!Config.isHookEnabled(LocationSpoofer.NAME)) {
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                "Turn on \"${LocationSpoofer.NAME}\" in GrindrPlus first, then restart Grindr"
            )
            return false
        }
        if (!isValidCoordinate(lat, lon)) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
            return false
        }
        // Worked out before saving, so a value that can't be used is never stored.
        val geohash = try {
            coordsToGeoHash(lat, lon)
        } catch (t: Throwable) {
            Logger.e("Couldn't compute the geohash: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, INVALID_COORDINATES)
            return false
        }
        Config.put("current_location", "$lat,$lon")
        if (clearForced) ForcedLocation.clear()

        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.updateLocation(geohash)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "Location updated successfully" else "Failed to update location"
            )
        }

        GrindrPlus.showToast(Toast.LENGTH_LONG, "Teleported to $lat, $lon")
        return true
    }

    private companion object {
        const val NOT_AVAILABLE = "This isn't available on this Grindr version"
        const val INVALID_COORDINATES =
            "Invalid coordinates: latitude must be -90 to 90 and longitude -180 to 180"
    }
}
