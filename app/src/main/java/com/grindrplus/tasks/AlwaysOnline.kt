package com.grindrplus.tasks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.Utils.coordsToGeoHash
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge

import com.grindrplus.core.logw
import com.grindrplus.utils.Task
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import kotlinx.coroutines.CancellationException

class AlwaysOnline :
    Task(
        id = "Always Online",
        description = "Keeps you online by periodically fetching cascade. May be blocked by Android doze/battery or OEM background limits, and can stop working if your Grindr session/token expires (re-open Grindr to refresh).",
        initialDelayMillis = 5 * 1000,
        intervalMillis = (Config.get("always_online_interval_mins", 15) as Number).toLong() * 60 * 1000
    ) {
    override val enabledByDefault: Boolean = false

    var lastRunTime: Long = 0
        private set
    var lastRunSuccess: Boolean = false
        private set
    override var lastError: String? = null
    var runCount: Int = 0
        private set

    override suspend fun execute(priority: CallPriority): Boolean {
        runCount++
        val runNumber = runCount
        logd("AlwaysOnline run #$runNumber starting (last run: ${if (lastRunTime > 0) "${(System.currentTimeMillis() - lastRunTime) / 1000}s ago" else "never"})")

        // This task needs two Grindr names; where the name table has no entry for them it stays idle.
        if (!GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER) ||
            !GrindrNames.has(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)
        ) {
            lastRunTime = System.currentTimeMillis()
            lastRunSuccess = false
            lastError = "Not available on this Grindr version."
            logw("Run #$runNumber skipped: $lastError")
            return false
        }

        try {
            val grindrLocationProviderInstance =
                GrindrPlus.instanceManager.getInstance<Any>(GrindrPlus.grindrLocationProvider)
            if (grindrLocationProviderInstance == null) {
                lastRunTime = System.currentTimeMillis()
                lastRunSuccess = false
                lastError = "Location provider not initialized yet."
                logw("Run #$runNumber skipped: $lastError")
                return false
            }

            val location = getObjectField(
                grindrLocationProviderInstance,
                GrindrNames.name(K.LOCATION_GRINDR_LOCATION_PROVIDER_LAST_LOCATION)
            )
            val latitude: Double
            val longitude: Double

            if (location != null) {
                latitude = callMethod(location, "getLatitude") as Double
                longitude = callMethod(location, "getLongitude") as Double
            } else {
                // app does not have Location access permissions or something else
                // for task to work anyway we can fall back to spoofed coordinates (if present) from Config.
                // An empty forced_coordinates means "not set": fall back to the teleport location.
                val coords = fallbackCoordinates()

                if (coords != null) {
                    latitude = coords.first
                    longitude = coords.second
                    val locationName = (Config.get("current_location_name", "") as String)
                        .takeIf { it.isNotEmpty() }
                    logd("Run #$runNumber: using fallback location ${locationName ?: "($latitude, $longitude)"}")
                } else {
                    lastRunTime = System.currentTimeMillis()
                    lastRunSuccess = false
                    lastError = "Location unavailable due to Android's standby or permission restrictions" +
                            " (and we found no spoofed location to fallback into)"
                    logw("Run #$runNumber skipped: $lastError")
                    return false
                }
            }
            val geoHash = coordsToGeoHash(latitude, longitude)

            logd("Run #$runNumber: fetching cascade for geoHash $geoHash")
            val result = GrindrPlus.httpClient.fetchCascade(geoHash, priority = priority)

            lastRunTime = System.currentTimeMillis()
            if (result.has("items")) {
                lastRunSuccess = true
                lastError = null
                logd("Run #$runNumber completed successfully (next run in ${intervalMillis / 1000}s)")
                return true
            } else {
                lastRunSuccess = false
                lastError = "Cascade fetch returned no profiles (HTTP 200, empty result)."
                loge("Run #$runNumber failed: $lastError")
                return false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastRunTime = System.currentTimeMillis()
            lastRunSuccess = false
            lastError = "Cascade fetch failed: ${e.message}"
            loge("Run #$runNumber failed: $lastError")
            Logger.writeRaw(e.stackTraceToString())
            return false
        }
    }

    /** Forced coordinates if set (non-blank), else the teleport location; null if neither is valid. */
    private fun fallbackCoordinates(): Pair<Double, Double>? {
        val forced = (Config.get("forced_coordinates", "") as? String).orEmpty()
        val text = forced.ifBlank { (Config.get("current_location", "") as? String).orEmpty() }
        val parts = text.split(",").map { it.trim() }
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return lat to lon
    }
}
