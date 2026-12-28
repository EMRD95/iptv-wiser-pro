package dev.openstream.tv.ui

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Keeps UI content inside safe system bar and display cutout bounds under Android 15/16
 * forced edge-to-edge while keeping dark matching bar icons and full-bleed background color.
 * On Android TV (zero insets) and API 21-34 (non-edge-to-edge default), no extra padding is added.
 */
fun AppCompatActivity.applyEdgeToEdgeInsets(root: View, includeIme: Boolean = false) {
    WindowInsetsControllerCompat(window, window.decorView).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
    }
    val baseLeft = root.paddingLeft
    val baseTop = root.paddingTop
    val baseRight = root.paddingRight
    val baseBottom = root.paddingBottom
    val typeMask = WindowInsetsCompat.Type.systemBars() or
        WindowInsetsCompat.Type.displayCutout() or
        (if (includeIme) WindowInsetsCompat.Type.ime() else 0)
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
        val insets = windowInsets.getInsets(typeMask)
        view.setPadding(
            baseLeft + insets.left,
            baseTop + insets.top,
            baseRight + insets.right,
            baseBottom + insets.bottom
        )
        WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(root)
}

/**
 * Keeps fullscreen player controls clear of camera cutouts / punch-holes while letting the video
 * surface extend seamlessly edge-to-edge behind transient system bars.
 */
fun AppCompatActivity.applyCutoutInsets(overlay: View) {
    val baseLeft = overlay.paddingLeft
    val baseTop = overlay.paddingTop
    val baseRight = overlay.paddingRight
    val baseBottom = overlay.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(overlay) { view, windowInsets ->
        val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
        view.setPadding(
            baseLeft + cutout.left,
            baseTop + cutout.top,
            baseRight + cutout.right,
            baseBottom + cutout.bottom
        )
        windowInsets
    }
    ViewCompat.requestApplyInsets(overlay)
}
