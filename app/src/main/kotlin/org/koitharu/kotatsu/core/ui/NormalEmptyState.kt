package org.koitharu.kotatsu.core.ui

import android.graphics.drawable.LayerDrawable
import androidx.annotation.DrawableRes
import androidx.annotation.StyleRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.image.CoilImageView

internal fun CoilImageView.setEmptyStateIcon(@DrawableRes icon: Int) {
	val palette = when (icon) {
		R.drawable.ic_empty_favourites, R.drawable.ic_empty_history, R.drawable.ic_empty_feed ->
			context.normalChoicePalette()
		else -> null
	}
	if (palette == null) {
		setImageAsync(icon)
		return
	}

	// Isolate ?colorPrimary without duplicating paths or tinting the mascot's outline and paper.
	fun layer(@StyleRes overlay: Int) = resources.getDrawable(icon, resources.newTheme().apply {
		setTo(context.theme)
		applyStyle(overlay, true)
	}).mutate()

	val accent = layer(R.style.ThemeOverlay_MiyorareEmptyAccent).apply { setTint(palette.primary) }
	val artwork = layer(R.style.ThemeOverlay_MiyorareEmptyArtwork)
	// Feed paints accents above the paper. The heart and clock sit under their outlines.
	val layers = if (icon == R.drawable.ic_empty_feed) arrayOf(artwork, accent) else arrayOf(accent, artwork)
	disposeImage()
	setImageDrawable(LayerDrawable(layers))
}
