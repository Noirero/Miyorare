package org.koitharu.kotatsu.core.ui

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.search.SearchBar
import kotlin.math.roundToInt
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.SurfacePart

/**
 * Keeps MainActivity's search row on the same Modern glass geometry as Normal Favourites.
 *
 * Favourites still owns its richer decorative header, but search/settings/overflow are shared
 * MainActivity controls. Styling them here prevents Updates/History/Explore from falling back to
 * the old Material pill after the Favourites header detaches.
 */
fun View.applyMiyorareSharedMainChrome() {
    val palette = context.miyorareViewPaletteFromPreferences() ?: return
    val searchBar = findViewById<SearchBar>(R.id.search_bar) ?: return
    val searchRow = findViewById<LinearLayout>(R.id.layout_search)
    val density = resources.displayMetrics.density
    fun dp(value: Float) = (value * density).roundToInt()

    val glass = palette.neonGlass()
    val darkTheme = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val fillBase = if (darkTheme) {
        ColorUtils.blendARGB(glass.surfaceStrong, glass.innerHighlight, 0.08f)
    } else {
        ColorUtils.blendARGB(palette.surfaceContainer, palette.primary, 0.06f)
    }
    val fill = ColorUtils.setAlphaComponent(fillBase, if (darkTheme) 92 else 58)
    val sideControlSize = dp(MiyorareFavouritesVisualSpec.SEARCH_SIDE_BUTTON_DP)
    val radius = dp(MiyorareFavouritesVisualSpec.SEARCH_RADIUS_DP).toFloat()

    searchRow?.takeIf { it.childCount >= 3 }?.apply {
        setPaddingRelative(
            dp(MiyorareFavouritesVisualSpec.SEARCH_ROW_HORIZONTAL_MARGIN_DP),
            paddingTop,
            dp(MiyorareFavouritesVisualSpec.SEARCH_ROW_HORIZONTAL_MARGIN_DP),
            dp(MiyorareFavouritesVisualSpec.SEARCH_ROW_BOTTOM_PADDING_DP),
        )
        // Layout-w600dp-land starts with a page title. The action frames must be selected
        // by their contained buttons, not by the first/last position in the search row.
        val settingsFrame = findViewById<MaterialButton>(R.id.button_settings)?.parent as? View
        (settingsFrame?.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
            params.width = sideControlSize
            params.height = sideControlSize
            params.marginEnd = dp(MiyorareFavouritesVisualSpec.SEARCH_CONTROL_GAP_DP)
            settingsFrame?.layoutParams = params
        }
        val overflowFrame = findViewById<MaterialButton>(R.id.button_overflow)?.parent as? View
        (overflowFrame?.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
            params.width = sideControlSize
            params.height = sideControlSize
            overflowFrame?.layoutParams = params
        }
    }

    searchBar.apply {
        val visualHeight = dp(MiyorareFavouritesVisualSpec.SEARCH_VISUAL_HEIGHT_DP)
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            val gap = dp(MiyorareFavouritesVisualSpec.SEARCH_CONTROL_GAP_DP)
            params.height = visualHeight
            params.leftMargin = 0
            params.rightMargin = gap
            params.marginStart = 0
            params.marginEnd = gap
            layoutParams = params
        } ?: run {
            layoutParams = layoutParams.apply { height = visualHeight }
        }
        minimumHeight = visualHeight
        backgroundTintList = ColorStateList.valueOf(fill)
        // Width zero is enough to hide SearchBar's native stroke. Do not mutate its stroke color here:
        // this Material version may leave the internal ColorStateList null until later, and its
        // setter dereferences getDefaultColor(), crashing MainActivity during startup.
        setStrokeWidth(0f)
        foreground = createSharedMainGlassOutline(
            glass = glass,
            radius = radius,
            density = density,
            darkTheme = darkTheme,
        )
        elevation = 0f
    }

    for (id in intArrayOf(R.id.button_settings, R.id.button_overflow)) {
        findViewById<MaterialButton>(id)?.apply {
            layoutParams = layoutParams.apply {
                width = sideControlSize
                height = sideControlSize
                if (this is FrameLayout.LayoutParams) gravity = Gravity.CENTER
            }
            minimumWidth = sideControlSize
            minimumHeight = sideControlSize
            setInsetTop(0)
            setInsetBottom(0)
            backgroundTintList = ColorStateList.valueOf(fill)
            iconTint = ColorStateList.valueOf(if (darkTheme) glass.content else palette.onSurface)
            cornerRadius = radius.roundToInt()
            strokeWidth = 0
            strokeColor = ColorStateList.valueOf(Color.TRANSPARENT)
            foreground = createSharedMainGlassOutline(
                glass = glass,
                radius = radius,
                density = density,
                darkTheme = darkTheme,
            )
            elevation = 0f
        }
    }
    applySurfaceSearch(palette)
}

internal fun View.applySurfaceSearch(palette: MiyorareViewPalette, resolved: SurfaceMaterial? = null) {
    val radius = resources.displayMetrics.density * MiyorareFavouritesVisualSpec.SEARCH_RADIUS_DP
    val row = findViewById<ViewGroup>(R.id.layout_search) ?: return
    // The Favourites header calls this on the window decor. Resolve the Activity
    // from the inflated row, since a DecorContext can end at the application.
    val style = resolved ?: row.surfaceMaterial(SurfacePart.SEARCH, palette) ?: return
    val controls = mutableListOf<View>()
    row.findViewById<SearchBar>(R.id.search_bar)?.apply {
        controls.add(this)
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        textView.setHintTextColor(style.ink)
        textView.setTextColor(style.ink)
        textView.compoundDrawableTintList = ColorStateList.valueOf(style.ink)
        setStrokeWidth(0f)
        navigationIcon?.mutate()?.setTint(style.ink)
        foreground = null
    }
    for (id in intArrayOf(R.id.button_settings, R.id.button_overflow)) {
        row.findViewById<MaterialButton>(id)?.apply {
            controls.add(this)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            iconTint = ColorStateList.valueOf(style.ink)
            strokeWidth = 0
            foreground = null
        }
    }
    row.background = SurfaceRow(row, controls, style.forSearchRow(), radius)
}

private fun createSharedMainGlassOutline(
    glass: MiyorareNeonGlassColors,
    radius: Float,
    density: Float,
    darkTheme: Boolean,
): Drawable {
    // One soft halo + one crisp edge. The previous outer/mid/near/edge stack looked like
    // nested controls on bright backgrounds, especially around Search and the two side buttons.
    val glowWidth = ((if (darkTheme) 7f else 5f) * density).roundToInt().coerceAtLeast(1)
    val glowAlphaFactor = if (darkTheme) 0.12f else 0.07f
    val edgeAlphaFactor = if (darkTheme) 0.92f else 0.68f

    val halo = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = radius
        setStroke(
            glowWidth,
            ColorUtils.setAlphaComponent(
                glass.glow,
                (Color.alpha(glass.glow) * glowAlphaFactor).roundToInt(),
            ),
        )
    }
    val edge = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = (radius - density).coerceAtLeast(0f)
        setStroke(
            density.roundToInt().coerceAtLeast(1),
            ColorUtils.setAlphaComponent(
                glass.borderStrong,
                (Color.alpha(glass.borderStrong) * edgeAlphaFactor).roundToInt(),
            ),
        )
    }
    return LayerDrawable(
        arrayOf(
            halo,
            InsetDrawable(edge, density.roundToInt().coerceAtLeast(1)),
        ),
    )
}
