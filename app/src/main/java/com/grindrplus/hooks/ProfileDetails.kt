package com.grindrplus.hooks

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.widget.TextView
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.Utils
import com.grindrplus.core.Utils.bmiFrom
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.profile.ProfileFailures
import com.grindrplus.hooks.profile.profileNotLoadedText
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.ui.Utils.formatEpochSeconds
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import java.util.ArrayList
import kotlin.math.roundToInt

class ProfileDetails : Hook(
	"Profile details",
	"Add extra fields and details to profiles"
) {
    /** Boosting profiles of the latest grid read. Replaced whole on each read, so it never grows. */
    @Volatile
    private var boostedProfiles: Set<String> = emptySet()
    // Names are read when used: the name table may not be installed when the hook is created.
    private val blockedProfilesObserver
        get() = GrindrNames.name(K.BLOCK_BLOCKED_PROFILES_OBSERVER) // search for 'Intrinsics.checkNotNullParameter(dataList, "dataList");' - typically the last match
    private val profileViewHolder
        get() = GrindrNames.name(K.BLOCK_BLOCKED_PROFILE_VIEW_HOLDER) // search for 'Intrinsics.checkNotNullParameter(individualUnblockActivityViewModel, "individualUnblockActivityViewModel");'

    private val distanceUtils get() = GrindrNames.name(K.PROFILE_DISTANCE_UTILS)
    private val profileBarView get() = GrindrNames.name(K.PROFILE_PROFILE_BAR_VIEW)
    private val profileViewState get() = GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE)
    private val serverDrivenCascadeCachedState get() = GrindrNames.name(K.CASCADE_CACHE_STATE)
    private val serverDrivenCascadeCachedProfile get() = GrindrNames.name(K.CASCADE_CACHED_PROFILE)

    @SuppressLint("DefaultLocale")
    override fun init() {
        if (!GrindrNames.has(K.PROFILE_BAR_PROFILE_IS_TELEPORTING)) {
            logi("Profile details will leave out \"Teleporting\": not in this Grindr version")
        }

        if (listOf(
                K.CASCADE_CACHE_STATE,
                K.CASCADE_CACHE_STATE_GET_ITEMS,
                K.CASCADE_CACHED_PROFILE,
                K.CASCADE_CACHED_PROFILE_IS_BOOSTING,
                K.CASCADE_CACHED_PROFILE_GET_PROFILE_ID,
            ).all { GrindrNames.has(it) }
        ) {
            findClass(serverDrivenCascadeCachedState).hook(GrindrNames.name(K.CASCADE_CACHE_STATE_GET_ITEMS), HookStage.AFTER) { param ->
                val items = param.getResult() as? List<*> ?: return@hook
                boostedProfiles = items
                    .filter { (it?.javaClass?.name ?: "") == serverDrivenCascadeCachedProfile }
                    .filter { getObjectField(it, GrindrNames.name(K.CASCADE_CACHED_PROFILE_IS_BOOSTING)) as? Boolean == true }
                    .mapNotNullTo(HashSet()) { callMethod(it, GrindrNames.name(K.CASCADE_CACHED_PROFILE_GET_PROFILE_ID)) as? String }
            }
        } else {
            logi("Profile details will leave out \"(Boosting)\": not in this Grindr version")
        }

        findClass(blockedProfilesObserver).hook("onChanged", HookStage.AFTER) { param ->
            val obj = getObjectField(param.thisObject(), GrindrNames.name(K.BLOCK_BLOCKED_PROFILES_OBSERVER_TARGET))
            val profileList = getObjectField(obj, GrindrNames.name(K.BLOCK_BLOCKED_PROFILES_TARGET_PROFILE_LIST)) as ArrayList<*>

            for (profile in profileList) {
                val profileId = callMethod(profile, GrindrNames.name(K.BLOCK_BLOCKED_PROFILE_GET_PROFILE_ID)) as String
                val name = callMethod(profile, GrindrNames.name(K.BLOCK_BLOCKED_PROFILE_GET_DISPLAY_NAME)) as? String
                // Grindr passes the same profiles again when the list changes, so the ID may be there already.
                val displayName = BlockedNames.withId(name, profileId)
                if (displayName != name) {
                    setObjectField(profile, GrindrNames.name(K.BLOCK_BLOCKED_PROFILE_DISPLAY_NAME), displayName)
                }
            }
        }

        findClass(profileViewHolder).hookConstructor(HookStage.AFTER) { param ->
            val textView =
                getObjectField(param.thisObject(), GrindrNames.name(K.BLOCK_BLOCKED_PROFILE_VIEW_HOLDER_NAME_TEXT)) as TextView

            textView.setOnLongClickListener {
                val profileId = BlockedNames.idFrom(textView.text.toString())
                    ?: return@setOnLongClickListener false

                copyToClipboard("Profile ID", profileId)
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Profile ID: $profileId")
                true
            }
        }

        Guard.step("noting why a profile can't be loaded", ::logw) { ProfileFailures.start() }

        findClass(profileBarView).hook(GrindrNames.name(K.PROFILE_PROFILE_BAR_VIEW_SET_PROFILE), HookStage.BEFORE) { param ->
            val barProfile = param.arg<Any>(GrindrNames.arg(K.PROFILE_PROFILE_BAR_VIEW_SET_PROFILE_PROFILE))
            val profileId = getObjectField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_PROFILE_ID)) as String
            val accountCreationTime =
                formatEpochSeconds(GrindrPlus.spline.invert(profileId.toDouble()).toLong())
            val distance = callMethod(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_GET_DISTANCE)) ?: "Unknown (hidden)"
            setObjectField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_DISTANCE), distance)

            if (profileId in boostedProfiles) {
                val lastSeen = callMethod(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_GET_LAST_SEEN_TEXT))
                setObjectField(
                    barProfile,
                    GrindrNames.name(K.PROFILE_BAR_PROFILE_LAST_SEEN_TEXT),
                    withBoostingMark(lastSeen?.toString())
                )
            }

            val grindrName = callMethod(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_GET_DISPLAY_NAME))
            val notLoaded = isEmptyProfile(grindrName?.toString(), profileId) && lookupFailed(barProfile)
            if (notLoaded) {
                setObjectField(
                    barProfile,
                    GrindrNames.name(K.PROFILE_BAR_PROFILE_LAST_SEEN_TEXT),
                    profileNotLoadedText(ProfileFailures.of(profileId))
                )
            }

            val displayName = if (notLoaded) profileId else grindrName ?: profileId
            setObjectField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_DISPLAY_NAME), displayName)

            val viewBinding = getObjectField(param.thisObject(), GrindrNames.name(K.PROFILE_PROFILE_BAR_VIEW_BINDING))
            val displayNameTextView = getObjectField(viewBinding, GrindrNames.name(K.PROFILE_PROFILE_BAR_BINDING_DISPLAY_NAME)) as TextView

            displayNameTextView.setOnLongClickListener {
                GrindrPlus.showToast(Toast.LENGTH_LONG, "Profile ID: $profileId")
                copyToClipboard("Profile ID", profileId)
                true
            }

            displayNameTextView.setOnClickListener {
                val properties =
                    mapOf(
                        "Estimated creation" to accountCreationTime,
                        "Profile ID" to profileId,
                        "Approximate distance" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_APPROXIMATE_DISTANCE)) as? Boolean,
                        "Favorite" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_FAVORITE)) as? Boolean,
                        "From viewed me" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_FROM_VIEWED_ME)) as? Boolean,
                        "JWT boosting" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_JWT_BOOSTING)) as? Boolean,
                        "New" to Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_NEW)) as? Boolean,
                        "Teleporting" to
                                (if (GrindrNames.has(K.PROFILE_BAR_PROFILE_IS_TELEPORTING))
                                    Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_TELEPORTING)) as? Boolean
                                else null),
                        "Online now" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_ONLINE_NOW)) as? Boolean,
                        "Is roaming" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_ROAMING)) as? Boolean,
                        "Found via roam" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_FOUND_VIA_ROAM)) as? Boolean,
                        "Is top pick" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_TOP_PICK)) as? Boolean,
                        "Is visiting" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_IS_VISITING)) as? Boolean,
                        "Is distance approximate" to
                                Utils.safeGetField(barProfile, GrindrNames.name(K.PROFILE_BAR_PROFILE_APPROXIMATE_DISTANCE)) as? Boolean,
                    )
                        .filterValues { it != null }

                val detailsText = properties.map { (key, value) -> "• $key: $value" }.joinToString("\n")

                val dialog =
                    AlertDialog.Builder(it.context)
                        .setTitle("Hidden profile details")
                        .setMessage(detailsText)
                        .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
                        .setNeutralButton("Copy Details") { dialog, _ ->
                            copyToClipboard("Profile Details", detailsText)
                            GrindrPlus.showToast(Toast.LENGTH_SHORT, "Profile details copied to clipboard")
                            dialog.dismiss()
                        }
                        .create()

                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(android.graphics.Color.WHITE)
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(android.graphics.Color.WHITE)
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(android.graphics.Color.WHITE)
                }

                dialog.show()
            }
        }

        // DistanceUtils.c(boolean z2, double d11, boolean z6)
        // z2 = isAbbreviated, d11 = distance in meters, z6 = isFeet/imperial
        findClass(distanceUtils).hook(GrindrNames.name(K.PROFILE_DISTANCE_UTILS_FORMAT_DISTANCE), HookStage.AFTER) { param ->
            val isAbbreviated = param.arg<Boolean>(GrindrNames.arg(K.PROFILE_DISTANCE_UTILS_FORMAT_DISTANCE_IS_ABBREVIATED))
            val distance = param.arg<Double>(GrindrNames.arg(K.PROFILE_DISTANCE_UTILS_FORMAT_DISTANCE_DISTANCE))
            val isFeet = param.arg<Boolean>(GrindrNames.arg(K.PROFILE_DISTANCE_UTILS_FORMAT_DISTANCE_IS_FEET))

            param.setResult(
                if (isFeet) {
                    val feet = (distance * 3.280839895).roundToInt()
                    if (feet < 5280) {
                        String.format("%d feet", feet)
                    } else {
                        String.format("%d miles %d feet", feet / 5280, feet % 5280)
                    }
                } else {
                    val meters = distance.roundToInt()
                    if (meters < 1000) {
                        String.format("%d meters", meters)
                    } else {
                        String.format("%d km %d m", meters / 1000, meters % 1000)
                    }
                }
            )
        }

        findClass(profileViewState).hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_GET_WEIGHT), HookStage.AFTER) { param ->
            if (Config.get("show_bmi_in_profile", true) as Boolean) {
                val weight = param.getResult()
                val height = callMethod(param.thisObject(), GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_GET_HEIGHT))

                if (weight != null && height != null) {
                    if (Config.get("do_gui_safety_checks", true) as Boolean) {
                        if (weight.toString().contains("(")) {
                            logw("BMI details are already present?")
                            return@hook
                        }
                    }
                    val bmi = bmiFrom(weight.toString(), height.toString()) ?: return@hook
                    val label = bmiLabel(bmi) ?: return@hook
                    param.setResult("$weight - ${String.format("%.1f", bmi)} ($label)")
                }
            }
        }
    }

    /** Grindr's lookup of this profile failed. False when this Grindr version has no name for that. */
    private fun lookupFailed(profile: Any): Boolean {
        if (!GrindrNames.has(K.PROFILE_PROFILE_VIEW_STATE_GET_FETCH_STATE) || !GrindrNames.has(K.PROFILE_FETCH_STATE_ERROR)) return false
        val state = runCatching { callMethod(profile, GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_GET_FETCH_STATE)) }.getOrNull()
        return state?.javaClass?.name == GrindrNames.name(K.PROFILE_FETCH_STATE_ERROR)
    }
}

