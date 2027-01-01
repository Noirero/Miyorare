package org.koitharu.kotatsu.core.prefs

/** Stable storage identifiers. Neither localized labels nor section order are persisted. */
internal enum class SurfaceStyle(val symbol: String) {
	DEFAULT("◈"), LIQUID("◒"), CALM("○"), LUMINOUS("✦"), ACRYLIC("▧"), SOFT("◌"), RAISED("◆")
}

internal enum class SurfacePart { NAVIGATION, SEARCH, CATEGORIES, PANELS }
internal enum class SurfacePreset { FULL, LIGHT, NAVIGATION, DEFAULT }

internal data class SurfaceChoice(val style: SurfaceStyle = SurfaceStyle.DEFAULT, val strength: Int = 50) {
	init { require(strength in 0..100) }
}

internal data class SurfaceStyles(
	val main: SurfaceChoice = SurfaceChoice(),
	val overrides: Map<SurfacePart, SurfaceChoice> = emptyMap(),
	val locked: Set<SurfacePart> = emptySet(),
	val economy: Boolean = false,
	val reduceMotion: Boolean = false,
) {
	val minimalNavigationMotion: Boolean get() = reduceMotion || economy

	fun resolve(part: SurfacePart?) = part?.let { overrides[it] } ?: main

	fun choose(part: SurfacePart?, choice: SurfaceChoice): SurfaceStyles = when (part) {
		null -> copy(main = choice)
		else -> copy(overrides = overrides + (part to choice))
	}

	fun follow(part: SurfacePart) = copy(overrides = overrides - part, locked = locked - part)

	// Freeze the effective choice, including its strength, even for a previously inherited section.
	fun lock(part: SurfacePart, enabled: Boolean) = if (enabled) {
		choose(part, resolve(part)).copy(locked = locked + part)
	} else {
		copy(locked = locked - part)
	}

	fun preset(preset: SurfacePreset): SurfaceStyles {
		val base = when (preset) {
			SurfacePreset.FULL -> SurfaceChoice(SurfaceStyle.LIQUID, 80)
			SurfacePreset.LIGHT -> SurfaceChoice(SurfaceStyle.SOFT, 30)
			else -> SurfaceChoice()
		}
		val kept = overrides.filterKeys { it in locked }
		val parts = if (preset == SurfacePreset.NAVIGATION && SurfacePart.NAVIGATION !in locked) {
			kept + (SurfacePart.NAVIGATION to SurfaceChoice(SurfaceStyle.LIQUID))
		} else kept
		return copy(main = base, overrides = parts)
	}

	val mixed: Boolean get() = SurfacePart.entries.map { resolve(it).style }.toSet().size > 2

	// One native preference is a single atomic backup/restore unit. Old installs need no rewrite.
	fun encode() = buildString {
		append("1|${main.style}:${main.strength}|$economy|$reduceMotion")
		for (part in SurfacePart.entries) {
			val choice = overrides[part] ?: continue
			append("|${part}:${choice.style}:${choice.strength}:${part in locked}")
		}
	}

	companion object {
		const val KEY = "miyorare_surface_styles"

		fun parse(raw: Any?): SurfaceStyles? {
			if (raw !is String || raw.length > 256) return null
			val fields = raw.split('|')
			if (fields.size !in 4..8 || fields[0] != "1") return null
			val main = fields[1].split(':')
			if (main.size != 2) return null
			var result = SurfaceStyles(
				main = choice(main[0], main[1]) ?: return null,
				economy = fields[2].toBooleanStrictOrNull() ?: return null,
				reduceMotion = fields[3].toBooleanStrictOrNull() ?: return null,
			)
			for (field in fields.drop(4)) {
				val data = field.split(':')
				if (data.size != 4) return null
				val part = SurfacePart.entries.firstOrNull { it.name == data[0] } ?: return null
				if (part in result.overrides) return null
				result = result.choose(part, choice(data[1], data[2]) ?: return null)
					.lock(part, data[3].toBooleanStrictOrNull() ?: return null)
			}
			return result
		}

		private fun choice(name: String, value: String): SurfaceChoice? {
			val style = SurfaceStyle.entries.firstOrNull { it.name == name } ?: return null
			return SurfaceChoice(style, value.toIntOrNull()?.takeIf { it in 0..100 } ?: return null)
		}
	}
}
