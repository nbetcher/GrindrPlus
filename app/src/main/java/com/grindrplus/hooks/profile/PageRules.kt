package com.grindrplus.hooks.profile

/** How long a page may stay empty before it is reported. */
internal const val PAGE_WAIT_MS = 8_000L

/** A page bound ahead of time isn't on screen yet: it is looked at again this many times. */
internal const val PAGE_MAX_LOOKS = 8

internal enum class PageCheck { FORGET, LOOK_AGAIN, REPORT }

/**
 * What to do with a page some time after it was bound to the profile [boundId]. [filledId] is the profile it last got
 * content for, [looks] how often it was looked at, this time included.
 */
internal fun checkPage(stillBound: Boolean, boundId: String, filledId: String?, attached: Boolean, looks: Int): PageCheck =
    when {
        !stillBound || filledId == boundId -> PageCheck.FORGET
        attached -> PageCheck.REPORT
        looks < PAGE_MAX_LOOKS -> PageCheck.LOOK_AGAIN
        else -> PageCheck.FORGET
    }

/** What Grindr's page content builder is waiting for, from its saved step. */
internal fun pageStepName(step: Int?): String = when (val n = step?.and(Int.MAX_VALUE)) {
    null -> "not known"
    0 -> "0 (start)"
    1 -> "1 (genders)"
    2 -> "2 (Right Now post)"
    3 -> "3 (explicit-images setting)"
    4, 6 -> "$n (insights)"
    5, 7 -> "$n (insights texts)"
    8 -> "8 (pronouns)"
    9, 10 -> "$n (last tap)"
    11 -> "11 (travel plans)"
    else -> "$n"
}
