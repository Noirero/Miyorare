package org.koitharu.kotatsu.settings.about.whatsnew

import androidx.compose.ui.graphics.Color

/** Opaque feature-local palette; global accent and wallpaper never tint the dossier. */
internal data class DossierColors(
    val cover: Color, val card: Color, val rear: Color,
    val text: Color, val secondary: Color, val accent: Color,
    val inactive: Color, val cta: Color, val metal: Color, val seam: Color,
    val controlOutline: Color,
) {
    val inactiveText = Color(0xFFF0F4F8)
    val selected = Color(0xFF00667B)
    val selectedText = Color.White
    val cyan = Color(0xFF00D9EE)
    val ctaText = Color(0xFF071C23)

    companion object {
        fun resolve(dark: Boolean, amoled: Boolean): DossierColors = when {
            dark && amoled -> DossierColors(
                Color(0xFF101215), Color(0xFF1B2026), Color(0xFF242B33),
                Color(0xFFF0F4F8), Color(0xFFC3CCD5), Color(0xFF00D9EE),
                Color(0xFF242B33), Color(0xFF00D9EE), Color(0xFFA5B4C3),
                Color(0xFF53606E), Color(0xFF8997A5),
            )
            dark -> DossierColors(
                Color(0xFF252B32), Color(0xFF303842), Color(0xFF3D4854),
                Color(0xFFF0F4F8), Color(0xFFC3CCD5), Color(0xFF00D9EE),
                Color(0xFF303842), Color(0xFF00D9EE), Color(0xFFC3CCD5),
                Color(0xFF74818F), Color(0xFF8997A5),
            )
            else -> DossierColors(
                Color(0xFFE5E9EF), Color(0xFFD9E0E7), Color(0xFFC3CCD5),
                Color(0xFF202B38), Color(0xFF455361), Color(0xFF00667B),
                Color(0xFF303842), Color(0xFF00B8D0), Color(0xFF8493A3),
                Color(0xFF687789), Color(0xFF687789),
            )
        }
    }
}
