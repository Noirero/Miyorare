package org.koitharu.kotatsu.main.ui.nav

/** Keep the existing glass brush and chrome; Solid supplies an opaque theme-derived base beneath it. */
internal fun navigationBackgroundColor(container: Int, hasGlass: Boolean, solidBackground: Boolean): Int = when {
	solidBackground -> container or 0xFF000000.toInt()
	hasGlass -> 0x00000000
	else -> container
}