/** True for Grindr's empty stand-in for a profile it doesn't have (its name may already be the ID set here). */
internal fun isEmptyProfile(name: String?, profileId: String): Boolean = name.isNullOrBlank() || name == profileId

/** The names in the blocked list, with the profile ID behind them. */
internal object BlockedNames {
    private val trailingId = Regex("\\((\\d+)\\)$")

    /** [name] with " (id)" behind it, once; just the ID when there is no name. */
    fun withId(name: String?, id: String): String = when {
        name.isNullOrEmpty() -> id
        name == id || name.endsWith(" ($id)") -> name
        else -> "$name ($id)"
    }

    /** The profile ID in a text made by [withId], or null when there is none. */
    fun idFrom(text: String): String? =
        trailingId.find(text)?.groupValues?.get(1)
            ?: text.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
}

/** The "last seen" text of a boosting profile. Grindr may fill the same profile again, so the mark is added once. */
internal fun withBoostingMark(lastSeen: String?): String = when {
    lastSeen.isNullOrBlank() -> "Boosting"
    lastSeen == "Boosting" || lastSeen.endsWith("(Boosting)") -> lastSeen
    else -> "$lastSeen (Boosting)"
}

/** The usual name for a BMI, or null when it isn't a real number (a height of 0). */
internal fun bmiLabel(bmi: Double): String? = when {
    !bmi.isFinite() -> null
    bmi < 18.5 -> "Underweight"
    bmi < 25.0 -> "Normal weight"
    bmi < 30.0 -> "Overweight"
    else -> "Obese"
}
