package com.mindful.android

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Runtime shield that blocks split-screen and HyperOS/Android floating (freeform)
 * windows even if the OEM overrides `android:resizeableActivity="false"`.
 *
 * Covers the Activity content completely with a touch-absorbing fullscreen view
 * while `isInMultiWindowMode` is true, and removes it automatically once fullscreen.
 */
class MultiWindowGuard(private val activity: Activity) {
    private var shieldView: FrameLayout? = null
    private var lastToastMs: Long = 0L

    fun sync(isInMultiWindow: Boolean = isCurrentlyMultiWindow()) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (isInMultiWindow) {
            showShield()
        } else {
            hideShield()
        }
    }

    private fun isCurrentlyMultiWindow(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInMultiWindowMode

    private fun showShield() {
        if (shieldView != null) return
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return

        val density = activity.resources.displayMetrics.density
        val pad = (24 * density).toInt()

        val message = TextView(activity).apply {
            text = "Split screen & floating windows are disabled.\nExit split screen or close this floating window to continue."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(pad, 0, pad, (16 * density).toInt())
        }

        val btn = Button(activity).apply {
            text = "Open Fullscreen"
            isAllCaps = false
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.WHITE)
            val hPad = (20 * density).toInt()
            val vPad = (10 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            setOnClickListener {
                val relaunch = Intent(activity.applicationContext, activity.javaClass).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                runCatching { activity.startActivity(relaunch) }
                activity.finish()
            }
        }

        val inner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(message)
            addView(
                btn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val overlay = FrameLayout(activity).apply {
            setBackgroundColor(Color.parseColor("#FF0A0A0D"))
            isClickable = true
            isFocusable = true
            setOnTouchListener { _, _ -> true }
            addView(
                inner,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )
        }

        contentRoot.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.bringToFront()
        shieldView = overlay

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastToastMs > 2_000L) {
            lastToastMs = now
            Toast.makeText(
                activity,
                "Split screen & floating windows are disabled for Mindful.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun hideShield() {
        val view = shieldView ?: return
        shieldView = null
        (view.parent as? ViewGroup)?.removeView(view)
    }

    fun dispose() {
        hideShield()
    }
}
