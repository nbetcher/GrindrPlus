package com.grindrplus.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

/**
 * Android's own file window, opened from a Grindr screen. The answer arrives in the screen's onActivityResult, which
 * is hooked on first use. Call everything here on the main thread. When Grindr is closed while the window is open,
 * the answer is lost and the user has to choose again.
 */
object FilePicker {
    private const val REQUEST_CODE = 0x4750

    private var hooked = false
    private var waiting: ((Activity, Uri) -> Unit)? = null

    /** Lets the user choose where to save [fileName]. [onPicked] gets the screen and the new file; not called on cancel. */
    fun create(activity: Activity, fileName: String, onPicked: (Activity, Uri) -> Unit) = show(
        activity,
        Intent(Intent.ACTION_CREATE_DOCUMENT).putExtra(Intent.EXTRA_TITLE, fileName),
        "No file app found. Use Copy instead",
        onPicked
    )

    /** Lets the user choose a text file. [onPicked] gets the screen and the file; not called on cancel. */
    fun open(activity: Activity, onPicked: (Activity, Uri) -> Unit) = show(
        activity,
        Intent(Intent.ACTION_OPEN_DOCUMENT),
        "No file app found",
        onPicked
    )

    private fun show(activity: Activity, intent: Intent, noApp: String, onPicked: (Activity, Uri) -> Unit) {
        try {
            hookResult()
            waiting = onPicked
            activity.startActivityForResult(
                intent.addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain"),
                REQUEST_CODE
            )
        } catch (t: Throwable) {
            waiting = null
            Logger.e("Couldn't open the file window: ${t.message}")
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (t is ActivityNotFoundException) noApp else "Couldn't open the file window"
            )
        }
    }

    private fun hookResult() {
        if (hooked) return
        Activity::class.java.getDeclaredMethod(
            "onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java
        ).hook(HookStage.BEFORE) { param ->
            if (param.arg<Int>(0) != REQUEST_CODE) return@hook
            val onPicked = waiting ?: return@hook
            waiting = null
            if (param.arg<Int>(1) != Activity.RESULT_OK) return@hook
            val uri = param.argNullable<Intent>(2)?.data ?: return@hook
            onPicked(param.thisObject() as Activity, uri)
        }
        hooked = true
    }
}
