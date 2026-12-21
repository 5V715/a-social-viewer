package dev.silas.socialviewer

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout

/** Settings dialog for the story viewer address (see [StoryViewer]). */
object ViewerDialog {
    fun show(activity: Activity) {
        val prefs = StoryViewerPrefs(activity)
        val input = EditText(activity).apply {
            setText(prefs.address)
            hint = activity.getString(R.string.viewer_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val box = FrameLayout(activity).apply {
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.viewer_title)
            .setMessage(R.string.viewer_message)
            .setView(box)
            .setPositiveButton(R.string.viewer_save, null) // validated below
            .setNeutralButton(R.string.viewer_use_instagram) { _, _ -> prefs.address = "" }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = input.text.toString().trim()
                if (address.isNotEmpty() && !StoryViewer.isValid(address)) {
                    input.error = activity.getString(R.string.viewer_invalid)
                } else {
                    prefs.address = address
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }
}
